package com.hectrvictorious.rehearse.follow

/** One line of the sermon on the Display: words [firstWord] up to, not including, [endWord], as written. */
data class PrompterLine(val firstWord: Int, val endWord: Int, val text: String, val paragraphStart: Boolean)

/**
 * A manuscript cut into short lines for the Display, which shows a few at a time and moves a line at a time. A line
 * ends before it grows past [maxChars], or after a comma or a full stop once it is long enough to be a phrase, so
 * a line reads as one breath. Every paragraph starts a line. A number spoken as several words stays whole.
 */
class PrompterLines private constructor(val lines: List<PrompterLine>, private val words: Int) {
    val size: Int get() = lines.size

    operator fun get(index: Int): PrompterLine = lines[index]

    /** The line holding word [word]; the last line once every word is said. */
    fun lineOf(word: Int): Int {
        if (lines.isEmpty()) return 0
        if (word >= words) return lines.size - 1
        var low = 0
        var high = lines.size - 1
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (lines[mid].firstWord <= word) low = mid else high = mid - 1
        }
        return low
    }

    companion object {
        const val MAX_CHARS = 30

        /** Past this many characters a comma or a full stop ends the line. */
        private const val PHRASE_CHARS = 16
        private val PAUSE = Regex("[,.;:!?\u2014\u2013]")
        private val SPACE = Regex("\\s+")

        fun of(manuscript: Manuscript, maxChars: Int = MAX_CHARS): PrompterLines {
            val text = manuscript.text
            val words = manuscript.words
            val lines = mutableListOf<PrompterLine>()
            for (paragraph in manuscript.paragraphs) {
                // Tokens: runs of words that share a place in the text ("23" is "twenty three").
                val tokens = mutableListOf<IntRange>()
                var i = paragraph.firstWord
                while (i < paragraph.endWord) {
                    var j = i + 1
                    while (j < paragraph.endWord && words[j].start == words[i].start) j++
                    tokens += i until j
                    i = j
                }
                var first = 0
                while (first < tokens.size) {
                    val startChar = words[tokens[first].first].start
                    var last = first
                    while (last + 1 < tokens.size) {
                        val next = tokens[last + 1]
                        if (words[next.first].end - startChar > maxChars) break
                        val length = words[tokens[last].first].end - startChar
                        val between = text.substring(words[tokens[last].first].end, words[next.first].start)
                        if (length >= PHRASE_CHARS && PAUSE.containsMatchIn(between)) break
                        last++
                    }
                    val endChar = if (last + 1 < tokens.size) words[tokens[last + 1].first].start else paragraph.end
                    val shown = text.substring(startChar, endChar).replace(SPACE, " ").trim()
                    lines += PrompterLine(tokens[first].first, tokens[last].last + 1, shown, paragraphStart = first == 0)
                    first = last + 1
                }
            }
            return PrompterLines(lines, words.size)
        }
    }
}
