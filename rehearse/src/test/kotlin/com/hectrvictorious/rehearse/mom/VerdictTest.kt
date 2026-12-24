package com.hectrvictorious.rehearse.mom

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VerdictTest {
    private val now = 1_797_400_000_000L
    private val fine = MomReport(
        kind = "status", t = now, link = "connected", worn = true, focus = "on", keep = "on", installs = true, calls = "ready", sound = "glasses",
        ai = "ready", background = "free", settings = "", needs = "", voice = VoiceDay(woke = 5, answered = 5),
    )

    @Test
    fun nothingWrongIsAllSetWithNoButton() {
        val v = verdict(fine, now)
        assertEquals("All set", v.words)
        assertNull(v.fix)
    }

    @Test
    fun glassesThatArentConnectedAreNotAllSet() {
        val away = fine.copy(link = "off", sound = "phone", worn = null, focus = null, keep = "no_link", bluetooth = true, linkedAt = now - 3 * 3_600_000)
        val v = verdict(away, now)
        assertEquals("Her glasses aren't connected", v.words)
        assertEquals(Tone.PLAIN, v.tone)
        assertTrue(v.note, v.note.startsWith("Last connected 3 h ago."))
        assertEquals(Fix.Ask("Reconnect", Act.RECONNECT), v.fix)
        assertEquals("Her glasses aren't connected", verdict(away.copy(link = "connecting", linkedAt = null, bluetooth = null), now).words)
        val off = verdict(away.copy(bluetooth = false), now)
        assertEquals("Bluetooth is off on her phone", off.words)
        assertEquals(Tone.BAD, off.tone)
        assertEquals("bluetooth", alarm(away.copy(bluetooth = false), now, now)?.key)
        assertNull(alarm(away, now, now))
        assertEquals("away", alarm(away.copy(linkedAt = now - 25 * 3_600_000), now, now)?.key)
        assertNull(alarm(away.copy(linkedAt = now - 50 * 3_600_000), now, now))
    }

    @Test
    fun theWorstTroubleComesFirstWithItsOneButton() {
        val all = fine.copy(voice = VoiceDay(failed = 1, trouble = "key"), keep = "gave_up", settings = "voice", needs = "sms")
        assertTrue(verdict(all, now).fix is Fix.NewKey)
        assertEquals(Fix.Ask("Turn hearing help on", Act.FOCUS_ON), verdict(all.copy(voice = null), now).fix)
        assertEquals(Fix.Ask("Get her phone ready", Act.GET_READY), verdict(all.copy(voice = null, keep = "on"), now).fix)
        assertEquals(Fix.Look("Open it on her phone", "access"), verdict(fine.copy(needs = "sms"), now).fix)
        assertEquals(Act.UPDATE, (verdict(fine.copy(newer = "9.9.9"), now).fix as Fix.Ask).act)
        // An update goes on by itself, so it doesn't hide what needs a hand.
        assertEquals(Fix.Look("Open it on her phone", "access"), verdict(fine.copy(newer = "9.9.9", needs = "sms"), now).fix)
        assertEquals("An update didn't go on", verdict(fine.copy(newer = "9.9.9", install = "No room.", needs = "sms"), now).words)
        assertTrue(verdict(fine.copy(voice = VoiceDay(trouble = "credit")), now).fix is Fix.Web)
        // Quiet for hours: what it last said no longer counts.
        assertEquals("Her phone has gone quiet", verdict(all, now + 4 * 3_600_000).words)
    }

    @Test
    fun anOlderSuperTwilaIsNotAskedForWhatItDoesntKnow() {
        val old = fine.copy(settings = null, needs = null, voice = null)
        assertEquals("All set", verdict(old, now).words)
        assertEquals(Fix.Look("Open it on her phone", null), verdict(old.copy(calls = "contacts"), now).fix)
        assertEquals("An update is waiting", verdict(old.copy(newer = "9.9.9", background = "optimized"), now).words)
    }

    @Test
    fun onlySeriousTroubleRingsOut() {
        assertNull(alarm(fine, now, now))
        assertNull(alarm(fine.copy(needs = "sms", settings = "voice", link = "off"), now, now))
        assertEquals("key", alarm(fine.copy(voice = VoiceDay(trouble = "key")), now, now)?.key)
        // A refusal it is still retrying says nothing yet.
        assertNull(alarm(fine.copy(keep = "refused"), now, now))
        assertEquals("hearing", alarm(fine.copy(keep = "refused"), now, now + 11 * 60_000)?.key)
        assertEquals("quiet", alarm(null, now, now + 25 * 3_600_000)?.key)
        // Never heard from: nothing to miss.
        assertNull(alarm(null, 0, now))
    }

    @Test
    fun readsHerDayFromTheReport() {
        val r = MomReport.read("""{"kind":"status","t":5,"link":"off","linkedAt":3,"bluetooth":false,"voice":{"woke":9,"silent":2,"answered":6,"failed":1,"seconds":5,"trouble":"busy","troubleAt":4},"wake":"Hey SuperTwyla","settings":"","needs":"mic"}""")!!
        assertEquals(VoiceDay(9, 2, 6, 1, 5, "busy", 4), r.voice)
        val rows = rows(r, 5)
        assertEquals("Bluetooth is off on her phone. Last connected just now.", rows.single { it.name == "Glasses" }.note)
        assertEquals("6 of 7 answered", rows.single { it.name == "Questions in the last day" }.value)
        assertTrue(rows.single { it.name == "Allowed on her phone" }.note.contains("Microphone"))
        assertTrue(rows.none { it.name == "Settings" })
    }
}
