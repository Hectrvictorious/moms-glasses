package com.macedonga.visor.connection

import com.macedonga.visor.core.settings.ProtoField
import com.macedonga.visor.core.settings.encodeProto
import com.macedonga.visor.core.settings.parseProto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAppEntriesTest {
    private val site = "https://hectrvictorious.github.io/moms-glasses"
    private val icon = "$site/glasses/landing/icon.png"

    // partner_app_settings as the glasses read it: every message field must itself read as that message.
    private val image = mapOf<Int, Any?>(1 to null)
    private val item = mapOf<Int, Any?>(1 to null, 2 to image)
    private val display = mapOf<Int, Any?>(1 to item, 2 to null)
    private val entry = mapOf<Int, Any?>(1 to null, 2 to display)
    private val partnerApps = mapOf<Int, Any?>(3 to entry)

    @Suppress("UNCHECKED_CAST")
    private fun readable(bytes: ByteArray, schema: Map<Int, Any?>): Boolean {
        val fields = parseProto(bytes) ?: return false
        return fields.all { f ->
            val sub = schema[f.number] as Map<Int, Any?>?
            sub == null || (f.wireType == 2 && readable(f.bytes, sub))
        }
    }

    private fun readable(entries: List<ProtoField>) = readable(encodeProto(entries), partnerApps)

    private fun text(n: Int, s: String) = ProtoField(n, 2, bytes = s.encodeToByteArray())
    private fun message(n: Int, fields: List<ProtoField>) = ProtoField(n, 2, bytes = encodeProto(fields))

    /** An entry as Josh's Glasses 0.2.7 wrote it: the icon's address bare in Item field 2. */
    private fun bare(key: String, name: String, url: String, iconUrl: String) =
        message(3, listOf(text(1, key), message(2, listOf(message(1, listOf(text(1, name), text(2, iconUrl))), text(2, url)))))

    @Test
    fun `an entry's icon is an Image message the glasses can read`() {
        val e = WebAppEntries.entry("dev_mode_web_app_0", "Landing", "$site/glasses/landing/", icon)
        assertTrue(readable(listOf(e)))
        val app = WebAppEntries.appOf(e)!!
        assertEquals(WebApp("dev_mode_web_app_0", "Landing", "$site/glasses/landing/", icon), app)
    }

    @Test
    fun `0_2_7's bare icon keeps the glasses from reading the whole list, and mending fixes it`() {
        val other = WebAppEntries.entry("dev_mode_web_app_0", "Chess", "https://chess.example/")
        val old = bare("dev_mode_web_app_1", "Landing", "$site/glasses/landing.html", "https://hectrvictorious.github.io/the-landing/icon-192.png")
        assertFalse(readable(listOf(other, old)))

        val mended = WebAppEntries.mended(old)
        assertNotNull(mended)
        assertTrue(readable(listOf(other, mended!!)))
        assertEquals(
            WebApp("dev_mode_web_app_1", "Landing", "$site/glasses/landing.html", "https://hectrvictorious.github.io/the-landing/icon-192.png"),
            WebAppEntries.appOf(mended),
        )
        // The listing read 0.2.7's form too, so the phone showed what the Display couldn't.
        assertEquals(WebAppEntries.appOf(mended), WebAppEntries.appOf(old))
    }

    @Test
    fun `entries that read already are left as they are`() {
        assertNull(WebAppEntries.mended(WebAppEntries.entry("dev_mode_web_app_0", "Boat", "$site/glasses/boat/", "$site/glasses/boat/icon.png")))
        assertNull(WebAppEntries.mended(WebAppEntries.entry("dev_mode_web_app_1", "Chess", "https://chess.example/")))
        assertNull(WebAppEntries.mended(message(1, listOf(text(1, "some.app")))))
    }

    @Test
    fun `an entry moves to its folder's page under the same key`() {
        val chess = WebAppEntries.entry("dev_mode_web_app_0", "Chess", "https://chess.example/")
        val old = WebAppEntries.mended(bare("dev_mode_web_app_1", "Landing", "$site/glasses/landing.html", "https://hectrvictorious.github.io/the-landing/icon-192.png"))!!
        val settings = message(1, listOf(text(1, "some.app")))
        val moved = WebAppEntries.moved(listOf(settings, chess, old), "$site/glasses/landing.html", "$site/glasses/landing/", "Landing", icon)!!
        assertEquals(3, moved.size)
        assertTrue(readable(moved))
        assertEquals(listOf(WebApp("dev_mode_web_app_0", "Chess", "https://chess.example/", ""), WebApp("dev_mode_web_app_1", "Landing", "$site/glasses/landing/", icon)),
            moved.mapNotNull(WebAppEntries::appOf))
        assertTrue(moved.first() === settings)
    }

    @Test
    fun `a move onto a page that has an entry already drops the old one, and nothing moves without an entry`() {
        val old = WebAppEntries.entry("dev_mode_web_app_0", "Landing", "$site/glasses/landing.html")
        val new = WebAppEntries.entry("dev_mode_web_app_1", "Landing", "$site/glasses/landing/", icon)
        assertEquals(listOf(new), WebAppEntries.moved(listOf(old, new), "$site/glasses/landing.html", "$site/glasses/landing/", "Landing", icon))
        assertNull(WebAppEntries.moved(listOf(new), "$site/glasses/landing.html", "$site/glasses/landing/", "Landing", icon))
    }
}
