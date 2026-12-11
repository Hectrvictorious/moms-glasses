package com.hectrvictorious.rehearse

import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/** A manuscript's text from what he opens or shares: plain text, Markdown or a Word file. */
object Import {
    const val DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"

    /** Bigger than any sermon; a file past this is something else. */
    const val MAX_BYTES = 8 * 1024 * 1024

    sealed interface Result {
        data class Text(val text: String) : Result
        data class Refused(val why: String) : Result
    }

    /** [bytes] of a file called [name] (may be blank) of type [type] (may be blank). */
    fun file(bytes: ByteArray, name: String, type: String): Result {
        val lower = name.lowercase()
        val text = when {
            lower.endsWith(".docx") || type == DOCX -> docx(bytes)
                ?: return Result.Refused("That Word file couldn't be read. Try saving it again, or paste the text.")
            lower.endsWith(".doc") || type == "application/msword" ->
                return Result.Refused("That is an old Word file (.doc). Save it as .docx, or paste the text.")
            lower.endsWith(".pdf") || type == "application/pdf" ->
                return Result.Refused("PDFs can't be read here. From Word or Google Docs, send a copy as Word (.docx), or paste the text.")
            lower.endsWith(".md") || lower.endsWith(".markdown") || type == "text/markdown" -> markdown(bytes.decodeToString())
            else -> plain(bytes) ?: return Result.Refused("That file isn't text. Open a .txt, .md or Word (.docx) file, or paste the text.")
        }
        return shared(text)
    }

    /** Text shared or pasted as it is. A bare link (Google Docs' Share) is not a manuscript. */
    fun shared(text: String): Result {
        val t = text.replace("\r\n", "\n").trim()
        if (t.isEmpty()) return Result.Refused("There was no text in it.")
        if (LINK.matches(t)) {
            return Result.Refused(
                "That is a link, not the text. In Google Docs, use Share and export, then Send a copy, as Word (.docx); or copy the text and paste it.",
            )
        }
        return Result.Text(t)
    }

    /** Text when it reads as text: UTF-8 (or UTF-16 with its mark) and no control bytes beyond lines and tabs. */
    internal fun plain(bytes: ByteArray): String? {
        val text = when {
            bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            else -> bytes.decodeToString().removePrefix("﻿")
        }
        val odd = text.count { it < ' ' && it != '\n' && it != '\r' && it != '\t' }
        return if (odd > text.length / 100 + 2) null else text
    }

    /** Markdown with its marks taken off, so the reader shows only what he will say. */
    internal fun markdown(text: String): String {
        val out = StringBuilder()
        var fenced = false
        for (raw in text.replace("\r\n", "\n").lines()) {
            if (raw.trimStart().startsWith("```")) {
                fenced = !fenced
                continue
            }
            var line = raw
            if (!fenced) {
                line = line.replace(IMAGE, "")
                    .replace(LINKED, "$1")
                    .replace(HEADING, "")
                    .replace(QUOTE, "")
                    .replace(BULLET, "")
                    .replace("**", "")
                    .replace("__", "")
                    .replace(STARRED, "$1")
                if (RULE.matches(line)) line = ""
            }
            out.append(line).append('\n')
        }
        return out.toString().replace(COMMENT, "").trim()
    }

    /** The paragraphs of a Word file's body, a blank line between them. Null when it isn't one. */
    internal fun docx(bytes: ByteArray): String? = runCatching {
        val xml = ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            generateSequence { zip.nextEntry }.firstOrNull { it.name == "word/document.xml" } ?: return null
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val n = zip.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                // A zip can unpack to far more than it weighs.
                if (out.size() > 4 * MAX_BYTES) return null
            }
            out.toByteArray()
        }
        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        for (feature in NO_OUTSIDE) runCatching { factory.setFeature(feature.key, feature.value) }
        val reader = WordBody()
        factory.newSAXParser().parse(ByteArrayInputStream(xml), reader)
        reader.paragraphs.joinToString("\n\n").trim()
    }.getOrNull()

    /** Word's paragraphs (w:p) and their text runs (w:t), tabs and line breaks; deleted text (w:delText) is left out. */
    private class WordBody : DefaultHandler() {
        val paragraphs = mutableListOf<String>()
        private var paragraph: StringBuilder? = null
        private var inText = false

        override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
            if (uri != W) return
            when (localName) {
                "p" -> {
                    // A paragraph inside another (a text box) is a paragraph of its own.
                    flush()
                    paragraph = StringBuilder()
                }
                "t" -> inText = true
                "tab" -> paragraph?.append(' ')
                "br", "cr" -> paragraph?.append('\n')
            }
        }

        override fun endElement(uri: String, localName: String, qName: String) {
            if (uri != W) return
            when (localName) {
                "t" -> inText = false
                "p" -> flush()
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (inText) paragraph?.appendRange(ch, start, start + length)
        }

        private fun flush() {
            val text = paragraph?.toString()?.trim()
            if (!text.isNullOrEmpty()) paragraphs += text
            paragraph = null
        }
    }

    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

    // No DTDs or outside entities: a file can't make the parser read anything else.
    private val NO_OUTSIDE = mapOf(
        "http://apache.org/xml/features/disallow-doctype-decl" to true,
        "http://xml.org/sax/features/external-general-entities" to false,
        "http://xml.org/sax/features/external-parameter-entities" to false,
        "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
    )

    private val LINK = Regex("(?i)https?://\\S+")
    private val IMAGE = Regex("!\\[[^\\]]*]\\([^)]*\\)")
    private val LINKED = Regex("\\[([^\\]]*)]\\([^)]*\\)")
    private val HEADING = Regex("^\\s{0,3}#{1,6}\\s+")
    private val QUOTE = Regex("^\\s{0,3}>\\s?")
    private val BULLET = Regex("^\\s*(?:[-*+]|\\d+[.)])\\s+")
    private val STARRED = Regex("(?<![\\w*])\\*(?!\\s)([^*\\n]+?)(?<!\\s)\\*(?![\\w*])")
    private val RULE = Regex("^\\s{0,3}(?:[-*_]\\s*){3,}$")
    private val COMMENT = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)
}
