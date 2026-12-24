package com.hectrvictorious.rehearse.mom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MomRowsTest {
    private val now = 1_797_400_000_000L

    private fun row(rows: List<Row>, name: String) = rows.single { it.name == name }

    @Test
    fun herStatusInThePagesWords() {
        val r = MomReport(
            kind = "status", t = now, app = "1.1.0", link = "connected", worn = true, focus = "on", keep = "on", boost = 1,
            battery = 12, charging = false, phone = 80, installs = true,
        )
        val rows = rows(r, now)
        assertEquals(Row("Glasses", "Connected", Tone.GOOD), row(rows, "Glasses"))
        assertEquals(Row("Hearing help", "On", Tone.GOOD, "On, and kept on."), row(rows, "Hearing help"))
        assertEquals("+1", row(rows, "Voice boost").value)
        assertEquals(Tone.BAD, row(rows, "Glasses battery").tone)
        assertEquals(Row("App", "Super Twila 1.1.0", Tone.PLAIN, "Up to date. Updates install themselves."), row(rows, "App"))
        // Super Twila before 1.1.0 says nothing of calls.
        assertTrue(rows.none { it.name.startsWith("Call") })
    }

    @Test
    fun callsWhatsMissingAndWhatWentWrongNeverWhom() {
        val r = MomReport(
            kind = "status", t = now, link = "connected", calls = "contacts", sound = "phone", callTrouble = "not_found",
            callTroubleAt = now - 120_000, ai = "none", background = "optimized",
        )
        val rows = rows(r, now)
        assertEquals(
            Row("Calls by voice", "Partly set up", Tone.BAD, "On her phone: Super Twila > Settings > Phone access, turn on Contacts."),
            row(rows, "Calls by voice"),
        )
        assertEquals(Tone.BAD, row(rows, "Call sound").tone)
        assertTrue(row(rows, "Call sound").note.contains("not for calls"))
        assertEquals("No contact matched the name she said.", row(rows, "Last voice call that didn't go").value)
        assertTrue(row(rows, "Last voice call that didn't go").note.startsWith("2 min ago. "))
        assertEquals("Not set up", row(rows, "AI answers").value)
        assertTrue(row(rows, "Runs in the background").note.contains("Sleeping apps"))
        // With her glasses away, call sound on the phone is no trouble.
        assertEquals(Tone.PLAIN, row(rows(r.copy(link = "off"), now), "Call sound").tone)
    }

    @Test
    fun saysWhichGlassesSheHas() {
        val rows = rows(MomReport.read("""{"kind":"status","t":1,"boost":2,"model":"Ray-Ban Meta (Gen 2)","style":"boosted","allAround":"chip"}""")!!, 1)
        assertEquals("Boosted style, the strongest.", row(rows, "Voice boost").note)
        assertEquals(Row("Her glasses", "Ray-Ban Meta (Gen 2)", note = "This pair can't do all-around hearing: its sound chip doesn't allow it."), row(rows, "Her glasses"))
    }
}
