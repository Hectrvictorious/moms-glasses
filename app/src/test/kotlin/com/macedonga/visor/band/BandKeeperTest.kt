package com.macedonga.visor.band

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BandKeeperTest {
    private fun step(look: BandLook, heard: Boolean = false) = runBlocking { bandStep(look) { heard } }

    @Test
    fun aBandTheDisplayHoldsIsLeftAlone() {
        assertEquals(BandStep.WAIT, step(BandLook(held = true, wantsShare = false), heard = true))
    }

    @Test
    fun aLostBandIsAskedForAgainAndAgain() {
        for (misses in 0..50) assertEquals(BandStep.NUDGE, step(BandLook(held = false, wantsShare = false, misses = misses)))
    }

    @Test
    fun aBandThatIsThereButNotTakenIsWokenByThePhone() {
        val look = BandLook(held = false, wantsShare = false)
        assertEquals(BandStep.NUDGE, step(look.copy(misses = 1), heard = true))
        assertEquals(BandStep.BORROW, step(look.copy(misses = 2), heard = true))
        assertEquals(BandStep.NUDGE, step(look.copy(misses = 9, borrows = 3), heard = true))
    }

    @Test
    fun pausedSharingComesBackWithTheBand() {
        // Off its charger: the phone hears it, or the Display has it already.
        assertEquals(BandStep.NUDGE, step(BandLook(held = false, wantsShare = true, misses = 5)))
        assertEquals(BandStep.SHARE, step(BandLook(held = false, wantsShare = true, misses = 5), heard = true))
        assertEquals(BandStep.SHARE, step(BandLook(held = true, wantsShare = true)))
    }

    @Test
    fun aRelayThatFailsIsNotTriedEveryMinute() {
        val look = BandLook(held = true, wantsShare = true, relayFailures = 1)
        assertEquals(BandStep.WAIT, step(look.copy(pausedFor = 60_000)))
        assertEquals(BandStep.SHARE, step(look.copy(pausedFor = 5 * 60_000)))
        assertEquals(30 * 60_000L, sharePause(40))
    }

    @Test
    fun thePhoneListensOnlyWhenItMatters() {
        var asked = false
        runBlocking { bandStep(BandLook(held = false, wantsShare = false)) { asked = true; true } }
        assertFalse(asked)
        assertTrue(lookAfter(1) < lookAfter(20))
    }

    @Test
    fun aBandTheDisplayListsButCannotUseIsSeenToByThePhone() {
        // Josh's log of 28 December 2026: the Display listed the band as connected, and its links to it failed at these times.
        val at = listOf(20_000L, 20_050L, 52_000L, 80_000L, 80_050L, 110_000L)
        val failures = BandFailures()
        failures.add(at[0])
        failures.add(at[1])
        assertFalse(failures.keepFailing(30_000))
        at.drop(2).forEach { failures.add(it) }
        assertTrue(failures.keepFailing(111_000))
        val look = BandLook(held = true, wantsShare = false, needsPhone = true)
        assertEquals(BandStep.BORROW, step(look))
        assertEquals(BandStep.WAIT, step(look.copy(borrows = 3)))
        assertEquals(0, failures.recent(300_000))
    }

    @Test
    fun aManifestLeftHalfDoneWaitsForTheBand() {
        val look = BandLook(held = false, wantsShare = false, needsPhone = true)
        assertEquals(BandStep.NUDGE, step(look))
        assertEquals(BandStep.BORROW, step(look, heard = true))
    }
}
