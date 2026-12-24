package com.macedonga.visor.phone

import com.macedonga.visor.core.assistant.CallAsks
import com.macedonga.visor.core.assistant.HearingAsk
import com.macedonga.visor.core.assistant.HearingAsks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Hearing help asked for by voice, as the phone may write it down. */
class HearingAsksTest {
    private val wake = listOf("Super Twila")

    private fun all(want: HearingAsk?, vararg said: String) = said.forEach { assertEquals(it, want, HearingAsks.parse(it, wake)) }

    @Test
    fun superhearingIsAllTheWayUp() = all(
        HearingAsk.FULL,
        "Turn on superhearing", "Hey Super Twila, turn on superhearing?", "Super Twila, turn on super hearing.", "supertwila turn on super-hearing",
        "Super Twyla, super hearing", "superhearing", "Turn super hearing on please", "Can you turn on super herring", "Turn my hearing all the way up",
        "turn up my hearing help", "Turn up the voice boost", "start super hearing",
    )

    @Test
    fun superhearingOffIsSofterNotSilent() = all(
        HearingAsk.SOFTER,
        "Turn off superhearing", "Hey Super Twila, turn superhearing off", "stop super hearing", "Turn down my hearing help", "turn my hearing down",
    )

    @Test
    fun hearingHelpOnAndOff() {
        all(HearingAsk.ON, "Turn on my hearing help", "Super Twila, turn my hearing back on", "start conversation focus")
        all(HearingAsk.OFF, "Stop hearing help", "Hey Super Twila, turn off my hearing help", "turn conversation focus off")
    }

    @Test
    fun otherWordsAreLeftAlone() {
        all(
            null,
            "", "Super Twila", "Turn it up", "Turn off the lights", "What is super hearing?", "I'm having trouble hearing", "When is my hearing test",
            "Remind me to turn on superhearing at five", "Call the hearing center", "Turn on the radio", "How do I turn on superhearing",
        )
        assertNull(CallAsks.parse("Hey Super Twila, turn on superhearing", wake))
    }
}
