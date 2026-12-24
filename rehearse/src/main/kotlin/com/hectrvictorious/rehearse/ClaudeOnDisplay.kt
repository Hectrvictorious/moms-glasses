package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.glasses.ClaudeScreen
import com.hectrvictorious.rehearse.glasses.Picture
import com.hectrvictorious.rehearse.glasses.PictureWindow
import com.hectrvictorious.rehearse.glasses.TextWindow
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * What Claude puts on the Display, words or pictures, in a window of our own, as [TextWindow] and [PictureWindow] draw
 * it. It stays until he goes back on the glasses, Claude takes it off, or something else of ours shows. A swipe on the
 * band or the touchpad turns the page.
 */
class ClaudeOnDisplay(
    private val visor: () -> Visor?,
    /** A picture as a `data:` URI the Display takes, small enough to cross Bluetooth quickly; null when it can't be had. */
    private val load: suspend (Picture) -> String?,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) : ClaudeScreen {
    private val turns = Mutex()
    private var running: Job? = null
    private var ours: Visor? = null

    private val _showing = MutableStateFlow(false)

    /** Whether it's on the Display, as far as the phone knows. */
    val showing: StateFlow<Boolean> = _showing.asStateFlow()

    override suspend fun words(title: String, text: String): Int {
        val pages = TextWindow.pages(title, text)
        if (pages.isEmpty()) throw IllegalStateException("there are no words to show")
        open(pages.size, TextWindow.layout(pages[0])) { TextWindow.layout(pages[it]) }
        // How much, never what: the words are his.
        say("claude window shows words (${text.length} characters, ${pages.size} pages)")
        return pages.size
    }

    override suspend fun pictures(found: List<Picture>): List<Picture> {
        // The first that loads is shown first; the rest load as he swipes to them.
        var first: String? = null
        val left = found.dropWhile { p -> load(p).also { first = it } == null }
        val uri = first?.takeIf { left.isNotEmpty() } ?: throw IllegalStateException("none of the pictures loaded")
        val kept = arrayOfNulls<String>(left.size).also { it[0] = uri }
        open(left.size, PictureWindow.layout(left[0], uri, 1, left.size)) { i ->
            if (kept[i] == null) kept[i] = load(left[i])
            PictureWindow.layout(left[i], kept[i], i + 1, left.size)
        }
        say("claude window shows a picture (1 of ${left.size})")
        return left
    }

    override suspend fun close() = turns.withLock {
        val was = running != null
        stop()
        if (was) say("claude window closed")
    }

    private suspend fun open(count: Int, first: Layout, page: suspend (Int) -> Layout): Unit = turns.withLock {
        val v = visor() ?: throw IllegalStateException("The glasses aren't connected")
        stop()
        v.scopes()
        if (!v.supports(Methods.DISPLAY_LAYOUT_SHOW)) throw IllegalStateException("These glasses can't show windows from this app")
        v.display.layout.show(first)
        ours = v
        _showing.value = true
        running = scope.launch { run(v, count, page) }
    }

    private suspend fun stop() {
        running?.cancelAndJoin()
        running = null
        ours?.let { v -> runCatching { v.display.layout.close() } }
        ours = null
        _showing.value = false
    }

    private suspend fun run(v: Visor, count: Int, page: suspend (Int) -> Layout) {
        val at = MutableStateFlow(0)
        try {
            coroutineScope {
                if (count > 1) {
                    launch {
                        var drawn = 0
                        at.collect { i ->
                            if (i == drawn) return@collect
                            guard("not drawn") {
                                v.display.layout.show(page(i))
                                drawn = i
                            }
                        }
                    }
                    launch {
                        guard("no swipes") {
                            v.glasses.inputs(InputsRequest { sources = listOf(InputSource.TOUCHPAD, InputSource.BAND) }).collect { input ->
                                when (input.action) {
                                    in FORWARD -> at.update { (it + 1).coerceAtMost(count - 1) }
                                    in BACKWARD -> at.update { (it - 1).coerceAtLeast(0) }
                                    else -> Unit
                                }
                            }
                        }
                    }
                }
                val end = v.display.layout.state.first { !it.showing }
                say("claude window: off the Display (${end.reason})")
                coroutineContext.cancelChildren()
            }
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            say("claude window: stopped (${x.message})")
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
            say("claude window: $what (${x.message})")
        }
    }

    private companion object {
        val FORWARD = setOf(InputAction.NAV_DOWN, InputAction.NAV_RIGHT)
        val BACKWARD = setOf(InputAction.NAV_UP, InputAction.NAV_LEFT)
    }
}
