package com.macedonga.visor.phone

import android.media.AudioManager
import com.macedonga.visor.log.EventLog

/** Where a call under way sounds. */
enum class CallRoute { BLUETOOTH, SPEAKER, EARPIECE }

/** Which routes of this call still want turning up: each once, so a call she turns down stays down. One caller only. */
class LoudCalls {
    private val done = mutableSetOf<CallRoute>()

    /** Whether to turn the call up now; [route] is null with no call. The earpiece is at her ear, and left alone. */
    fun due(route: CallRoute?): Boolean {
        if (route == null) {
            done.clear()
            return false
        }
        return route != CallRoute.EARPIECE && done.add(route)
    }
}

/** Mom's calls at full volume, in her glasses and on the speaker, so she need not hunt for a way to hear them. */
class CallVolume(private val audio: AudioManager, private val log: EventLog) {
    private val calls = LoudCalls()

    /** The call's sound now; null with no call answered or dialled. */
    @Suppress("DEPRECATION") // The only two that also tell of the phone app's own calls.
    fun route(): CallRoute? = when {
        audio.mode != AudioManager.MODE_IN_CALL && audio.mode != AudioManager.MODE_IN_COMMUNICATION -> null
        audio.isSpeakerphoneOn -> CallRoute.SPEAKER
        audio.isBluetoothScoOn -> CallRoute.BLUETOOTH
        else -> CallRoute.EARPIECE
    }

    fun look(route: CallRoute?) {
        if (!calls.due(route)) return
        // Android keeps a headset's call volume apart from the phone's own, on some versions under its own stream.
        val streams = if (route == CallRoute.BLUETOOTH) listOf(BLUETOOTH_CALL, AudioManager.STREAM_VOICE_CALL) else listOf(AudioManager.STREAM_VOICE_CALL)
        val now = streams.mapNotNull { stream ->
            runCatching {
                audio.setStreamVolume(stream, audio.getStreamMaxVolume(stream), 0)
                "${audio.getStreamVolume(stream)} of ${audio.getStreamMaxVolume(stream)}"
            }.getOrNull()
        }
        log.add("Calls: sound on ${route?.name?.lowercase()}, turned up to ${now.joinToString(" and ").ifEmpty { "nothing, Android refused" }}")
    }

    private companion object {
        // AudioManager.STREAM_BLUETOOTH_SCO, hidden from apps.
        const val BLUETOOTH_CALL = 6
    }
}
