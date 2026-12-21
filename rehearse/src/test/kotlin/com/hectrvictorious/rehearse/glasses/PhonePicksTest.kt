package com.hectrvictorious.rehearse.glasses

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhonePicksTest {
    private val top = Spot("Search", 0.1f, 0.05f, 0.9f, 0.1f)
    private val bottom = Spot("Send", 0.7f, 0.9f, 0.95f, 0.95f)

    private fun look(vararg spots: Spot, w: Int = 720, h: Int = 1680, bytes: Int = 1000) =
        ScreenLook(ByteArray(bytes), w, h, spots.toList(), "com.example")

    @Test
    fun keysComeAfterTheScreensSpots() {
        val picks = PhonePicks.picks(look(top, bottom))
        assertEquals(listOf("Search", "Send", "Scroll down", "Scroll up", "Back", "Home"), picks.map { it.words })
    }

    @Test
    fun aTallScreenShowsAWindowShapedPart() {
        // 720 wide, cut to 600 by 540: 648 of its 1680 rows.
        assertEquals(648f / 1680f, PhonePicks.slice(look(w = 720, h = 1680), 600, 540), 0.0001f)
        // An unfolded, almost square screen shows whole.
        assertEquals(1f, PhonePicks.slice(look(w = 720, h = 640), 600, 540), 0.0001f)
    }

    @Test
    fun thePartShownFollowsTheBoxOnlyWhenItLeaves() {
        val slice = 0.4f
        // Inside what shows: it stays.
        assertEquals(0f, PhonePicks.top(Pick.Tap(top), slice, 0f), 0f)
        // Off the bottom: the part shown moves, as far as the screen goes.
        assertEquals(0.6f, PhonePicks.top(Pick.Tap(bottom), slice, 0f), 0.0001f)
        // A key keeps the part where it was.
        assertEquals(0.3f, PhonePicks.top(Pick.Press(PhoneScreen.Key.BACK), slice, 0.3f), 0f)
    }

    @Test
    fun swipesGoRound() {
        assertEquals(1, PhonePicks.step(0, 1, 6))
        assertEquals(0, PhonePicks.step(5, 1, 6))
        assertEquals(5, PhonePicks.step(0, -1, 6))
        assertEquals(0, PhonePicks.step(0, 1, 0))
    }

    @Test
    fun theCaptionSaysWhatAPinchDoes() {
        val picks = PhonePicks.picks(look(top, Spot("", 0f, 0.5f, 0.2f, 0.6f)))
        assertEquals("Search · 1 of 2", PhonePicks.caption(picks, 0, null))
        assertEquals("Unlabeled button · 2 of 2", PhonePicks.caption(picks, 1, null))
        assertEquals("▸ Back", PhonePicks.caption(picks, 4, null))
        assertEquals("Tapping Search…", PhonePicks.caption(picks, 0, "Tapping Search…"))
    }

    @Test
    fun aClocksMinuteIsTheSameScreen() {
        assertTrue(look(top, bytes = 1000).same(look(top, bytes = 1010)))
        assertFalse(look(top, bytes = 1000).same(look(top, bottom, bytes = 1000)))
        assertFalse(look(top, bytes = 1000).same(look(top, bytes = 1400)))
    }
}
