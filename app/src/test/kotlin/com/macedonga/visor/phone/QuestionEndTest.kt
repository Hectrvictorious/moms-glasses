package com.macedonga.visor.phone

import com.macedonga.visor.core.assistant.QuestionEnd
import org.junit.Assert.assertEquals
import org.junit.Test

/** How long the phone waits after her last word before it answers. */
class QuestionEndTest {
    private val word = 100_000L

    @Test
    fun aPauseEndsTheQuestionWhileTheMicrophoneStaysOpen() {
        assertEquals(1_500, QuestionEnd.waitMs(word, word, 0))
        assertEquals(300, QuestionEnd.waitMs(word + 1_200, word, 0))
        assertEquals(0, QuestionEnd.waitMs(word + 1_500, word, 0))
    }

    @Test
    fun anotherWordStartsThePauseAgain() {
        assertEquals(1_500, QuestionEnd.waitMs(word + 1_400, word + 1_400, 0))
    }

    @Test
    fun theMicrophoneClosingLeavesASecondForTheLastWords() {
        assertEquals(1_000, QuestionEnd.waitMs(word + 500, word, word + 500))
        assertEquals(0, QuestionEnd.waitMs(word + 1_500, word, word + 500))
        assertEquals(600, QuestionEnd.waitMs(word + 1_300, word + 900, word + 500))
    }

    @Test
    fun wordsAfterTheMicrophoneClosedNeverHoldItPastTheGrace() {
        assertEquals(100, QuestionEnd.waitMs(word + 3_400, word + 3_300, word + 500))
        assertEquals(0, QuestionEnd.waitMs(word + 3_500, word + 3_400, word + 500))
    }
}
