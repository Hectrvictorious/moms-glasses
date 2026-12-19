package com.hectrvictorious.rehearse.boat

import com.hectrvictorious.rehearse.landing.LandingKey
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The family's messages: sealed by the boat app (sealed.json came from its own seal(), in Node), read as it reads them. */
class FamilyTest {
    private val sealed = Json.parseToJsonElement(javaClass.getResource("/boat/sealed.json")!!.readText()).jsonObject
    private val envs = sealed["envs"]!!.jsonArray.map { it.jsonObject }
    private val key = FamilyKey.from(sealed["link"]!!.jsonPrimitive.content)!!

    @Test
    fun whatTheBoatAppSealedOpensHere() {
        assertEquals(sealed["fp"]!!.jsonPrimitive.content, key.fp)
        assertEquals("café ☕", (key.open(envs[0])!!["note"] as JsonPrimitive).content)
        val news = FamilyNews.read(key, envs)
        assertEquals(3, news.seen)
        assertEquals(3, news.opened)
        assertEquals(listOf(Trip("2026-12-19", Port.BH, 14 * 60 + 15, "Josh", car = true, res = "yes", back = 16 * 60 + 30)), news.trips)
        assertEquals(Reserved(Port.BH, 14 * 60 + 15, cars = 2, truck = 25, full = false), news.reserved(LocalDate.of(2026, 12, 19), Port.BH, 14 * 60 + 15))
        assertEquals("philbrook", news.boat)
    }

    @Test
    fun aMessageChangedOnTheWayDoesntOpen() {
        val moved = JsonObject(envs[0] + ("ts" to JsonPrimitive(envs[0]["ts"]!!.jsonPrimitive.content.toLong() + 1)))
        assertNull(key.open(moved))
        val other = FamilyKey.from("A".repeat(43))!!
        assertNull(other.open(envs[0]))
        assertEquals(0, FamilyNews.read(other, envs).seen)
    }

    @Test
    fun theKeyComesOnlyFromTheBoatAppsLink() {
        val raw = sealed["link"]!!.jsonPrimitive.content.substringAfter("#join=").substringBefore('&')
        assertEquals(key, FamilyKey.from("Tap this to link your Swan’s Island Boat app with mine: https://hectrvictorious.github.io/swans-island-boat/#join=$raw"))
        assertEquals(key, FamilyKey.from("https://hectrvictorious.github.io/swans-island-boat/%23join%3D$raw"))
        assertEquals(key, FamilyKey.from("  $raw\n"))
        assertNull(FamilyKey.from("https://hectrvictorious.github.io/the-landing/#join=$raw"))
        assertNull(FamilyKey.from("https://hectrvictorious.github.io/swans-island-boat/#join=${raw.drop(1)}"))
        assertNull(FamilyKey.from("https://hectrvictorious.github.io/swans-island-boat/"))
        // And The Landing doesn't take the boat app's link for its own.
        assertNull(LandingKey.from(sealed["link"]!!.jsonPrimitive.content))
        assertFalse(key.toString().contains(raw))
    }

