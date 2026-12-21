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
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.notify.GlassesNotification
import dagger.hilt.android.qualifiers.ApplicationContext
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

/** A photo to text: on this phone already ([uri]), or still on the glasses ([capture]). */
internal data class PhotoPick(val handle: String, val takenAt: Long, val uri: String? = null, val capture: Capture? = null)

private fun CaptureType.isPhoto() = this == CaptureType.PHOTO || this == CaptureType.LIVE

/**
 * The newest [count] photos taken since [since], oldest first: this phone's copies and what the glasses still hold.
 * Videos are left out, and so is anything the person deleted from the phone.
 */
internal fun newestPhotos(kept: Collection<Kept>, onGlasses: List<Capture>, dismissed: Set<String>, count: Int, since: Long): List<PhotoPick> {
    val here = kept.filter { it.type.isPhoto() && it.handle !in dismissed }.map { PhotoPick(it.handle, it.takenAt, uri = it.uri) }
    val held = here.mapTo(HashSet()) { it.handle }
    val there = onGlasses.filter { it.type.isPhoto() && it.handle !in held && it.handle !in dismissed }
        .mapNotNull { c -> c.takenAtMillis?.let { PhotoPick(c.handle, it, capture = c) } }
    return (here + there).filter { it.takenAt >= since }.sortedByDescending { it.takenAt }.take(count).reversed()
}

/** When the newest video since [since] was taken, if one was taken after [after]: a photo ask may have meant it. */
internal fun newerVideo(kept: Collection<Kept>, onGlasses: List<Capture>, since: Long, after: Long): Long? =
    (kept.filter { it.type == CaptureType.VIDEO }.map { it.takenAt } + onGlasses.filter { it.isVideo }.mapNotNull { it.takenAtMillis })
        .filter { it >= since && it > after }.maxOrNull()

/**
 * The newest photos the glasses took, texted for the assistant as picture messages, one MMS each with the words on the
 * first. Photos still on the glasses come over first, as an import brings them, and leave the glasses as an import's
 * do. It runs on its own after the answer: a notice on the glasses, or on the phone without a Display, says how it went.
 */
