package com.hectrvictorious.rehearse.glasses

import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.LayoutStyle

// Words Claude puts on the Display for Josh to read: a spelling, a translation, an address, a recipe. A few words are
// large; more are smaller, a page at a time, the next page a swipe away.

/** What Claude puts on the Display, words or pictures, in a window of its own. */
interface ClaudeScreen {
    /** Puts [text] on the Display, [title] small above it; how many pages it took. Throws with the reason when it can't. */
    suspend fun words(title: String, text: String): Int

    /** Puts the first of [found] that loads on the Display, the rest a swipe away; gives those it shows. Throws when none loads. */
    suspend fun pictures(found: List<Picture>): List<Picture>

    suspend fun close()
}

/** One page: its lines as written, and whether they're large. */
data class TextPage(val title: String, val lines: List<String>, val large: Boolean, val number: Int, val of: Int)

object TextWindow {
    /** The most Claude may show at once, in characters. */
    const val MOST = 6_000

    /** [text] cut into pages, in the order he reads them; empty when there's nothing to show. */
    fun pages(title: String, text: String): List<TextPage> {
        val lines = text.take(MOST).lines().map { it.replace(SPACE, " ").trim() }.filter { it.isNotEmpty() }
        if (lines.isEmpty()) return emptyList()
        val name = title.replace(SPACE, " ").trim()
        // Large only when every word fits a line whole.
        if (lines.sumOf { wrap(it, LARGE_CHARS).size } <= LARGE_ROWS && lines.all { l -> l.split(' ').all { it.length <= LARGE_CHARS } }) {
            return listOf(TextPage(name, lines, large = true, 1, 1))
        }
        val pages = mutableListOf<List<String>>()
        var page = mutableListOf<String>()
        var rows = 0
        for (line in lines) {
            var piece = mutableListOf<String>()
            for (row in wrap(line, CHARS)) {
                if (rows == ROWS) {
                    if (piece.isNotEmpty()) page += piece.joinToString(" ")
                    pages += page
                    page = mutableListOf()
                    piece = mutableListOf()
                    rows = 0
                }
                piece += row
                rows++
            }
            page += piece.joinToString(" ")
        }
        pages += page
        return pages.mapIndexed { i, p -> TextPage(name, p, large = false, i + 1, pages.size) }
    }

    fun layout(page: TextPage): Layout = Layout {
        padding = PADDING
        gap = GAP
        if (page.title.isNotEmpty()) text(page.title) { style = LayoutStyle.META; maxLines = 1 }
        for (line in page.lines) text(line) { style = if (page.large) LayoutStyle.HEADING else LayoutStyle.BODY }
        if (page.of > 1) text("${page.number} of ${page.of} · swipe for more") { style = LayoutStyle.META; maxLines = 1 }
    }

    /** About where the Display breaks [line]: rows of at most [chars], a longer word cut. */
    private fun wrap(line: String, chars: Int): List<String> {
        val rows = mutableListOf<String>()
        var row = ""
        for (word in line.split(' ').flatMap { it.chunked(chars) }) {
            if (row.isNotEmpty() && row.length + 1 + word.length > chars) {
                rows += row
                row = word
            } else {
                row = if (row.isEmpty()) word else "$row $word"
            }
        }
        return rows + row
    }

    private val SPACE = Regex("\\s+")

    // 600 pixels, less the padding: 40 px type holds about 22 characters a row, 28 px about 32.
    private const val LARGE_CHARS = 22
    private const val LARGE_ROWS = 6
    private const val CHARS = 32
    private const val ROWS = 9
    private const val PADDING = 28
    private const val GAP = 8
}
