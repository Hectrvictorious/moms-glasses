package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.glasses.LandingScreen
import com.hectrvictorious.rehearse.glasses.ListDay
import com.hectrvictorious.rehearse.glasses.ListView
import com.hectrvictorious.rehearse.glasses.ListWindow
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.InputsRequest
import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.Methods
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The Landing on the Display in a window of our own, as [ListWindow] draws it: today's list, the line he's on in amber.
 * A swipe on the band or the touchpad moves to the next line or back, a pinch checks the line off or puts it back, and
 * back on the glasses closes it. It follows The Landing as the phone holds it, so a line checked off by voice or on the
 * phone shows here too, and a tap made out of signal waits on the phone, as the window says.
 */
class LandingWindow(
    private val visor: () -> Visor?,
    /** The Landing as the phone holds it; null while it isn't linked. */
    private val days: Flow<ListDay?>,
    /** Checks a line off (true) or puts it back, as a tap on the phone's list does. */
    private val tick: (key: String, done: Boolean) -> Unit,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    /** How long taps wait on the phone before the window says so: a tap on its way doesn't jolt the list. */
    private val waitingAfterMs: Long = 5_000,
) : LandingScreen {
    private val turns = Mutex()
    private var running: Job? = null
    private var ours: Visor? = null

    private val _showing = MutableStateFlow(false)

    /** Whether the list is on the Display, as far as the phone knows. */
    val showing: StateFlow<Boolean> = _showing.asStateFlow()

    override suspend fun show(): Unit = turns.withLock {
        val v = visor() ?: throw IllegalStateException("The glasses aren't connected.")
        stop()
        // Asking for the scopes opens the connection, which also says what this Visor can do.
        v.scopes()
        if (!v.supports(Methods.DISPLAY_LAYOUT_SHOW)) throw IllegalStateException("These glasses can't show windows from this app.")
        val day = days.first() ?: throw IllegalStateException("The Landing isn't linked yet.")
        val lister = Lister(v, ListWindow.view(day, key = null, was = -1))
        lister.draw()
        ours = v
        _showing.value = true
        running = scope.launch { lister.run() }
        say("landing window shows ${lister.size()} lines")
    }

    override suspend fun close() = turns.withLock {
        val was = running != null
        stop()
        if (was) say("landing window closed")
    }

    private suspend fun stop() {
        running?.cancelAndJoin()
        running = null
        ours?.let { v -> runCatching { v.display.layout.close() } }
        ours = null
        _showing.value = false
    }

    private inner class Lister(private val v: Visor, first: ListView) {
        private val view = MutableStateFlow(first)
        @Volatile private var drawn: Layout? = null
        @Volatile private var picked = 0L

        fun size() = view.value.lines.size

        suspend fun draw() = draw(ListWindow.layout(view.value))

        private suspend fun draw(layout: Layout) {
            v.display.layout.show(layout)
            drawn = layout
        }

        suspend fun run() {
            try {
                coroutineScope {
                    // A StateFlow hands over only the newest view: a draw never waits behind an older one. The
                    // Display draws again only when the screen would change.
                    launch {
                        view.collect { now ->
                            val layout = ListWindow.layout(now)
                            if (layout == drawn) return@collect
                            try {
                                draw(layout)
                            } catch (x: CancellationException) {
                                throw x
                            } catch (x: Exception) {
                                say("landing window: not drawn (${x.message})")
                            }
                        }
                    }
                    // The Landing as it changes: a new edition, a tap from the phone or Claude. The mark stays on its line.
                    launch {
                        days.collect { day ->
                            if (day != null) view.update { ListWindow.view(day, it.marked?.key, it.mark).copy(waiting = it.waiting) }
                        }
                    }
                    // Taps still on the phone: said once they have waited a while, at once when they've gone.
                    launch {
                        days.map { it?.waiting ?: 0 }.distinctUntilChanged().collectLatest { n ->
                            if (n > 0) delay(waitingAfterMs)
                            view.update { it.copy(waiting = n) }
                        }
                    }
                    launch { inputs() }
                    // Back on the glasses, or another window over ours: the list is off. The first state is the one now.
                    val end = v.display.layout.state.first { !it.showing }
                    say("landing window: off the Display (${end.reason})")
                    coroutineContext.cancelChildren()
                }
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("landing window: stopped (${x.message})")
            } finally {
                _showing.value = false
            }
        }

        private suspend fun inputs() {
            try {
                v.glasses.inputs(InputsRequest { sources = listOf(InputSource.TOUCHPAD, InputSource.BAND) }).collect { input ->
                    when (input.action) {
                        in FORWARD -> move(1)
                        in BACKWARD -> move(-1)
                        in PICK -> pick()
                        else -> Unit
                    }
                }
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("landing window: no swipes (${x.message})")
            }
        }

        private fun move(by: Int) = view.update {
            if (it.lines.isEmpty()) it else it.copy(mark = (it.mark + by).coerceIn(0, it.lines.size - 1))
        }

        private fun pick() {
            val now = clock()
            // A pinch heard twice changes the line once.
            if (now - picked < PICK_GAP_MS) return
            val line = view.value.marked ?: return
            picked = now
            val done = !line.done
            // Shown at once; the book's own copy follows a moment later and says the same.
            view.update { v -> v.copy(lines = v.lines.map { if (it.key == line.key) it.copy(done = done) else it }) }
            tick(line.key, done)
            say("landing window: ${if (done) "checked off" else "put back"} ${line.key}")
        }
    }

    private companion object {
        const val PICK_GAP_MS = 700L

        // While a window shows, the Display gives a swipe on the band or the touchpad as navigation, as the sermon has it.
        val FORWARD = setOf(InputAction.NAV_DOWN, InputAction.NAV_RIGHT)
        val BACKWARD = setOf(InputAction.NAV_UP, InputAction.NAV_LEFT)

        // A pinch on the band or a tap on the touchpad, as the Display's select. Not the band's own tap, which may come
        // for back (the middle-finger pinch) too: going back must not check a line off on the way out.
        val PICK = setOf(InputAction.SELECT)
    }
}
