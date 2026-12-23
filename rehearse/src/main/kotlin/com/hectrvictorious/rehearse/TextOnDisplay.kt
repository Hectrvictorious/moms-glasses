package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.glasses.TextPage
import com.hectrvictorious.rehearse.glasses.TextScreen
import com.hectrvictorious.rehearse.glasses.TextWindow
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.InputsRequest
import com.macedonga.visor.kit.protocol.Methods
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Words Claude puts on the Display in a window of our own, as [TextWindow] draws them. They stay until he goes back on
 * the glasses, Claude takes them off, or something else of ours shows. A swipe on the band or the touchpad turns the page.
 */
class TextOnDisplay(
    private val visor: () -> Visor?,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) : TextScreen {
    private val turns = Mutex()
    private var running: Job? = null
    private var ours: Visor? = null

    private val _showing = MutableStateFlow(false)

    /** Whether the words are on the Display, as far as the phone knows. */
    val showing: StateFlow<Boolean> = _showing.asStateFlow()

    override suspend fun show(title: String, text: String): Int = turns.withLock {
        val pages = TextWindow.pages(title, text)
        if (pages.isEmpty()) throw IllegalStateException("there are no words to show")
        val v = visor() ?: throw IllegalStateException("Visor isn't connected")
        stop()
        v.scopes()
        if (!v.supports(Methods.DISPLAY_LAYOUT_SHOW)) throw IllegalStateException("This Visor draws no windows for apps")
        v.display.layout.show(TextWindow.layout(pages[0]))
        ours = v
        _showing.value = true
        running = scope.launch { run(v, pages) }
        // How much, never what: the words are his.
        say("text window shows (${text.length} characters, ${pages.size} pages)")
        pages.size
    }

    override suspend fun close() = turns.withLock {
        val was = running != null
        stop()
        if (was) say("text window closed")
    }

    private suspend fun stop() {
        running?.cancelAndJoin()
        running = null
        ours?.let { v -> runCatching { v.display.layout.close() } }
        ours = null
        _showing.value = false
    }

    private suspend fun run(v: Visor, pages: List<TextPage>) {
        val at = MutableStateFlow(0)
        try {
            coroutineScope {
                if (pages.size > 1) {
                    launch {
                        var drawn = 0
                        at.collect { page ->
                            if (page == drawn) return@collect
                            guard("not drawn") {
                                v.display.layout.show(TextWindow.layout(pages[page]))
                                drawn = page
                            }
                        }
                    }
                    launch {
                        guard("no swipes") {
                            v.glasses.inputs(InputsRequest { sources = listOf(InputSource.TOUCHPAD, InputSource.BAND) }).collect { input ->
                                when (input.action) {
                                    in FORWARD -> at.update { (it + 1).coerceAtMost(pages.size - 1) }
                                    in BACKWARD -> at.update { (it - 1).coerceAtLeast(0) }
                                    else -> Unit
                                }
                            }
                        }
                    }
                }
                val end = v.display.layout.state.first { !it.showing }
                say("text window: off the Display (${end.reason})")
                coroutineContext.cancelChildren()
            }
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            say("text window: stopped (${x.message})")
        } finally {
            _showing.value = false
        }
    }

    private suspend fun guard(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            say("text window: $what (${x.message})")
        }
    }

    private companion object {
        val FORWARD = setOf(InputAction.NAV_DOWN, InputAction.NAV_RIGHT)
        val BACKWARD = setOf(InputAction.NAV_UP, InputAction.NAV_LEFT)
    }
}
