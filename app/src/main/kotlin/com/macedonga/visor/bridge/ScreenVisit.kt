package com.macedonga.visor.bridge

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.R
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.nio.ByteBuffer
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/**
 * The screen helper, the separate app that can see and tap the phone's screen: Super Twila's, or Josh's Glasses' own.
 * It has no internet of its own.
 */
@Singleton
class ScreenHelperClient @Inject constructor(@ApplicationContext private val context: Context) {

    /** Installed, whether or not it is turned on. */
    fun installed(): Boolean = runCatching { context.packageManager.getPackageInfo(PACKAGE, 0) }.isSuccess

    /** Its version, when installed. */
    fun version(): String? = runCatching { context.packageManager.getPackageInfo(PACKAGE, 0).versionName }.getOrNull()

    /** Turned on in Android's Accessibility settings, and answering. */
    fun on(): Boolean = call(STATUS)?.getBoolean("on") == true

    /** Installed by Super Twila itself, so Android lets Super Twila update it with no tap. */
    fun ours(): Boolean = runCatching {
        context.packageManager.getInstallSourceInfo(PACKAGE).installingPackageName == context.packageName
    }.getOrDefault(false)

    /** One call to the helper; null when it is not installed or did not answer. Blocks. */
    fun call(method: String, arg: String? = null, extras: Bundle? = null): Bundle? =
        runCatching { context.contentResolver.call(DOOR, method, arg, extras) }.getOrNull()

    companion object {
        const val PACKAGE = BuildConfig.SCREEN_HELPER
        const val STATUS = "status"
        val DOOR: Uri = Uri.parse("content://$PACKAGE.screen")
    }
}

/**
 * What rides sealed in front of each picture of her screen: the look it belongs to ([v], the id of the page's ask that
 * started it), its number in that look ([n] of at most [max]), when it was taken, its size, and the app on top.
 */
@Serializable
data class FrameNote(val v: String, val n: Int, val max: Int, val t: Long, val w: Int, val h: Int, val app: String? = null)

/** What gets sealed for one picture: the note's length (4 bytes, big-endian), the note's JSON, then the JPEG. */
fun framePlain(note: FrameNote, jpeg: ByteArray): ByteArray {
    val meta = bridgeJson.encodeToString(FrameNote.serializer(), note).toByteArray(Charsets.UTF_8)
    return ByteBuffer.allocate(4 + meta.size + jpeg.size).putInt(meta.size).put(meta).put(jpeg).array()
}

/**
 * Josh looking at her screen. While a look lasts, the top of her screen says "Josh is looking at your screen" (the
 * helper draws it) and her phone shows a notification saying the same. A picture goes to his page only when the screen
 * changes, at most one every [MIN_GAP_MS], and fewer once ntfy.sh's burst is spent. A look ends when Josh stops it,
 * when his page goes quiet for [IDLE_MS], after [MAX_FRAMES] pictures, or when the helper is turned off. Nothing is
 * kept on the phone.
 */
