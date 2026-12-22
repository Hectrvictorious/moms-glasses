package com.macedonga.visor.core.assistant

/**
 * When a question the glasses left to the phone is over. With a wake word of the wearer's own they can keep their
 * microphone open after the last word, waiting for the phone to say it has heard enough, so a pause ends the question too.
 */
object QuestionEnd {
    /** The microphone is still open: a pause this long is the end, long enough for a breath in the middle of a sentence. */
    const val PAUSE_MS = 1_500L

    /** The microphone has closed: the recogniser's last words, or the glasses' own transcript, can still be on their way. */
    const val QUIET_MS = 1_000L
    const val GRACE_MS = 3_000L

    /** How much longer to wait at [now]; 0 once the question is over. [micEndedAt] is 0 while the microphone is open. */
    fun waitMs(now: Long, lastWordAt: Long, micEndedAt: Long): Long {
        val left = if (micEndedAt == 0L) lastWordAt + PAUSE_MS - now
        else minOf(maxOf(lastWordAt, micEndedAt) + QUIET_MS, micEndedAt + GRACE_MS) - now
        return left.coerceAtLeast(0)
    }
}
