package com.macedonga.visor.phone

import com.macedonga.visor.core.assistant.ANSWER_TOO_LATE
import com.macedonga.visor.core.assistant.ON_GLASSES
import com.macedonga.visor.core.assistant.Trouble
import com.macedonga.visor.core.assistant.TurnRecord
import com.macedonga.visor.core.assistant.TurnSource
import com.macedonga.visor.core.assistant.voiceTrouble
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceHealthTest {
    private val now = 1_797_400_000_000L
    private val minute = 60_000L

    private fun turn(minutesAgo: Long, answer: String = "", problem: String = "", modelMs: Long = 0, source: TurnSource = TurnSource.GLASSES) =
        TurnRecord("$minutesAgo", now - minutesAgo * minute, "q", answer = answer, problem = problem, modelMs = modelMs, source = source)

    @Test
    fun countsADayOfQuestions() {
        val turns = listOf(
            turn(30 * 60, "yesterday's"),
            turn(90, "yes", modelMs = 4_000),
            turn(80, "yes", modelMs = 6_400),
            turn(70, "Sorry.", "the model answered 529: overloaded"),
            turn(60, problem = ON_GLASSES),
            turn(50, "from the phone", source = TurnSource.PHONE),
            turn(0),
        )
        // Woken for the four from the glasses, once with nothing after it, and just now.
        val wakes = listOf(90L, 80, 70, 60, 40, 0).map { now - it * minute - 2_000 }
        val day = voiceDay(turns, wakes, now)
        assertEquals(VoiceDay(woke = 6, silent = 1, answered = 3, failed = 1, seconds = 6), day.copy(trouble = null, troubleAt = null))
        assertEquals("busy", day.trouble)
        // Once a later question works, the trouble is over.
        assertNull(voiceDay(turns + turn(1, "yes", modelMs = 3_000), wakes, now).trouble)
        assertEquals(VoiceDay(), voiceDay(emptyList(), emptyList(), now))
    }

    @Test
    fun aCallDoesNotHideADeadKeyAndANewKeyClearsIt() {
        val refused = turn(60, "Sorry.", "the model answered 401: authentication_error")
        val day = voiceDay(listOf(refused, turn(10, "Calling Josh Greene.")), emptyList(), now)
        assertEquals("key", day.trouble)
        assertEquals(0, day.answered)
        val since = voiceDay(listOf(refused), emptyList(), now, keyAt = now - 5 * minute)
        assertNull(since.trouble)
        assertEquals(0, since.failed)
        // Refused again after it, or failed for another reason: said.
        assertEquals("key", voiceDay(listOf(refused, turn(1, "Sorry.", "the model answered 401: authentication_error")), emptyList(), now, now - 5 * minute).trouble)
        assertEquals("busy", voiceDay(listOf(turn(60, "Sorry.", "the model answered 529: overloaded")), emptyList(), now, now - 5 * minute).trouble)
    }

    @Test
    fun namesWhatWentWrong() {
        assertNull(voiceTrouble(""))
        assertNull(voiceTrouble(ON_GLASSES))
        assertEquals(Trouble.SLOW, voiceTrouble(ANSWER_TOO_LATE))
        assertEquals(Trouble.KEY, voiceTrouble("the model answered 401: {\"type\":\"authentication_error\"}"))
        assertEquals(Trouble.CREDIT, voiceTrouble("the model answered 400: Your credit balance is too low to access the Anthropic API."))
        assertEquals(Trouble.BUSY, voiceTrouble("the model answered 429: rate_limit_error"))
        assertEquals(Trouble.BUSY, voiceTrouble("the model answered 529: overloaded_error"))
        assertEquals(Trouble.OTHER, voiceTrouble("the model answered 400: messages: field required"))
        assertEquals(Trouble.OFFLINE, voiceTrouble("Unable to resolve host \"api.anthropic.com\": No address associated with hostname"))
        assertEquals(Trouble.SLOW, voiceTrouble("Timed out waiting for 40000 ms"))
        assertEquals(Trouble.OTHER, voiceTrouble("the model gave no answer"))
    }

    @Test
    fun keepsOnlyHerOwnWakePhrases() {
        assertEquals(listOf("Hey SuperTwyla"), ownPhrases(listOf("Hey SuperTwyla", "hey muse", "Hey Meta", " ")))
    }
}
