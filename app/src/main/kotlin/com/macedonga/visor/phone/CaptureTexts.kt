package com.macedonga.visor.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import com.macedonga.visor.R
import com.macedonga.visor.connection.Mms
import com.macedonga.visor.connection.RequestLog
import com.macedonga.visor.connection.RequestSource
import com.macedonga.visor.core.assistant.HandsetDone
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.media.Capture
import com.macedonga.visor.core.media.CaptureType
import com.macedonga.visor.core.media.ImportProblem
import com.macedonga.visor.core.media.Kept
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.core.media.shrinkVideo
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.notify.GlassesNotification
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** A photo or video to text: on this phone already ([uri]), or still on the glasses ([capture]). */
internal data class CapturePick(val handle: String, val takenAt: Long, val video: Boolean, val uri: String? = null, val capture: Capture? = null)

private fun CaptureType.isPhoto() = this == CaptureType.PHOTO || this == CaptureType.LIVE

/**
 * The newest [photos] photos and [videos] videos taken since [since], oldest first: this phone's copies and what the
 * glasses still hold. Anything the person deleted from the phone is left out.
 */
internal fun newestCaptures(kept: Collection<Kept>, onGlasses: List<Capture>, dismissed: Set<String>, photos: Int, videos: Int, since: Long): List<CapturePick> {
    val here = kept.filter { it.handle !in dismissed && (it.type.isPhoto() || it.type == CaptureType.VIDEO) }
        .map { CapturePick(it.handle, it.takenAt, it.type == CaptureType.VIDEO, uri = it.uri) }
    val held = here.mapTo(HashSet()) { it.handle }
    val there = onGlasses.filter { it.handle !in held && it.handle !in dismissed && (it.type.isPhoto() || it.isVideo) }
        .mapNotNull { c -> c.takenAtMillis?.let { CapturePick(c.handle, it, c.isVideo, capture = c) } }
    val recent = (here + there).filter { it.takenAt >= since }.sortedByDescending { it.takenAt }
    return (recent.filter { !it.video }.take(photos) + recent.filter { it.video }.take(videos)).sortedBy { it.takenAt }
}

/** When the newest video since [since] was taken, if after [after]: an ask for photos only may have meant it. */
internal fun newerVideo(kept: Collection<Kept>, onGlasses: List<Capture>, since: Long, after: Long): Long? =
    (kept.filter { it.type == CaptureType.VIDEO }.map { it.takenAt } + onGlasses.filter { it.isVideo }.mapNotNull { it.takenAtMillis })
        .filter { it >= since && it > after }.maxOrNull()

/** "a photo", "3 photos and a video". */
internal fun captureWords(photos: Int, videos: Int): String {
    fun one(n: Int, what: String) = if (n == 1) "a $what" else "$n ${what}s"
    return listOfNotNull(one(photos, "photo").takeIf { photos > 0 }, one(videos, "video").takeIf { videos > 0 }).joinToString(" and ")
}

/**
 * The newest photos and videos the glasses took, texted for the assistant as picture messages, one MMS each with the
 * words on the first. What is still on the glasses comes over first, as an import brings it, and leaves the glasses as
 * an import's does; a video is made small enough for a picture message. It runs on its own after the answer: a notice
 * on the glasses, or on the phone without a Display, says how it went.
 */
