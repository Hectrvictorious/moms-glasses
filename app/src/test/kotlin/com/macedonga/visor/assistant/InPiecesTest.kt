package com.macedonga.visor.assistant

import com.macedonga.visor.core.assistant.InPieces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InPiecesTest {
    private var now = 100_000L
    private val said = InPieces { now }

    @Test fun `a sentence with an uh in it is one question`() {
        // Josh's log of Dec 31 2026: the pieces came 1524 ms apart, and each was answered on its own.
        val first = said.add("but I have saved all my")
        now += 1_524
        assertTrue(said.waitMs(first)!! > 0)
        val second = said.add("Uh stuff")
        assertNull(said.waitMs(first))
        assertNull(said.take(first))
        now += InPieces.PAUSE_MS
        assertEquals(0L, said.waitMs(second))
        assertEquals("but I have saved all my Uh stuff", said.take(second))
    }

    @Test fun `words still being spoken hold the question`() {
        val first = said.add("one")
        now += 1_900
        said.speaking()
        now += 1_000
        assertTrue(said.waitMs(first)!! > 0)
        val second = said.add("two")
        now += InPieces.PAUSE_MS
        assertEquals("one two", said.take(second))
    }

    @Test fun `a noise that never becomes words does not hold it for good`() {
        val only = said.add("one")
        said.speaking()
        now += InPieces.LOST_MS
        assertEquals(0L, said.waitMs(only))
        assertEquals("one", said.take(only))
    }

    @Test fun `the next question starts afresh`() {
        said.take(said.add("one"))
        assertEquals("two", said.take(said.add("two")))
    }

    @Test fun `the session stays while a question is gathered`() {
        assertFalse(said.waiting)
        said.speaking()
        assertTrue(said.waiting)
        said.take(said.add("one"))
        assertFalse(said.waiting)
    }
}
