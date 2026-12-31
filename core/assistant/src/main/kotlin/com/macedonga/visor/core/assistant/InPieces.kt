package com.macedonga.visor.core.assistant

/**
 * A follow-up as the phone hears it. The recogniser hands over a new piece at every pause, so a sentence with an "uh"
 * in it comes as two: it is one question, whole once nothing more has been said for [PAUSE_MS] and nobody is mid-word.
 */
class InPieces(private val clock: () -> Long = System::currentTimeMillis) {
    private val pieces = ArrayList<String>()
    private var lastAt = 0L
    // The last sign of words whose piece has not come yet; 0 when there is none.
    private var speakingAt = 0L

    /** Someone is speaking: more words are on their way. */
    @Synchronized fun speaking() {
        speakingAt = clock()
    }

    /** The words being spoken came, whether or not they are part of the question. */
    @Synchronized fun came() {
        speakingAt = 0
    }

    /** One more piece; its number is for [waitMs] and [take]. */
    @Synchronized fun add(text: String): Int {
        pieces += text
        lastAt = clock()
        speakingAt = 0
        return pieces.size
    }

    /** A question is being gathered, or words are on their way. */
    val waiting: Boolean @Synchronized get() = pieces.isNotEmpty() || (speakingAt > 0 && clock() < speakingAt + LOST_MS)

    @Synchronized fun clear() {
        pieces.clear()
        speakingAt = 0
    }

    /** How long until the question may be whole, 0 when it is; null when piece [number] is not the last, which then brings them all. */
    @Synchronized fun waitMs(number: Int): Long? {
        if (pieces.size != number) return null
        // A word that never becomes a piece, such as a noise, holds the question only this long.
        val words = if (speakingAt == 0L) 0L else speakingAt + LOST_MS
        return (maxOf(lastAt + PAUSE_MS, words) - clock()).coerceAtLeast(0)
    }

    /** The whole question, once; null when piece [number] is not its last. */
    @Synchronized fun take(number: Int): String? {
        if (pieces.size != number) return null
        return pieces.joinToString(" ").also { pieces.clear() }
    }

    companion object {
        /** Josh's "...I have saved all my" and "uh stuff" came 1.5 s apart. */
        const val PAUSE_MS = 2_000L
        const val LOST_MS = 2_500L
    }
}
