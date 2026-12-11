package com.hectrvictorious.rehearse

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportTest {

    private fun text(r: Import.Result) = (r as? Import.Result.Text)?.text ?: error("refused: $r")

    private fun refused(r: Import.Result) = (r as? Import.Result.Refused)?.why ?: error("taken: $r")

    /** A Word file as Word writes one, cut down to the parts that matter here. */
    private fun docx(body: String): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write("<Types/>".toByteArray())
            zip.putNextEntry(ZipEntry("word/document.xml"))
            zip.write(
                ("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""" +
                    """<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body</w:body></w:document>""")
                    .toByteArray(),
            )
        }
        return out.toByteArray()
    }

    @Test
    fun readsAWordFile() {
        val file = docx(
            "<w:p><w:r><w:t>Good morning, </w:t></w:r><w:r><w:rPr><w:b/></w:rPr><w:t>church.</w:t></w:r></w:p>" +
                "<w:p/>" +
                "<w:p><w:r><w:t>The Lord is my shepherd;</w:t><w:br/><w:t xml:space=\"preserve\">I shall not want.</w:t></w:r></w:p>" +
                "<w:p><w:del><w:r><w:delText>Cut this.</w:delText></w:r></w:del><w:r><w:t>Amen.</w:t></w:r></w:p>",
        )
        assertEquals(
            "Good morning, church.\n\nThe Lord is my shepherd;\nI shall not want.\n\nAmen.",
            text(Import.file(file, "Sermon.docx", "")),
        )
    }

    @Test
    fun aBrokenWordFileIsRefused() {
        assertTrue(refused(Import.file("not a zip".toByteArray(), "x.docx", Import.DOCX)).contains("couldn't be read"))
    }

    @Test
    fun takesTheMarksOffMarkdown() {
        val md = """
            # Psalm 23

            **The Lord** is my *shepherd*; I shall not [want](https://example.com).
            > He restores my soul.
            - He leads me
            ![a picture](pic.png)
            ---
            <!-- a note to self -->
            Amen.
        """.trimIndent()
        assertEquals(
            "Psalm 23\n\nThe Lord is my shepherd; I shall not want.\nHe restores my soul.\nHe leads me\n\n\n\nAmen.",
            text(Import.file(md.toByteArray(), "notes.md", "")),
        )
    }

    @Test
    fun plainTextAndOthers() {
        assertEquals("Grace and peace.", text(Import.file("﻿Grace and peace.\r\n".toByteArray(), "a.txt", "text/plain")))
        val utf16 = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "Hi there".toByteArray(Charsets.UTF_16LE)
        assertEquals("Hi there", text(Import.file(utf16, "a.txt", "")))
        assertTrue(refused(Import.file(byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8), "a.bin", "")).contains("isn't text"))
        assertTrue(refused(Import.file("%PDF-1.7".toByteArray(), "a.pdf", "")).contains("PDF"))
    }

    @Test
    fun aSharedLinkIsNotAManuscript() {
        assertTrue(refused(Import.shared("https://docs.google.com/document/d/abc/edit?usp=sharing")).contains("link"))
        assertEquals("See https://example.com today.", text(Import.shared("See https://example.com today.")))
    }
}
