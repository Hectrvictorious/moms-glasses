package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.glasses.GlassesTools
import com.hectrvictorious.rehearse.glasses.Sermon
import com.hectrvictorious.rehearse.glasses.SermonShelf
import com.hectrvictorious.rehearse.glasses.TodayCard
import com.hectrvictorious.rehearse.landing.Ends
import com.hectrvictorious.rehearse.landing.FakeNet
import com.hectrvictorious.rehearse.landing.Landing
import com.hectrvictorious.rehearse.landing.LandingBook
import com.hectrvictorious.rehearse.landing.LandingFixture
import com.hectrvictorious.rehearse.landing.MemoryShelf
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.BriefingCard
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.KitJson
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.problem
import com.macedonga.visor.kit.protocol.ToolAnswer
import com.macedonga.visor.kit.testing.FakeVisor
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The phone's side of the glasses against FakeVisor, the VDK's own Visor for tests: the card on the Briefing, a tap on
 * it, Claude's tool calls and the teleprompter, through the same calls the real Visor answers.
 */
@OptIn(KitInternal::class)
class GlassesLinkTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val said: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val reports: MutableList<Link> = Collections.synchronizedList(mutableListOf())
    private val net = FakeNet().apply { pages[Ends.LIVE.edition] = LandingFixture.edition().toString() }
    private val fake = FakeVisor()
    private var visor: Visor? = null

    @After
    fun done() {
        visor?.close()
        fake.close()
        scope.cancel()
    }

    private fun book(): LandingBook = LandingBook(LandingFixture.key, MemoryShelf(), net, clock = { LandingFixture.NOW })

    /** Serves FakeVisor as the app serves Visor, with [book] as The Landing; returns once Visor answered. */
    private suspend fun serve(book: LandingBook?): Visor {
        val books = MutableStateFlow(book)
        val v = Visor.connect(fake.dispatcher, fake.caller)
        visor = v
        val tools = GlassesTools(
            book = { books.value },
            shelf = Sermons,
            prompter = { if ((reports.lastOrNull() as? Link.Open)?.display == true) VisorPrompter({ v }, ::say) else null },
            scope = scope,
            clock = { LandingFixture.NOW },
        )
        // As Glasses.tick does it.
        val tick: (String, Boolean) -> Unit = { key, done ->
            val b = books.value
            val today = b?.today()
            val writes = if (b == null || today == null) emptyList() else Landing.tick(b.docs.value, today, key, done, LandingFixture.NOW)
            if (b != null && writes.isNotEmpty()) {
                scope.launch {
                    b.write(writes)
                    b.flush()
                }
            }
        }
        val link = GlassesLink(books, tools, tick, ::say, debuggable = true, clock = { LandingFixture.NOW })
        scope.launch { link.serve(v) { reports += it } }
        return v
    }

    private fun say(line: String) {
        said += line
    }

    @Test
    fun theCardShowsTodayAndATapChecksALineOff() = runBlocking<Unit> {
        val book = book().also { it.sync() }
        serve(book)
        val first = waitFor("the card") { fake.display.cards.value.singleOrNull() }
        assertEquals(TodayCard.ID, first.id)
        assertEquals(TodayCard.NAME, first.name)
        assertEquals(null, first.problem())
        val text = json(first)
        assertTrue(text, text.contains("8 to go"))
        assertTrue(text, text.contains("Draft Sunday's sermon outline"))
        assertTrue(reports.last() == Link.Open(fake.granted, cards = true, tools = true, display = true))

        // The wearer taps "Walk the dog" in the card's detail.
        val walk = book.today()!!.items.first { it.key == "i/t2" }
        fake.display.clickCard(TodayCard.ID, TodayCard.clickId(walk))
        waitFor("the tick") { book.today()!!.items.first { it.key == "i/t2" }.done.takeIf { it } }
        val after = waitFor("the card again") { fake.display.cards.value.single().takeIf { json(it).contains("7 to go") } }
        // Its row now puts it back.
        val back = TodayCard.clickId(book.today()!!.items.first { it.key == "i/t2" })
        assertTrue(back.startsWith("u-"))
        assertTrue(json(after).contains(back))
        // And the tap went to The Landing, sealed.
        waitFor("the send") { net.posts.singleOrNull() }
        assertEquals(0, book.status.value.waiting)

        // Tapping it again puts it back.
        fake.display.clickCard(TodayCard.ID, back)
        waitFor("the untick") { (!book.today()!!.items.first { it.key == "i/t2" }.done).takeIf { it } }
        waitFor<BriefingCard>("the card a third time") { fake.display.cards.value.single().takeIf { json(it).contains("8 to go") } }
    }

    @Test
    fun claudeGetsThirteenToolsThatAnswer() = runBlocking<Unit> {
        val book = book().also { it.sync() }
        serve(book)
        waitFor("the tools") { fake.assistant.tools.takeIf { it.size == 13 } }
        assertEquals(
            listOf(
                GlassesTools.TODAY, GlassesTools.CHECK_OFF, GlassesTools.ADD, GlassesTools.LANDING_SHOW, GlassesTools.LANDING_CLOSE,
                GlassesTools.SERMON_SHOW, GlassesTools.SERMON_CLOSE, GlassesTools.BOAT_TIMES, GlassesTools.BOAT_SHOW, GlassesTools.BOAT_CLOSE,
                GlassesTools.TEXT_SHOW, GlassesTools.PICTURE_SHOW, GlassesTools.SCREEN_CLEAR,
            ),
            fake.assistant.tools.map { it.name },
        )

        // The boat's timetable needs nothing else; the weather and the cars say they aren't here.
        val boat = call(GlassesTools.BOAT_TIMES)
        assertFalse(boat.text, boat.error)
        assertTrue(boat.text, boat.text.contains("Boats today from Swan's Island: "))
        assertTrue(boat.text, boat.text.contains("isn't linked to the boat app's family link"))
        val christmas = call(GlassesTools.BOAT_TIMES, "day" to JsonPrimitive("2026-12-25"))
        assertTrue(christmas.text, christmas.text.contains("Friday, December 25: Christmas Day schedule."))
        val nonsense = call(GlassesTools.BOAT_TIMES, "day" to JsonPrimitive("the day after the storm"))
        assertTrue(nonsense.text, nonsense.error)

        val list = call(GlassesTools.TODAY)
        assertFalse(list.text, list.error)
        assertTrue(list.text, list.text.contains("Left (8):"))
        assertTrue(list.text, list.text.contains("Call the plumbing supply about the faucet"))

        val plumbing = call(GlassesTools.CHECK_OFF, "item" to JsonPrimitive("the plumbing supply"))
        assertFalse(plumbing.text, plumbing.error)
        assertTrue(plumbing.text, plumbing.text.startsWith("Checked off \"Call the plumbing supply about the faucet\". 7 to go."))
        assertTrue(book.today()!!.reminders.first { it.title.startsWith("Call the plumbing") }.done)
        assertEquals(1, net.posts.size)

        val again = call(GlassesTools.CHECK_OFF, "item" to JsonPrimitive("plumbing"))
        assertEquals("\"Call the plumbing supply about the faucet\" is already checked off.", again.text)

        val unknown = call(GlassesTools.CHECK_OFF, "item" to JsonPrimitive("zebra"))
        assertTrue(unknown.error)
        assertTrue(unknown.text, unknown.text.contains("The lines are: "))

        val added = call(GlassesTools.ADD, "text" to JsonPrimitive("call Sam about the youth retreat"))
        assertFalse(added.text, added.error)
        assertTrue(added.text, added.text.startsWith("Sent to The Landing: \"call Sam about the youth retreat\"."))
        assertEquals(2, net.posts.size)

        val shown = call(GlassesTools.SERMON_SHOW, "title" to JsonPrimitive("neighbor"))
        assertFalse(shown.text, shown.error)
        assertEquals(Sermons.TEXT, fake.display.prompter.value)
        assertEquals(true, fake.display.prompterStyle?.followVoice)
        assertEquals(32.0, fake.display.prompterStyle?.sizeSp)
        val closed = call(GlassesTools.SERMON_CLOSE)
        assertFalse(closed.text, closed.error)
        assertEquals(null, fake.display.prompter.value)
    }

    @Test
    fun withoutTheDisplayClaudeStillHasTheList() = runBlocking<Unit> {
        fake.granted = fake.granted - Scope.DISPLAY
        serve(book().also { it.sync() })
        waitFor("the tools") { fake.assistant.tools.takeIf { it.size == 13 } }
        val open = reports.last() as Link.Open
        assertFalse(open.cards)
        assertFalse(open.display)
        assertTrue(open.tools)
        assertTrue(fake.display.cards.value.isEmpty())
        assertFalse(call(GlassesTools.TODAY).error)
        val shown = call(GlassesTools.SERMON_SHOW)
        assertTrue(shown.error)
        assertEquals(null, fake.display.prompter.value)
    }

    @Test
    fun beforeTheLandingIsLinkedTheCardSaysHow() = runBlocking<Unit> {
        serve(null)
        val card = waitFor("the card") { fake.display.cards.value.singleOrNull() }
        assertTrue(json(card).contains("Not linked yet."))
        waitFor("the tools") { fake.assistant.tools.takeIf { it.size == 13 } }
        val list = call(GlassesTools.TODAY)
        assertTrue(list.error)
        assertTrue(list.text, list.text.contains("isn't linked on Josh's phone yet"))
    }

    @Test
    fun losingTheDisplayLeavesClaudesToolsRunning() = runBlocking<Unit> {
        val book = book().also { it.sync() }
        serve(book)
        waitFor("the card") { fake.display.cards.value.singleOrNull() }
        waitFor("the tools") { fake.assistant.tools.takeIf { it.size == 13 } }
        // Josh takes the Display back in Visor: the taps stop and the next card fails; the tools carry on.
        fake.granted = fake.granted - Scope.DISPLAY
        val walk = call(GlassesTools.CHECK_OFF, "item" to JsonPrimitive("walk the dog"))
        assertFalse(walk.text, walk.error)
        waitFor("the card to stop") { said.firstOrNull { it.startsWith("card stopped") } }
        assertFalse(call(GlassesTools.TODAY).error)
    }

    @Test
    fun closingTheConnectionTakesTheToolsAway() = runBlocking<Unit> {
        val v = serve(book().also { it.sync() })
        waitFor("the tools") { fake.assistant.tools.takeIf { it.size == 13 } }
        v.close()
        waitFor("the end") { said.firstOrNull { it == "visor closed" } }
        waitFor<Boolean>("the tools to go") { fake.assistant.tools.isEmpty().takeIf { it } }
    }

    private suspend fun call(tool: String, vararg args: Pair<String, JsonPrimitive>): ToolAnswer =
        fake.assistant.call(tool, JsonObject(args.toMap())) ?: throw AssertionError("$tool wasn't answered in 5 seconds; the app said: $said")

    private fun json(card: BriefingCard): String = KitJson.encodeToString(BriefingCard.serializer(), card)

    private suspend fun <T : Any> waitFor(what: String, check: () -> T?): T = try {
        withTimeout(8_000) {
            var got = check()
            while (got == null) {
                delay(20)
                got = check()
            }
            got
        }
    } catch (x: Exception) {
        throw AssertionError("waited for $what; the app said: $said", x)
    }

    /** One made-up manuscript. */
    private object Sermons : SermonShelf {
        const val TEXT = "The Neighbor on the Road\n\nA made-up manuscript for tests. Who is my neighbor? The one who stopped."

        override fun list(): List<Sermon> = listOf(Sermon("m1", "The Neighbor on the Road", 17))

        override fun text(id: String): String? = TEXT.takeIf { id == "m1" }
    }
}
