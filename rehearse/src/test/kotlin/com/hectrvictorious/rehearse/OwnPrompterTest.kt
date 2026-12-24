package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.follow.Words
import com.hectrvictorious.rehearse.glasses.Teleprompter
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.LayoutNode
import com.macedonga.visor.kit.protocol.LayoutType
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.testing.FakeVisor
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The teleprompter's own window against FakeVisor: the Display hears him through the VDK's transcripts, our follower
 * keeps the place, the window moves a line at a time, swipes move it too, and Meta's teleprompter takes over where
 * the app may not hear him.
 */
@OptIn(KitInternal::class)
class OwnPrompterTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val said: MutableList<String> = CopyOnWriteArrayList()
    private val fake = FakeVisor()
    private var visor: Visor? = null
    @Volatile private var now = 1_000_000_000L
    private val prompter = OwnPrompter({ visor }, scope, { said += it }, VisorPrompter({ visor }) { said += it }, clock = { now })

    @After
    fun done() {
        runBlocking { runCatching { prompter.close() } }
        visor?.close()
        fake.close()
        scope.cancel()
    }

    private suspend fun connect(): Visor = Visor.connect(fake.dispatcher, fake.caller).also { visor = it }

    private fun texts(node: LayoutNode): List<LayoutNode> =
        (if (node.type == LayoutType.TEXT) listOf(node) else emptyList()) + node.children.flatMap(::texts)

    /** The window's lines, top to bottom. */
    private fun shown(): List<LayoutNode> = fake.display.layout.value?.root?.let(::texts).orEmpty()

    /** The line he is on: the amber one. */
    private fun amber(): String? = shown().firstOrNull { it.color?.id == AMBER }?.text

    private suspend fun until(what: String, ms: Long = 5_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > end) fail("$what. The window: ${shown().map { "${it.text} ${it.color?.id}" }}. Said: $said")
            delay(20)
        }
    }

    /** He reads [text] aloud: the Display's guess grows two words at a time, then the sentence is final. */
    private suspend fun read(text: String) {
        until("the Display listens") { fake.voice.listening.value > 0 }
        val words = text.split(Regex("\\s+")).filter { it.isNotBlank() }
        for (k in 2 until words.size step 2) {
            fake.voice.say(words.take(k).joinToString(" "), partial = true, confidence = null)
            delay(15)
        }
        fake.voice.say(text, partial = false, confidence = null)
    }

    /** A swipe, again until the window takes it: the swipes are heard a moment after the window shows. */
    private suspend fun swipe(source: InputSource, action: InputAction, then: String) {
        repeat(10) {
            fake.glasses.input(source, action)
            val end = System.currentTimeMillis() + 500
            while (System.currentTimeMillis() < end) {
                if (amber() == then) return
                delay(20)
            }
        }
        fail("$action didn't move the window to \"$then\": ${amber()}")
    }

    @Test
    fun theSermonInItsOwnWindowTheFirstLineInAmber() = runBlocking {
        connect()
        prompter.show(TITLE, SERMON)
        until("the title in amber") { amber() == "The Neighbor on the Road" }
        assertEquals(
            listOf(
                "The Neighbor on the Road", "A made-up manuscript for the", "test phone. A lawyer asked who", "his neighbor was,",
                "and Jesus told him a story.", "The one who stopped on the",
            ),
            shown().map { it.text },
        )
        assertEquals("not on Meta's teleprompter", null, fake.display.prompter.value)
        assertTrue(prompter.showing.value)
    }

    @Test
    fun itFollowsHisVoiceALineAtATime() = runBlocking {
        connect()
        prompter.show(TITLE, SERMON)
        read("The Neighbor on the Road")
        until("on the second line") { amber() == "A made-up manuscript for the" }
        read("A made-up manuscript for the test phone.")
        until("on the third line") { amber() == "test phone. A lawyer asked who" }
        // The line before stays, dimmed; the ones after are there already.
        val lines = shown()
        assertEquals(SAID, lines.first { it.text == "A made-up manuscript for the" }.color?.id)
        assertEquals("primary", lines.last().color?.id)
        until("past \"phone\", the 13th word") { prompter.word.value == 13 }
    }

    @Test
    fun thePhoneCanHearHimForTheDisplay() = runBlocking {
        connect()
        prompter.show(TITLE, SERMON)
        until("the title in amber") { amber() == "The Neighbor on the Road" }
        prompter.hear("The Neighbor on", false)
        prompter.hear("The Neighbor on the Road", true)
        until("on the second line") { amber() == "A made-up manuscript for the" }
        // What the Display hears of the same words doesn't count twice, nor move it while the phone hears.
        until("the Display listens") { fake.voice.listening.value > 0 }
        fake.voice.say("A made-up manuscript for the test phone.", partial = false, confidence = null)
        delay(300)
        assertEquals("A made-up manuscript for the", amber())
        // The phone went quiet: the Display's hearing moves it again.
        now += 11_000
        fake.voice.say("A made-up manuscript for the test phone.", partial = false, confidence = null)
        until("on the third line") { amber() == "test phone. A lawyer asked who" }
        prompter.close()
        prompter.hear("A lawyer asked who his neighbor was", true)
        assertEquals(null, prompter.word.value)
    }

    @Test
    fun whenTheDisplayCannotHearThePhoneTakesOver() = runBlocking {
        connect()
        val deaf = OwnPrompter({ visor }, scope, { said += it }, clock = { now }, ears = { flow { throw IllegalStateException("no ears") } })
        deaf.show(TITLE, SERMON)
        until("it says so", 20_000) { shown().any { it.text.orEmpty().startsWith("Not hearing you") } }
        assertEquals("no ears", deaf.trouble.value)
        deaf.hear("The Neighbor on the Road", true)
        until("on the second line, the notice gone") {
            amber() == "A made-up manuscript for the" && shown().none { it.text.orEmpty().startsWith("Not hearing you") }
        }
        deaf.close()
        assertEquals(null, deaf.trouble.value)
    }

    @Test
    fun refusedTheMicrophoneMetasTeleprompterTakesOver() = runBlocking {
        connect()
        val refused = OwnPrompter(
            { visor }, scope, { said += it }, clock = { now },
            ears = { flow { throw KitException(ErrorCode.FAILED, "permission ASR denied", reason = "permission_denied") } },
        )
        refused.show(TITLE, SERMON)
        until("on Meta's teleprompter") { fake.display.prompter.value == SERMON }
        assertEquals(true, fake.display.prompterStyle?.followVoice)
        until("our window gone") { fake.display.layout.value == null }
        assertTrue(refused.showing.value)
        refused.close()
        assertEquals(null, fake.display.prompter.value)
    }

    private fun refusing(meta: Teleprompter, metaMs: Long = 60_000) = OwnPrompter(
        { visor }, scope, { said += it }, meta, clock = { now }, metaMs = { metaMs },
        ears = { flow { throw KitException(ErrorCode.FAILED, "permission ASR denied", reason = "permission_denied") } },
    )

    @Test
    fun refusedByMetasToTheWindowComesBackAndThePhoneMovesIt() = runBlocking {
        connect()
        val alone = refusing(object : Teleprompter {
            override suspend fun show(title: String, text: String): Unit = throw IllegalStateException("no")
            override suspend fun close() = Unit
        })
        alone.show(TITLE, SERMON)
        until("our window back, saying so") { shown().any { it.text.orEmpty().startsWith("Not hearing you") } }
        until("the phone knows why") { alone.trouble.value != null && alone.showing.value }
        alone.hear("The Neighbor on the Road.", true)
        until("on the second line") { amber() == "A made-up manuscript for the" }
        alone.close()
    }

    @Test
    fun metasTeleprompterDoesNotCountAsOpenForever() = runBlocking {
        connect()
        val refused = refusing(VisorPrompter({ visor }) { said += it }, metaMs = 300)
        refused.show(TITLE, SERMON)
        until("on Meta's teleprompter") { fake.display.prompter.value == SERMON }
        until("counted as closed") { !refused.showing.value }
        refused.close()
    }

    @Test
    fun aRefrainSaidAgainDoesNotPullItAhead() = runBlocking {
        connect()
        prompter.show("Psalm 136", PSALM)
        var words = 0
        for (verse in PSALM.lines().take(3)) {
            read(verse)
            words += Words.normalAll(verse).size
            until("at the end of the verse, word $words") { prompter.word.value == words }
        }
        assertTrue("on verse 4: ${amber()}", amber()!!.startsWith("To him who alone"))
    }

    @Test
    fun aSwipeOnTheBandOrTheTouchpadMovesALine() = runBlocking {
        connect()
        prompter.show(TITLE, SERMON)
        until("the Display listens") { fake.voice.listening.value > 0 }
        swipe(InputSource.BAND, InputAction.NAV_DOWN, then = "A made-up manuscript for the")
        swipe(InputSource.TOUCHPAD, InputAction.NAV_DOWN, then = "test phone. A lawyer asked who")
        swipe(InputSource.BAND, InputAction.NAV_UP, then = "A made-up manuscript for the")
        // And he reads on from there.
        read("A made-up manuscript for the test phone.")
        until("read on from the line swiped to") { amber() == "test phone. A lawyer asked who" }
    }

    @Test
    fun backOnTheGlassesEndsItAndItGoesOnFromThereSoonAfter() = runBlocking {
        connect()
        prompter.show(TITLE, SERMON)
        read("The Neighbor on the Road. A made-up manuscript for the test phone.")
        until("on the third line") { amber() == "test phone. A lawyer asked who" }
        fake.display.back()
        until("off the Display") { !prompter.showing.value && prompter.word.value == null }
        until("no longer listening") { fake.voice.listening.value == 0 }
        // Ten minutes later, on again: where it was.
        now += 10 * 60_000
        prompter.show(TITLE, SERMON)
        until("where it was") { amber() == "test phone. A lawyer asked who" }
        // Closed on purpose: from the top.
        prompter.close()
        assertEquals(null, fake.display.layout.value)
        assertFalse(prompter.showing.value)
        prompter.show(TITLE, SERMON)
        until("from the top") { amber() == "The Neighbor on the Road" }
    }

    @Test
    fun hoursLaterItStartsFromTheTop() = runBlocking {
        connect()
        prompter.show(TITLE, SERMON)
        read("The Neighbor on the Road. A made-up manuscript for the test phone.")
        until("on the third line") { amber() == "test phone. A lawyer asked who" }
        fake.display.back()
        until("off the Display") { !prompter.showing.value }
        now += 3 * 60 * 60_000
        prompter.show(TITLE, SERMON)
        until("from the top") { amber() == "The Neighbor on the Road" }
    }

    @Test
    fun whereItMayNotHearHimMetasTeleprompterTakesIt() = runBlocking {
        fake.granted = fake.granted - Scope.MICROPHONE
        connect()
        prompter.show(TITLE, SERMON)
        assertEquals(SERMON, fake.display.prompter.value)
        assertEquals(true, fake.display.prompterStyle?.followVoice)
        assertEquals(null, fake.display.layout.value)
        assertTrue(prompter.showing.value)
        prompter.close()
        assertEquals(null, fake.display.prompter.value)
        assertFalse(prompter.showing.value)
    }

    private companion object {
        const val AMBER = "#F2A541"
        const val SAID = "#7A808A"
        const val TITLE = "The Neighbor on the Road"
        const val SERMON = "The Neighbor on the Road\n\nA made-up manuscript for the test phone. A lawyer asked who his neighbor " +
            "was, and Jesus told him a story.\n\nThe one who stopped on the road and showed mercy was the neighbor. Go and do likewise."

        // Psalm 136 (KJV): every verse ends on the same words.
        const val PSALM = """O give thanks unto the LORD; for he is good: for his mercy endureth for ever.
O give thanks unto the God of gods: for his mercy endureth for ever.
O give thanks to the Lord of lords: for his mercy endureth for ever.
To him who alone doeth great wonders: for his mercy endureth for ever.
To him that by wisdom made the heavens: for his mercy endureth for ever."""
    }
}