    @Test
    fun theFamilysNewsAsTheBoatAppDerivesIt() {
        val k = Sealer()
        val day = "2026-12-19"
        fun rows(cars: Int) = """[{"sec":"bh","t":855,"to":"si","truck":0,"cars":$cars,"full":false}]"""
        val list = listOf(
            // A trip planned, then changed; a late copy of the first version, sent again, doesn't undo the change.
            k.seal("t", """{"tid":"a","date":"$day","from":"bh","t":855,"who":"Josh","car":true,"at":1000}""", ts = 1000),
            k.seal("t", """{"tid":"a","date":"$day","from":"si","t":405,"who":"Both","car":false,"back":{"t":855},"at":2000}""", ts = 2000),
            k.seal("t", """{"tid":"a","date":"$day","from":"bh","t":855,"who":"Josh","car":true,"at":1500}""", ts = 9000),
            // Planned and taken back.
            k.seal("t", """{"tid":"b","date":"$day","from":"bh","t":990,"who":"Sarah","at":1100}""", ts = 1100),
            k.seal("t", """{"tid":"b","del":true,"at":1200}""", ts = 1200),
            // A trip from Frenchboro isn't one the boat app keeps.
            k.seal("t", """{"tid":"c","date":"$day","from":"fb","t":510,"who":"Josh","at":1300}""", ts = 1300),
            // The day's counts, read twice; a post the search moved from November doesn't count, one pasted by hand does.
            k.seal("x", """{"date":"$day","rows":${rows(1)},"src":"auto","at":1000}""", ts = 1000),
            k.seal("x", """{"date":"$day","rows":${rows(3)},"src":"auto","at":2000}""", ts = 2000),
            k.seal("x", """{"date":"$day","rows":${rows(4)},"src":"auto","fix":{"from":"2026-11-10"},"at":3000}""", ts = 3000),
            k.seal("x", """{"date":"2026-12-20","rows":${rows(2)},"src":"pasted","fix":{"from":"2026-11-10"},"at":4000}""", ts = 4000),
            k.seal("b", """{"boat":"henrylee","src":"auto","at":1000}""", ts = 1000),
            k.seal("b", """{"boat":"curtis","src":"Sarah","at":2500}""", ts = 2500),
            k.seal("b", """{"boat":"ferry","src":"auto","at":2600}""", ts = 2600),
            k.seal("p", """{"reason":"notyet","at":3500}""", ts = 3500),
        )
        val news = FamilyNews.read(k.key, list)
        assertEquals(14, news.seen)
        assertEquals(12, news.opened)
        assertEquals(listOf(Trip(day, Port.SI, 405, "Both", car = false, res = "", back = 855)), news.trips)
        assertEquals(3, news.reserved(LocalDate.parse(day), Port.BH, 855)!!.cars)
        assertFalse(news.traffic[day]!!.fixed)
        assertEquals(2, news.reserved(LocalDate.parse("2026-12-20"), Port.BH, 855)!!.cars)
        assertTrue(news.traffic["2026-12-20"]!!.fixed)
        // The moved post was still a read of the page; the pasted one wasn't.
        assertEquals(3000, news.lastRead)
        assertEquals("curtis" to 2500L, news.boat to news.boatAt)
        assertEquals("notyet", news.problem)
    }

    @Test
    fun whetherAMovedPostCouldMeanTheDay() {
        assertTrue(FamilyNews.couldMean("2026-12-18", null, "2026-12-19"))
        assertTrue(FamilyNews.couldMean("2026-12-20", null, "2026-12-19"))
        assertFalse(FamilyNews.couldMean("2026-12-17", null, "2026-12-19"))
        assertFalse(FamilyNews.couldMean("2026-11-10", null, "2026-12-19"))
        assertTrue(FamilyNews.couldMean("2026-01-03", null, "2027-01-03"))
        assertFalse(FamilyNews.couldMean("2026-02-03", null, "2027-02-03"))
        assertTrue(FamilyNews.couldMean(null, "12/1926 Ferry Reservations", "2026-12-19"))
        assertFalse(FamilyNews.couldMean(null, "11/10/26 Ferry Reservations", "2026-12-19"))
        assertFalse(FamilyNews.couldMean(null, "Ferry Reservations", "2026-12-19"))
    }
}

/** Seals as the boat app does, under a test key. */
class Sealer(raw: String = "Q".repeat(42) + "A") {
    val key = FamilyKey.from(raw)!!
    private val bytes = Base64.getUrlDecoder().decode(raw)
    private var n = 0

    fun seal(k: String, payload: String, ts: Long, id: String = "id" + (++n).toString().padStart(8, '0')): JsonObject {
        val fp = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(8)
        val iv = ByteArray(12) { (it + n).toByte() }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(bytes, "AES"), GCMParameterSpec(128, iv))
        cipher.updateAAD("v1|$fp|$id|$k|$ts".toByteArray())
        val ct = cipher.doFinal(payload.toByteArray())
        fun b64(b: ByteArray) = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
        return Json.parseToJsonElement("""{"v":1,"fp":"$fp","id":"$id","k":"$k","ts":$ts,"iv":"${b64(iv)}","ct":"${b64(ct)}"}""").jsonObject
    }
}
