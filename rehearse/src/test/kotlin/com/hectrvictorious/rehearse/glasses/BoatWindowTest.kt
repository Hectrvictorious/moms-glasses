package com.hectrvictorious.rehearse.glasses

import com.hectrvictorious.rehearse.boat.BoatDay
import com.hectrvictorious.rehearse.boat.BoatNow
import com.hectrvictorious.rehearse.boat.Conditions
import com.macedonga.visor.kit.protocol.LayoutColor
import com.macedonga.visor.kit.protocol.LayoutNode
import com.macedonga.visor.kit.protocol.LayoutType
import java.time.LocalDate
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The boat's window as the Display gets it, and the days Josh may name when he asks about the boat. */
class BoatWindowTest {
    private val now = LocalDate.of(2026, 12, 18).atTime(14, 5).atZone(BoatNow.ET)

    private fun texts(node: LayoutNode): List<LayoutNode> =
        (if (node.type == LayoutType.TEXT) listOf(node) else emptyList()) + node.children.flatMap(::texts)

    @Test
    fun aRedNoticeAndARoughRideSayItInRed() {
        val conditions = Conditions.parse(
            Json.parseToJsonElement(
                """{"marine": {"updated": "2026-12-18T10:31:00-05:00", "periods": [{"name": "This Afternoon", "text": "S winds 25 to 30 kt with gusts up to 40 kt. Seas 6 to 8 ft."}]},
                "alerts": [{"event": "Gale Warning", "onset": "2026-12-18T06:00:00-05:00", "ends": "2026-12-19T06:00:00-05:00"}],
                "ferry511": [{"id": "2971", "route": "Swans Island to Bass Harbor", "status": "Cancelled", "notices": ["The 2:15 PM is cancelled for weather."], "icon": "red"}]}""",
            ),
        )
        val shown = texts(BoatWindow.layout(now, BoatDay(conditions, null, linked = false, checked = now.toInstant().toEpochMilli()), 0).root)
        val notice = shown.single { it.text!!.startsWith("511: ") }
        assertEquals("511: The 2:15 PM is cancelled for weather.", notice.text)
        assertEquals(LayoutColor.RED, notice.color)
        val ride = shown.first { it.text!!.startsWith("May cancel") || it.text!!.startsWith("Rough") }
        assertEquals(LayoutColor.RED, ride.color)
    }

    @Test
    fun itSaysWhenItLastHeardOnlyWhenThatWasAWhileAgo() {
        val ms = now.toInstant().toEpochMilli()
        fun footer(day: BoatDay) = texts(BoatWindow.layout(now, day, 0).root).last().text
        assertEquals("Not checked yet: the phone hasn't reached the boat app. Link the boat app for the cars.", footer(BoatDay(null, null, linked = false)))
        // Linked and fresh: nothing under the boats.
        assertEquals("3:00 PM · in 55m", footer(BoatDay(null, null, linked = true, checked = ms)))
        assertEquals(
            "Checked 12:50 PM. The boat app's site didn't answer.",
            footer(BoatDay(null, null, linked = true, checked = ms - 75 * 60_000, trouble = "The boat app's site didn't answer.")),
        )
    }

    @Test
    fun theDaysHeMayName() {
        val friday = LocalDate.of(2026, 12, 18)
        assertEquals(friday, GlassesTools.day("", friday))
        assertEquals(friday, GlassesTools.day("this afternoon", friday))
        assertEquals(friday.plusDays(1), GlassesTools.day("Tomorrow", friday))
        assertEquals(LocalDate.of(2026, 12, 19), GlassesTools.day("this Saturday", friday))
        assertEquals(LocalDate.of(2026, 12, 22), GlassesTools.day("tues", friday))
        assertEquals(friday, GlassesTools.day("Friday", friday))
        assertEquals(LocalDate.of(2026, 12, 25), GlassesTools.day("next friday", friday))
        assertEquals(LocalDate.of(2026, 12, 24), GlassesTools.day("2026-12-24", friday))
        assertEquals(LocalDate.of(2026, 12, 24), GlassesTools.day("12/24", friday))
        assertEquals(LocalDate.of(2027, 1, 2), GlassesTools.day("1/2", friday))
        assertEquals(LocalDate.of(2027, 7, 4), GlassesTools.day("7/4/27", friday))
        assertNull(GlassesTools.day("the day after the storm", friday))
        assertNull(GlassesTools.day("13/40", friday))
        assertTrue(GlassesTools.day("su", friday) == null)
    }
}
