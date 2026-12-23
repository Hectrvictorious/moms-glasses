package com.hectrvictorious.rehearse.glasses

import com.hectrvictorious.rehearse.landing.Item
import com.hectrvictorious.rehearse.landing.Landing
import com.hectrvictorious.rehearse.landing.LandingFixture
import com.hectrvictorious.rehearse.landing.Today
import com.macedonga.visor.kit.protocol.BriefingCard
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.KitJson
import com.macedonga.visor.kit.protocol.problem
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Today card and the matching behind Claude's tools, on the made-up day. */
@OptIn(KitInternal::class)
class GlassesPartsTest {
    private val now = LandingFixture.NOW
    private val today: Today = requireNotNull(Landing.today(LandingFixture.docs(), now))

    private fun card(view: CardView): Pair<BriefingCard, String> {
        val card = TodayCard.build(view)
        assertNull("the Display takes it", card.problem())
        assertTrue(card.name.length <= 40)
        return card to KitJson.encodeToString(BriefingCard.serializer(), card)
    }

    @Test
    fun theCardIsOneTheDisplayTakesInEveryState() {
        assertTrue(card(CardView(null, linked = false, 0, 0, now)).second.contains("Not linked yet."))
        assertTrue(card(CardView(null, linked = true, 0, now, now)).second.contains("Waiting for The Landing's first edition."))

        val (_, fresh) = card(CardView(today, linked = true, 0, now, now))
        assertTrue(fresh, fresh.contains("8 to go"))
        assertTrue(fresh, fresh.contains("1 done"))
        assertTrue(fresh, fresh.contains("Tap one to check it off."))
        assertTrue(fresh, !fresh.contains("Not updated"))

        val (_, stale) = card(CardView(today, linked = true, 2, now - 3 * 3_600_000L, now))
        assertTrue(stale, stale.contains("Not updated since 7:00 AM."))

        val (_, never) = card(CardView(today, linked = true, 0, 0, now))
        assertTrue(never, never.contains("Not updated yet: the phone hasn't reached The Landing."))

        // Every line ticked.
        var all = LandingFixture.docs()
        var day: Today = today
        repeat(20) {
            if (day.left.isEmpty()) return@repeat
            val docs = all.toMutableMap()
            Landing.tick(docs, day, day.left.first().key, true, now).forEach { w ->
                when (w.w) {
                    "set" -> docs[w.p] = w.d!!
                    "upd" -> docs[w.p] = com.hectrvictorious.rehearse.landing.LandingBook.merge(docs.getValue(w.p), w.d!!)
                }
            }
            all = docs
            day = requireNotNull(Landing.today(all, now))
        }
        val (_, done) = card(CardView(day, linked = true, 0, now, now))
        assertTrue(done, done.contains("All done"))
        assertTrue(done, done.contains("Tap one to put it back."))
    }

    @Test
    fun everyLineHasATapThatFindsIt() {
        val (_, json) = card(CardView(today, linked = true, 0, now, now))
        assertEquals(8 + 1, today.all.size)
        today.all.forEach { item ->
            val id = TodayCard.clickId(item)
            assertTrue("${item.title} is on the card", json.contains("\"$id\""))
            assertEquals(item to !item.done, TodayCard.read(id, today))
        }
        assertNull(TodayCard.read("d-000000000000", today))
        assertNull(TodayCard.read("x-" + TodayCard.clickId(today.all.first()).drop(2), today))
        assertNull(TodayCard.read(TodayCard.clickId(today.all.first()), null))
    }

    @Test
    fun findsTheLineJoshMeans() {
        fun one(words: String) = (Match.find(words, today.all) as? Match.One)?.item?.title
        assertEquals("Call the plumbing supply about the faucet", one("plumbing"))
        assertEquals("Call the plumbing supply about the faucet", one("check off the plumbing call"))
        assertEquals("Walk the dog", one("walking the dog"))
        assertEquals("Draft Sunday's sermon outline", one("the sermon outline"))
        assertEquals("Keyboard practice", one("Keyboard practice"))
        assertEquals("Email the deacons", one("emailed the deacons"))
        assertEquals("Return the library books", one("library"))
        assertEquals(Match.None, Match.find("zebra", today.all))
        assertEquals(Match.None, Match.find("the", today.all))

        val two = listOf(Item("a", "Call Sam", "", "", false, true), Item("b", "Call the bank", "", "", false, true))
        assertEquals(listOf("a", "b"), (Match.find("call", two) as Match.Several).items.map { it.key })
        assertEquals("b", (Match.find("call the bank", two) as Match.One).item.key)
    }

    @Test
    fun theToolsAreOnesClaudeTakes() {
        val tools = GlassesTools({ null }, object : SermonShelf {
            override fun list() = emptyList<Sermon>()
            override fun text(id: String): String? = null
        }, { null }, kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Job()), phone = { { "" } }, duet = { { "" } }, phoneOffered = { true })
        assertTrue(tools.specs.any { it.name == GlassesTools.PHONE_DUET })
        assertTrue(tools.specs.any { it.name == GlassesTools.PHONE_SCREEN_SHOW })
        val name = Regex("^[A-Za-z][A-Za-z0-9_-]{0,39}$")
        tools.specs.forEach { spec ->
            assertTrue(spec.name, name.matches(spec.name))
            assertTrue(spec.description.length in 40..1000)
            val schema = spec.schema as JsonObject
            assertEquals(JsonPrimitive("object"), schema["type"])
            val props = (schema["properties"] as? JsonObject).orEmpty()
            (schema["required"] as? JsonArray).orEmpty().forEach { assertTrue(props.containsKey((it as JsonPrimitive).content)) }
        }
    }
}
