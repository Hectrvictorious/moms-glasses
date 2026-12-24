package com.macedonga.visor.phone

import com.macedonga.visor.core.assistant.CallAsks
import com.macedonga.visor.core.assistant.FocusStyle
import com.macedonga.visor.core.assistant.HearingAsk
import com.macedonga.visor.core.assistant.HearingAsks
import com.macedonga.visor.core.assistant.HearingCause
import com.macedonga.visor.core.assistant.HearingRun
import com.macedonga.visor.core.assistant.hearingChange
import com.macedonga.visor.core.assistant.hearsHelp
import com.macedonga.visor.core.assistant.keptAfterBoost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
        "start super hearing", "I can't hear", "I can't hear you", "Super Twila, I can't hear what he's saying", "I'm having trouble hearing",
    )

    @Test
    fun superhearingOffIsSofterNotSilent() = all(
        HearingAsk.SOFTER,
        "Turn off superhearing", "Hey Super Twila, turn superhearing off", "stop super hearing", "Turn down my hearing help", "turn my hearing down",
    )

    @Test
    fun hearingHelpOnAndOff() {
        all(HearingAsk.ON, "Turn on my hearing help", "Super Twila, turn my hearing back on", "start conversation focus")
        all(HearingAsk.ON, "my hearing help is off", "my hearing isn't working", "put my hearing back on", "My hearing aids stopped working")
        all(HearingAsk.OFF, "hearing off", "Stop hearing help", "Hey Super Twila, turn off my hearing help", "turn conversation focus off")
    }

    @Test
    fun tooLoudOrTooQuietInHerWords() {
        all(
            HearingAsk.SOFTER,
            "It's too loud", "too loud", "Super Twila, my glasses are too loud", "everything is too loud", "Turn it down", "turn down the volume",
            "make it quieter", "turn my hearing aids down", "I'd like my hearing turned down", "I was wondering if you could turn my hearing down",
            "Oh, it's just too loud", "Could you turn it down please", "This is way too loud",
        )
        all(HearingAsk.LITTLE_SOFTER, "turn it down a little", "turn down my hearing a little", "turn it down a bit please", "a little quieter")
        all(HearingAsk.LOUDER, "Turn it up", "make it louder", "it's too quiet", "turn up my hearing help", "Turn up the voice boost")
        all(HearingAsk.LITTLE_LOUDER, "turn it up a little", "turn my hearing up a bit")
        // With hearing help off, "it" is something else.
        for (said in listOf("It's too loud", "Turn it down", "Turn it up", "everything is too loud")) {
            assertNull(said, HearingAsks.parse(said, wake, running = false))
        }
        assertEquals(HearingAsk.SOFTER, HearingAsks.parse("My hearing help is too loud", wake, running = false))
    }

    @Test
    fun allTheWayAndLouderWords() {
        all(HearingAsk.LOWEST, "turn it all the way down", "turn my hearing down all the way")
        all(HearingAsk.FULL, "turn it all the way up")
        all(HearingAsk.SOFTER, "it's loud", "volume down", "it's hurting my ears", "oh my, it's too loud", "that hurts my ears", "it's very loud")
        all(HearingAsk.LITTLE_SOFTER, "that's a bit loud")
        assertEquals(FocusStyle.STANDARD to -2, hearingChange(HearingAsk.LOWEST, FocusStyle.BOOSTED, 2).let { it.style to it.volume })
    }

    @Test
    fun smallTalkAboutQuietIsNoAsk() = all(
        null, "It's so quiet today", "it is very quiet", "everyone is so quiet", "it's so low", "it's quiet",
    )

    @Test
    fun aQuestionThatStopsHearingHelpStillMeansIt() {
        val now = 1_797_400_000_000L
        fun hears(run: HearingRun, offAt: Long = 0, stoppedAt: Long = 0, cause: HearingCause = HearingCause.NONE) = hearsHelp(run, cause, offAt, stoppedAt, now)
        assertTrue(hears(HearingRun.ON))
        assertTrue(hears(HearingRun.PAUSED))
        assertTrue("off since the wake word", hears(HearingRun.OFF, offAt = now - 5_000))
        assertFalse("off long before", hears(HearingRun.OFF, offAt = now - 10 * 60_000))
        assertFalse("never on", hears(HearingRun.OFF))
        assertFalse("stopped on purpose", hears(HearingRun.OFF, offAt = now - 5_000, stoppedAt = now - 6_000))
        assertFalse("music", hears(HearingRun.PAUSED, cause = HearingCause.MUSIC))
    }

    @Test
    fun eachTimeSheAsksItGoesFurther() {
        val full = FocusStyle.BOOSTED to 2
        fun after(from: Pair<FocusStyle, Int>, vararg asks: HearingAsk) =
            asks.fold(from) { at, ask -> hearingChange(ask, at.first, at.second).let { it.style to it.volume } }
        assertEquals(FocusStyle.STANDARD to 0, after(full, HearingAsk.SOFTER))
        assertEquals(FocusStyle.STANDARD to -1, after(full, HearingAsk.SOFTER, HearingAsk.SOFTER))
        assertEquals(FocusStyle.STANDARD to -2, after(full, HearingAsk.SOFTER, HearingAsk.SOFTER, HearingAsk.SOFTER, HearingAsk.SOFTER))
        assertEquals(FocusStyle.BOOSTED to 0, after(full, HearingAsk.LITTLE_SOFTER))
        assertEquals(full, after(full, HearingAsk.SOFTER, HearingAsk.LOUDER))
        assertEquals(full, after(FocusStyle.STANDARD to -2, HearingAsk.FULL))
        // The words own up when there is nowhere left to go.
        assertTrue("as low as it goes" in hearingChange(HearingAsk.SOFTER, FocusStyle.STANDARD, -2).words)
        assertTrue("already" in hearingChange(HearingAsk.LOUDER, FocusStyle.BOOSTED, 2).words)
    }

    @Test
    fun joshsButtonsLeaveHerEverydaySoundAlone() {
        val full = FocusStyle.BOOSTED to 2
        val soft = FocusStyle.STANDARD to 0
        // She turned it down for now: his minus and plus move that, and the next time they go on it is full again.
        assertEquals(full, keptAfterBoost(soft, full, FocusStyle.STANDARD to -1))
        assertEquals(full, keptAfterBoost(soft, full, FocusStyle.STANDARD to 1))
        // At her everyday sound, they change that.
        assertEquals(FocusStyle.BOOSTED to 1, keptAfterBoost(full, full, FocusStyle.BOOSTED to 1))
        assertEquals(full, keptAfterBoost(FocusStyle.BOOSTED to 1, FocusStyle.BOOSTED to 1, full))
    }

    @Test
    fun otherWordsAreLeftAlone() {
        all(
            null,
            "", "Super Twila", "Turn off the lights", "What is super hearing?", "It's too loud in restaurants, where should we eat", "It's off", "When is my hearing test",
            "Remind me to turn on superhearing at five", "Call the hearing center", "Turn on the radio", "How do I turn on superhearing",
        )
        assertNull(CallAsks.parse("Hey Super Twila, turn on superhearing", wake))
    }
}
