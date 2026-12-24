package com.hectrvictorious.rehearse

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Base64
import com.hectrvictorious.rehearse.glasses.PhonePicks
import com.hectrvictorious.rehearse.glasses.PhoneScreen
import com.hectrvictorious.rehearse.glasses.PhoneScreenWindow
import com.hectrvictorious.rehearse.glasses.Pick
import com.hectrvictorious.rehearse.glasses.ScreenLook
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.InputsRequest
import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.LayoutStyle
import com.macedonga.visor.kit.protocol.Methods
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Josh's phone screen on the Display, a picture at a time: the Display takes no live video from an app, only pictures
 * over Bluetooth. An amber box marks what a pinch would tap; a swipe on the band or the touchpad moves it to the next
 * thing or back, and past the last thing on the screen come the phone's own keys (Scroll down, Scroll up, Back, Home).
 * After a tap or a key a new picture comes; while nothing happens the window looks again every few seconds. Back on the
 * glasses closes it. Only a part of a tall screen shows at once, the whole width, following the box.
 */
class PhoneOnDisplay(
    private val visor: () -> Visor?,
    private val screen: () -> PhoneScreen?,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) : PhoneScreenWindow {
    private val turns = Mutex()
    private var running: Job? = null
    private var ours: Visor? = null
    private var held: PhoneScreen? = null

    private val _showing = MutableStateFlow(false)

    /** Whether the phone's screen is on the Display, as far as the phone knows. */
    val showing: StateFlow<Boolean> = _showing.asStateFlow()

    override suspend fun show(): Unit = turns.withLock {
        val v = visor() ?: throw IllegalStateException("The glasses aren't connected.")
        val phone = screen() ?: throw IllegalStateException("This app can't see the phone's screen.")
        phone.missing()?.let { throw IllegalStateException(it) }
        stop()
        v.scopes()
        if (!v.supports(Methods.DISPLAY_LAYOUT_SHOW)) throw IllegalStateException("These glasses can't show windows from this app.")
        phone.keep(true)
        held = phone
        val viewer = try {
            Viewer(v, phone, phone.look()).also { it.draw() }
        } catch (x: Exception) {
            phone.keep(false)
            held = null
            throw x
        }
        ours = v
        _showing.value = true
        running = scope.launch { viewer.run() }
        say("phone screen window shows (${viewer.size()} picks)")
    }

    override suspend fun close() = turns.withLock {
        val was = running != null
        stop()
        if (was) say("phone screen window closed")
    }

    private suspend fun stop() {
        running?.cancelAndJoin()
        running = null
        ours?.let { v -> runCatching { v.display.layout.close() } }
        ours = null
        held?.keep(false)
        held = null
        _showing.value = false
    }

    /** What the window shows: the last look, the pick marked on it, where the part shown starts, and what's under way. */
    private data class View(val look: ScreenLook, val mark: Int, val top: Float, val busy: String? = null)

    private inner class Viewer(private val v: Visor, private val phone: PhoneScreen, first: ScreenLook) {
        private val view = MutableStateFlow(fresh(first, mark = 0, was = 0f))
        private val acting = Mutex()
        @Volatile private var drawn: View? = null
        @Volatile private var lastMove = 0L

        fun size() = PhonePicks.picks(view.value.look).size

        suspend fun draw() = draw(view.value)

        private suspend fun draw(now: View) {
            v.display.layout.show(layout(now))
            drawn = now
        }

        suspend fun run() {
            try {
                coroutineScope {
                    // Only the newest view is drawn: a picture on its way over Bluetooth is never followed by stale ones.
                    launch {
                        view.collect { now ->
                            if (now == drawn) return@collect
                            try {
                                draw(now)
                            } catch (x: CancellationException) {
                                throw x
                            } catch (x: Exception) {
                                say("phone screen window: not drawn (${x.message})")
                            }
                        }
                    }
                    // The phone answers only while it's told the window is open.
                    launch {
                        while (true) {
                            delay(KEEP_MS)
                            phone.keep(true)
                        }
                    }
                    // A screen that changes by itself: a new picture when it has.
                    launch {
                        while (true) {
                            delay(LOOK_MS)
                            if (System.currentTimeMillis() - lastMove < LOOK_MS) continue
                            acting.withLock { runCatching { phone.look() }.onSuccess { look -> view.update { if (look.same(it.look)) it else fresh(look, it.mark, it.top) } } }
                        }
                    }
                    launch { inputs(this@coroutineScope) }
                    val end = v.display.layout.state.first { !it.showing }
                    say("phone screen window: off the Display (${end.reason})")
                    coroutineContext.cancelChildren()
                }
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("phone screen window: stopped (${x.message})")
            } finally {
                _showing.value = false
            }
        }

        private suspend fun inputs(window: CoroutineScope) {
            try {
                v.glasses.inputs(InputsRequest { sources = listOf(InputSource.TOUCHPAD, InputSource.BAND) }).collect { input ->
                    when (input.action) {
                        in FORWARD -> move(1)
                        in BACKWARD -> move(-1)
                        // A tap waits for its new picture; swipes meanwhile are dropped, so a pinch acts on what was shown.
                        in PICK -> if (!acting.isLocked) window.launch { act() }
                        else -> Unit
                    }
                }
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("phone screen window: no swipes (${x.message})")
            }
        }

        private fun move(by: Int) {
            if (acting.isLocked) return
            lastMove = System.currentTimeMillis()
            view.update { now ->
                val picks = PhonePicks.picks(now.look)
                val mark = PhonePicks.step(now.mark, by, picks.size)
                now.copy(mark = mark, top = PhonePicks.top(picks.getOrNull(mark), slice(now.look), now.top))
            }
        }

        private suspend fun act() = acting.withLock {
            val now = view.value
            val pick = PhonePicks.picks(now.look).getOrNull(now.mark) ?: return@withLock
            view.value = now.copy(busy = if (pick is Pick.Press) "${pick.words}…" else "Tapping ${pick.words.ifBlank { "it" }}…")
            val done = runCatching {
                when (pick) {
                    is Pick.Tap -> phone.tap(pick.spot.x, pick.spot.y)
                    is Pick.Press -> phone.press(pick.key)
                }
            }.getOrElse { false }
            say("phone screen window: ${if (pick is Pick.Press) pick.key.name.lowercase() else "tap"}${if (done) "" else " didn't go"}")
            delay(SETTLE_MS)
            val look = runCatching { phone.look() }.getOrElse { x ->
                view.value = now.copy(busy = "No picture: ${x.message ?: "the phone didn't answer"}")
                return@withLock
            }
            // A scroll keeps the box on its key, to scroll again with a pinch; anything else starts at the top.
            view.value = if (pick is Pick.Press && pick.key in KEEP_MARK) fresh(look, now.mark, now.top) else fresh(look, mark = 0, was = 0f)
            lastMove = System.currentTimeMillis()
        }

        private fun fresh(look: ScreenLook, mark: Int, was: Float): View {
            val picks = PhonePicks.picks(look)
            val keep = picks.getOrNull(mark)?.takeIf { it is Pick.Press }
            val m = if (keep != null) mark else mark.coerceIn(0, (picks.size - 1).coerceAtLeast(0))
            return View(look, m, PhonePicks.top(picks.getOrNull(m), slice(look), was))
        }
    }

    private fun slice(look: ScreenLook) = PhonePicks.slice(look, PICTURE_W, PICTURE_H)

    private fun layout(now: View): Layout {
        val picks = PhonePicks.picks(now.look)
        val picture = picture(now.look, picks.getOrNull(now.mark), now.top)
        return Layout {
            padding = 0
            gap = GAP
            image(picture) { height = PICTURE_H }
            text(PhonePicks.caption(picks, now.mark, now.busy)) {
                style = LayoutStyle.BODY
                maxLines = 1
            }
        }
    }

    /** The part of the screen shown, the box drawn on it, as a JPEG `data:` URI the size the window draws it. */
    private fun picture(look: ScreenLook, pick: Pick?, top: Float): String {
        val full = BitmapFactory.decodeByteArray(look.jpeg, 0, look.jpeg.size) ?: error("the picture can't be read")
        val slice = slice(look)
        val from = Rect(0, (top * full.height).toInt(), full.width, ((top + slice) * full.height).toInt().coerceAtMost(full.height))
        val scale = minOf(PICTURE_W.toFloat() / from.width(), PICTURE_H.toFloat() / from.height())
        val w = (from.width() * scale).toInt().coerceAtLeast(1)
        val h = (from.height() * scale).toInt().coerceAtLeast(1)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.BLACK)
        canvas.drawBitmap(full, from, Rect(0, 0, w, h), Paint(Paint.FILTER_BITMAP_FLAG))
        full.recycle()
        // The spot's edges are fractions of the whole screen; the picture holds the screen's full width and [slice] of its height.
        (pick as? Pick.Tap)?.spot?.let { s ->
            val box = RectF(s.left * w, (s.top - top) / slice * h, s.right * w, (s.bottom - top) / slice * h)
            box.inset(-BOX_STROKE, -BOX_STROKE)
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = AMBER
                style = Paint.Style.STROKE
                strokeWidth = BOX_STROKE
            }
            canvas.drawRoundRect(box, BOX_RADIUS, BOX_RADIUS, stroke)
        }
        val bytes = ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
        out.recycle()
        return "data:image/jpeg;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    private companion object {
        // The Display is 600 by 600: the picture over a line of words.
        const val PICTURE_W = 600
        const val PICTURE_H = 540
        const val GAP = 6
        const val BOX_STROKE = 4f
        const val BOX_RADIUS = 10f
        const val AMBER = 0xFFF2A541.toInt()
        // Small enough to cross Bluetooth quickly, sharp enough to read.
        const val JPEG_QUALITY = 60
        const val KEEP_MS = 30_000L
        const val LOOK_MS = 5_000L
        // A tap's new screen takes a moment to draw.
        const val SETTLE_MS = 700L
        val KEEP_MARK = setOf(PhoneScreen.Key.SCROLL_DOWN, PhoneScreen.Key.SCROLL_UP)
        val FORWARD = setOf(InputAction.NAV_DOWN, InputAction.NAV_RIGHT)
        val BACKWARD = setOf(InputAction.NAV_UP, InputAction.NAV_LEFT)
        val PICK = setOf(InputAction.SELECT)
    }
}
