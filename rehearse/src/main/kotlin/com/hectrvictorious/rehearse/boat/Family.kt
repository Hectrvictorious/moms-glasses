package com.hectrvictorious.rehearse.boat

import java.net.URLDecoder
import java.security.MessageDigest
import java.time.LocalDate
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

// What Josh and Sarah share through the boat app (its "Shared data" in site/index.html): planned trips, the car
// reservation counts from the island's daily Facebook post, which boat is running, and a problem the daily check hit.
// Each message is sealed with AES-GCM under the family key from the family link (after #join=), its clear fields bound
// in as additional data. They come from the relay (ntfy.sh) and from the archive the boat app's site keeps.

/** The boat app's family key: 32 bytes, 43 base64url letters in the family link. */
class FamilyKey private constructor(val raw: String, private val bytes: ByteArray) {
    /** Names the key in every message, so one sealed with another key is passed over. */
    val fp: String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }.take(8)

    /** The message's payload, or null when it isn't this family's or doesn't open. */
    fun open(env: JsonObject): JsonObject? = runCatching {
        if ((env["v"] as? JsonPrimitive)?.intOrNull != 1 || env.str("fp") != fp) return null
        val id = env.str("id") ?: return null
        val k = env.str("k") ?: return null
        val ts = (env["ts"] as? JsonPrimitive)?.longOrNull ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(bytes, "AES"), GCMParameterSpec(128, b64d(env.str("iv") ?: return null)))
        cipher.updateAAD("v1|$fp|$id|$k|$ts".toByteArray())
        Json.parseToJsonElement(String(cipher.doFinal(b64d(env.str("ct") ?: return null)), Charsets.UTF_8)) as? JsonObject
    }.getOrNull()

    override fun equals(other: Any?): Boolean = other is FamilyKey && other.raw == raw

    override fun hashCode(): Int = raw.hashCode()

    // Never the key itself, so it can't reach a log by accident.
    override fun toString(): String = "FamilyKey($fp)"

    companion object {
        private val IN_LINK = Regex("[#&]join=([A-Za-z0-9_-]{43})(?![A-Za-z0-9_-])")
        private val ALONE = Regex("^\\s*([A-Za-z0-9_-]{43})\\s*$")

        /** The key in the boat app's family link, or the key on its own; null for anything else, The Landing's link too. */
        fun from(text: String): FamilyKey? {
            val s = runCatching { URLDecoder.decode(text, "UTF-8") }.getOrDefault(text)
            val raw = if ("://" in s) IN_LINK.find(s)?.takeIf { "swans-island-boat" in s }?.groupValues?.get(1) else ALONE.find(s)?.groupValues?.get(1)
            val bytes = raw?.let { runCatching { b64d(it) }.getOrNull() } ?: return null
            return if (bytes.size == 32) FamilyKey(raw, bytes) else null
        }

        internal fun b64d(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trimEnd('='))
    }
}

/** A trip one of them planned: who goes, from where and when, with a car or walking on, the boat back. */
data class Trip(val date: String, val from: Port, val t: Int, val who: String, val car: Boolean, val res: String, val back: Int?)

/** A sailing's line in the island's traffic post: cars reserved (4 make it full) and feet of truck. */
data class Reserved(val from: Port, val t: Int, val cars: Int, val truck: Int, val full: Boolean)

/** One day's traffic post. [fix]: the boat app moved it from the day its heading states. */
data class Traffic(val date: String, val rows: List<Reserved>, val at: Long, val fixed: Boolean)

