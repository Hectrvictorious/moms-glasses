package com.macedonga.visor.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MessageLinesTest {
    @Test fun `a stream gets one line a second`() {
        var now = 0L
        val lines = MessageLines { now }
        assertEquals("Message from service 4, type 1, 20 bytes", lines.line(4, 1, 20))
        now = 500
        assertNull(lines.line(4, 1, 20))
        assertEquals("Message from service 4, type 2, 9 bytes", lines.line(4, 2, 9))
        now = 1_000
        assertEquals("Message from service 4, type 1, 30 bytes (1 more since)", lines.line(4, 1, 30))
    }
}
