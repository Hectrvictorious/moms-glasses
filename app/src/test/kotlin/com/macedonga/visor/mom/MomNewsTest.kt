package com.macedonga.visor.mom

import com.macedonga.visor.bridge.GlassesNow
import com.macedonga.visor.features.KeepNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MomNewsTest {
    private val well = GlassesNow(GlassesNow.LINKED, worn = true, focus = "on", keep = "on", boost = 0, battery = 80, charging = false)

    private fun news(
        g: GlassesNow, setUp: Boolean = true, allowed: Boolean = true, bluetooth: Boolean = true, patient: Boolean = false, asked: Boolean = false,
    ) = newsOf(g, setUp, allowed, bluetooth, patient, asked)

    private fun off(keep: KeepNote) = well.copy(focus = "off", keep = keep.name.lowercase())

    @Test
    fun allWell() {
        assertEquals(News.GOOD, news(well))
        // Glasses that haven't said whether they are worn are not told to be put on.
        assertEquals(News.GOOD, news(well.copy(worn = null)))
    }

    @Test
    fun connectedButNotOn() = assertEquals(News.PUT_ON, news(well.copy(worn = false, focus = "off", keep = "not_worn")))

    @Test
    fun breaksComeBackByThemselvesAndAskNothingOfHer() {
        for (keep in listOf(KeepNote.AFTER_SOUND, KeepNote.AFTER_VIDEO, KeepNote.AFTER_WARM, KeepNote.AFTER_UNUSED, KeepNote.BOUNCING, KeepNote.RETRYING)) {
            val news = news(off(keep))
            assertEquals("$keep", Tone.WAITING, news.tone)
            assertEquals("$keep", null, news.fix)
        }
    }

    @Test
    fun hearingHelpThatStaysOffHasAButton() {
        for (keep in listOf(KeepNote.HELD_OFF, KeepNote.SWITCHED_OFF, KeepNote.REFUSED, KeepNote.GAVE_UP)) {
            assertEquals("$keep", Fix.HEARING_ON, news(off(keep)).fix)
            assertEquals("$keep", News.STARTING, news(off(keep), asked = true))
        }
    }

    @Test
    fun awayInTheOrderSheCanFixIt() {
        val away = well.copy(link = "off", worn = null, focus = null, keep = "no_link")
        assertEquals(News.NOT_SET_UP, news(away, setUp = false, allowed = false, bluetooth = false))
        assertEquals(News.NOT_ALLOWED, news(away, allowed = false, bluetooth = false))
        assertEquals(News.BLUETOOTH_OFF, news(away, bluetooth = false, patient = true))
        assertEquals(News.LOOKING, news(away, patient = true))
        assertEquals(News.AWAY, news(away))
        assertEquals(News.AWAY, news(away.copy(link = "connecting")))
    }

    @Test
    fun lowBatteryUnlessCharging() {
        assertTrue(batteryLow(well.copy(battery = 12)))
        assertFalse(batteryLow(well.copy(battery = 12, charging = true)))
        assertFalse(batteryLow(well))
        assertFalse(batteryLow(well.copy(battery = null)))
    }
}
