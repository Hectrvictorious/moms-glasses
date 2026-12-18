package com.hectrvictorious.rehearse.follow

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The sermon cut into the Display's short lines. */
class PrompterLinesTest {
    private val sermon = Manuscript.parse(SERMON)
    private val lines = PrompterLines.of(sermon)

    @Test
    fun everyWordOnceInOrder() {
        assertEquals(0, lines[0].firstWord)
        for (k in 1 until lines.size) assertEquals("line $k starts where line ${k - 1} ends", lines[k - 1].endWord, lines[k].firstWord)
        assertEquals(sermon.words.size, lines[lines.size - 1].endWord)
        for (l in lines.lines) assertTrue("no empty line", l.endWord > l.firstWord)
    }

    @Test
    fun theTextAsWrittenShortLines() {
        for (l in lines.lines) assertTrue("\"${l.text}\" is ${l.text.length} long", l.text.length <= PrompterLines.MAX_CHARS)
        // Put back together, each paragraph is its text as written.
        for ((p, paragraph) in sermon.paragraphs.withIndex()) {
            val written = sermon.text.substring(paragraph.start, paragraph.end).replace(Regex("\\s+"), " ").trim()
            val shown = lines.lines.filter { sermon.words[it.firstWord].paragraph == p }.joinToString(" ") { it.text }
            assertEquals(written, shown)
        }
    }

    @Test
    fun eachParagraphStartsALine() {
        val starts = lines.lines.filter { it.paragraphStart }.map { it.firstWord }
        assertEquals(sermon.paragraphs.map { it.firstWord }, starts)
    }

    @Test
    fun aPauseEndsALongEnoughLine() {
        // "Good morning," is too short to stand alone; "Good morning, church." isn't, and the comma after "Psalm 23"
        // ends the next line.
        assertEquals("Good morning, church.", lines[0].text)
        assertEquals("Turn with me to Psalm 23,", lines[1].text)
    }

    @Test
    fun aNumberSpokenAsWordsStaysWhole() {
        val psalm = sermon.words.indexOfFirst { it.norm == "psalm" }
        // "23" is two words, "twenty three", on one line.
        assertEquals(lines.lineOf(psalm + 1), lines.lineOf(psalm + 2))
    }

    @Test
    fun theLineOfAWord() {
        for ((k, l) in lines.lines.withIndex()) {
            assertEquals(k, lines.lineOf(l.firstWord))
            assertEquals(k, lines.lineOf(l.endWord - 1))
        }
        assertEquals(lines.size - 1, lines.lineOf(sermon.words.size))
    }

    @Test
    fun aWordLongerThanALine() {
        val long = Manuscript.parse("Supercalifragilisticexpialidociously antidisestablishmentarianism words")
        val cut = PrompterLines.of(long, maxChars = 12)
        assertEquals(listOf("Supercalifragilisticexpialidociously", "antidisestablishmentarianism", "words"), cut.lines.map { it.text })
    }

    private companion object {
        const val SERMON = """Good morning, church. Turn with me to Psalm 23, a song many of us learned as children and still say at the bedside of people we love.

The Lord is my shepherd; I shall not want. He makes me lie down in green pastures. He leads me beside still waters. He restores my soul.

So this week, when the worry comes back, say it again with me: The Lord is my shepherd. I shall not want. Amen."""
    }
}
