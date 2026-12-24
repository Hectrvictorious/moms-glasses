package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.boat.BoatDay
import com.hectrvictorious.rehearse.boat.BoatNow
import com.hectrvictorious.rehearse.glasses.BoatScreen
import com.hectrvictorious.rehearse.glasses.BoatWindow
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.InputsRequest
import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.Methods
import java.time.Instant
import java.time.ZonedDateTime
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The boat app on the Display in a window of our own, as [BoatWindow] draws it: the next boat each way, counting down
 * by the minute. A swipe forward on the band or the touchpad shows the boats after those, a swipe back the earlier
 * ones, a pinch looks for news at once, and back on the glasses closes it. It follows the boat app as the phone holds
 * it, and looks again every few minutes while it shows.
 */
class BoatOnDisplay(
    private val visor: () -> Visor?,
    private val days: StateFlow<BoatDay>,
    /** Reads the boat app's site and relay again: when it's been a while, or at once with force. */
    private val refresh: suspend (force: Boolean) -> Unit,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) : BoatScreen {
    private val turns = Mutex()
    private var running: Job? = null
    private var ours: Visor? = null

    private val _showing = MutableStateFlow(false)

    /** Whether the boat is on the Display, as far as the phone knows. */
    val showing: StateFlow<Boolean> = _showing.asStateFlow()

    override suspend fun show(): Unit = turns.withLock {
        val v = visor() ?: throw IllegalStateException("The glasses aren't connected.")
        stop()
        v.scopes()
        if (!v.supports(Methods.DISPLAY_LAYOUT_SHOW)) throw IllegalStateException("These glasses can't show windows from this app.")
        val boats = Boats(v)
        boats.draw()
        ours = v
        _showing.value = true
        running = scope.launch { boats.run() }
        say("boat window shows")
    }

    override suspend fun close() = turns.withLock {
        val was = running != null
        stop()
        if (was) say("boat window closed")
    }

    private suspend fun stop() {
        running?.cancelAndJoin()
        running = null
        ours?.let { v -> runCatching { v.display.layout.close() } }
        ours = null
        _showing.value = false
    }

    private fun now(): ZonedDateTime = Instant.ofEpochMilli(clock()).atZone(BoatNow.ET)

    private inner class Boats(private val v: Visor) {
        private val skip = MutableStateFlow(0)
        private val minute = MutableStateFlow(clock() / 60_000)
        @Volatile private var drawn: Layout? = null
        @Volatile private var asked = 0L

        private fun layout() = BoatWindow.layout(now(), days.value, skip.value)

        suspend fun draw() = draw(layout())

        private suspend fun draw(layout: Layout) {
            v.display.layout.show(layout)
            drawn = layout
        }

        suspend fun run() {
            try {
                coroutineScope {
                    // The newest of the boat app's news, the swipes and the clock: drawn again only when it would change.
                    launch {
                        combine(days, skip, minute) { _, _, _ -> layout() }.collect { layout ->
                            if (layout == drawn) return@collect
                            try {
                                draw(layout)
                            } catch (x: CancellationException) {
                                throw x
                            } catch (x: Exception) {
                                say("boat window: not drawn (${x.message})")
                            }
                        }
                    }
                    // The countdown: once a minute, on the minute.
                    launch {
                        while (true) {
                            delay(60_000 - clock() % 60_000)
                            minute.value = clock() / 60_000
                        }
                    }
                    // The boat app's news while it shows: the book itself reads the site no more than every 15 minutes.
                    launch {
                        while (true) {
                            runCatching { refresh(false) }
                            delay(LOOK_MS)
                        }
                    }
                    launch { inputs(this@coroutineScope) }
                    val end = v.display.layout.state.first { !it.showing }
                    say("boat window: off the Display (${end.reason})")
                    coroutineContext.cancelChildren()
                }
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("boat window: stopped (${x.message})")
            } finally {
                _showing.value = false
            }
        }

        private suspend fun inputs(window: CoroutineScope) {
            try {
                v.glasses.inputs(InputsRequest { sources = listOf(InputSource.TOUCHPAD, InputSource.BAND) }).collect { input ->
                    when (input.action) {
                        in FORWARD -> skip.update { s -> if (s < BoatWindow.MOST && later(s + 1)) s + 1 else s }
                        in BACKWARD -> skip.update { (it - 1).coerceAtLeast(0) }
                        // The site can take a while: the swipes go on meanwhile.
                        in PICK -> if (clock() - asked >= LOOK_GAP_MS) {
                            asked = clock()
                            say("boat window: looking for news")
                            window.launch { runCatching { refresh(true) } }
                        }
                        else -> Unit
                    }
                }
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("boat window: no swipes (${x.message})")
            }
        }

        /** Whether there's a boat to show either way that many boats on. */
        private fun later(s: Int) = BoatWindow.sailings(now(), days.value, s).any { it.second != null }
    }

    private companion object {
        const val LOOK_MS = 5 * 60_000L
        const val LOOK_GAP_MS = 30_000L
        val FORWARD = setOf(InputAction.NAV_DOWN, InputAction.NAV_RIGHT)
        val BACKWARD = setOf(InputAction.NAV_UP, InputAction.NAV_LEFT)
        val PICK = setOf(InputAction.SELECT)
    }
}
