package com.hectrvictorious.rehearse.boat

import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The glasses' timetable against the boat app's own engine, day by day (testphone/boat_golden.js wrote golden.json). */
class TimetableTest {
    private val golden = Json.parseToJsonElement(javaClass.getResource("/boat/golden.json")!!.readText()).jsonObject

    @Test
    fun everyDayMatchesTheBoatApp() {
        val notes = golden["notes"]!!.jsonArray.map { it.jsonPrimitive.content }
        val days = golden["days"]!!.jsonObject
        assertTrue(days.size > 600)
        for ((key, v) in days) {
            val want = v.jsonArray
            val plan = Timetable.day(LocalDate.parse(key))
            val legs = plan.legs.joinToString(",") {
                listOf(it.from.id, it.to.id, it.t, it.arr).joinToString("-") + (if (it.nopax) "-x" else "") + (if (it.soft) "-s" else "")
            }
            assertEquals("$key label", want[0].jsonPrimitive.content, plan.label)
            assertEquals("$key holiday", want[1].jsonPrimitive.content, plan.holiday.orEmpty())
            assertEquals("$key assumed", want[2].jsonPrimitive.boolean, plan.assumed)
            assertEquals("$key boats", want[3].jsonPrimitive.content, legs)
            assertEquals("$key notes", (want[4] as JsonArray).map { notes[it.jsonPrimitive.int] }, plan.notes)
        }
    }

    @Test
    fun theNextBoatEachWay() {
        // Friday, December 18, 2026, at 2:05 PM: the 2:15 from Swan's Island, the 3:00 from Bass Harbor.
        val plan = Timetable.day(LocalDate.of(2026, 12, 18))
        assertEquals("2:15 PM", Timetable.fmt(plan.next(Port.SI, 14 * 60 + 5)!!.t))
        assertEquals("3:00 PM", Timetable.fmt(plan.next(Port.BH, 14 * 60 + 5)!!.t))
        assertEquals(null, plan.next(Port.BH, 17 * 60))
        // The third Tuesday's fuel run is no boat to take: the next from Bass Harbor after 10:00 is the 1:30.
        val tuesday = Timetable.day(LocalDate.of(2026, 12, 15))
        assertEquals("1:30 PM", Timetable.fmt(tuesday.next(Port.BH, 10 * 60)!!.t))
        // Nor is the Frenchboro run on Christmas.
        val christmas = Timetable.day(LocalDate.of(2026, 12, 25))
        assertEquals("9:30 AM", Timetable.fmt(christmas.next(Port.BH, 7 * 60)!!.t))
        assertEquals("1h 05m", Timetable.fmtDur(65))
        assertEquals("25m", Timetable.fmtDur(25))
        assertEquals("now", Timetable.fmtDur(0))
    }
}
