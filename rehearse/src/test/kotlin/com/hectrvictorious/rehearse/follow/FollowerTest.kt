package com.hectrvictorious.rehearse.follow

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The follower read to as a recognizer hears a preacher: a sentence at a time, guesses growing, words misheard. */
class FollowerTest {

    private val sermon = Manuscript.parse(SERMON)

    /** Reads [text] aloud: the recognizer's guesses grow a few words at a time, then the sentence is final. */
    private fun Follower.read(text: String, chunk: Int = 3): Int {
        val said = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        for (sentence in said.chunked(9)) {
            for (k in chunk..sentence.size step chunk) hear(sentence.take(k).joinToString(" "), final = false)
            hear(sentence.joinToString(" "), final = true)
        }
        return position
    }

    private fun paragraph(i: Int) = sermon.text.substring(sermon.paragraphs[i].start, sermon.paragraphs[i].end)

    private fun wordAt(text: String): Int {
        val at = sermon.text.indexOf(text)
        return sermon.words.indexOfFirst { it.start >= at }
    }

    @Test
    fun splitsParagraphsAndSpellsFigures() {
        assertEquals(6, sermon.paragraphs.size)
        val psalm = sermon.words.indexOfFirst { it.norm == "psalm" }
        assertEquals(listOf("psalm", "twenty", "three"), sermon.words.subList(psalm, psalm + 3).map { it.norm })
        // "23" is two words that share its place in the text.
        assertEquals(sermon.words[psalm + 1].start, sermon.words[psalm + 2].start)
        assertEquals(listOf("john", "three", "sixteen"), Words.normalAll("John 3:16"))
        assertEquals(listOf("dont", "there", "to"), Words.normalAll("Don't their too"))
    }

    @Test
    fun followsAPlainReadingToTheEnd() {
        val f = Follower(sermon)
        var last = 0
        for (i in sermon.paragraphs.indices) {
            f.read(paragraph(i))
            assertTrue("never back while reading on", f.position >= last)
            last = f.position
            assertEquals("at the end of paragraph $i", sermon.paragraphs[i].endWord, f.position)
        }
        assertFalse(f.lost)
    }

    @Test
    fun keepsItsPlaceThroughMisheardAndDroppedWords() {
        val random = Random(7)
        val f = Follower(sermon)
        for (i in sermon.paragraphs.indices) {
            val heard = paragraph(i).split(Regex("\\s+")).mapNotNull { w ->
                when (random.nextInt(100)) {
                    in 0..9 -> null // not heard at all
                    in 10..19 -> listOf("uh", "this", "um", "well", "yes", "barn").random(random) // misheard
                    else -> w
                }
            }.joinToString(" ")
            f.read(heard)
            assertTrue("near the end of paragraph $i: ${f.position}", sermon.paragraphs[i].endWord - f.position in 0..4)
        }
    }

    @Test
    fun staysPutWhileHeSaysSomethingElse() {
        val f = Follower(sermon)
        f.read(paragraph(0))
        val there = f.position
        f.read("let me stop here a moment and tell you about my grandmother's kitchen table on a winter morning")
        assertTrue("moved only a little: $there to ${f.position}", f.position - there in 0..2)
        assertTrue(f.lost)
        // Back on the page, it picks up again.
        f.read(paragraph(1))
        assertEquals(sermon.paragraphs[1].endWord, f.position)
        assertFalse(f.lost)
    }

    @Test
    fun followsWhenHeSkipsAhead() {
        val f = Follower(sermon)
        f.read(paragraph(0))
        // Paragraph 1 skipped: the first sentence of paragraph 3 is far beyond the place.
        f.read("Notice that the shepherd does not drive the sheep from behind with a stick")
        val target = wordAt("Notice that the shepherd")
        assertTrue("jumped to paragraph 3: ${f.position}", f.position in target + 10..target + 16)
    }

    @Test
    fun goesBackWhenHeReadsASentenceAgain() {
        val f = Follower(sermon)
        f.read(paragraph(0))
        f.read(paragraph(1))
        val start = wordAt("He makes me lie down")
        f.read("He makes me lie down in green pastures")
        assertTrue("back at the sentence read again: ${f.position}", f.position in start + 6..start + 9)
    }

