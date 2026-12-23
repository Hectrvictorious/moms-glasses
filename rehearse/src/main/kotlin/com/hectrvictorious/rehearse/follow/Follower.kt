package com.hectrvictorious.rehearse.follow

/**
 * Keeps the place in a [Manuscript] as Josh reads it aloud. It is fed what the speech recognizer hears, a growing guess
 * for the sentence under way ([hear] with final false) and then its last word on it (final true), and it lines the last
 * words heard up against the manuscript near the place. Misheard, dropped or added words don't lose it; a word or two
 * said off the page doesn't move it; reading a sentence again moves it back; skipping ahead moves it once enough words
 * agree. Words that already moved the place count for nothing after: said again further on (a refrain, a line quoted
 * twice), they would pull the place there. [position] is the first word not yet said.
 */
class Follower(val manuscript: Manuscript) {
    private val words = manuscript.words

    var position: Int = 0
        private set

    /** Whether the last few things heard matched nothing near the place: words off the page. */
    var lost: Boolean = false
        private set

    // Words of the sentences already finished, newest last.
    private val heard = ArrayDeque<String>()

    // The newest guess at the sentence under way, to tell a revised guess from a new sentence.
    private var guess: List<String> = emptyList()

    // Every word heard has a number, counted from the first: the finished sentences' words, then the one under way's.
    private var finished = 0
    private var underWay = 0

    // Words numbered below this are spent: they moved the place to where it is, or were said before a jump.
    private var spent = 0
    private var misses = 0

    // A place far off that the words heard matched once: the place goes there when the next words read on from it.
    private var far: Int? = null

    /** Josh tapped a place: reading goes on from [word]. */
    fun jumpTo(word: Int) {
        position = word.coerceIn(0, words.size)
        heard.clear()
        spent = finished + underWay
        misses = 0
        lost = false
        far = null
    }

    /** What the recognizer heard so far of the sentence under way, or all of it when [final]. The new place. */
    fun hear(text: String, final: Boolean): Int {
        val now = Words.normalAll(text)
        // The recognizer started over without its last word on the sentence before: that guess has to do for it, or
        // the new sentence's words would count as words already heard.
        if (startsOver(now)) finish(guess)
        val recent = (heard + now).takeLast(SPOKEN)
        val place = follow(now, recent, finished + now.size - recent.size)
        if (place < position) {
            // Back to read something again: what was heard before was said further on, and would pull him there.
            heard.clear()
        }
        position = place
        if (final) {
            finish(now)
        } else {
            underWay = now.size
            guess = now
        }
        return position
    }

    private fun finish(sentence: List<String>) {
        heard.addAll(sentence)
        while (heard.size > SPOKEN) heard.removeFirst()
        finished += sentence.size
        underWay = 0
        guess = emptyList()
        // The last guess may have held more words than the sentence did: the next sentence's are all new.
        spent = spent.coerceAtMost(finished)
    }

    /** Whether [now] is a new sentence rather than [guess] revised: much shorter, and with other words at its start. */
    private fun startsOver(now: List<String>): Boolean {
        if (now.isEmpty() || now.size > guess.size - RESTART_WORDS) return false
        val same = now.indices.count { Words.match(now[it], guess[it]) != Words.NONE }
        return same * 2 < now.size
    }

    /** The place after [now], the sentence under way, with [recent] the newest words heard, numbered from [first]. */
    private fun follow(now: List<String>, recent: List<String>, first: Int): Int {
        if (now.isEmpty() || words.isEmpty()) return position
        // The same words again, or fewer: nothing new to go on.
        if (first + recent.size <= spent) return position

        val near = places(recent, first, position - BEHIND, position + AHEAD, near = true)
        var to: Place? = null
        var stay = false
        when {
            // Reading on: the newest words match past the place.
            near.ahead != null && near.ahead.fresh >= NEAR_ENOUGH -> to = near.ahead
            // Reading a sentence again: new words match a little way back, clearly.
            near.behind != null && near.behind.fresh >= BACK_ENOUGH && position - (near.behind.end + 1) > WOBBLE -> to = near.behind
            // Still on the words just said, or too little to go on.
            near.behind != null && near.behind.evidence >= NEAR_ENOUGH -> stay = true
        }
        if (to == null && !stay && misses >= 1 && recent.size >= FAR_WORDS) {
            // Off the page for a while, or far from it: the whole manuscript, for a long clear match only, and only
            // once the words after it read on from there too. A line quoted from elsewhere moves nothing.
            val found = places(recent, first, 0, words.size, near = false)
            val best = listOfNotNull(found.ahead, found.behind).filter { it.fresh >= FAR_ENOUGH }.maxByOrNull { it.fresh }
            if (best != null) {
                val there = best.end + 1
                val waiting = far
                when {
                    waiting != null && there - waiting in CONFIRM_WORDS..CONFIRM_SPAN -> to = best
                    waiting != null && there - waiting in 0 until CONFIRM_WORDS -> Unit
                    else -> far = there
                }
            }
        }
        if (to == null) {
            if (stay) return position
            misses++
            lost = misses >= LOST_AFTER
            return position
        }
        misses = 0
        lost = false
        far = null
        spent = maxOf(spent, to.lastHeard + 1)
        return to.end + 1
    }

