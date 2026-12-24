package com.macedonga.visor.connection

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.telephony.SmsManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One picture or video, with an optional caption, as an MMS through Android's MMS service ([MmsPdu] writes it).
 * Android files what a non-default app sends in the SMS store.
 */
object Mms {
    /** Sends [image] to [to]; null when the carrier took it, else why not. */
    suspend fun send(context: Context, to: String, image: ByteArray, caption: String): String? {
        val jpeg = fit(image, maxBytes(context)) ?: return "The picture could not be read"
        return deliver(context, MmsPdu.sendReq(to, MmsMedia.jpeg(jpeg), caption))
    }

    /** Sends [mp4], [durationMs] long and already within [maxBytes], to [to]; null when the carrier took it, else why not. */
    suspend fun sendVideo(context: Context, to: String, mp4: ByteArray, durationMs: Long, caption: String): String? {
        if (mp4.size > maxBytes(context)) return "The video is too big for a picture message"
        return deliver(context, MmsPdu.sendReq(to, MmsMedia.mp4(mp4, durationMs), caption))
    }

    private suspend fun deliver(context: Context, pdu: ByteArray): String? {
        val dir = File(context.cacheDir, "mms").apply { mkdirs() }
        val file = File(dir, "${UUID.randomUUID()}.pdu").apply { writeBytes(pdu) }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        // The MMS service reads the message from the uri in its own process.
        for (pkg in listOf("com.android.phone", "com.android.mms.service")) {
            runCatching { context.grantUriPermission(pkg, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
        val action = "${context.packageName}.MMS_SENT.${UUID.randomUUID()}"
        val result = CompletableDeferred<Int>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                result.complete(resultCode)
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        return try {
            val sent = PendingIntent.getBroadcast(context, 0, Intent(action).setPackage(context.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT)
            context.getSystemService(SmsManager::class.java).sendMultimediaMessage(context, uri, null, null, sent)
            when (val code = withTimeoutOrNull(SEND_TIMEOUT_MS) { result.await() }) {
                null -> "No answer from the phone's MMS service"
                Activity.RESULT_OK -> null
                else -> "Not sent (MMS error $code)"
            }
        } catch (e: Exception) {
            e.message ?: e.toString()
        } finally {
            context.unregisterReceiver(receiver)
            file.delete()
        }
    }

    /** The most an MMS may hold here, less room for the headers and the words. SmsManager's MMS config needs no permission. */
    fun maxBytes(context: Context): Int {
        val max = runCatching { context.getSystemService(SmsManager::class.java).carrierConfigValues.getInt(SmsManager.MMS_CONFIG_MAX_MESSAGE_SIZE, 0) }.getOrDefault(0)
        return (if (max > 0) max else DEFAULT_MAX_BYTES) - PDU_ROOM
    }

    /** The picture as a JPEG under [maxBytes]: scaled to at most 1600 px, then lower quality until it fits. */
    private fun fit(image: ByteArray, maxBytes: Int): ByteArray? {
        val bitmap = runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(image))) { decoder, info, _ ->
                val side = maxOf(info.size.width, info.size.height)
                if (side > MAX_SIDE) decoder.setTargetSampleSize((side + MAX_SIDE - 1) / MAX_SIDE)
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        }.getOrNull() ?: return null
        var scaled = bitmap
        while (true) {
            for (quality in intArrayOf(85, 70, 55, 40)) {
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality, out)
                if (out.size() <= maxBytes) return out.toByteArray()
            }
            if (scaled.width < 320) return null
            scaled = Bitmap.createScaledBitmap(scaled, scaled.width * 3 / 4, scaled.height * 3 / 4, true)
        }
    }

    private const val DEFAULT_MAX_BYTES = 300 * 1024
    private const val PDU_ROOM = 8 * 1024
    private const val MAX_SIDE = 1600
    private const val SEND_TIMEOUT_MS = 120_000L
}