internal class ScreenVisit(
    private val context: Context,
    private val helper: ScreenHelperClient,
    private val log: EventLog,
    /** Whether today's share of ntfy messages leaves room for another picture. */
    private val roomForPicture: () -> Boolean,
    /** Seals and uploads one picture; false when it didn't go. */
    private val upload: (note: FrameNote, jpeg: ByteArray) -> Boolean,
    /** Tells Josh's page why no picture is coming in look [key]. */
    private val note: (key: String, words: String) -> Unit,
    /** Tells Josh's page look [key] ended, and why. */
    private val ended: (key: String, words: String) -> Unit,
) {
    private var job: Job? = null
    private val wake = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var heardAt = 0L

    @Volatile
    private var stopped: String? = null

    /** The id of the page's ask that started the running look, or last joined it: its pictures carry it, and so do Josh's taps. */
    @Volatile
    var key = ""
        private set

    // The grey thumbnails of the last pictures sent, by number: a tap is checked against the one Josh tapped on.
    private val sent = object : LinkedHashMap<Int, ByteArray>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, ByteArray>) = size > KEPT
    }

    // ntfy.sh takes a burst of requests from one address, then about one every five seconds. Pictures keep inside it.
    private var tokens = BURST.toDouble()
    private var filledAt = 0L

    val active: Boolean get() = job?.isActive == true

    /** Why a look can't start now, in words for Josh; null when it can. Blocks. */
    fun blocker(): String? = when {
        !helper.installed() -> "The screen helper isn't installed on her phone yet. It takes one visit to her phone to set up."
        !helper.on() -> "The screen helper is installed but turned off in her phone's Accessibility settings."
        else -> null
    }

    /**
     * Starts a look for the page's ask [askId], or hands the one running to it (a page opened again), with a fresh
     * picture either way.
     */
    fun start(scope: CoroutineScope, askId: String) {
        heardAt = System.currentTimeMillis()
        key = askId
        if (active) {
            wake.trySend(Unit)
            return
        }
        stopped = null
        synchronized(sent) { sent.clear() }
        job = scope.launch {
            var reason = "Her phone's glasses service stopped."
            try {
                reason = look()
            } catch (e: CancellationException) {
                stopped?.let { reason = it }
                throw e
            } catch (e: Exception) {
                reason = "It failed on her phone: ${e.message}"
            } finally {
                helper.call("notice", "off")
                notification(false)
                log.add("Bridge: Josh's look at her screen ended. $reason")
                ended(key, reason)
            }
        }
    }

    /** Josh's page is still open: the look goes on. */
    fun heard() {
        heardAt = System.currentTimeMillis()
    }

    /** Josh did something: the look goes on, and a fresh picture follows shortly. */
    fun touched() {
        heardAt = System.currentTimeMillis()
        wake.trySend(Unit)
    }

    fun stop(reason: String) {
        stopped = reason
        job?.cancel()
    }

    /**
     * Whether her screen still looks as it did in picture [frame] of look [visit], so that a tap Josh made on that
     * picture lands where he meant: around the point ([x], [y], fractions of the screen) when there is one, so a
     * notification or the clock changing elsewhere doesn't stop it; otherwise the whole screen. False when it changed,
     * or can't be seen to be the same.
     */
    suspend fun stillShows(visit: String, frame: Int, x: Double? = null, y: Double? = null): Boolean {
        if (visit != key) return false
        val then = synchronized(sent) { sent[frame] } ?: return false
        repeat(3) {
            val sig = helper.call("take", extras = shotSize())?.getByteArray("sig")
            if (sig != null) return !(if (x != null && y != null) differsNear(then, sig, x, y) else differs(then, sig))
            // Screenshots come at most three a second; the look itself may have just taken one.
            delay(400)
        }
        return false
    }

    private suspend fun look(): String {
        if (helper.call("notice", "on")?.getBoolean("ok") != true) return "The screen helper didn't answer."
        notification(true)
        log.add("Bridge: Josh is looking at her screen")
        var count = 0
        var lastSig: ByteArray? = null
        var sentAt = 0L
        var noticeAt = System.currentTimeMillis()
        var forced = true
        var trouble: String? = null
        var failures = 0
        var silent = 0
        while (currentCoroutineContext().isActive) {
            val now = System.currentTimeMillis()
            if (now - heardAt > IDLE_MS) return "Josh's page went quiet for three minutes."
            if (count >= MAX_FRAMES) return "This look used its $MAX_FRAMES pictures. Press See her screen again to keep going."
            if (now - noticeAt > NOTICE_EVERY_MS) {
                helper.call("notice", "on")
                noticeAt = now
            }
            val off = context.getSystemService(PowerManager::class.java)?.isInteractive == false
            val shot = if (off) null else helper.call("take", extras = shotSize())
            if (!off && shot == null) {
                if (++silent >= MAX_FAILURES) return "The screen helper stopped answering."
            } else {
                silent = 0
            }
            if (shot?.getString("error") == "off") return "The screen helper was turned off."
            val problem = when {
                off -> "Her screen is off. Pictures come again when she turns it on."
                shot?.getString("error") == null -> null
                context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true ->
                    "Her phone is locked. Pictures come again when she unlocks it."
                else -> "No picture: ${shot?.getString("error")}."
            }
            if (problem != trouble) {
                // Her screen coming back needs no word: the next picture says it.
                if (problem != null) {
                    log.add("Bridge: no picture of her screen. $problem")
                    note(key, problem)
                }
                trouble = problem
            }
            if (problem == null && shot != null) {
                val jpeg = shot.getByteArray("jpeg")
                val sig = shot.getByteArray("sig")
                val changed = forced || lastSig == null || sig == null || differs(lastSig, sig)
                if (jpeg != null && changed && now - sentAt >= MIN_GAP_MS && token(now)) {
                    if (!roomForPicture()) return "Her phone has used today's share of messages, so the pictures stopped."
                    val frame = FrameNote(key, count + 1, MAX_FRAMES, now, shot.getInt("w"), shot.getInt("h"), shot.getString("app"))
                    if (upload(frame, jpeg)) {
                        count++
                        sentAt = now
                        lastSig = sig
                        forced = false
                        failures = 0
                        if (sig != null) synchronized(sent) { sent[count] = sig }
                    } else if (++failures >= MAX_FAILURES) {
                        return "Her phone couldn't send pictures: ntfy.sh or her internet refused them."
                    } else {
                        delay(FAILED_WAIT_MS)
                        continue
                    }
                }
            }
            // Josh's tap wakes it early; a quiet screen is looked at again every LOOK_MS.
            val nudged = withTimeoutOrNull(LOOK_MS) { wake.receive() }
            if (nudged != null) {
                delay(SETTLE_MS)
                forced = true
            }
        }
        return stopped ?: "Josh stopped looking."
    }

    private fun token(now: Long): Boolean {
        if (filledAt == 0L) filledAt = now
        tokens = minOf(BURST.toDouble(), tokens + (now - filledAt).toDouble() / REFILL_MS)
        filledAt = now
        if (tokens < 1) return false
        tokens -= 1
        return true
    }

    private fun shotSize() = Bundle().apply {
        putInt("width", WIDTH)
        putInt("quality", QUALITY)
    }

    private fun notification(on: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!on) {
            manager.cancel(NOTIFICATION_ID)
            return
        }
        val channel = NotificationChannel(CHANNEL, context.getString(R.string.bridge_screen_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
            setSound(null, null)
            enableVibration(false)
        }
        manager.createNotificationChannel(channel)
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(context.getString(R.string.bridge_screen_looking))
            .setContentText(context.getString(R.string.bridge_screen_looking_text))
            .setOngoing(true)
            .build()
        manager.notify(NOTIFICATION_ID, n)
    }

    companion object {
        const val IDLE_MS = 3 * 60_000L
        const val MAX_FRAMES = 80
        const val MIN_GAP_MS = 1_800L
        const val LOOK_MS = 1_500L
        const val SETTLE_MS = 700L
        const val NOTICE_EVERY_MS = 30_000L

        // Wide enough to read her screen's text on Josh's page; about 100 KB a picture.
        const val WIDTH = 720
        const val QUALITY = 60
        const val BURST = 30
        const val REFILL_MS = 6_000.0
        const val MAX_FAILURES = 3
        const val FAILED_WAIT_MS = 6_000L
        const val KEPT = 12
        private const val CHANNEL = "help_from_josh"
        private const val NOTIFICATION_ID = 41

        /** A real change on the screen, not a blinking cursor or the clock: the grey thumbnails differ on average. */
        fun differs(a: ByteArray, b: ByteArray): Boolean {
            if (a.size != b.size) return true
            var sum = 0L
            for (i in a.indices) sum += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
            return sum.toDouble() / a.size >= 1.5
        }

        // The screen helper's thumbnails: 16 across, 32 down, one grey byte each, row by row.
        private const val SIG_W = 16
        private const val SIG_H = 32

        /**
         * A change around ([x], [y]) on the screen: the thumbnail's cells within about an eighth of the width and a tenth
         * of the height of it. Finer than [differs], since it looks at less.
         */
        fun differsNear(a: ByteArray, b: ByteArray, x: Double, y: Double): Boolean {
            if (a.size != b.size || a.size != SIG_W * SIG_H) return differs(a, b)
            val cx = (x.coerceIn(0.0, 1.0) * SIG_W).toInt().coerceAtMost(SIG_W - 1)
            val cy = (y.coerceIn(0.0, 1.0) * SIG_H).toInt().coerceAtMost(SIG_H - 1)
            var sum = 0L
            var cells = 0
            for (row in (cy - 3).coerceAtLeast(0)..(cy + 3).coerceAtMost(SIG_H - 1)) {
                for (col in (cx - 2).coerceAtLeast(0)..(cx + 2).coerceAtMost(SIG_W - 1)) {
                    val i = row * SIG_W + col
                    sum += abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
                    cells++
                }
            }
            return sum.toDouble() / cells >= 1.0
        }
    }
}
