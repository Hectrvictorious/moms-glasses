package com.hectrvictorious.rehearse.boat

import java.time.Instant
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ride rating against the boat app's own (golden.json), and conditions.json read as the boat app reads it. */
class ConditionsTest {
    private val golden = Json.parseToJsonElement(javaClass.getResource("/boat/golden.json")!!.readText()).jsonObject

    @Test
    fun marineSentencesReadAsTheBoatAppReadsThem() {
        for (pair in golden["marine"]!!.jsonArray) {
            val (text, want) = pair.jsonArray.let { it[0].jsonPrimitive.content to it[1].jsonObject }
            val got = parseMarine(text)
            fun n(k: String) = want[k]!!.jsonPrimitive.intOrNull
            assertEquals(text, listOf(n("lo"), n("hi"), n("gust"), n("seasLo"), n("seasHi")), listOf(got.lo, got.hi, got.gust, got.seasLo, got.seasHi))
            assertEquals(text, want["seasMid"]!!.jsonPrimitive.doubleOrNull, got.seasMid)
            assertEquals(text, want["dirs"]!!.jsonArray.map { it.jsonPrimitive.doubleOrNull }, got.dirs)
            assertEquals(text, want["fog"]!!.jsonPrimitive.boolean to want["spray"]!!.jsonPrimitive.boolean, got.fog to got.spray)
        }
    }

    @Test
    fun theFiveLevelsAsTheBoatAppRatesThem() {
        val tiers = golden["tiers"]!!.jsonArray
        assertTrue(tiers.size > 500)
        for (row in tiers) {
            val r = row.jsonArray
            fun d(i: Int) = r[i].takeUnless { it is JsonNull }?.jsonPrimitive?.doubleOrNull
            val alert = r[4].jsonPrimitive.content
            val got = rideTier(d(0), d(1), d(2), d(3), listOfNotNull(alert.takeIf { it.isNotEmpty() }))
            assertEquals("$r", r[5].jsonPrimitive.int to r[6].jsonPrimitive.boolean, got)
        }
    }

    private val sample = """
        {"generatedAt": "2026-12-18T18:07:00+00:00",
         "marine": {"zone": "ANZ052", "updated": "2026-12-18T10:31:00-05:00", "periods": [
           {"name": "Today", "text": "SW winds 10 to 15 kt with gusts up to 25 kt. Seas 2 to 3 ft."},
           {"name": "Tonight", "text": "S winds 15 to 20 kt. Seas 3 to 5 ft. Patchy fog."}]},
         "alerts": [{"event": "Small Craft Advisory", "onset": "2026-12-18T18:00:00-05:00", "ends": "2026-12-19T06:00:00-05:00"}],
         "hourly": [{"t": "2026-12-18T14:00:00-05:00", "wind": "15 mph", "dir": "SW", "temp": 38, "short": "Cloudy", "pop": 10}],
         "grid": [{"h": ${Instant.parse("2026-12-18T19:00:00Z").toEpochMilli() / 3_600_000}, "w": 12, "g": 22, "d": 225, "f": 38, "x": null}],
         "ferry511": [
           {"id": "2971", "route": "Swans Island to Bass Harbor", "status": "", "notices": [], "icon": "green"},
           {"id": "2972", "route": "Bass Harbor to Swans Island", "status": "Delayed", "notices": ["The 3:00 PM is running 30 minutes late."], "icon": "yellow"},
           {"id": "2990", "route": "Rockland to Vinalhaven", "status": "", "notices": ["Not ours."], "icon": "yellow"}]}
    """.trimIndent()

    @Test
    fun theRideOnABoatFromTheForecast() {
        val c = Conditions.parse(Json.parseToJsonElement(sample))!!
        val now = Instant.parse("2026-12-18T19:05:00Z")
        // The 2:15 from Swan's Island: the grid's 12 kt and gusts 22, the hourly 15 mph (13 kt), the day's forecast.
        val ride = c.rideAt(Conditions.at(LocalDate.of(2026, 12, 18), 14 * 60 + 15), now)!!
        assertEquals(13, ride.windKt)
        assertEquals(25, ride.gustKt)
        assertEquals("SW 13 kt, gusts 25", ride.wind)
        assertEquals("2–3 ft", ride.seas)
        assertEquals("Choppy", ride.chip)
        assertEquals("Today", ride.period)
        // Tonight: the advisory in effect, the southerly, the fog.
        val late = c.rideAt(Conditions.at(LocalDate.of(2026, 12, 18), 19 * 60), now)!!
        assertEquals(listOf("Small Craft Advisory"), late.alerts)
        assertEquals(4, late.tier)
        assertTrue(late.fog)
        // More than 75 hours out, nothing.
        assertNull(c.rideAt(Conditions.at(LocalDate.of(2026, 12, 23), 14 * 60), now))
        // 511: only Swan's Island's routes, and only the ones with something to say.
        assertEquals(listOf("Bass Harbor to Swans Island"), c.notices.map { it.route })
        assertEquals(listOf("The 3:00 PM is running 30 minutes late."), c.notices.single().texts)
        assertEquals(false, c.notices.single().bad)
        assertEquals("SW", Conditions.compass(225.0))
    }
}
