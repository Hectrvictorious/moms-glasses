package com.hectrvictorious.rehearse.landing

import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LandingTest {
    private val key = LandingFixture.key

    @Test
    fun readsTheKeyFromTheLinkTheLandingGives() {
        val link = "https://hectrvictorious.github.io/the-landing/#join=${LandingFixture.KEY}"
        assertEquals(LandingFixture.KEY, LandingKey.from(link)?.raw)
        assertEquals(LandingFixture.KEY, LandingKey.from("  ${LandingFixture.KEY}\n")?.raw)
        assertEquals(LandingFixture.KEY, LandingKey.from(link.replace("#", "%23").replace("=", "%3D"))?.raw)
        assertNull(LandingKey.from("https://hectrvictorious.github.io/the-landing/"))
        assertNull(LandingKey.from("join=" + LandingFixture.KEY + "x"))
        // The same names as the phone app: the first 8 hex of the key's SHA-256, and its relay topic.
        assertEquals("0c001f72", key.fp)
        assertEquals("tle334166d52f10fa2f3315a", key.topic)
        assertFalse(key.toString().contains(LandingFixture.KEY))
    }

    @Test
    fun sealsAndOpensInPartsOf2700Bytes() {
        val bytes = ByteArray(6000) { (it % 251).toByte() }
        val parts = Seal.group(key, "o", bytes, "groupid0001", 1234L)
        assertEquals(3, parts.size)
        assertTrue(parts.all { it.n == 3 && it.g == "groupid0001" && it.id == "groupid0001.${it.i}" })
        assertTrue(bytes.contentEquals(Seal.openGroup(key, parts.reversed())))
        // Read back from JSON as a relay hands them over.
        val again = parts.map { requireNotNull(Envelope.read(Json.parseToJsonElement(it.json().toString()).jsonObject, key)) }
        assertTrue(bytes.contentEquals(Seal.openGroup(key, again)))
        // Relabelled, it no longer opens: what the envelope says is bound to what it holds.
        val moved = parts[0].let { Envelope(it.fp, it.id, it.k, it.ts + 1, it.g, it.i, it.n, it.iv, it.ct) }
        try {
            Seal.open(key, moved)
            fail("a relabelled part opened")
        } catch (expected: Exception) {
        }
        // Another key's envelopes are passed over unopened.
        val other = requireNotNull(LandingKey.from("A".repeat(43)))
        assertNull(Envelope.read(parts[0].json(), other))
    }

    @Test
    fun readsTodayAsThePageDoes() {
        val today = requireNotNull(Landing.today(LandingFixture.docs(), LandingFixture.NOW))
        assertEquals("2026-12-12", today.date)
        assertTrue(today.isToday)
        assertEquals(listOf("t1", "t2", "t3", "t4", "t5"), today.items.map { it.key.removePrefix("i/") })
        assertEquals(listOf(true, false, false, false, false), today.items.map { it.done })
        assertFalse("an event can't be ticked", today.items.first { it.key == "i/t4" }.tickable)
        // The day's reminders: one still open from Thursday first, then today's by time. Not the one for later, not the
        // daily one done yesterday... which falls on today again, so it shows, not done.
        assertEquals(
            listOf("Return the library books", "Call the plumbing supply about the faucet", "Email the deacons", "Take out the recycling", "Water the plants"),
            today.reminders.map { it.title },
        )
        assertEquals("10:30 AM", today.reminders.first { it.key == "r/R1" }.time)
        assertEquals("p/P1", today.reminders.first { it.title == "Email the deacons" }.key)
        assertEquals("Draft Sunday's sermon outline", today.one?.title)
        assertEquals("i/t3", today.one?.itemKey)
        assertEquals("three lines to tick and five reminders", 3 + 5, today.left.size)
        assertEquals("r/R1", today.next(LandingFixture.NOW)?.key)
    }

    @Test
    fun beforeTheMorningEditionItShowsTheNewestDay() {
        val docs = LandingFixture.docs().filterKeys { it != "days/2026-12-12" }
        val today = requireNotNull(Landing.today(docs, LandingFixture.NOW))
        assertEquals("2026-12-11", today.date)
        assertFalse(today.isToday)
    }

    @Test
    fun ticksAsThePageTicks() {
        val docs = LandingFixture.docs()
        val today = requireNotNull(Landing.today(docs, LandingFixture.NOW))
        // A line of its own gets a tick in the day's ticks.
        val walk = Landing.tick(docs, today, "i/t2", true, LandingFixture.NOW).single()
        assertEquals("upd", walk.w)
        assertEquals("days/2026-12-12", walk.p)
        assertEquals("2026-12-12T15:00:00.000Z", ((walk.d!!["ticks"] as JsonObject)["t2"] as JsonPrimitive).content)
        // A line that is a task changes the task.
        val sermon = Landing.tick(docs, today, "i/t3", true, LandingFixture.NOW).single()
        assertEquals("loops/L1", sermon.p)
        assertEquals("done", sermon.d!!.str("status"))
        assertEquals("glasses", sermon.d.str("doneVia"))
        // Already ticked: nothing to write. Taking a tick back sends false.
        assertTrue(Landing.tick(docs, today, "i/t1", true, LandingFixture.NOW).isEmpty())
        val back = Landing.tick(docs, today, "i/t1", false, LandingFixture.NOW).single()
        assertEquals("false", ((back.d!!["ticks"] as JsonObject)["t1"] as JsonPrimitive).content)
        // A reminder still being filed gets a note that it was done, tied to it.
        val deacons = Landing.tick(docs, today, "p/P1", true, LandingFixture.NOW).single()
        assertEquals("set", deacons.w)
        assertTrue(deacons.p.startsWith("inbox/"))
        assertEquals("add/done/P1", deacons.d!!.str("ref"))
        // The habit being built is the evening's keyboard line: ticking the line says yes for the habit too.
        val keys = Landing.tick(docs, today, "i/t5", true, LandingFixture.NOW)
        assertEquals(listOf("days/2026-12-12", "habits/H1"), keys.map { it.p })
        assertEquals("""{"days":{"2026-12-12":"yes"},"miss":{"2026-12-12":""},"updatedAt":"2026-12-12T15:00:00.000Z","by":"glasses"}""", keys[1].d.toString())
        // Events and unknown lines write nothing.
        assertTrue(Landing.tick(docs, today, "i/t4", true, LandingFixture.NOW).isEmpty())
        assertTrue(Landing.tick(docs, today, "i/nope", true, LandingFixture.NOW).isEmpty())
    }

    @Test
    fun theBookTakesTheEditionAndSendsTapsSealed() = runBlocking {
        val net = FakeNet()
        net.pages[Ends.LIVE.edition] = LandingFixture.edition().toString()
        val book = LandingBook(key, MemoryShelf(), net, clock = { LandingFixture.NOW })
        book.sync()
        assertEquals("2026-12-12T13:05:00.000Z", book.baseAt)
        val today = requireNotNull(book.today())
        assertEquals(5, today.items.size)

        assertTrue(book.write(Landing.tick(book.docs.value, today, "i/t2", true, LandingFixture.NOW)))
        assertTrue("it shows at once", book.today()!!.items.first { it.key == "i/t2" }.done)
        book.flush()
        val sent = net.posts.single()
        assertEquals(Ends.LIVE.relay + key.topic, sent.first)
        val env = requireNotNull(Envelope.read(Json.parseToJsonElement(sent.second).jsonObject, key))
        assertEquals("o", env.k)
        val op = requireNotNull(Op.read(Json.parseToJsonElement(Seal.open(key, env).decodeToString()).jsonObject))
        assertEquals(env.g, op.id)
        assertEquals("days/2026-12-12", op.p)
        assertEquals(0, book.status.value.waiting)
    }

    @Test
    fun aLaterTapWinsEvenInTheSameMillisecond() = runBlocking {
        val net = FakeNet().apply { pages[Ends.LIVE.edition] = LandingFixture.edition().toString() }
        val book = LandingBook(key, MemoryShelf(), net, clock = { LandingFixture.NOW })
        book.sync()
        repeat(20) { n ->
            val done = n % 2 == 0
            book.write(Landing.tick(book.docs.value, book.today()!!, "i/t2", done, LandingFixture.NOW))
            assertEquals(done, book.today()!!.items.first { it.key == "i/t2" }.done)
        }
    }

    @Test
    fun sendsThatOverlapSendEachTapOnce() = runBlocking {
        val now = LandingFixture.NOW
        val net = FakeNet().apply { pages[Ends.LIVE.edition] = LandingFixture.edition().toString(); takes = 50 }
        val book = LandingBook(key, MemoryShelf(), net, clock = { now })
        book.sync()
        val before = net.posts.size
        book.write(Landing.tick(book.docs.value, book.today()!!, "i/t2", true, now))
        // On the phone the tap's own send, a sync and Claude's send can all start at once.
        listOf(launch { book.flush() }, launch { book.flush() }, launch { book.sync() }).joinAll()
        assertEquals(before + 1, net.posts.size)
        assertEquals(0, book.status.value.waiting)
    }

    @Test
    fun aRefusingRelayKeepsTheTapForLater() = runBlocking {
        var now = LandingFixture.NOW
        val net = FakeNet().apply { pages[Ends.LIVE.edition] = LandingFixture.edition().toString(); answer = 429 }
        val shelf = MemoryShelf()
        val book = LandingBook(key, shelf, net, clock = { now })
        book.sync()
        book.write(Landing.tick(book.docs.value, book.today()!!, "i/t2", true, now))
        book.flush()
        assertEquals(1, book.status.value.waiting)
        assertEquals(now + 20_000, book.retryAt())
        // Waiting: no second try before the time.
        book.flush()
        assertEquals(1, net.posts.size)
        // Still there after the app restarts, and sent once the relay takes it.
        now += 21_000
        net.answer = 200
        val again = LandingBook(key, shelf, net, clock = { now })
        assertTrue(again.today()!!.items.first { it.key == "i/t2" }.done)
        again.flush()
        assertEquals(0, again.status.value.waiting)
    }

    @Test
    fun takesOtherDevicesTapsAndDropsTheOnesAnEditionFolded() = runBlocking {
        val net = FakeNet()
        net.pages[Ends.LIVE.edition] = LandingFixture.edition().toString()
        // The phone app ticked the walk; it comes through the relay.
        val tap = Op("phoneTap0000001", LandingFixture.NOW - 60_000, "upd", "days/2026-12-12",
            JsonObject(mapOf("ticks" to JsonObject(mapOf("t2" to JsonPrimitive("2026-12-12T14:59:00.000Z"))))))
        val line = Seal.group(key, "o", tap.json().toString().encodeToByteArray(), tap.id, tap.ts).joinToString("\n") {
            JsonObject(mapOf("event" to JsonPrimitive("message"), "message" to JsonPrimitive(it.json().toString()))).toString()
        }
        net.pages[Ends.LIVE.relay + key.topic + "/json?poll=1&since=12h"] = line
        val book = LandingBook(key, MemoryShelf(), net, clock = { LandingFixture.NOW })
        book.sync()
        assertTrue(book.today()!!.items.first { it.key == "i/t2" }.done)
        // The next edition has taken it in and says so: the tap goes, and the edition's own docs stand.
        val docs = LandingFixture.docs().toMutableMap()
        net.pages[Ends.LIVE.edition] = LandingFixture.edition(asOf = "2026-12-12T18:00:00.000Z", g = "edition0002", docs = docs, folded = listOf(tap.id)).toString()
        book.sync()
        assertFalse(book.today()!!.items.first { it.key == "i/t2" }.done)
    }

    @Test
    fun addsNewThingsForTheNextPass() {
        val add = requireNotNull(Landing.add("  call Sam about   the youth retreat ", LandingFixture.NOW))
        assertEquals("set", add.w)
        val d = requireNotNull(add.d)
        assertEquals("add/other", d.str("ref"))
        assertEquals("capture", d.str("kind"))
        assertEquals("New for The Landing (said to my glasses): call Sam about the youth retreat", d.str("text"))
        assertEquals("false", d["handled"].toString())
        assertNull(Landing.add("   ", LandingFixture.NOW))
        assertNotNull(Landing.add("x".repeat(900), LandingFixture.NOW)?.d?.str("text")?.takeIf { it.length < 700 })
    }

    @Test
    fun remindersFallOnTheirNextDay() {
        assertEquals("2026-12-12", Landing.nextOn("2026-12-05", "weekly", "2026-12-12"))
        assertEquals("2026-12-13", Landing.nextOn("2026-12-06", "weekly", "2026-12-13"))
        assertEquals("2026-12-20", Landing.nextOn("2026-12-06", "weekly", "2026-12-14"))
        assertEquals("2026-12-14", Landing.nextOn("2026-12-01", "weekdays", "2026-12-12"))
        assertEquals("2027-02-28", Landing.nextOn("2026-12-31", "monthly", "2027-02-01"))
        assertEquals("2026-12-10", Landing.nextOn("2026-12-10", "", "2026-12-12"))
    }
}

class FakeNet : Net {
    val pages = mutableMapOf<String, String>()
    val posts = mutableListOf<Pair<String, String>>()
    var answer = 200
    /** How long a post takes, in milliseconds. */
    var takes = 0L

    override suspend fun get(url: String): String? = pages[url]

    override suspend fun post(url: String, body: String): Int {
        posts += url to body
        if (takes > 0) delay(takes)
        return answer
    }
}

class MemoryShelf : Shelf {
    val texts = mutableMapOf<String, String>()

    override fun read(name: String): String? = texts[name]

    override fun write(name: String, text: String) {
        texts[name] = text
    }

    override fun delete(name: String) {
        texts.remove(name)
    }
}
