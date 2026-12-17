package com.hectrvictorious.rehearse.mom

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Vectors made by Super Twila's own Seal.kt and BridgeCode.kt. */
class SealingTest {
    private val code = "ST1:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4v"

    @Test
    fun sealedAsHerPhoneSealsIt() {
        val key = ByteArray(32) { (it * 3).toByte() }
        val nonce = ByteArray(12) { (it + 1).toByte() }
        val sealed = "AQECAwQFBgcICQoLDF3nq0ezh9KlVH73UY6Z_xvvshKuAgBrqGJ1lLoSjxG9sQ"
        assertEquals(sealed, Sealing.seal(key, Sealing.UP, """{"kind":"status"}""", nonce))
        assertEquals("""{"kind":"status"}""", Sealing.open(key, Sealing.UP, sealed))
        // An ask can't be played back as a report, nor opened with another key.
        assertNull(Sealing.open(key, Sealing.DOWN, sealed))
        assertNull(Sealing.open(ByteArray(32), Sealing.UP, sealed))
    }

    @Test
    fun herCodeNamesTheTopics() {
        val c = MomCode.parse(code)!!
        assertEquals("st000102030405060708090a0b0c0d0e0fu", c.up)
        assertEquals("st000102030405060708090a0b0c0d0e0fd", c.down)
        assertArrayEquals(ByteArray(32) { (it + 16).toByte() }, c.key)
        assertEquals(code, c.text)
        // Pasted with words around it, as a message might bring it.
        assertEquals(code, MomCode.parse("Her code: $code.\n")?.text)
        assertNull(MomCode.parse("ST1:AAEC"))
        assertNull(MomCode.parse(code + "A"))
        assertNull(MomCode.parse(null))
    }

    @Test
    fun aPictureOpensIntoItsNoteAndJpeg() {
        val key = ByteArray(32) { 7 }
        val note = FrameNote("look-1", 3, 40, 1_700_000_000_000, 320, 640, "com.android.settings")
        val jpeg = byteArrayOf(-1, -40, -1, -32, 1, 2, 3)
        val sealed = Sealing.sealBytes(key, Sealing.FRAME, Picture.plain(note, jpeg))
        val p = Picture.split(Sealing.openBytes(key, Sealing.FRAME, sealed))!!
        assertEquals(note, p.note)
        assertArrayEquals(jpeg, p.jpeg)
        // Sealed as a report, it isn't a picture.
        assertNull(Sealing.openBytes(key, Sealing.UP, sealed))
        assertNull(Picture.split(byteArrayOf(0, 0, 0, 99, 1)))
    }
}
