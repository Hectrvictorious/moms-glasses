package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.glasses.CardView
import com.hectrvictorious.rehearse.glasses.GlassesTools
import com.hectrvictorious.rehearse.glasses.Teleprompter
import com.hectrvictorious.rehearse.glasses.TodayCard
import com.hectrvictorious.rehearse.glasses.TodayCard.draw
import com.hectrvictorious.rehearse.glasses.ToolReply
import com.hectrvictorious.rehearse.landing.LandingBook
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.VisorState
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.protocol.PrompterStyle
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.ToolCall
import com.macedonga.visor.kit.protocol.Topics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One connection to Visor, served: the Today card kept on the Display's Briefing, its taps heard, and Claude's tool
 * calls answered, each as far as the scopes Josh granted allow. Apart from Android, so a test can serve a FakeVisor.
 */
class GlassesLink(
    private val book: StateFlow<LandingBook?>,
    private val tools: GlassesTools,
    /** Ticks a line of today's page, or unticks it. */
    private val tick: (key: String, done: Boolean) -> Unit,
    private val say: (String) -> Unit,
    private val debuggable: Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Serves [v] until Visor closes the connection, reporting what works to [report]. */
    suspend fun serve(v: Visor, report: (Link) -> Unit) = coroutineScope {
        val scopes = v.scopes()
        val display = Scope.DISPLAY in scopes
        val cards = display && v.supports(Methods.DISPLAY_CARDS_SET)
        val assistant = Scope.ASSISTANT in scopes && v.supports(Topics.ASSISTANT_TOOLS)
        report(Link.Open(scopes, cards, assistant, display))
        say("visor open: scopes ${scopes.joinToString(",") { it.id }}, card $cards, tools $assistant")
        val jobs = buildList {
            if (cards) {
                add(launch { guard("card") { v.display.cards.keep(TodayCard.ID, TodayCard.NAME, TodayCard.ICON, views()) { draw(it) } } })
                add(launch { guard("clicks") { v.display.cards.clicks.collect { if (it.card == TodayCard.ID) clicked(it.id) } } })
            }
            if (assistant) {
                add(launch { guard("tools") { v.assistant.tools(tools.specs).collect { call -> launch { answer(v, call) } } } })
            }
        }
        try {
            // Until Visor closes the connection for good, or the app closes it to connect again or to stop.
            v.state.first { it is VisorState.Closed }
        } finally {
            jobs.forEach { it.cancel() }
            say("visor closed")
        }
    }

    /** One part failing leaves the others running. */
    private suspend fun guard(what: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            say("$what stopped: ${x.message}")
        }
    }

    private suspend fun answer(v: Visor, call: ToolCall) {
        val reply = withTimeoutOrNull(TOOL_MS) { tools.answer(call.tool, call.arguments) }
            ?: ToolReply("The phone took too long. Try again in a moment.", error = true)
        say("tool ${call.tool}: ${if (reply.error) "error" else "ok"}" + if (debuggable) ": ${reply.text}" else "")
        try {
            if (reply.error) v.assistant.fail(call, reply.text) else v.assistant.answer(call, reply.text)
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            say("tool ${call.tool}: the answer didn't reach Visor (${x.message})")
        }
    }

    private fun clicked(id: String) {
        val hit = TodayCard.read(id, book.value?.today())
        if (hit == null) {
            say("click $id: no such line now")
            return
        }
        say("click $id: ${hit.first.key}")
        tick(hit.first.key, hit.second)
    }

    /** What the card shows, again each minute and whenever The Landing changes. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun views(): Flow<CardView> = book.flatMapLatest { b ->
        if (b == null) minutes().map { CardView(null, linked = false, 0, 0, it) }
        else combine(b.docs, b.status, minutes()) { _, status, now -> CardView(b.today(), true, status.waiting, status.lastOk, now) }
    }

    private fun minutes(): Flow<Long> = flow {
        while (true) {
            val now = clock()
            emit(now / 60_000 * 60_000)
            delay(60_000 - now % 60_000)
        }
    }

    private companion object {
        /** Visor waits 15 seconds for an answer. */
        const val TOOL_MS = 13_000L
    }
}

/** The Display's teleprompter through the Visor connection of the moment. */
class VisorPrompter(private val visor: () -> Visor?, private val say: (String) -> Unit) : Teleprompter {
    override suspend fun show(title: String, text: String) {
        val v = visor() ?: throw IllegalStateException("The glasses aren't connected")
        v.display.prompter.show(text, STYLE)
        say("prompter shows $title")
    }

    override suspend fun close() {
        visor()?.display?.prompter?.close()
        say("prompter closed")
    }

    companion object {
        /** A sermon in large type, scrolling as he reads aloud. */
        val STYLE: PrompterStyle = PrompterStyle {
            sizeSp = 32.0
            followVoice = true
        }
    }
}
