package com.macedonga.visor.josh

import android.content.Context
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.notify.GlassesNotification
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What the card says, by the assistant's phase; null when it should be gone. */
internal fun cardWords(phase: AssistantPhase): String? = when (phase) {
    AssistantPhase.LISTENING -> "Listening"
    AssistantPhase.THINKING -> "Thinking"
    AssistantPhase.SPEAKING -> "Answering"
    else -> null
}

/**
 * Claude's card on the Display: while Claude listens, thinks and answers, a notification from "Claude" with our spark,
 * the spark pulsing as it works, and gone a few seconds after. Only glasses with a display, and only while the card is
 * on (it is unless Josh turns it off on the home card).
 *
 * A notification is the one thing the Display shows from the phone over whatever is on it. Whether it shows over
 * Meta's own assistant view, and whether each beat of the pulse buzzes, only the glasses can tell: the first post pops
 * up as usual, and the beats after it go at low importance, which keeps them quiet on the phone's own notifications.
 */
class ClaudeCard(
    context: Context,
    /** Made only once the glasses connect: making it asks the phone for its speech model. */
    private val assistant: () -> Assistant,
    private val connection: GlassesConnection,
    private val log: EventLog,
) {
    private val prefs = context.getSharedPreferences("josh", Context.MODE_PRIVATE)
    private val own = context.packageName

    private val _on = MutableStateFlow(prefs.getBoolean(ON, true))
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _pulse = MutableStateFlow(prefs.getBoolean(PULSE, true))

    /** Whether the spark pulses; off, the card still shows, with one post per change. */
    val pulse: StateFlow<Boolean> = _pulse.asStateFlow()

    fun setOn(on: Boolean) {
        prefs.edit().putBoolean(ON, on).apply()
        _on.value = on
    }

    fun setPulse(on: Boolean) {
        prefs.edit().putBoolean(PULSE, on).apply()
        _pulse.value = on
    }

    // The uuid the card was last posted with, which its removal must name.
    @Volatile private var shown: String? = null

    private val _phase = MutableStateFlow(AssistantPhase.OFF)

    /** What Claude is doing, for the home card. */
    val phase: StateFlow<AssistantPhase> = _phase.asStateFlow()

    fun start(scope: CoroutineScope) {
        scope.launch {
            connection.state.first { it.link == LinkState.READY }
            val assistant = assistant()
            launch { assistant.phase.collect { _phase.value = it } }
            combine(_on, _pulse, assistant.phase) { on, pulse, phase -> Triple(on, pulse, phase) }.collectLatest { (on, pulse, phase) ->
                val words = if (on) cardWords(phase) else null
                if (words == null) {
                    // A short wait, so the card doesn't blink between one phase and the next.
                    if (shown != null && on) delay(LINGER_MS)
                    hide()
                    return@collectLatest
                }
                var frame = 0
                do {
                    show(words, frame, first = shown == null)
                    frame++
                    if (pulse) delay(PULSE_MS)
                } while (pulse)
            }
        }
    }

    private fun ready(): Boolean {
        val state = connection.state.value
        return state.link == LinkState.READY && isDisplayBuild(state.info?.build)
    }

    private fun show(words: String, frame: Int, first: Boolean) {
        if (!ready()) return
        val note = GlassesNotification(
            key = KEY,
            pkg = own,
            appName = "Claude",
            title = "Claude",
            text = "$words…",
            postTime = System.currentTimeMillis(),
            type = GlassesNotification.TYPE_MIRRORED,
            provider = GlassesNotification.PROVIDER_MIRRORED,
            icon = sparkIcon(frame),
            // Pops up once; each beat after that only redraws it.
            importance = if (first) 3 else 2,
            uuid = shown ?: java.util.UUID.randomUUID().toString(),
        )
        if (first) log.add("Claude card: $words")
        shown = note.uuid
        val envelope = note.envelope()
        connection.submit { it.sendOnService(GlassesNotification.SVC, GlassesNotification.MT_UPSERT_CHUNK, envelope) }
    }

    private fun hide() {
        val uuid = shown ?: return
        shown = null
        if (connection.state.value.link != LinkState.READY) return
        val removal = GlassesNotification.removal(KEY, GlassesNotification.PROVIDER_MIRRORED, uuid)
        connection.submit { it.sendOnService(GlassesNotification.SVC, GlassesNotification.MT_REMOVE, removal) }
    }

    private companion object {
        const val KEY = "josh:claude-card"
        const val ON = "claude_card"
        const val PULSE = "claude_card_pulse"
        const val LINGER_MS = 3_000L
    }
}
