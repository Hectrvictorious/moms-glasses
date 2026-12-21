package com.hectrvictorious.screenhelper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/** One look at the screen: a JPEG, its size, and a coarse 16 x 32 grey thumbnail that tells a real change from none. */
class Frame(val jpeg: ByteArray, val width: Int, val height: Int, val sig: ByteArray)

/** Something on the screen that can be tapped: its words and its edges, as fractions of the screen. */
class Spot(val words: String, val left: Float, val top: Float, val right: Float, val bottom: Float)

/**
 * The accessibility service: screenshots, taps and the system's back, home and recents, for Super Twila to pass to
 * Josh's page. It does nothing unless Super Twila has announced Josh's visit with [notice], which puts a red "Josh is
 * looking at your screen" at the top of her screen, and it stops by itself a minute after Super Twila goes quiet.
 */
class ScreenHelper : AccessibilityService() {
    private val main = Handler(Looper.getMainLooper())
    private val work = Executors.newSingleThreadExecutor()
    private var noticeView: View? = null

    @Volatile
    private var visitUntil = 0L

    // The full size of the last screenshot, which Josh's taps are measured against.
    @Volatile
    private var screenWidth = 0

    @Volatile
    private var screenHeight = 0

    // The app of the last window change: a fallback, since a helper Android has just started again hasn't seen one.
    @Volatile
    private var lastWindow: String? = null

    /** The app on top: the active window's, or the last window change's when Android can't say. */
    val foreground: String?
        get() = runCatching { rootInActiveWindow?.packageName?.toString() }.getOrNull() ?: lastWindow

