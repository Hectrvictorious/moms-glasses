package com.macedonga.visor.notify

import com.macedonga.visor.core.settings.GlassesContact
import com.macedonga.visor.core.settings.encodeContact
import com.macedonga.visor.core.settings.shapeOf
import com.macedonga.visor.core.settings.shareUnit
import com.macedonga.visor.core.settings.sharedAtOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactShareTimesTest {
    private val sarah = GlassesContact("42", "Sarah", listOf(GlassesContact.Number(2, "1", "mobile", "+12075550123")))

    @Test
    fun aShareTimeReadsBackAsWritten() {
        assertEquals(1_766_340_000_000L, sharedAtOf(encodeContact(sarah.copy(sharedAt = 1_766_340_000_000L))))
        assertEquals(1_766_340_000L, sharedAtOf(encodeContact(sarah.copy(sharedAt = 1_766_340_000L))))
        assertEquals(0L, sharedAtOf(encodeContact(sarah)))
    }

    @Test
    fun theUnitFollowsTheMetaAppsOwnTimes() {
        assertEquals(1000L, shareUnit(listOf(0, 1_600_000_000L, 1_700_000_000L)))
        assertEquals(1L, shareUnit(listOf(1_600_000_000_000L)))
        assertEquals(1L, shareUnit(listOf(0, 0)))
        assertEquals(1L, shareUnit(emptyList()))
    }

    @Test
    fun aLayoutNamesFieldsButNoValues() {
        val shape = shapeOf(encodeContact(sarah.copy(sharedAt = 1_766_340_000_000L)))
        assertTrue(shape, "name: text" in shape)
        assertTrue(shape, "scoreSharedAt: int of 13 digits" in shape)
        assertTrue(shape, "isFavorite: bool" in shape)
        assertFalse(shape, "Sarah" in shape)
        assertFalse(shape, "555" in shape)
    }

    @Test
    fun somethingElseIsUnreadableNotAnError() {
        assertEquals(null, sharedAtOf(ByteArray(0)))
        assertTrue(shapeOf(byteArrayOf(1, 2, 3)).isNotEmpty())
    }
}
