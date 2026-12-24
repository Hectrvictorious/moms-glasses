package com.macedonga.visor.josh

import org.junit.Assert.assertEquals
import org.junit.Test

class SendLogTest {
    @Test
    fun `a short log goes whole`() = assertEquals("one\ntwo", SendLog.end("one\ntwo", 10))

    @Test
    fun `a long log keeps its end, from the start of a line`() =
        assertEquals("(earlier lines left out)\nthree\nfour", SendLog.end("one\ntwo\nthree\nfour", 12))
}