    override fun onServiceConnected() {
        running = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) event.packageName?.let { lastWindow = it.toString() }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        running = null
        main.post { hideNotice() }
        work.shutdown()
        super.onDestroy()
    }

    /** Josh's visit starts or goes on ([on]), or ends. Super Twila repeats it while he looks; silence ends it. */
    fun notice(on: Boolean) {
        visitUntil = if (on) SystemClock.elapsedRealtime() + VISIT_MS else 0L
        main.post {
            if (on && BuildConfig.NOTICE) showNotice() else hideNotice()
            main.removeCallbacks(expire)
            if (on) main.postDelayed(expire, VISIT_MS + 500)
        }
    }

    private val expire = Runnable { if (!visiting()) hideNotice() }

    private fun visiting() = SystemClock.elapsedRealtime() < visitUntil

    // Android takes at most about three screenshots a second; asks that come closer together wait their turn.
    private val shots = Any()
    private var shotAt = 0L

    /** The screen now, at most [maxWidth] wide. Blocks up to five seconds; not on the main thread. */
    fun take(maxWidth: Int, quality: Int): Frame = synchronized(shots) {
        check(visiting()) { "Josh's visit isn't announced" }
        val wait = shotAt + SHOT_GAP_MS - SystemClock.uptimeMillis()
        if (wait > 0) Thread.sleep(wait)
        try {
            screenshot(maxWidth, quality)
        } finally {
            shotAt = SystemClock.uptimeMillis()
        }
    }

    private fun screenshot(maxWidth: Int, quality: Int): Frame {
        val done = CountDownLatch(1)
        var frame: Frame? = null
        var failure: String? = null
        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            work,
            object : TakeScreenshotCallback {
                override fun onSuccess(shot: ScreenshotResult) {
                    try {
                        frame = encode(shot, maxWidth, quality)
                    } catch (e: Exception) {
                        failure = e.message ?: e.javaClass.simpleName
                    } finally {
                        done.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    failure = when (errorCode) {
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "asked too soon after the last screenshot"
                        ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "the app on her screen doesn't allow screenshots"
                        else -> "the screenshot failed (code $errorCode)"
                    }
                    done.countDown()
                }
            },
        )
        if (!done.await(5, TimeUnit.SECONDS)) error("no screenshot within five seconds")
        return frame ?: error(failure ?: "no screenshot")
    }

    private fun encode(shot: ScreenshotResult, maxWidth: Int, quality: Int): Frame {
        val buffer = shot.hardwareBuffer
        try {
            val hardware = Bitmap.wrapHardwareBuffer(buffer, shot.colorSpace) ?: error("the screenshot can't be read")
            val full = hardware.copy(Bitmap.Config.ARGB_8888, false)
            hardware.recycle()
            screenWidth = full.width
            screenHeight = full.height
            val scale = minOf(1f, maxWidth.toFloat() / full.width)
            val small = if (scale < 1f) {
                Bitmap.createScaledBitmap(full, (full.width * scale).roundToInt().coerceAtLeast(1), (full.height * scale).roundToInt().coerceAtLeast(1), true)
            } else {
                full
            }
            val out = ByteArrayOutputStream()
            small.compress(Bitmap.CompressFormat.JPEG, quality, out)
            val frame = Frame(out.toByteArray(), small.width, small.height, signature(small))
            if (small !== full) small.recycle()
            full.recycle()
            return frame
        } finally {
            buffer.close()
        }
    }

    private fun signature(bitmap: Bitmap): ByteArray {
        val tiny = Bitmap.createScaledBitmap(bitmap, SIG_W, SIG_H, true)
        val pixels = IntArray(SIG_W * SIG_H)
        tiny.getPixels(pixels, 0, SIG_W, 0, 0, SIG_W, SIG_H)
        if (tiny !== bitmap) tiny.recycle()
        return ByteArray(pixels.size) { i ->
            val c = pixels[i]
            ((((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)) / 10).toByte()
        }
    }

    /** A tap, or a long press, at a point given as a fraction of the screen's width and height. */
    fun tap(x: Float, y: Float, long: Boolean): Boolean {
        check(visiting()) { "Josh's visit isn't announced" }
        val (w, h) = size()
        val path = Path().apply { moveTo(x.coerceIn(0f, 1f) * (w - 1), y.coerceIn(0f, 1f) * (h - 1)) }
        return stroke(path, if (long) LONG_PRESS_MS else TAP_MS)
    }

    /** A swipe from one point to another, as fractions of the screen; a scroll is a swipe. */
    fun swipe(x: Float, y: Float, x2: Float, y2: Float, ms: Long): Boolean {
        check(visiting()) { "Josh's visit isn't announced" }
        val (w, h) = size()
        val path = Path().apply {
            moveTo(x.coerceIn(0f, 1f) * (w - 1), y.coerceIn(0f, 1f) * (h - 1))
            lineTo(x2.coerceIn(0f, 1f) * (w - 1), y2.coerceIn(0f, 1f) * (h - 1))
        }
        return stroke(path, ms.coerceIn(50L, 3_000L))
    }

    private fun stroke(path: Path, ms: Long): Boolean {
        val done = CountDownLatch(1)
        var ok = false
        val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build()
        val sent = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    ok = true
                    done.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    done.countDown()
                }
            },
            main,
        )
        if (!sent) return false
        done.await(ms + 3_000, TimeUnit.MILLISECONDS)
        return ok
    }

    /** Back, home, recent apps, notifications or quick settings, as the phone's own buttons do them. */
    fun global(name: String): Boolean {
        check(visiting()) { "Josh's visit isn't announced" }
        val action = when (name) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> return false
        }
        return performGlobalAction(action)
    }

    /**
     * What can be tapped on the screen now, top to bottom, left to right: each one's words (its own, or the first its
     * children have) and where it is, as fractions of the screen. At most [MAX_SPOTS].
     */
    fun spots(): List<Spot> {
        check(visiting()) { "Josh's visit isn't announced" }
        val (w, h) = size()
        val found = mutableListOf<Spot>()
        val roots = runCatching { windows.mapNotNull { it.root } }.getOrDefault(emptyList()).ifEmpty { listOfNotNull(rootInActiveWindow) }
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
        roots.forEach { walk(it, 0) }
        // A box inside another box that taps too is kept: the inner one is usually the one meant.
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

    /** Puts [text] in the box that has the cursor, in place of what is there. */
    fun type(text: String): Boolean {
        check(visiting()) { "Josh's visit isn't announced" }
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        if (!node.isEditable) return false
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun size(): Pair<Int, Int> {
        if (screenWidth > 0 && screenHeight > 0) return screenWidth to screenHeight
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun showNotice() {
        if (noticeView != null) return
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).roundToInt()
        val view = TextView(this).apply {
            text = getString(R.string.looking)
            setTextColor(Color.WHITE)
            textSize = 15f
            setPadding(dp(16), dp(7), dp(16), dp(7))
            background = GradientDrawable().apply {
                setColor(NOTICE_RED)
                cornerRadius = dp(18).toFloat()
            }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(40)
        }
        runCatching { getSystemService(WindowManager::class.java).addView(view, params) }.onSuccess { noticeView = view }
    }

    private fun hideNotice() {
        noticeView?.let { v -> runCatching { getSystemService(WindowManager::class.java).removeView(v) } }
        noticeView = null
    }

    companion object {
        /** The service while Android has it running: on in Accessibility settings. */
        @Volatile
        var running: ScreenHelper? = null
            private set

        private const val VISIT_MS = 60_000L
        private const val SHOT_GAP_MS = 350L
        private const val TAP_MS = 60L
        private const val LONG_PRESS_MS = 900L
        private const val SIG_W = 16
        private const val SIG_H = 32
        private const val MAX_SPOTS = 80
        private const val MIN_SIDE = 8
        // Spots whose middles fall in the same of these bands across the screen read as one row, left to right.
        private const val ROWS = 40
        private const val NOTICE_RED = 0xE6C62828.toInt()
    }
}
