package com.macedonga.visor.josh

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.hectrvictorious.rehearse.glasses.Spot
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.roundToInt
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/**
 * Josh's Glasses' own Accessibility service, for his phone's screen on the Display: screenshots, what can be tapped,
 * taps, swipes, Back and Home. It does nothing unless the phone screen window is open ([open]); it reads no text of its
 * own accord, and nothing it sees leaves the phone but the picture on his glasses.
 */
class PhoneScreenService : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private val shots = Mutex()
    private var shotAt = 0L

    override fun onServiceConnected() {
        running = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        if (running === this) running = null
        work.shutdown()
        super.onDestroy()
    }

    /** The screen now, at most [maxWidth] wide, as a JPEG, with its size. */
    suspend fun take(maxWidth: Int, quality: Int): Triple<ByteArray, Int, Int> = shots.withLock {
        check(open) { "the phone screen window isn't open" }
        // Android takes at most about three screenshots a second.
        val wait = shotAt + SHOT_GAP_MS - SystemClock.uptimeMillis()
        if (wait > 0) kotlinx.coroutines.delay(wait)
        try {
            withTimeout(5_000) {
                suspendCancellableCoroutine { done ->
                    takeScreenshot(
                        Display.DEFAULT_DISPLAY,
                        work,
                        object : TakeScreenshotCallback {
                            override fun onSuccess(shot: ScreenshotResult) {
                                done.resume(runCatching { encode(shot, maxWidth, quality) })
                            }

                            override fun onFailure(errorCode: Int) {
                                done.resume(
                                    Result.failure(
                                        IllegalStateException(
                                            when (errorCode) {
                                                ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "the app on screen doesn't allow screenshots"
                                                ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "asked too soon after the last screenshot"
                                                else -> "the screenshot failed (code $errorCode)"
                                            },
                                        ),
                                    ),
                                )
                            }
                        },
                    )
                }
            }.getOrThrow()
        } finally {
            shotAt = SystemClock.uptimeMillis()
        }
    }

    private fun encode(shot: ScreenshotResult, maxWidth: Int, quality: Int): Triple<ByteArray, Int, Int> {
        val buffer = shot.hardwareBuffer
        try {
            val hardware = Bitmap.wrapHardwareBuffer(buffer, shot.colorSpace) ?: error("the screenshot can't be read")
            val full = hardware.copy(Bitmap.Config.ARGB_8888, false)
            hardware.recycle()
            screenW = full.width
            screenH = full.height
            val scale = minOf(1f, maxWidth.toFloat() / full.width)
            val small = if (scale < 1f) {
                Bitmap.createScaledBitmap(full, (full.width * scale).roundToInt().coerceAtLeast(1), (full.height * scale).roundToInt().coerceAtLeast(1), true)
            } else {
                full
            }
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, quality, out)
            val result = Triple(out.toByteArray(), small.width, small.height)
            if (small !== full) small.recycle()
            full.recycle()
            return result
        } finally {
            buffer.close()
        }
    }

    @Volatile private var screenW = 0
    @Volatile private var screenH = 0

    private fun size(): Pair<Int, Int> {
        if (screenW > 0 && screenH > 0) return screenW to screenH
        val bounds = getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds
        return bounds.width() to bounds.height()
    }

    /** The app on top. */
    val foreground: String? get() = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull()

    /**
     * What can be tapped on the screen now, top to bottom, left to right: each one's words (its own, or the first its
     * children have) and where it is, as fractions of the screen.
     */
    fun spots(): List<Spot> {
        check(open) { "the phone screen window isn't open" }
        val (w, h) = size()
        val found = mutableListOf<Spot>()
        val box = Rect()
        fun walk(node: AccessibilityNodeInfo, depth: Int) {
            if (depth > 40 || found.size >= MAX_SPOTS || !node.isVisibleToUser) return
            if (node.isClickable || node.isCheckable || node.isEditable) {
                node.getBoundsInScreen(box)
                if (box.width() >= MIN_SIDE && box.height() >= MIN_SIDE && box.intersect(0, 0, w, h)) {
                    found += Spot(words(node).take(60), box.left / w.toFloat(), box.top / h.toFloat(), box.right / w.toFloat(), box.bottom / h.toFloat())
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { walk(it, depth + 1) }
        }
        rootInActiveWindow?.let { walk(it, 0) }
        return found.distinctBy { listOf(it.left, it.top, it.right, it.bottom) }
            .sortedWith(compareBy({ ((it.top + it.bottom) / 2 * ROWS).toInt() }, { it.left }))
    }

    private fun words(node: AccessibilityNodeInfo, depth: Int = 0): String {
        val own = (node.contentDescription ?: node.text ?: node.hintText)?.toString()?.trim().orEmpty()
        if (own.isNotEmpty() || depth > 4) return own
        for (i in 0 until node.childCount) {
            val inner = node.getChild(i)?.let { words(it, depth + 1) }.orEmpty()
            if (inner.isNotEmpty()) return inner
        }
        return ""
    }

    /** A tap at a point given as fractions of the screen. */
    suspend fun tap(x: Float, y: Float): Boolean {
        check(open) { "the phone screen window isn't open" }
        val (w, h) = size()
        return stroke(Path().apply { moveTo(x.coerceIn(0f, 1f) * (w - 1), y.coerceIn(0f, 1f) * (h - 1)) }, TAP_MS)
    }

    /** A swipe from one point to another, as fractions of the screen. */
    suspend fun swipe(x: Float, y: Float, x2: Float, y2: Float, ms: Long): Boolean {
        check(open) { "the phone screen window isn't open" }
        val (w, h) = size()
        val path = Path().apply {
            moveTo(x.coerceIn(0f, 1f) * (w - 1), y.coerceIn(0f, 1f) * (h - 1))
            lineTo(x2.coerceIn(0f, 1f) * (w - 1), y2.coerceIn(0f, 1f) * (h - 1))
        }
        return stroke(path, ms)
    }

    private suspend fun stroke(path: Path, ms: Long): Boolean = withTimeout(ms + 3_000) {
        suspendCancellableCoroutine { done ->
            val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
            val sent = dispatchGesture(
                gesture,
                object : GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (done.isActive) done.resume(true)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (done.isActive) done.resume(false)
                    }
                },
                main,
            )
            if (!sent && done.isActive) done.resume(false)
        }
    }

    /** Back or Home, as the phone's own buttons. */
    fun global(back: Boolean): Boolean {
        check(open) { "the phone screen window isn't open" }
        return performGlobalAction(if (back) GLOBAL_ACTION_BACK else GLOBAL_ACTION_HOME)
    }

    companion object {
        /** The service while Android has it running: on in Accessibility settings. */
        @Volatile
        var running: PhoneScreenService? = null
            private set

        /** While the phone screen window is open; otherwise the service does nothing. */
        @Volatile
        var open = false

        /** Turned on in Android's Accessibility settings, whether or not Android has started it yet. */
        fun enabled(context: Context): Boolean {
            val mine = ComponentName(context, PhoneScreenService::class.java).flattenToString()
            val on = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            return on.split(':').any { it.equals(mine, ignoreCase = true) }
        }

        private const val SHOT_GAP_MS = 350L
        private const val TAP_MS = 60L
        private const val MAX_SPOTS = 80
        private const val MIN_SIDE = 8
        // Spots whose middles fall in the same of these bands across the screen read as one row, left to right.
        private const val ROWS = 40
    }
}