@Singleton
class CaptureTexts @Inject constructor(
    @ApplicationContext private val context: Context,
    private val media: MediaImport,
    private val connection: GlassesConnection,
    private val requests: RequestLog,
    private val log: EventLog,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // One send at a time, so two asks do not fetch the same captures at once.
    private val one = Mutex()

    /** Starts sending the newest [photos] photos and [videos] videos to [contact], [words] with the first: what the model tells the wearer. */
    suspend fun send(contact: ContactNumber, photos: Int, videos: Int, words: String): HandsetDone {
        val connected = connection.state.value.link == LinkState.READY
        if (connected) freshList()
        val since = System.currentTimeMillis() - WINDOW_MS
        val kept = media.index.entries.value.values
        val onGlasses = media.captures.value
        val picks = newestCaptures(kept, onGlasses, media.index.dismissed.value, photos, videos, since)
        val asked = captureWords(photos, videos)
        if (picks.isEmpty()) {
            val why = if (connected) "The glasses took no ${if (videos > 0 && photos == 0) "videos" else "photos"} in the last two days."
            else "Nothing from the last two days is on the phone, and the glasses are not connected."
            return HandsetDone("$why Nothing was sent.", failed = true, subject = contact.name)
        }
        if (!connected && picks.any { it.uri == null }) {
            return HandsetDone("They are still on the glasses, which are not connected. Nothing was sent.", failed = true, subject = contact.name)
        }
        scope.launch { one.withLock { deliver(contact, picks, words) } }
        val found = captureWords(picks.count { !it.video }, picks.count { it.video })
        val taken = if (picks.size == 1) "taken ${at(picks[0].takenAt)}"
        else "taken between ${clock(picks.first().takenAt)} and ${clock(picks.last().takenAt)}"
        val fewer = if (found != asked) " Only $found from the last two days." else ""
        val video = if (videos > 0) "" else newerVideo(kept, onGlasses, since, picks.last().takenAt)
            ?.let { " The newest capture is a video, taken ${at(it)}, which was not asked for." }.orEmpty()
        val slow = when {
            picks.any { it.video } -> " A video is made small enough for a picture message first, so it looks softer and a long one is cut to its first part; it takes a few minutes."
            picks.any { it.uri == null } -> " What is still on the glasses comes over Wi-Fi first, so it takes a minute or two."
            else -> ""
        }
        val with = if (words.isBlank()) "" else " with the words"
        return HandsetDone(
            "Sending $found, $taken, to ${contact.label}$with.$fewer$video$slow Not sent yet: a notice on the glasses will say " +
                "when they have gone.",
            subject = contact.name,
        )
    }

    /** Asks the glasses for their list again and waits for it, so what was just taken is in it. */
    private suspend fun freshList() {
        val before = media.lists.value
        media.refresh()
        withTimeoutOrNull(LIST_MS) { media.lists.first { it > before } }
    }

    private suspend fun deliver(contact: ContactNumber, picks: List<CapturePick>, words: String) {
        val missing = picks.filter { it.uri == null }
        var fetchProblem: String? = null
        if (missing.isNotEmpty()) {
            log.add("Texts: fetching ${missing.size} from the glasses")
            media.import(missing.mapNotNull { it.capture })
            val handles = missing.mapTo(HashSet()) { it.handle }
            // Each one is here, is a problem the import reported, or is no longer coming.
            withTimeoutOrNull(if (missing.any { it.video }) FETCH_VIDEO_MS else FETCH_MS) {
                combine(media.index.entries, media.problem, media.inFlight) { entries, problem, flying ->
                    handles.all { it in entries || it in problem?.handles.orEmpty() || it !in flying }
                }.first { it }
            }
            fetchProblem = media.problem.value?.takeIf { p -> p.handles.any { it in handles } }?.let { problemWords(it.kind) }
        }
        val entries = media.index.entries.value
        var sent = 0
        var why: String? = null
        var cut = false
        for (p in picks) {
            val uri = p.uri ?: entries[p.handle]?.uri
            // The words go with the first that goes.
            val caption = if (sent == 0) words else ""
            val error = if (uri == null) {
                fetchProblem ?: "It did not come off the glasses"
            } else {
                val id = requests.start("mms://send/${contact.number}", RequestSource.SMS)
                val went = if (p.video) video(contact.number, Uri.parse(uri), caption) else photo(contact.number, Uri.parse(uri), caption)
                cut = cut || went.cut
                requests.finish(id, went.error ?: "sent as MMS", failed = went.error != null, bytes = went.bytes)
                went.error
            }
            if (error == null) sent++ else why = why ?: error
        }
        val title = contact.name.ifEmpty { contact.label }
        val all = captureWords(picks.count { !it.video }, picks.count { it.video })
        val text = when {
            why == null -> "${all.replaceFirstChar { it.uppercase() }} sent" + if (cut) " (the video cut to its first part)" else ""
            sent == 0 -> "Not sent: $why"
            else -> "$sent of ${picks.size} sent. The rest did not go: $why"
        }
        log.add("Texts: " + if (why == null) "sent $all to ${contact.label}" else "$sent of ${picks.size} went to ${contact.label}: $why")
        notice(title, text)
    }

    /** How one MMS went: why not, its size, and whether a video was cut to its first part. */
    private class Went(val error: String?, val bytes: Long, val cut: Boolean = false)

    private suspend fun photo(number: String, uri: Uri, caption: String): Went {
        val bytes = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            ?: return Went("The photo could not be read on the phone", 0)
        return Went(Mms.send(context, number, bytes, caption), bytes.size.toLong())
    }

    /** The video made small enough for a picture message, then sent. */
    private suspend fun video(number: String, uri: Uri, caption: String): Went {
        val out = File(File(context.cacheDir, "texts").apply { mkdirs() }, "${UUID.randomUUID()}.mp4")
        try {
            val shrunk = runCatching { shrinkVideo(context, uri, out, Mms.maxBytes(context)) }
                .getOrElse { return Went("The video could not be made small enough: ${it.message}", 0) }
            val bytes = shrunk.file.readBytes()
            return Went(Mms.sendVideo(context, number, bytes, shrunk.durationMs, caption), bytes.size.toLong(), shrunk.cut)
        } finally {
            out.delete()
        }
    }

    private fun problemWords(kind: ImportProblem.Kind): String = when (kind) {
        ImportProblem.Kind.WIFI_OFF -> "Turn on the phone's Wi-Fi: photos and videos come off the glasses over Wi-Fi"
        ImportProblem.Kind.NOT_ALLOWED -> "The app may not use Wi-Fi Direct, which brings photos and videos off the glasses"
        ImportProblem.Kind.CUT_OFF -> "The glasses went quiet before it came"
        else -> "It did not come off the glasses"
    }

    /** On the Display when it is there, else on the phone. */
    private fun notice(title: String, text: String) {
        val state = connection.state.value
        if (state.link == LinkState.READY && isDisplayBuild(state.info?.build)) {
            val note = GlassesNotification(
                key = "texts-${UUID.randomUUID()}",
                pkg = context.packageName,
                appName = context.applicationInfo.loadLabel(context.packageManager).toString(),
                title = title,
                text = text,
                postTime = System.currentTimeMillis(),
                type = GlassesNotification.TYPE_MIRRORED,
                provider = GlassesNotification.PROVIDER_MIRRORED,
            )
            val envelope = note.envelope()
            connection.submit { it.sendOnService(GlassesNotification.SVC, GlassesNotification.MT_UPSERT_CHUNK, envelope) }
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.photo_texts_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val n = Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(title).setContentText(text).setAutoCancel(true).build()
        runCatching { manager.notify(NOTIFICATION_ID, n) }
    }

    private companion object {
        const val WINDOW_MS = 48 * 3_600_000L
        const val LIST_MS = 5_000L
        const val FETCH_MS = 5 * 60_000L
        const val FETCH_VIDEO_MS = 12 * 60_000L
        const val CHANNEL = "photo_texts"
        const val NOTIFICATION_ID = 12

        /** "14:02" today, else "Mon 14:02". */
        fun clock(time: Long): String {
            val at = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
            return at.format(DateTimeFormatter.ofPattern(if (at.toLocalDate() == LocalDate.now()) "HH:mm" else "EEE HH:mm", Locale.ENGLISH))
        }

        /** "at 14:02" today, else "on Mon 14:02". */
        fun at(time: Long): String = (if (clock(time).contains(' ')) "on " else "at ") + clock(time)
    }
}