    @Test
    fun readsOnAfterGoingBack() {
        val f = Follower(sermon)
        f.read(paragraph(0))
        f.read(paragraph(1))
        f.read("He makes me lie down in green pastures")
        f.read("He leads me beside still waters. He restores my soul.")
        assertEquals(sermon.paragraphs[1].endWord, f.position)
        f.read(paragraph(2))
        assertEquals(sermon.paragraphs[2].endWord, f.position)
    }

    @Test
    fun goesBackAParagraph() {
        val f = Follower(sermon)
        for (i in 0..2) f.read(paragraph(i))
        // He starts paragraph 2 over from its first words.
        f.read("When David wrote these words he had spent years in the fields with real sheep")
        assertEquals(wordAt("He knew how easily"), f.position)
    }

    @Test
    fun hearsFiguresAsWords() {
        val f = Follower(sermon)
        f.read("Turn with me to Psalm twenty three")
        assertEquals(wordAt("Psalm 23") + 3, f.position)
    }

    @Test
    fun aRepeatedLineKeepsTheNearerPlace() {
        val f = Follower(sermon)
        f.read(paragraph(0))
        f.read("The Lord is my shepherd")
        // The line opens paragraph 1 and comes back in paragraph 5; the reading is at paragraph 1.
        assertEquals(sermon.paragraphs[1].firstWord + 5, f.position)
    }

    @Test
    fun aRefrainNeverPullsItAhead() {
        // Psalm 136 (KJV): every verse ends on the same words, so the words just said are also said further on.
        val psalm = Manuscript.parse(PSALM)
        val f = Follower(psalm)
        var said = 0
        for (verse in PSALM.split("\n")) {
            val words = verse.split(Regex("\\s+")).filter { it.isNotBlank() }
            for (k in 1..words.size) {
                said += Words.normalAll(words[k - 1]).size
                f.hear(words.take(k).joinToString(" "), final = k == words.size)
                assertTrue("at word $said, never ahead of him: ${f.position}", f.position <= said + 1)
            }
            assertEquals("at the end of the verse", said, f.position)
        }
    }

    @Test
    fun aLineQuotedFromElsewhereMovesNothing() {
        val f = Follower(sermon)
        for (i in 0..3) f.read(paragraph(i))
        val there = f.position
        // Paragraph 1's lines, said again in an aside at the end of paragraph 3, and the aside goes on.
        f.read("as I said before, He leads me beside still waters. He restores my soul. And you know what that means for us today")
        assertTrue("stayed at $there: ${f.position}", f.position - there in 0..2)
        f.read(paragraph(4))
        assertEquals(sermon.paragraphs[4].endWord, f.position)
    }

    @Test
    fun followsALongSkipOnceHeReadsOnThere() {
        val f = Follower(sermon)
        f.read(paragraph(0))
        // Paragraphs 1 to 3 skipped: far past the words it looks through near the place.
        f.read("Some of you are walking through a valley this week. A diagnosis, a loss, a quiet worry that will not leave.")
        assertEquals(wordAt("The psalm does not promise"), f.position)
    }

    @Test
    fun aTapMovesThePlace() {
        val f = Follower(sermon)
        f.jumpTo(sermon.paragraphs[4].firstWord)
        f.read(paragraph(4))
        assertEquals(sermon.paragraphs[4].endWord, f.position)
    }

    @Test
    fun guessesRevisedMidSentenceDontShakeIt() {
        val f = Follower(sermon)
        f.read(paragraph(0))
        f.hear("the lord is mice", final = false)
        f.hear("the lord is my shepherd i shall", final = false)
        f.hear("the lord is my shepherd i shall not want he makes me lie", final = false)
        f.hear("the lord is my shepherd I shall not want he makes me lie down in green pass", final = false)
        f.hear("The Lord is my shepherd. I shall not want. He makes me lie down in green pastures.", final = true)
        assertEquals(wordAt("He leads me"), f.position)
    }

    @Test
    fun aMisheardWordOrTwoNeverThrowsItAhead() {
        // The newest words of a guess are often wrong for a moment, and small words are said everywhere on the page.
        for (wrong in listOf("and they", "the sheep", "it promises", "will not", "and shepherd", "the way", "this week")) {
            val f = Follower(sermon)
            f.read(paragraph(0))
            f.hear("The Lord is my shepherd I shall", final = false)
            val there = f.position
            f.hear("The Lord is my shepherd I shall $wrong", final = false)
            assertTrue("\"$wrong\" moved it from $there to ${f.position}", f.position - there in 0..3)
            f.hear("The Lord is my shepherd I shall not want He makes me lie down", final = true)
            assertEquals(wordAt("in green pastures"), f.position)
        }
    }

