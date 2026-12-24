package com.hectrvictorious.rehearse.boat

import java.time.LocalDate
import java.time.ZonedDateTime
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The next boats as the glasses tell of them, and what Claude is told. */
class BoatNowTest {
    private fun at(date: String, h: Int, m: Int): ZonedDateTime = LocalDate.parse(date).atTime(h, m).atZone(BoatNow.ET)

    private val unlinked = BoatDay(conditions = null, news = null, linked = false)

    @Test
    fun theNextBoatsAndTheOnesAfter() {
        // Friday, December 18, 2026, 2:05 PM.
        val now = at("2026-12-18", 14, 5)
        val si = BoatNow.next(Port.SI, now, 0, unlinked)!!
        assertEquals("2:15 PM · in 10m · be there", si.title)
        assertEquals(Port.BH, si.leg.to)
        val bh = BoatNow.next(Port.BH, now, 0, unlinked)!!
        assertEquals("3:00 PM · in 55m", bh.title)
        assertEquals("4:30 PM · in 2h 25m", BoatNow.next(Port.BH, now, 1, unlinked)!!.title)
        // After the last boat, tomorrow's first; after Saturday's, Sunday's by name.
        assertEquals("6:45 AM tomorrow", BoatNow.next(Port.SI, at("2026-12-18", 17, 0), 0, unlinked)!!.title)
        assertEquals("7:30 AM tomorrow", BoatNow.next(Port.BH, at("2026-12-18", 23, 30), 0, unlinked)!!.title)
        assertEquals("7:30 AM Sunday", BoatNow.next(Port.SI, at("2026-12-18", 23, 30), 5, unlinked)!!.title)
    }

    @Test
    fun theFrenchboroRunIsNoBoatToSwansIsland() {
        // Sunday, December 20: from Bass Harbor 8:15, 9:45, then the 1:00 goes to Frenchboro; the next is the 3:00.
        val now = at("2026-12-20", 10, 0)
        val next = BoatNow.next(Port.BH, now, 0, unlinked)!!
        assertEquals("3:00 PM · in 5h 00m", next.title)
        assertEquals(Port.SI, next.leg.to)
    }

    @Test
    fun theCarsAndTripsOnABoat() {
        val k = Sealer()
        val news = FamilyNews.read(
            k.key,
            listOf(
                k.seal("x", """{"date":"2026-12-18","rows":[{"sec":"bh","t":900,"truck":25,"cars":2},{"sec":"si","t":945,"cars":4,"full":true}],"at":1}""", ts = 1),
                k.seal("t", """{"tid":"a","date":"2026-12-18","from":"bh","t":900,"who":"Josh","car":true,"back":{"t":945},"at":1}""", ts = 1),
            ),
        )
        val day = BoatDay(null, news, linked = true)
        val now = at("2026-12-18", 14, 5)
        val bh = BoatNow.next(Port.BH, now, 0, day)!!
        assertEquals("2/4 cars · Filling up · 25′ of truck", bh.cars)
        assertEquals(listOf("Planned · Josh"), bh.trips)
        val si = BoatNow.next(Port.SI, now, 1, day)!!
        assertEquals("3:45 PM · in 1h 40m", si.title)
        assertEquals("Cars FULL · Busy", si.cars)
        assertEquals(listOf("Return · Josh"), si.trips)
        assertNull(BoatNow.next(Port.SI, now, 0, day)!!.cars)
    }

    @Test
    fun gettingACarOnAsTheBoatAppHasIt() {
        val winter = Timetable.day(LocalDate.of(2026, 12, 18))
        val summer = Timetable.day(LocalDate.of(2027, 7, 4))
        assertEquals(1, BoatNow.space(Reserved(Port.BH, 900, 2, 9, false), winter))
        assertEquals(2, BoatNow.space(Reserved(Port.BH, 900, 2, 10, false), winter))
        assertEquals(3, BoatNow.space(Reserved(Port.BH, 900, 4, 0, false), winter))
        assertEquals(4, BoatNow.space(Reserved(Port.BH, 900, 3, 100, false), winter))
        // Summer and a Frenchboro day each add a notch.
        assertEquals(4, BoatNow.space(Reserved(Port.BH, 900, 2, 10, false), summer))
        assertTrue(summer.frenchboroDay)
    }

    @Test
    fun whatClaudeIsToldAboutTheBoat() {
        val conditions = Conditions.parse(
            Json.parseToJsonElement(
                """{"marine": {"periods": [{"name": "This Afternoon", "text": "SW winds 10 to 15 kt. Seas 2 to 3 ft."}]},
                "ferry511": [{"id": "2972", "route": "Bass Harbor to Swans Island", "status": "Delayed", "notices": ["The 3:00 PM is running 30 minutes late."], "icon": "yellow"}]}""",
            ),
        )
        val now = at("2026-12-18", 14, 5)
        val text = BoatNow.describe(now, BoatDay(conditions, null, linked = false))
        assertTrue(text, text.contains("It is Friday, December 18, 2:05 PM in Maine."))
        assertTrue(text, text.contains("Next from Swan's Island: the 2:15 PM (in 10m), arriving Bass Harbor at 2:55 PM."))
        assertTrue(text, text.contains("Then the 3:45 PM."))
        assertTrue(text, text.contains("Next from Bass Harbor: the 3:00 PM (in 55m), arriving Swan's Island at 3:40 PM."))
        assertTrue(text, text.contains("Boats today from Bass Harbor: 7:30 AM, 9:00 AM, 11:00 AM, 1:30 PM, 3:00 PM, 4:30 PM."))
        assertTrue(text, text.contains("New England 511, Bass Harbor to Swans Island: Delayed. The 3:00 PM is running 30 minutes late."))
        assertTrue(text, text.contains("isn't linked to the boat app's family link"))
        assertFalse(text, text.contains("didn't answer"))
        // Christmas Day, asked a week ahead.
        val christmas = BoatNow.describe(now, unlinked, LocalDate.of(2026, 12, 25))
        assertTrue(christmas, christmas.contains("Friday, December 25: Christmas Day schedule."))
        assertTrue(christmas, christmas.contains("Boats that day from Swan's Island: 6:45 AM, 4:30 PM."))
        assertTrue(christmas, christmas.contains("The weather for the crossing isn't here"))
    }
}
