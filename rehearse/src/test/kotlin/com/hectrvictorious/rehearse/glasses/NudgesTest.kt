package com.hectrvictorious.rehearse.glasses

import com.hectrvictorious.rehearse.Nudger
import com.hectrvictorious.rehearse.boat.BoatDay
import com.hectrvictorious.rehearse.boat.FamilyNews
import com.hectrvictorious.rehearse.boat.Port
import com.hectrvictorious.rehearse.boat.Trip
import com.hectrvictorious.rehearse.landing.Landing
import com.hectrvictorious.rehearse.landing.LandingFixture
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** What comes up on the Display by itself, and when, on the made-up Saturday. */
class NudgesTest {
    /** [h]:[m] that Saturday, Eastern; the fixture's NOW is 10:00. */
    private fun at(h: Int, m: Int) = LandingFixture.NOW + ((h - 10) * 60 + m) * 60_000L

    private fun page(now: Long) = Landing.today(LandingFixture.docs(), now)

    private val trips = BoatDay(
        null,
        FamilyNews(
            trips = listOf(
                Trip("2026-12-12", Port.SI, 9 * 60, "Both", true, "", 16 * 60),
                Trip("2026-12-12", Port.BH, 13 * 60, "Sarah", true, "", null),
            ),
        ),
        linked = true,
    )

    private fun due(now: Long, boat: BoatDay? = null) = Nudges.due(Nudges.of(page(now), boat, now), emptySet(), now).map { it.title }

    @Test
    fun aLineAtItsTimeAndAnEventBefore() {
        assertEquals(emptyList<String>(), due(at(10, 29)))
        assertEquals(listOf("Call the plumbing supply about the faucet"), due(at(10, 30)))
        assertEquals(listOf("Staff call"), due(at(10, 50)))
        assertEquals("In 10 minutes, 11:00 AM", Nudges.of(page(at(10, 50)), null, at(10, 50)).first { it.title == "Staff call" }.text)
        assertEquals(listOf("Walk the dog"), due(at(15, 14)))
        assertEquals("a quarter of an hour late is too late", emptyList<String>(), due(at(15, 15)))
    }

    @Test
    fun nothingForWhatIsDoneOrHasNoClock() {
        // The coffee at 8:30 is checked off; "Evening" is no time to come up at.
        assertEquals(emptyList<String>(), due(at(8, 30)))
        assertTrue(Nudges.of(page(at(10, 0)), null, at(10, 0)).none { it.title == "Keyboard practice" || it.title == "Take out the recycling" })
    }

    @Test
    fun yesterdaysListDoesNotCount() {
        // Sunday before the morning's edition: the page is still Saturday's.
        val sunday = at(15, 0) + 24 * 60 * 60_000L
        assertTrue(due(sunday).none { it == "Walk the dog" })
    }

    @Test
    fun hisPlannedBoatsEachWayNotSarahs() {
        assertEquals(listOf("Boat at 9:00 AM from Swan's Island"), due(at(8, 15), trips))
        assertEquals(listOf("Boat at 4:00 PM from Bass Harbor"), due(at(15, 15), trips))
        assertEquals(emptyList<String>(), due(at(12, 15), trips))
    }

    @Test
    fun onceEachAndNeverOverASermon() = runBlocking {
        var now = at(10, 30)
        var sermon = true
        var on = true
        var fails = false
        var kept = setOf("2026-12-11/r/old")
        val posted = mutableListOf<String>()
        fun nudger() = Nudger(
            on = { on }, quiet = { sermon }, today = { page(now) }, boat = { null }, shown = { kept }, keep = { kept = it },
            post = { _, title, _ -> if (fails) throw IllegalStateException("away") else posted += title }, say = {}, clock = { now },
        )
        val n = nudger()
        n.look()
        assertEquals("held back", emptyList<String>(), posted)
        now = at(10, 35)
        sermon = false
        fails = true
        n.look()
        fails = false
        on = false
        n.look()
        assertEquals(emptyList<String>(), posted)
        on = true
        n.look()
        n.look()
        // Another start of the app remembers it.
        nudger().look()
        assertEquals(listOf("Call the plumbing supply about the faucet"), posted)
        assertEquals("yesterday's are forgotten", 1, kept.size)
    }
}
