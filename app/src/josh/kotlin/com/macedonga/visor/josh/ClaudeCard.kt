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
// LISTENING is the assistant waiting for its wake word, all day long: no card for it.
internal fun cardWords(phase: AssistantPhase): String? = when (phase) {
    AssistantPhase.THINKING -> "Thinking"
    AssistantPhase.SPEAKING -> "Answering"
    else -> null
}

/**
 * Claude's card on the Display: one notification from "Claude" with our spark when Claude starts on a question, gone a
 * few seconds after the answer. Only glasses with a display, and only while the card is on (it is unless Josh turns it
 * off on the home card).
 *
 * Every post slides up on the Display as a new notification, whatever its importance (seen on Josh's glasses, Dec 17):
 * so the card is posted once per question, never redrawn for a pulse or a change of phase.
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

    fun setOn(on: Boolean) {
        prefs.edit().putBoolean(ON, on).apply()
        _on.value = on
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
            combine(_on, assistant.phase) { on, phase -> on to phase }.collectLatest { (on, phase) ->
                val words = if (on) cardWords(phase) else null
                if (words == null) {
                    // A short wait, so the card doesn't blink between one phase and the next.
                    if (shown != null && on) delay(LINGER_MS)
                    hide()
                    return@collectLatest
                }
                if (shown == null) show(words)
            }
        }
    }

    private fun ready(): Boolean {
        val state = connection.state.value
        return state.link == LinkState.READY && isDisplayBuild(state.info?.build)
    }

    private fun show(words: String) {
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
            icon = sparkIcon(0),
            importance = 3,
            uuid = java.util.UUID.randomUUID().toString(),
        )
        log.add("Claude card: $words")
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
        const val LINGER_MS = 3_000L
    }
}
