package com.hectrvictorious.rehearse.boat

import com.hectrvictorious.rehearse.landing.FakeNet
import com.hectrvictorious.rehearse.landing.MemoryShelf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The boat app as the phone holds it: read from its site and relay, kept between runs, and an old family link said so. */
class BoatBookTest {
    private val ends = BoatEnds("https://boat.test/", "https://relay.test/sib")
    private val net = FakeNet()
    private val shelf = MemoryShelf()
    private var now = 1_797_620_700_000L // Friday, December 18, 2026, 2:05 PM in Maine
    private val k = Sealer()

    private fun book() = BoatBook(shelf, net, { ends }, { now })

    private fun site(vararg events: JsonObject) {
        net.pages["https://boat.test/conditions.json"] = """{"marine": {"periods": []}, "ferry511": []}"""
        net.pages["https://boat.test/data/sync.json"] = JsonObject(mapOf("v" to JsonPrimitive(1), "events" to JsonArray(events.toList()))).toString()
    }

    private fun relay(vararg events: JsonObject) {
        net.pages["https://relay.test/sib/json?poll=1&since=12h"] = events.joinToString("\n") {
            JsonObject(mapOf("event" to JsonPrimitive("message"), "message" to JsonPrimitive(it.toString()))).toString()
        }
    }

    @Test
    fun theSiteAndTheRelayTogetherAndKeptForNextTime() = runBlocking {
        site(k.seal("b", """{"boat":"philbrook","at":${now - 60_000}}""", ts = now - 60_000))
        relay(
            k.seal("x", """{"date":"2026-12-18","rows":[{"sec":"bh","t":900,"cars":3}],"at":$now}""", ts = now),
            k.seal("r", """{"acct":"Josh.car","d":1,"at":$now}""", ts = now),
        )
        val book = book()
        assertNull(book.refresh())
        assertNull(book.day.value.news)
        assertTrue(book.day.value.conditions != null)
        book.use(k.key)
        assertNull(book.refresh(force = true))
        val news = book.day.value.news!!
        assertEquals("philbrook", news.boat)
        assertEquals(3, news.traffic["2026-12-18"]!!.rows.single().cars)
        // Ride counts aren't the glasses' business: not kept.
        assertEquals(2, news.seen)
        assertEquals(now, book.day.value.checked)

        // Next time, with no signal: what the phone kept.
        net.pages.clear()
        val again = book()
        again.use(k.key)
        assertEquals("philbrook", again.day.value.news?.boat)
        assertTrue(again.day.value.conditions != null)
        // The family's news is looked for at the first look; the site's weather not again within the quarter hour.
        now += 60_000
        assertEquals("The boat app's shared messages didn't come.", again.refresh())
        now += BoatBook.EVERY_MS
        assertEquals("The boat app's site didn't answer.", again.refresh())
        assertEquals("philbrook", again.day.value.news?.boat)
        assertEquals(now - 60_000 - BoatBook.EVERY_MS, again.day.value.checked)
    }

    @Test
    fun anOldFamilyLinkIsSaidSo() = runBlocking {
        site(k.seal("b", """{"boat":"philbrook","at":$now}""", ts = now))
        relay()
        val book = book()
        book.use(Sealer("B".repeat(43)).key)
        assertEquals("That family link doesn't open the boat app's messages. Copy it again from the boat app.", book.refresh())
        assertEquals(0, book.day.value.news!!.seen)
        assertTrue(BoatNow.describe(java.time.Instant.ofEpochMilli(now).atZone(BoatNow.ET), book.day.value).contains("Trouble reading the boat app: That family link"))
        // The right one, and the trouble goes.
        book.use(k.key)
        assertNull(book.refresh(force = true))
        assertEquals("philbrook", book.day.value.news?.boat)
        assertNull(book.day.value.trouble)
    }

    @Test
    fun keptAsTheBoatAppKeepsThem() = runBlocking {
        val day = 86_400_000L
        site(
            *(1..8).map { k.seal("b", """{"boat":"henrylee","at":${now - it * day}}""", ts = now - it * day) }.toTypedArray(),
            k.seal("x", """{"date":"2026-11-20","rows":[],"at":${now - 28 * day}}""", ts = now - 28 * day),
            k.seal("t", """{"tid":"old","date":"2026-03-01","from":"si","t":405,"who":"Josh","at":${now - 300 * day}}""", ts = now - 300 * day),
        )
        relay()
        val book = book()
        book.use(k.key)
        assertNull(book.refresh())
        val kept = (kotlinx.serialization.json.Json.parseToJsonElement(shelf.texts["boat-messages"]!!) as JsonArray).map { (it as JsonObject)["k"].toString().trim('"') }
        // The last six boat notes, no reservation post older than three weeks, and a trip from 300 days ago.
        assertEquals(listOf("b", "b", "b", "b", "b", "b", "t"), kept.sorted())
        assertFalse(book.day.value.news!!.traffic.containsKey("2026-11-20"))
        assertEquals(1, book.day.value.news!!.trips.size)

        // Unlinked: the family's messages go.
        book.use(null)
        assertEquals("[]", shelf.texts["boat-messages"])
        assertNull(book.day.value.news)
        assertFalse(book.day.value.linked)
    }
}
