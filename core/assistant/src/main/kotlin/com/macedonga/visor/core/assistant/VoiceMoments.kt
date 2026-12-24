package com.macedonga.visor.core.assistant

import java.io.IOException
import java.net.SocketTimeoutException
import kotlinx.coroutines.TimeoutCancellationException

/** Why a question got no answer, as far as the person can do something about it. */
enum class Trouble { NO_MODEL, OFFLINE, KEY, CREDIT, BUSY, SLOW, OTHER }

/** How one spoken question went: nothing of what was said, only why it failed, if it did, and how long the model took. */
data class VoiceMoment(val trouble: Trouble?, val modelMs: Long)

fun troubleOf(error: Throwable, hasModel: Boolean = true): Trouble = when {
    !hasModel -> Trouble.NO_MODEL
    error is TimeoutCancellationException || error.isReadTimeout() -> Trouble.SLOW
    error is ModelRefused -> when (error.why) {
        Refusal.KEY -> Trouble.KEY
        Refusal.CREDIT -> Trouble.CREDIT
        Refusal.LIMIT -> Trouble.BUSY
        else -> if (error.code >= 500) Trouble.BUSY else Trouble.OTHER
    }
    error is IOException -> Trouble.OFFLINE
    else -> Trouble.OTHER
}

/** Worth asking the provider again: the request never got an answer, or the server was only out of breath. */
fun passing(error: Throwable): Boolean = when (error) {
    is ModelRefused -> error.code == 408 || error.code >= 500
    is IOException -> !error.isReadTimeout()
    else -> false
}

// Connecting times out too when there is no way out to the internet, and says so; a read may say only "timeout".
private fun Throwable.isReadTimeout() = this is SocketTimeoutException && !message.orEmpty().contains("connect", ignoreCase = true)

/** What the glasses say about [trouble], in English: to Josh himself when [own], else to the one he helps. */
fun troubleWords(trouble: Trouble, own: Boolean): String = if (own) {
    when (trouble) {
        Trouble.NO_MODEL -> "I can't answer questions yet. Add your Claude key in the app's settings."
        Trouble.OFFLINE -> "I can't get online right now. Check your phone's internet, then ask me again."
        Trouble.KEY -> "Your Claude key isn't working. Check it in the app's settings."
        Trouble.CREDIT -> "Your Claude key is out of credit. Add some, then ask me again."
        Trouble.BUSY -> "Claude is too busy right now. Ask me again in a minute."
        Trouble.SLOW -> "That took too long. Ask me again."
        Trouble.OTHER -> "Sorry, that didn't work. Ask me again."
    }
} else {
    when (trouble) {
        Trouble.NO_MODEL -> "I can't answer questions yet. To call someone, say: call, and their name."
        Trouble.OFFLINE -> "I can't get online right now. You can still say: call $HELPER."
        Trouble.KEY, Trouble.CREDIT -> "I can't answer questions right now. $HELPER can fix that. You can still say: call $HELPER."
        Trouble.BUSY, Trouble.SLOW, Trouble.OTHER -> "Sorry, that didn't work. Please ask me again."
    }
}
