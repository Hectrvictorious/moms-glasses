package com.macedonga.visor.core.assistant

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A newer question took the voice: this answer is not spoken, or stops. */
class Overtaken : IllegalStateException("a newer question came")

/**
 * One voice at a time: an answer waits until the one before it has let go, and only the [newest] question's answer
 * is spoken. Every voice leaves a line in the log, when and how long, never what it said.
 */
class OneVoice(
    private val newest: () -> String,
    private val say: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val turn = Mutex()

    // When the last voice ended. The glasses' own does not say: reckoned from the length of the text.
    @Volatile private var until = 0L
    @Volatile private var streaming = false

    val speaking: Boolean get() = streaming || clock() < until

    /** Whether something heard at [at] could be the answer itself, coming back through the open microphone. */
    fun spokeAt(at: Long): Boolean = streaming || at < until

    private fun check(id: String) {
        val now = newest()
        if (now.isNotEmpty() && now != id) throw Overtaken()
    }

    /** The phone's voice, streamed by [block], which stops itself once a newer question came. */
    suspend fun <T> stream(id: String, ms: Long, block: suspend () -> T): T = turn.withLock {
        check(id)
        val from = clock()
        val over = if (from < until) "; the glasses' own voice may still be speaking, ${until - from} ms left" else ""
        say("Voice: the phone's starts for ${id.take(8)}, $ms ms$over")
        until = 0
        streaming = true
        try {
            block().also { say("Voice: the phone's ended for ${id.take(8)}") }
        } catch (error: Throwable) {
            say("Voice: the phone's stopped for ${id.take(8)} after ${clock() - from} ms: ${error.message}")
            throw error
        } finally {
            until = clock()
            streaming = false
        }
    }

    /** The glasses' own voice: [block] hands them a text of [length] characters, and they speak it in their own time. */
    suspend fun <T> own(id: String, length: Int, block: suspend () -> T): T = turn.withLock {
        check(id)
        block().also {
            if (length > 0) {
                until = clock() + START_MS + length * CHAR_MS
                say("Voice: the glasses' own was given ${id.take(8)}, about ${length * CHAR_MS} ms")
            }
        }
    }

    private companion object {
        const val START_MS = 500L
        const val CHAR_MS = 65L
    }
}
