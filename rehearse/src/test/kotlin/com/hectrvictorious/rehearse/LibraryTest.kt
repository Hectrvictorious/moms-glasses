package com.hectrvictorious.rehearse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryTest {
    @Test
    fun fileNamesMakeTitles() {
        assertEquals("Christmas Eve", Library.fileTitle("2026-12-24 Christmas Eve.docx"))
        assertEquals("Scripture and Song", Library.fileTitle("2026-12-20 Scripture and Song.docx"))
        assertEquals("Easter Sunrise", Library.fileTitle("Easter Sunrise.md"))
        assertEquals("2026", Library.fileTitle("2026.txt"))
        assertNull(Library.fileTitle("2026-12-24.docx"))
    }
}
