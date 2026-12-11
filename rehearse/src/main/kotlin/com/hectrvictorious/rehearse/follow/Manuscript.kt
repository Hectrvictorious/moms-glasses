package com.hectrvictorious.rehearse.follow

/**
 * One word of the manuscript as the follower compares it ([norm]), and where it sits in the text ([start] to [end]),
 * for showing. A number written in figures becomes several words that share its place: "23" is "twenty three".
 */
data class Word(val norm: String, val start: Int, val end: Int, val paragraph: Int, val small: Boolean)

/** A paragraph's place in the text, and its words: [firstWord] up to, not including, [endWord]. */
data class Paragraph(val start: Int, val end: Int, val firstWord: Int, val endWord: Int)

/** A sermon manuscript, split into paragraphs and into words the follower can match against what it hears. */
class Manuscript private constructor(val text: String, val paragraphs: List<Paragraph>, val words: List<Word>) {

    /** The paragraph holding word [index]; the last one past the end. */
    fun paragraphOf(index: Int): Int {
        if (words.isEmpty()) return 0
        return words[index.coerceIn(0, words.size - 1)].paragraph
    }

    companion object {
        fun parse(raw: String): Manuscript {
            val text = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
            // Blank lines part the paragraphs when there are any; otherwise every line is one.
            val splitter = if (Regex("\n[ \t]*\n").containsMatchIn(text)) Regex("\n[ \t]*\n+") else Regex("\n+")
            val paragraphs = mutableListOf<Paragraph>()
            val words = mutableListOf<Word>()
            var at = 0
            for (match in splitter.findAll(text) + sequenceOf(null)) {
                val end = match?.range?.first ?: text.length
                if (text.substring(at, end).isNotBlank()) {
                    val first = words.size
                    for (token in TOKEN.findAll(text.substring(at, end))) {
                        for (norm in Words.normal(token.value)) {
                            words += Word(norm, at + token.range.first, at + token.range.last + 1, paragraphs.size, norm in Words.SMALL)
                        }
                    }
                    paragraphs += Paragraph(at, end, first, words.size)
                }
                at = match?.range?.last?.plus(1) ?: text.length
            }
            return Manuscript(text, paragraphs, words)
        }

        private val TOKEN = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}]+)*")
    }
}

/** How the follower reads a word, the manuscript's and the recognizer's alike. */
object Words {

    /** [text] as the words the follower compares. */
    fun normalAll(text: String): List<String> = TOKEN.findAll(text).flatMap { normal(it.value) }.toList()

    /** One token as one or more words: lower case, no apostrophes, figures spelled out, sound-alikes made one. */
    fun normal(token: String): List<String> {
        val t = token.lowercase().replace("'", "").replace("’", "")
        if (t.isEmpty()) return emptyList()
        val spelled = if (t.all { it.isDigit() }) spell(t) else listOf(t)
        return spelled.map { SAME[it] ?: it }
    }

    /** How well two normal words match: [EXACT], [CLOSE] (one slip of the recognizer) or [NONE]. */
    fun match(a: String, b: String): Int {
        if (a == b) return EXACT
        val shorter = minOf(a.length, b.length)
        if (shorter < 4) return NONE
        val allowed = if (shorter >= 8) 2 else 1
        return if (distance(a, b, allowed) <= allowed) CLOSE else NONE
    }

    const val EXACT = 2
    const val CLOSE = 1
    const val NONE = 0

    /** Edit distance, given up once past [limit]. */
    private fun distance(a: String, b: String, limit: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > limit) return limit + 1
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            var low = cur[0]
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if (cur[j] < low) low = cur[j]
            }
            if (low > limit) return limit + 1
            val swap = prev
            prev = cur
            cur = swap
        }
        return prev[b.length]
    }

    /** Figures as a speaker says them: 23 is "twenty three", 1990 "one thousand nine hundred ninety". */
    private fun spell(digits: String): List<String> {
        val n = digits.trimStart('0').ifEmpty { "0" }
        if (n.length > 9) return digits.map { ONES[it - '0'] }
        val value = n.toLong()
        if (value == 0L) return listOf("zero")
        val out = mutableListOf<String>()
        fun below1000(v: Int) {
            if (v >= 100) {
                out += ONES[v / 100]
                out += "hundred"
            }
            val r = v % 100
            when {
                r == 0 -> Unit
                r < 20 -> out += ONES[r]
                else -> {
                    out += TENS[r / 10]
                    if (r % 10 != 0) out += ONES[r % 10]
                }
            }
        }
        val millions = (value / 1_000_000).toInt()
        val thousands = ((value / 1_000) % 1_000).toInt()
        val rest = (value % 1_000).toInt()
        if (millions > 0) {
            below1000(millions)
            out += "million"
        }
        if (thousands > 0) {
            below1000(thousands)
            out += "thousand"
        }
        below1000(rest)
        return out
    }

    private val TOKEN = Regex("[\\p{L}\\p{N}]+(?:['’][\\p{L}]+)*")

    private val ONES = listOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten", "eleven", "twelve",
        "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen",
    )
    private val TENS = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")

    // Words a recognizer writes either way; each group is read as its first word.
    private val SAME: Map<String, String> = listOf(
        listOf("there", "their", "theyre"),
        listOf("to", "too", "two"),
        listOf("for", "four", "fore"),
        listOf("your", "youre"),
        listOf("here", "hear"),
        listOf("no", "know"),
        listOf("new", "knew"),
        listOf("right", "write", "rite"),
        listOf("one", "won"),
        listOf("son", "sun"),
        listOf("peace", "piece"),
        listOf("pray", "prey"),
        listOf("whole", "hole"),
        listOf("holy", "wholly"),
        listOf("by", "buy", "bye"),
        listOf("see", "sea"),
        listOf("ok", "okay"),
        listOf("amen", "ahmen"),
    ).flatMap { group -> group.map { it to group.first() } }.toMap()

    /** Words too common to say much about where he is. */
    val SMALL = setOf(
        "a", "an", "the", "and", "or", "but", "of", "to", "in", "on", "at", "for", "with", "is", "it", "that", "this", "as",
        "be", "by", "we", "i", "you", "he", "she", "they", "our", "us", "his", "her", "there", "was", "were", "are", "so",
        "not", "no", "from", "will", "have", "has", "had", "do", "does", "did", "if", "then", "than", "what", "who",
        "which", "all", "my", "me", "your", "its", "him", "them", "into", "up", "out", "about", "just", "can", "am",
        "been", "when", "how", "now", "one",
    )
}
