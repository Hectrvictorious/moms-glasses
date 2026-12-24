package com.hectrvictorious.rehearse

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where what he says is turned into text: on his phone, or by the phone's usual recognizer (Google's servers). */
enum class Where { PHONE, ONLINE }

/** What the listening is doing, for the reader to show. */
sealed interface Ears {
    data object Off : Ears

    data class Listening(val where: Where) : Ears

    /** Something's wrong; [stopped] when it gave up, otherwise it is trying again. */
    data class Trouble(val words: String, val stopped: Boolean, val needsMicrophone: Boolean = false) : Ears
}

/**
 * Android's speech recognizer, kept listening for as long as he rehearses. It uses the phone's own recognizer when
 * there is one (nothing leaves the phone, no waiting on a server), otherwise the phone's usual one. Nothing is
 * recorded or kept: each guess goes to [heard] (final once the recognizer is sure of a sentence) and is let go.
 * Main thread only, as SpeechRecognizer is.
 */
class Hearing(private val context: Context, private val heard: (String, Boolean) -> Unit) {
    private val _state = MutableStateFlow<Ears>(Ears.Off)
    val state: StateFlow<Ears> = _state.asStateFlow()

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var where = Where.PHONE
    private var wanted = false
    private var failures = 0

    // This run of the app: the phone's own recognizer failed for want of an English model, so the usual one is used.
    private var phoneCant = false

    val on: Boolean get() = wanted

    fun start() {
        if (wanted) return
        failures = 0
        val phone = !phoneCant && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        if (!phone && !SpeechRecognizer.isRecognitionAvailable(context)) {
            _state.value = Ears.Trouble(
                "This phone has no speech recognizer. Turn on Google's speech services (the Google app), then try again.",
                stopped = true,
            )
            return
        }
        wanted = true
        where = if (phone) Where.PHONE else Where.ONLINE
        open()
    }

    fun stop() {
        wanted = false
        main.removeCallbacksAndMessages(null)
        recognizer?.let {
            it.cancel()
            it.destroy()
        }
        recognizer = null
        _state.value = Ears.Off
    }

    private fun open() {
        recognizer?.destroy()
        recognizer = null
        val made = runCatching {
            if (where == Where.PHONE) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
        }.getOrNull()
        if (made == null) {
            if (where == Where.PHONE) {
                phoneCant = true
                where = Where.ONLINE
                return open()
            }
            giveUp("The speech recognizer wouldn't start.")
            return
        }
        made.setRecognitionListener(listener)
        recognizer = made
        listen()
    }

    private fun listen() {
        val r = recognizer ?: return
        if (!wanted) return
        r.startListening(request())
        _state.value = Ears.Listening(where)
    }

    private fun request() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, where == Where.PHONE)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        // A preacher pauses: a pause isn't the end. (Recognizers may ignore these.)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 5_000L)
        putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4_000L)
        if (Build.VERSION.SDK_INT >= 33) {
            // One long session that hands over each sentence as it ends, where the recognizer can: no restart, and
            // no chime, after every pause.
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, SESSION_MS)
        }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            _state.value = Ears.Listening(where)
        }

        override fun onBeginningOfSpeech() {
            failures = 0
        }

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() = Unit

        override fun onPartialResults(partialResults: Bundle?) {
            words(partialResults)?.let { heard(it, false) }
        }

        override fun onResults(results: Bundle?) {
            words(results)?.let { heard(it, true) }
            again(RESTART_MS)
        }

        override fun onSegmentResults(segmentResults: Bundle) {
            words(segmentResults)?.let { heard(it, true) }
        }

        override fun onEndOfSegmentedSession() {
            again(RESTART_MS)
        }

        override fun onError(error: Int) {
            trouble(error)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun words(bundle: Bundle?): String? =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.takeIf { it.isNotBlank() }

    private fun again(ms: Long, fresh: Boolean = false) {
        if (!wanted) return
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ if (fresh) open() else listen() }, ms)
    }

    private fun trouble(error: Int) {
        if (!wanted) return
        when (error) {
            // Silence, or nothing it could make out: listen on.
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> again(RESTART_MS)
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                giveUp("Josh's Glasses needs the microphone to hear you.", needsMicrophone = true)
            }
            else -> {
                if (where == Where.PHONE && error in PHONE_CANT) {
                    // The phone's own recognizer can't (no English model yet, or not really there): the usual one,
                    // while Android fetches the model for next time.
                    phoneCant = true
                    if (Build.VERSION.SDK_INT >= 33 && error in NO_MODEL) runCatching { recognizer?.triggerModelDownload(request()) }
                    if (SpeechRecognizer.isRecognitionAvailable(context)) {
                        where = Where.ONLINE
                        again(RESTART_MS, fresh = true)
                        return
                    }
                }
                failures++
                if (failures > MAX_FAILURES) {
                    giveUp(why(error) + " Press Listen to try again.")
                    return
                }
                _state.value = Ears.Trouble(why(error) + " Trying again…", stopped = false)
                val wait = minOf(MAX_WAIT_MS, 1_000L shl minOf(failures, 5))
                again(wait, fresh = error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT)
            }
        }
    }

    private fun giveUp(words: String, needsMicrophone: Boolean = false) {
        stop()
        _state.value = Ears.Trouble(words, stopped = true, needsMicrophone = needsMicrophone)
    }

    private fun why(error: Int) = when (error) {
        SpeechRecognizer.ERROR_AUDIO -> "The microphone isn't free; another app may be using it."
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER,
        SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
        -> "The speech recognizer can't reach its server. Is the phone online?"
        SpeechRecognizer.ERROR_TOO_MANY_REQUESTS, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The speech recognizer is busy."
        SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "The speech recognizer doesn't know English."
        SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "The phone's English speech model isn't downloaded yet."
        else -> "The speech recognizer stopped (error $error)."
    }

    private companion object {
        const val SESSION_MS = 60 * 60_000L
        const val RESTART_MS = 60L
        const val MAX_FAILURES = 6
        const val MAX_WAIT_MS = 30_000L
        val NO_MODEL = setOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        val PHONE_CANT = NO_MODEL + setOf(
            SpeechRecognizer.ERROR_NETWORK,
            SpeechRecognizer.ERROR_NETWORK_TIMEOUT,
            SpeechRecognizer.ERROR_SERVER,
            SpeechRecognizer.ERROR_SERVER_DISCONNECTED,
            SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT,
        )
    }
}