    /**
     * Where the newest words heard end in the manuscript ([end]), how strongly the words around there agree
     * ([evidence]), how much of that the words not yet spent give ([fresh]), and the number of the last word heard
     * that matched there ([lastHeard]).
     */
    private class Place(val end: Int, val evidence: Double, val fresh: Double, val lastHeard: Int)

    /** The likeliest place past the current one, and the likeliest one before it. */
    private class Places(val ahead: Place?, val behind: Place?)

    /**
     * The best places for the end of [spoken] among the manuscript's words [from] to [to]: a local alignment of the
     * words heard against the manuscript, which must end on a match, with up to two of the newest words left over
     * (misheard, or said past the match). Evidence for a place ahead counts only the matches past the current place
     * of words not yet spent, and a little for reading straight on from it: words said earlier, matched where they
     * were said, say nothing about where he is now. Evidence for a place behind counts the newest words' matches just
     * before it. [first] is the number of the first word of [spoken].
     */
    private fun places(spoken: List<String>, first: Int, from: Int, to: Int, near: Boolean): Places {
        val a = from.coerceAtLeast(0)
        val b = to.coerceAtMost(words.size)
        if (a >= b || spoken.isEmpty()) return Places(null, null)
        val n = spoken.size
        val w = b - a
        val score = Array(n + 1) { DoubleArray(w + 1) }
        val gain = Array(n + 1) { DoubleArray(w + 1) }
        val step = Array(n + 1) { ByteArray(w + 1) }
        for (i in 1..n) {
            for (j in 1..w) {
                val word = words[a + j - 1]
                val g = when (Words.match(spoken[i - 1], word.norm)) {
                    Words.EXACT -> if (word.small) SMALL_MATCH else MATCH
                    Words.CLOSE -> if (word.small) SMALL_MATCH else CLOSE_MATCH
                    else -> -MISMATCH
                }
                gain[i][j] = g
                val diagonal = score[i - 1][j - 1] + g
                val extra = score[i - 1][j] - GAP
                val skipped = score[i][j - 1] - GAP
                val top = maxOf(0.0, diagonal, extra, skipped)
                score[i][j] = top
                step[i][j] = when (top) {
                    0.0 -> STOP
                    diagonal -> DIAGONAL
                    extra -> EXTRA
                    else -> SKIPPED
                }
            }
        }
        // Spoken word i (from 1) is new when its number is not below [spent].
        val newFrom = spent - first + 1
        var ahead: Place? = null
        var behind: Place? = null
        var aheadRank = Double.NEGATIVE_INFINITY
        var behindRank = Double.NEGATIVE_INFINITY
        for (left in 0..2) {
            val last = n - left
            if (last < 1) break
            for (j in 1..w) {
                if (gain[last][j] <= 0 || step[last][j] != DIAGONAL) continue
                val end = a + j - 1
                val isAhead = end >= position
                val floor = if (isAhead) position else end - TAIL
                var evidence = 0.0
                var fresh = 0.0
                var lowest = Int.MAX_VALUE
                // The words heard and the manuscript's part ways where he skips; what is matched past a skip must
                // carry it alone, and more so the longer it is: two stray words never move the page.
                var lowestHeard = 0
                var carried = true
                var i = last
                var k = j
                while (i > 0 && k > 0 && step[i][k] != STOP) {
                    when (step[i][k]) {
                        DIAGONAL -> {
                            val at = a + k - 1
                            if (gain[i][k] > 0) {
                                if (isAhead && at < position) {
                                    // The match just before the new words: reading straight on from the place.
                                    if (lowest - at <= 3 && at >= position - 3) {
                                        evidence += STRAIGHT_ON
                                        fresh += STRAIGHT_ON
                                    }
                                    break
                                }
                                if (at >= floor && (isAhead || i > n - TAIL)) {
                                    if (isAhead && lowest != Int.MAX_VALUE) {
                                        val skipped = (lowest - at) - (lowestHeard - i)
                                        if (evidence < enough(skipped)) carried = false
                                    }
                                    lowestHeard = i
                                    if (i >= newFrom) fresh += gain[i][k]
                                    if (!isAhead || i >= newFrom) evidence += gain[i][k]
                                    lowest = at
                                }
                            }
                            i--
                            k--
                        }
                        EXTRA -> i--
                        else -> k--
                    }
                }
                if (isAhead && lowest != Int.MAX_VALUE) {
                    val skipped = (lowest - position) - (lowestHeard - newFrom).coerceAtLeast(0)
                    if (evidence < enough(skipped)) carried = false
                }
                if (!carried) continue
                evidence -= left * GAP
                fresh -= left * GAP
                // Nearer the place is likelier: ahead costs a little, behind a little more.
                val away = end + 1 - position
                val cost = when {
                    !near -> FAR_COST * kotlin.math.abs(away)
                    away >= 0 -> AHEAD_COST * away
                    else -> BEHIND_COST * -away
                }
                val rank = evidence - cost
                val place = Place(end, evidence, fresh, first + last - 1)
                if (isAhead && rank > aheadRank) {
                    aheadRank = rank
                    ahead = place
                } else if (!isAhead && rank > behindRank) {
                    behindRank = rank
                    behind = place
                }
            }
        }
        return Places(ahead, behind)
    }