@Singleton
class PhotoTexts @Inject constructor(
    @ApplicationContext private val context: Context,
    private val media: MediaImport,
    private val connection: GlassesConnection,
    private val requests: RequestLog,
    private val log: EventLog,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // One send at a time, so two asks do not fetch the same photos at once.
    private val one = Mutex()

    /** Starts sending the newest [count] photos to [contact], [words] with the first: what the model tells the wearer. */
    suspend fun send(contact: ContactNumber, count: Int, words: String): HandsetDone {
        val connected = connection.state.value.link == LinkState.READY
        if (connected) freshList()
        val now = System.currentTimeMillis()
        val since = now - WINDOW_MS
        val kept = media.index.entries.value.values
        val onGlasses = media.captures.value
        val picks = newestPhotos(kept, onGlasses, media.index.dismissed.value, count, since)
        if (picks.isEmpty()) {
            val why = if (connected) "The glasses took no photos in the last two days."
            else "No photos from the last two days are on the phone, and the glasses are not connected."
            return HandsetDone("$why Nothing was sent.", failed = true, subject = contact.name)
        }
        if (!connected && picks.any { it.uri == null }) {
            return HandsetDone(
                "The photos are still on the glasses, which are not connected. Nothing was sent.", failed = true, subject = contact.name,
            )
        }
        scope.launch { one.withLock { deliver(contact, picks, words) } }
        val photos = if (picks.size == 1) "1 photo" else "${picks.size} photos"
        val taken = if (picks.size == 1) "taken ${at(picks[0].takenAt)}"
        else "taken between ${clock(picks.first().takenAt)} and ${clock(picks.last().takenAt)}"
        val fewer = if (picks.size < count) " Only ${picks.size} were taken in the last two days." else ""
        val video = newerVideo(kept, onGlasses, since, picks.last().takenAt)
            ?.let { " The newest capture is a video, taken ${at(it)}; a video cannot go by text message." }.orEmpty()
        val fetch = if (picks.any { it.uri == null }) " Photos still on the glasses come over Wi-Fi first, so it takes a minute or two." else ""
        val with = if (words.isBlank()) "" else " with the words"
        return HandsetDone(
            "Sending $photos, $taken, to ${contact.label}$with.$fewer$video$fetch Not sent yet: a notice on the glasses will " +
                "say when they have gone.",
            subject = contact.name,
        )
    }

    /** Asks the glasses for their list again and waits for it, so a photo just taken is in it. */
    private suspend fun freshList() {
        val before = media.lists.value
        media.refresh()
        withTimeoutOrNull(LIST_MS) { media.lists.first { it > before } }
    }

    private suspend fun deliver(contact: ContactNumber, picks: List<PhotoPick>, words: String) {
        val missing = picks.filter { it.uri == null }
        var fetchProblem: String? = null
        if (missing.isNotEmpty()) {
            log.add("Photos: fetching ${missing.size} from the glasses to text")
            media.import(missing.mapNotNull { it.capture })
            val handles = missing.mapTo(HashSet()) { it.handle }
            // Each one is here, is a problem the import reported, or is no longer coming.
            withTimeoutOrNull(FETCH_MS) {
                combine(media.index.entries, media.problem, media.inFlight) { entries, problem, flying ->
                    handles.all { it in entries || it in problem?.handles.orEmpty() || it !in flying }
                }.first { it }
            }
            fetchProblem = media.problem.value?.takeIf { p -> p.handles.any { it in handles } }?.let { problemWords(it.kind) }
        }
        val entries = media.index.entries.value
        var sent = 0
        var why: String? = null
        for (p in picks) {
            val uri = p.uri ?: entries[p.handle]?.uri
            // The words go with the first photo that goes.
            val caption = if (sent == 0) words else ""
            val error = if (uri == null) {
                fetchProblem ?: "The photo did not come off the glasses"
            } else {
                val id = requests.start("mms://send/${contact.number}", RequestSource.SMS)
                val bytes = runCatching { context.contentResolver.openInputStream(Uri.parse(uri))?.use { it.readBytes() } }.getOrNull()
                val e = if (bytes == null) "The photo could not be read on the phone" else Mms.send(context, contact.number, bytes, caption)
                requests.finish(id, e ?: "sent as MMS", failed = e != null, bytes = bytes?.size?.toLong() ?: 0)
                e
            }
            if (error == null) sent++ else why = why ?: error
        }
        val title = contact.name.ifEmpty { contact.label }
        val text = when {
            why == null -> if (sent == 1) "Photo sent" else "$sent photos sent"
            sent == 0 -> "Not sent: $why"
            else -> "$sent of ${picks.size} photos sent. The rest did not go: $why"
        }
        val outcome = if (why == null) "texted $sent to ${contact.label}" else "$sent of ${picks.size} went to ${contact.label}: $why"
        log.add("Photos: $outcome")
        notice(title, text)
    }

    private fun problemWords(kind: ImportProblem.Kind): String = when (kind) {
        ImportProblem.Kind.WIFI_OFF -> "Turn on the phone's Wi-Fi: photos come off the glasses over Wi-Fi"
        ImportProblem.Kind.NOT_ALLOWED -> "The app may not use Wi-Fi Direct, which brings photos off the glasses"
        ImportProblem.Kind.CUT_OFF -> "The glasses went quiet before the photo came"
        else -> "The photo did not come off the glasses"
    }

    /** On the Display when it is there, else on the phone. */
    private fun notice(title: String, text: String) {
        val state = connection.state.value
        if (state.link == LinkState.READY && isDisplayBuild(state.info?.build)) {
            val note = GlassesNotification(
                key = "photos-${UUID.randomUUID()}",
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
