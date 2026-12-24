package com.macedonga.visor.core.media

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** A video made small enough for a picture message: how long it runs, and whether it was cut short. */
class Shrunk(val file: File, val durationMs: Long, val cut: Boolean)

/** How a video fits in so many bytes: how much of it to keep, its short side, and its video bitrate. */
internal data class ShrinkPlan(val keepMs: Long, val shortSide: Int, val videoBps: Int)

private const val AUDIO_BPS = 48_000
private const val MIN_VIDEO_BPS = 150_000
private const val MAX_VIDEO_BPS = 2_000_000

/**
 * [durationMs] of video in [maxBytes]: the bitrate the length leaves, a tenth kept back for the container and the
 * encoder's overshoot. A clip too long for [MIN_VIDEO_BPS] keeps only its first part.
 */
internal fun shrinkPlan(durationMs: Long, maxBytes: Int): ShrinkPlan {
    val bits = maxBytes * 8.0 * 0.9
    val keepMs = minOf(durationMs, (bits / (MIN_VIDEO_BPS + AUDIO_BPS) * 1000).toLong()).coerceAtLeast(1)
    val video = (bits / (keepMs / 1000.0) - AUDIO_BPS).toInt().coerceIn(MIN_VIDEO_BPS, MAX_VIDEO_BPS)
    val side = when {
        video >= 900_000 -> 720
        video >= 400_000 -> 480
        else -> 360
    }
    return ShrinkPlan(keepMs, side, video)
}

/**
 * [input] re-encoded into [output] to fit in [maxBytes] for a picture message: H.264 and AAC, smaller frames, and the
 * first part only of a long clip. Tried again at a lower bitrate when the encoder overshoots. Throws when it cannot.
 */
@OptIn(UnstableApi::class)
fun shrinkVideo(context: Context, input: Uri, output: File, maxBytes: Int): Shrunk {
    val retriever = MediaMetadataRetriever()
    val (durationMs, shortSide) = try {
        retriever.setDataSource(context, input)
        fun int(key: Int) = retriever.extractMetadata(key)?.toLongOrNull() ?: 0L
        int(MediaMetadataRetriever.METADATA_KEY_DURATION) to
            minOf(int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)).toInt()
    } finally {
        retriever.release()
    }
    check(durationMs > 0 && shortSide > 0) { "no video track" }
    val plan = shrinkPlan(durationMs, maxBytes)
    var bitrate = plan.videoBps
    repeat(TRIES) {
        export(context, input, output, plan.keepMs.takeIf { it < durationMs }, minOf(plan.shortSide, shortSide), bitrate)
        if (output.length() in 1L..maxBytes.toLong()) return Shrunk(output, plan.keepMs, plan.keepMs < durationMs)
        bitrate = (bitrate * 0.7).toInt()
    }
    error("it came out too big for a picture message")
}

@OptIn(UnstableApi::class)
private fun export(context: Context, input: Uri, output: File, keepMs: Long?, shortSide: Int, videoBps: Int) {
    val media = MediaItem.Builder().setUri(input)
        .apply { if (keepMs != null) setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(keepMs).build()) }
        .build()
    val item = EditedMediaItem.Builder(media).setEffects(Effects(emptyList(), listOf(Presentation.createForShortSide(shortSide)))).build()
    val encoders = DefaultEncoderFactory.Builder(context)
        .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(videoBps).build())
        .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(AUDIO_BPS).build())
        .build()
    val thread = HandlerThread("shrink-video").apply { start() }
    val done = CountDownLatch(1)
    var failure: ExportException? = null
    var transformer: Transformer? = null
    try {
        // A Transformer lives on the thread whose looper it was built with.
        val handler = Handler(thread.looper)
        handler.post {
            transformer = Transformer.Builder(context)
                .setLooper(thread.looper)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoders)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) = done.countDown()

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        failure = exportException
                        done.countDown()
                    }
                })
                .build()
                .also { it.start(item, output.path) }
        }
        if (!done.await(EXPORT_MINUTES, TimeUnit.MINUTES)) {
            handler.post { transformer?.cancel() }
            error("it took over $EXPORT_MINUTES minutes")
        }
        failure?.let { throw it }
    } finally {
        thread.quitSafely()
    }
}

private const val TRIES = 3
private const val EXPORT_MINUTES = 5L