    /** The evidence that moves the place past [skipped] words he didn't say. */
    private fun enough(skipped: Int): Double =
        if (skipped <= SLIP) 0.0 else (NEAR_ENOUGH + SKIP_COST * (skipped - SLIP)).coerceAtMost(SKIP_ENOUGH)

    companion object {
        /** How many of the newest words heard are lined up. */
        const val SPOKEN = 14
        const val BEHIND = 40
        const val AHEAD = 90
        const val FAR_WORDS = 7

        private const val MATCH = 3.0
        private const val CLOSE_MATCH = 2.0
        private const val SMALL_MATCH = 1.0
        private const val MISMATCH = 2.0
        private const val GAP = 1.0
        private const val AHEAD_COST = 0.03
        private const val BEHIND_COST = 0.06
        private const val FAR_COST = 0.0005
        private const val STRAIGHT_ON = 2.0

        // For a place behind: how far before it a match, and how far back among the words heard, still counts.
        private const val TAIL = 10

        // A word that says something and a small one, or two close ones.
        private const val NEAR_ENOUGH = 4.0
        private const val FAR_ENOUGH = 13.0
        private const val BACK_ENOUGH = 9.0
        private const val WOBBLE = 3

        // Skipping: a word or two unheard costs nothing, each one more asks for more evidence, up to a clear phrase.
        private const val SLIP = 2
        private const val SKIP_COST = 0.6
        private const val SKIP_ENOUGH = 11.0

        // A guess this much shorter than the one before may be a new sentence.
        private const val RESTART_WORDS = 3
        private const val LOST_AFTER = 3

        // A place far off is taken once the words after it go this many words on from it, and no further.
        private const val CONFIRM_WORDS = 3
        private const val CONFIRM_SPAN = 25

        private const val STOP: Byte = 0
        private const val DIAGONAL: Byte = 1
        private const val EXTRA: Byte = 2
        private const val SKIPPED: Byte = 3
    }
}

/** How fast he is reading, and how long the rest will take at that pace. */
class Pace {
    private val marks = ArrayDeque<Pair<Long, Int>>()

    /** The place [position] at time [now] (ms). */
    fun mark(now: Long, position: Int) {
        if (marks.isNotEmpty() && marks.last().second == position) return
        marks.addLast(now to position)
        while (marks.size > 2 && now - marks.first().first > WINDOW_MS) marks.removeFirst()
    }

    /** Words a minute over the last minute or so, or null until there is enough to say. */
    fun wordsPerMinute(now: Long): Int? {
        if (marks.size < 2) return null
        val (t0, p0) = marks.first()
        val (t1, p1) = marks.last()
        if (now - t1 > STALE_MS || t1 - t0 < MIN_SPAN_MS || p1 <= p0) return null
        return ((p1 - p0) * 60_000.0 / (t1 - t0)).toInt()
    }

    /** Minutes the words left take at [wpm]. */
    fun minutesLeft(wordsLeft: Int, wpm: Int): Double = if (wpm <= 0) 0.0 else wordsLeft.toDouble() / wpm

    fun clear() = marks.clear()

    private companion object {
        const val WINDOW_MS = 75_000L
        const val MIN_SPAN_MS = 10_000L
        const val STALE_MS = 30_000L
    }
}