    @Test
    fun goesOnWhenTheRecognizerStartsOver() {
        val f = Follower(sermon)
        f.read(paragraph(0))
        // The guess had grown long when the recognizer dropped it, with no last word on it.
        f.hear("The Lord is my shepherd I shall not want He makes me lie down in green pastures", final = false)
        assertEquals(wordAt("He leads me"), f.position)
        f.hear("He leads me beside", final = false)
        assertEquals(wordAt("still waters"), f.position)
    }

    @Test
    fun aLongStoryOffThePageMovesNothing() {
        val f = Follower(sermon)
        f.read(paragraph(0))
        f.read(paragraph(1))
        val there = f.position
        f.read(
            "and you know I was thinking about this on the drive in this morning because my dad used to take us out to " +
                "the farm and we would sit on the fence and watch the animals for hours and he would say to us that " +
                "the ones who wander are not bad they are just hungry and I think he was right about that",
        )
        assertTrue("stayed near ${there}: ${f.position}", f.position - there in 0..3)
    }

    @Test
    fun aSentenceNeverHeardIsStepped() {
        val f = Follower(sermon)
        f.read(paragraph(0))
        // "He leads me beside still waters." went unheard.
        f.read("The Lord is my shepherd I shall not want He makes me lie down in green pastures He restores my soul")
        assertEquals(sermon.paragraphs[1].endWord, f.position)
    }

    @Test
    fun onlyFinishedSentences() {
        val f = Follower(sermon)
        for (i in 0..2) for (sentence in paragraph(i).split(Regex("(?<=[.;:])\\s+"))) f.hear(sentence, final = true)
        assertEquals(sermon.paragraphs[2].endWord, f.position)
    }

    @Test
    fun keepsUpWithALongManuscript() {
        val long = Manuscript.parse((1..40).joinToString("\n\n") { "Part $it. " + SERMON.replace("\n\n", " ") })
        val f = Follower(long)
        val text = long.text.split(Regex("\\s+"))
        val started = System.nanoTime()
        f.read(text.take(4000).joinToString(" "))
        val ms = (System.nanoTime() - started) / 1_000_000
        assertTrue("followed to word ${f.position}", f.position > 3_900)
        assertTrue("took $ms ms", ms < 3_000)
    }

    @Test
    fun paceInWordsAMinute() {
        val pace = Pace()
        pace.mark(0, 0)
        pace.mark(30_000, 70)
        assertEquals(140, pace.wordsPerMinute(30_000))
        assertEquals(10.0, pace.minutesLeft(1_400, 140), 0.001)
        assertEquals(null, pace.wordsPerMinute(90_000))
    }

    private companion object {
        const val PSALM = """O give thanks unto the LORD; for he is good: for his mercy endureth for ever.
O give thanks unto the God of gods: for his mercy endureth for ever.
O give thanks to the Lord of lords: for his mercy endureth for ever.
To him who alone doeth great wonders: for his mercy endureth for ever.
To him that by wisdom made the heavens: for his mercy endureth for ever.
To him that stretched out the earth above the waters: for his mercy endureth for ever.
To him that made great lights: for his mercy endureth for ever."""

        // A few lines of Psalm 23 in a common modern wording; the rest is written for this test.
        const val SERMON = """Good morning, church. Turn with me to Psalm 23, a song many of us learned as children and still say at the bedside of people we love.

The Lord is my shepherd; I shall not want. He makes me lie down in green pastures. He leads me beside still waters. He restores my soul.

When David wrote these words he had spent years in the fields with real sheep. He knew how easily they wander, how quickly they panic, and how much they depend on someone who knows the way.

Notice that the shepherd does not drive the sheep from behind with a stick. He goes ahead of them, and they follow his voice because they know it. That is the picture of God that David leaves us with.

Some of you are walking through a valley this week. A diagnosis, a loss, a quiet worry that will not leave. The psalm does not promise that we will never walk there. It promises that we will not walk there alone.

So this week, when the worry comes back, say it again with me: The Lord is my shepherd. I shall not want. Amen."""
    }
}
