package com.macedonga.visor.josh

import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.session.LinkState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * What Claude on the glasses is doing, for the home card on the phone. Nothing of ours goes on the Display for it: the
 * glasses draw their own listening symbol for "Hey Meta", which no app can replace, and Josh chose Meta's look over a
 * half-replaced one (Dec 18).
 */
class ClaudeStatus(
    /** Made only once the glasses connect: making it asks the phone for its speech model. */
    private val assistant: () -> Assistant,
    private val connection: GlassesConnection,
) {
    private val _phase = MutableStateFlow(AssistantPhase.OFF)
    val phase: StateFlow<AssistantPhase> = _phase.asStateFlow()

    fun start(scope: CoroutineScope) {
        scope.launch {
            connection.state.first { it.link == LinkState.READY }
            assistant().phase.collect { _phase.value = it }
        }
    }
}
