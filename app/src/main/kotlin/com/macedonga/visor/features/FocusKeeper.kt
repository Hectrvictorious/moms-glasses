package com.macedonga.visor.features

import android.content.Context
import android.media.AudioManager
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.SVC_STATUS
import com.macedonga.visor.core.connection.decodeInputs
import com.macedonga.visor.core.connection.isDeviceStateType
import com.macedonga.visor.core.connection.isDisplayBuild
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.settings.asBool
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.launch

/** Keep it on: conversation focus on whenever the glasses are worn, as [FocusRules] decides. Runs with the service. */
@Singleton
class FocusKeeper @Inject constructor(
    private val connection: GlassesConnection,
    private val features: Features,
    private val hearing: Hearing,
    private val settings: GlassesSettings,
    private val log: EventLog,
    @ApplicationContext context: Context,
) {
    private val rules = FocusRules()
    private val audio = context.getSystemService(AudioManager::class.java)

    private val _note = MutableStateFlow(KeepNote.NO_LINK)

    /** What Keep it on is doing now. */
    val note: StateFlow<KeepNote> = _note.asStateFlow()

    @Volatile
    private var touchedAt = 0L
    private var job: Job? = null

    /** Keep focus on for as long as [scope] runs: the service's. */
    fun keep(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            launch { watchTouches() }
            launch { keepWearDetection() }
            val ticks = flow {
                while (true) {
                    emit(Unit)
                    delay(TICK_MS)
                }
            }
            merge(
                connection.state.map { }, hearing.state.map { }, features.state.map { }, features.keepOn.map { }, ticks,
            ).conflate().collect { step() }
        }
    }

    private fun step() {
        val state = connection.state.value
        val device = state.device
        val heard = hearing.state.value
        val f = features.state.value
        val view = KeepView(
            now = System.currentTimeMillis(),
            ready = state.link == LinkState.READY,
            worn = when (device?.mount) {
                "DON" -> true
                "DOFF" -> false
                else -> null
            },
            open = when (device?.hinge) {
                "OPEN" -> true
                "CLOSED" -> false
                else -> null
            },
            keepOn = features.keepOn.value,
            run = heard.run,
            cause = heard.cause,
            mode = heard.mode,
            refusal = heard.refusal,
            heardAt = heard.at,
            soundAt = hearing.soundAt,
            stoppedAt = hearing.stoppedAt,
            touchedAt = touchedAt,
            standing = f.standings[Feature.CONVERSATION_FOCUS] ?: Standing.UNKNOWN,
            configRead = f.configRead,
            busy = f.busy,
            phoneBusy = audio.mode != AudioManager.MODE_NORMAL || audio.isMusicActive,
            streaming = device?.streamingActive == true,
        )
        val before = rules.note
        when (rules.step(view)) {
            KeepStep.WAIT -> Unit
            KeepStep.READ -> {
                log.add("Keep it on: reading the glasses' configuration, to see whether conversation focus is allowed")
                features.check()
            }
            KeepStep.ALLOW -> if (features.set(Feature.CONVERSATION_FOCUS, true)) log.add("Keep it on: allowing conversation focus on these glasses")
            KeepStep.START -> {
                features.startFocus()
                log.add("Keep it on: starting conversation focus")
            }
            KeepStep.RESUME -> {
                hearing.resume()
                log.add("Keep it on: resuming conversation focus")
            }
        }
        val now = rules.note
        if (now != before) {
            _note.value = now
            logWords(now)?.let { log.add("Keep it on: $it") }
        }
    }

    /** The moves worth a line in the event log; the waits in between are not. */
    private fun logWords(note: KeepNote): String? = when (note) {
        KeepNote.ON -> "conversation focus is on"
        KeepNote.HELD_OFF -> "stopped by hand, so it stays off until the glasses come off"
        KeepNote.AFTER_SOUND -> "paused for a call or sound, back once the phone is quiet"
        KeepNote.AFTER_VIDEO -> "paused for video, back when it ends"
        KeepNote.AFTER_UNUSED -> "the glasses paused it after a while unused, back shortly"
        KeepNote.AFTER_WARM -> "the glasses are warm, back in a few minutes"
        KeepNote.RETRYING -> "the glasses did not answer, trying again"
        KeepNote.REFUSED -> "the glasses refused it, trying again later"
        KeepNote.UNAVAILABLE -> "these glasses cannot run conversation focus"
        else -> null
    }

    /** Touches on the touchpad, so focus ended just after one counts as stopped by hand. */
    private suspend fun watchTouches() {
        connection.serviceData
            .filter { it.serviceId == SVC_STATUS && isDeviceStateType(it.messageType) }
            .collect { push ->
                val display = isDisplayBuild(connection.state.value.info?.build)
                val inputs = runCatching { decodeInputs(push.messageType, push.payload, display) }.getOrDefault(emptyList())
                if (inputs.any { it.source == TOUCHPAD }) touchedAt = System.currentTimeMillis()
            }
    }

    /** The glasses' wear sensor tells when they go on, so with Keep it on it stays on. */
    private suspend fun keepWearDetection() {
        settings.state.map { it.readAt }.distinctUntilChanged().collect { readAt ->
            if (readAt == null || !features.keepOn.value) return@collect
            val s = settings.state.value
            if (WEAR_KEY in s.pending || WEAR_KEY in s.kept) return@collect
            val on = settings.value(WEAR_KEY)?.let { asBool(it) } ?: return@collect
            if (!on && settings.writeQuietly(WEAR_KEY, "true")) log.add("Keep it on: turning on wear detection, which says when the glasses go on")
        }
    }

    private companion object {
        const val TICK_MS = 2_000L
        const val TOUCHPAD = "captouch"
        const val WEAR_KEY = "wear_detection_enabled"
    }
}