/** What the family's messages say now. */
data class FamilyNews(
    val trips: List<Trip> = emptyList(),
    val traffic: Map<String, Traffic> = emptyMap(),
    /** The boat on the run (henrylee, philbrook, curtis) and when they heard. */
    val boat: String? = null,
    val boatAt: Long = 0,
    /** The daily check's last problem (signin, notyet, notfound, blocked, error) and when, and its last good read. */
    val problem: String? = null,
    val problemAt: Long = 0,
    val lastRead: Long = 0,
    /** How many of the family's messages there were, and how many opened as the boat app's. */
    val seen: Int = 0,
    val opened: Int = 0,
) {
    fun reserved(date: LocalDate, from: Port, t: Int): Reserved? = traffic[date.toString()]?.rows?.firstOrNull { it.from == from && it.t == t }

    fun tripsOn(date: LocalDate): List<Trip> = trips.filter { it.date == date.toString() }

    companion object {
        val BOATS = mapOf("henrylee" to "the Henry Lee", "philbrook" to "the Philbrook", "curtis" to "the Governor Curtis")

        /** The messages in [envs] that [key] opens, read as the boat app reads them (its derive). */
        fun read(key: FamilyKey, envs: Collection<JsonObject>): FamilyNews {
            class Event(val k: String, val ts: Long, val p: JsonObject) {
                val at: Long get() = (p["at"] as? JsonPrimitive)?.doubleOrNull?.toLong()?.takeIf { it > 0 } ?: ts
            }
            val mine = envs.filter { it.str("fp") == key.fp }
            val events = mine.distinctBy { it.str("id") }.mapNotNull { env ->
                val k = env.str("k") ?: return@mapNotNull null
                val p = key.open(env)?.takeIf { valid(k, it) } ?: return@mapNotNull null
                Event(k, (env["ts"] as? JsonPrimitive)?.longOrNull ?: 0, p)
            }.sortedBy { it.at }
            val trips = LinkedHashMap<String, Trip?>()
            val tripAt = HashMap<String, Long>()
            val traffic = HashMap<String, Traffic>()
            var news = FamilyNews(seen = mine.size, opened = events.size)
            for (e in events) {
                val p = e.p
                when (e.k) {
                    "t" -> {
                        val tid = p.str("tid")!!
                        if ((tripAt[tid] ?: Long.MIN_VALUE) <= e.at) {
                            tripAt[tid] = e.at
                            trips[tid] = if ((p["del"] as? JsonPrimitive)?.booleanOrNull == true) null else trip(p)
                        }
                    }
                    "x" -> {
                        val pasted = p.str("src") == "pasted"
                        if (!pasted) news = news.copy(lastRead = maxOf(news.lastRead, e.at))
                        val date = p.str("date")!!
                        val fix = p["fix"] as? JsonObject
                        // A move the heading can't explain doesn't count (an old post the search turned up, before Dec 18).
                        if (fix != null && !pasted && !couldMean(fix.str("from"), fix.str("stated") ?: p.str("label"), date)) continue
                        if ((traffic[date]?.at ?: Long.MIN_VALUE) <= e.at) {
                            traffic[date] = Traffic(date, (p["rows"] as JsonArray).mapNotNull { row(it) }, e.at, fix != null)
                        }
                    }
                    "b" -> if (news.boatAt <= e.at) news = news.copy(boat = p.str("boat"), boatAt = e.at)
                    "p" -> if (news.problemAt <= e.at) news = news.copy(problem = p.str("reason"), problemAt = e.at)
                }
            }
            return news.copy(trips = trips.values.filterNotNull(), traffic = traffic)
        }

        private fun trip(p: JsonObject): Trip? {
            val from = Port.entries.firstOrNull { it.id == p.str("from") } ?: return null
            return Trip(
                date = p.str("date") ?: return null,
                from = from,
                t = (p["t"] as? JsonPrimitive)?.intOrNull ?: return null,
                who = p.str("who").orEmpty(),
                car = (p["car"] as? JsonPrimitive)?.booleanOrNull == true,
                res = p.str("res").orEmpty(),
                back = ((p["back"] as? JsonObject)?.get("t") as? JsonPrimitive)?.intOrNull,
            )
        }

        private fun row(e: JsonElement): Reserved? {
            val r = e as? JsonObject ?: return null
            val from = Port.entries.firstOrNull { it.id == r.str("sec") } ?: return null
            val t = (r["t"] as? JsonPrimitive)?.intOrNull ?: return null
            fun n(k: String) = (r[k] as? JsonPrimitive)?.doubleOrNull?.toInt() ?: 0
            return Reserved(from, t, n("cars"), n("truck"), (r["full"] as? JsonPrimitive)?.booleanOrNull == true)
        }

        private val YMD = Regex("^\\d{4}-\\d\\d-\\d\\d$")

        // The shapes the boat app takes (its validP), for the kinds read here.
        private fun valid(k: String, p: JsonObject): Boolean = when (k) {
            "t" -> p.str("tid")?.let { it.length < 40 } == true &&
                ((p["del"] as? JsonPrimitive)?.booleanOrNull == true ||
                    (YMD.matches(p.str("date").orEmpty()) && p.str("from") in setOf("si", "bh") && (p["t"] as? JsonPrimitive)?.intOrNull != null))
            "x" -> YMD.matches(p.str("date").orEmpty()) && (p["rows"] as? JsonArray)?.let { it.size < 80 } == true
            "b" -> p.str("boat") in BOATS
            "p" -> p.str("reason") != null
            else -> false
        }

        /**
         * Could a post whose heading states the date [from] (null when garbled: then [head] is its text) mean [key]? A day
         * either side, or in January the same day with last year's year; a garbled date, a day of its month in its digits.
         */
        fun couldMean(from: String?, head: String?, key: String): Boolean {
            val day = LocalDate.parse(key)
            if (from != null) {
                val f = runCatching { LocalDate.parse(from) }.getOrNull() ?: return false
                if (kotlin.math.abs(f.toEpochDay() - day.toEpochDay()) <= 1) return true
                return day.monthValue == 1 && f.monthValue == 1 && f.dayOfMonth == day.dayOfMonth && f.year == day.year - 1
            }
            val loose = Regex("(1[0-2]|0?[1-9])\\s*/\\s*(\\d{1,8})").find(head.orEmpty()) ?: return false
            return loose.groupValues[1].toInt() == day.monthValue && day.dayOfMonth.toString() in loose.groupValues[2]
        }
    }
}

private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
