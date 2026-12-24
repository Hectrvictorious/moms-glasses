package com.hectrvictorious.rehearse.boat

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

// The weather for the crossing, as the boat app reads it: its site's conditions.json (the NWS marine forecast and
// alerts, the hourly forecast and grid, NOAA tides, New England 511), refreshed every half hour, and its five-level
// ride rating for a 130-foot ferry on a six-mile crossing (rideAt, parseMarine and rideTier in its page).

/** What the boat app's site says about the weather and the ferry's notices. */
class Conditions private constructor(
    val generatedAt: Instant?,
    private val marineUpdated: Instant?,
    private val periods: List<Pair<String, String>>,
    private val alerts: List<Alert>,
    private val hourly: List<Hourly>,
    private val grid: List<GridHour>,
    /** The ferry's notices on New England 511, Swan's Island's routes first. */
    val notices: List<Notice>,
) {
    class Alert(val event: String, val onset: Instant?, val ends: Instant?)
    private class Hourly(val t: Instant, val windKt: Int?, val dir: Double?)
    private class GridHour(val h: Long, val w: Double?, val g: Double?, val d: Double?, val x: String?)

    /** A 511 route: its status and notices. [bad]: closed, cancelled or suspended. */
    class Notice(val route: String, val status: String, val texts: List<String>, val bad: Boolean)

    private class Window(val name: String, val text: String, val start: Long, val end: Long)

    /** The marine forecast's periods laid end to end from the issue time: day periods end at 6 PM, night ones at 6 AM. */
    private val windows: List<Window> by lazy {
        var cur = (marineUpdated ?: Instant.now()).toEpochMilli()
        periods.map { (name, text) ->
            val end = nextBoundary(cur, if (NIGHT.containsMatchIn(name)) 6 else 18)
            Window(name, text, cur, end).also { cur = end }
        }
    }

    /** The ride on a boat leaving at [at], as the boat app rates it; null more than 75 hours out or with nothing known. */
    fun rideAt(at: Instant, now: Instant = Instant.now()): Ride? {
        val t = at.toEpochMilli()
        val ahead = (t - now.toEpochMilli()) / 3.6e6
        if (ahead < -1.5 || ahead > 75) return null
        val hour = Math.floorDiv(t, 3_600_000L)
        val g = grid.filter { abs(it.h - hour) <= 1 }.minByOrNull { abs(it.h - hour) }
        val h = hourly.firstOrNull { it.t.toEpochMilli() <= t && t < it.t.toEpochMilli() + 3_600_000L }
        val window = windows.firstOrNull { it.start <= t && t < it.end }
        val marine = window?.text?.let(::parseMarine)
        if (g == null && h?.windKt == null && marine == null) return null
        val s = listOfNotNull(g?.w, h?.windKt?.toDouble(), marine?.lo?.toDouble()).maxOrNull()
        val gust = listOfNotNull(g?.g, marine?.gust?.toDouble()).maxOrNull()
        val dir = g?.d ?: h?.dir ?: marine?.dirs?.firstOrNull()
        val inEffect = alerts.filter { (it.onset == null || it.onset.toEpochMilli() <= t) && (it.ends == null || it.ends.toEpochMilli() > t) }
        val tier = rideTier(s, gust, marine?.seasMid, dir, inEffect.map { it.event })
        return Ride(
            tier = tier.first,
            south = tier.second,
            windKt = s?.roundToInt(),
            gustKt = gust?.roundToInt(),
            dir = dir,
            seasLo = marine?.seasLo,
            seasHi = marine?.seasHi,
            alerts = inEffect.map { it.event }.filter { it.isNotBlank() }.distinct(),
            fog = marine?.fog == true || g?.x?.contains("fog", ignoreCase = true) == true || inEffect.any { it.event.contains("fog", ignoreCase = true) },
            spray = marine?.spray == true || inEffect.any { it.event.contains("freezing spray", ignoreCase = true) },
            period = window?.name,
        )
    }

    companion object {
        private val ET: ZoneId = ZoneId.of("America/New_York")
        private val NIGHT = Regex("night|tonight|overnight", RegexOption.IGNORE_CASE)
        private val COMPASS = listOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")

        /** The routes between Swan's Island and Bass Harbor on 511. */
        private val OURS = setOf("2971", "2972")

        fun compass(deg: Double): String = COMPASS[(((deg % 360) + 360) % 360 / 22.5).roundToInt() % 16]

        fun degrees(name: String?): Double? = COMPASS.indexOf(name).takeIf { it >= 0 }?.let { it * 22.5 }

        /** The first [hour] o'clock in Maine after [ms]. */
        internal fun nextBoundary(ms: Long, hour: Int): Long {
            val now = Instant.ofEpochMilli(ms).atZone(ET)
            var at = now.toLocalDate().atTime(hour, 0).atZone(ET)
            if (!at.toInstant().isAfter(now.toInstant())) at = now.toLocalDate().plusDays(1).atTime(hour, 0).atZone(ET)
            return at.toInstant().toEpochMilli()
        }

        /** A departure on [date] at minute [min], Maine time. */
        fun at(date: LocalDate, min: Int): Instant = date.atTime(min / 60, min % 60).atZone(ET).toInstant()

        fun parse(json: JsonElement): Conditions? {
            val o = json as? JsonObject ?: return null
            val marine = o["marine"] as? JsonObject
            return Conditions(
                generatedAt = time(o.str("generatedAt")),
                marineUpdated = time(marine?.str("updated")),
                periods = marine.list("periods").map { it.str("name").orEmpty() to it.str("text").orEmpty() },
                alerts = o.list("alerts").map { Alert(it.str("event").orEmpty(), time(it.str("onset")), time(it.str("ends"))) },
                hourly = o.list("hourly").mapNotNull { x ->
                    val t = time(x.str("t")) ?: return@mapNotNull null
                    val mph = Regex("\\d+").findAll(x.str("wind").orEmpty()).map { it.value.toInt() }.maxOrNull()
                    Hourly(t, mph?.let { (it / 1.15078).roundToInt() }, degrees(x.str("dir")))
                },
                grid = o.list("grid").mapNotNull { r ->
                    val h = (r["h"] as? JsonPrimitive)?.longOrNull ?: return@mapNotNull null
                    GridHour(h, r.num("w"), r.num("g"), r.num("d"), r.str("x"))
                },
                notices = o.list("ferry511").filter { it.str("id") in OURS }.map { f ->
                    val texts = (f["notices"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(String::isNotBlank) }
                    val status = f.str("status").orEmpty()
                    val icon = f.str("icon").orEmpty()
                    Notice(
                        route = f.str("route").orEmpty(),
                        status = status,
                        texts = if (texts.isEmpty() && icon.isNotEmpty() && icon != "green") listOf("A notice is flagged on New England 511 with no text. Check the terminal before you go.") else texts,
                        bad = Regex("clos|cancel|suspend", RegexOption.IGNORE_CASE).containsMatchIn("$status ${texts.joinToString(" ")}") || (icon == "red" && texts.isEmpty()),
                    )
                }.filter { it.texts.isNotEmpty() },
            )
        }

        private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.num(k: String): Double? = (this[k] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull
        private fun JsonObject?.list(k: String): List<JsonObject> = (this?.get(k) as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
        private fun time(s: String?): Instant? = s?.let {
            try {
                OffsetDateTime.parse(it).toInstant()
            } catch (x: DateTimeParseException) {
                null
            }
        }
    }
}

/** The ride on one boat. [tier] 1 to 5, as the boat app's chips: Calm, Easy crossing, Choppy, Rough, May cancel. */
data class Ride(
    val tier: Int,
    val south: Boolean,
    val windKt: Int?,
    val gustKt: Int?,
    val dir: Double?,
    val seasLo: Int?,
    val seasHi: Int?,
    val alerts: List<String>,
    val fog: Boolean,
    val spray: Boolean,
    val period: String?,
) {
    val chip: String get() = CHIPS[tier]

    /** "SW 12 kt, gusts 20". */
    val wind: String get() = windKt?.let { s ->
        (dir?.let { Conditions.compass(it) + " " } ?: "") + "$s kt" + (gustKt?.takeIf { it >= s + 5 }?.let { ", gusts $it" } ?: "")
    } ?: ""

    /** "1–2 ft". */
    val seas: String get() = when {
        seasHi == null -> ""
        seasLo == seasHi -> "$seasHi ft"
        else -> "$seasLo–$seasHi ft"
    }

    companion object {
        val CHIPS = listOf("", "Calm", "Easy crossing", "Choppy", "Rough", "May cancel")
    }
}

/** A marine forecast sentence read: wind, gusts and seas, the directions named, fog and freezing spray. */
data class Marine(
    val lo: Int?, val hi: Int?, val gust: Int?,
    val seasLo: Int?, val seasHi: Int?, val seasMid: Double?,
    val dirs: List<Double>, val fog: Boolean, val spray: Boolean,
)

private val DIRS = mapOf(
    "N" to 0.0, "NNE" to 22.5, "NE" to 45.0, "ENE" to 67.5, "E" to 90.0, "ESE" to 112.5, "SE" to 135.0, "SSE" to 157.5,
    "S" to 180.0, "SSW" to 202.5, "SW" to 225.0, "WSW" to 247.5, "W" to 270.0, "WNW" to 292.5, "NW" to 315.0, "NNW" to 337.5,
)
private val WIND = Regex("(\\d+)\\s*(?:to\\s*(\\d+)\\s*)?kt\\b", RegexOption.IGNORE_CASE)
private val GUST_BEFORE = Regex("gusts?\\s*(?:up\\s*)?(?:to\\s*)?$", RegexOption.IGNORE_CASE)
private val LESS_BEFORE = Regex("less than\\s*$", RegexOption.IGNORE_CASE)
private val SEAS = Regex("(?:seas?|waves?)\\s+(?:around\\s+|near\\s+|less than\\s+|up to\\s+)?(\\d+)(?:\\s*(?:to|-)\\s*(\\d+))?\\s*(?:ft|feet|foot)\\b", RegexOption.IGNORE_CASE)
private val BUILDING = Regex("(?:building|subsiding|increasing|decreasing)\\s+to\\s+(\\d+)(?:\\s*(?:to|-)\\s*(\\d+))?\\s*(?:ft|feet|foot)\\b", RegexOption.IGNORE_CASE)
private val DIR = Regex("\\b(NNE|NE|ENE|ESE|SE|SSE|SSW|SW|WSW|WNW|NW|NNW|N|E|S|W)\\s+(?:winds?\\s+)?(?:\\d|around|less|up)")

fun parseMarine(text: String): Marine {
    val t = text.replace(Regex("\\s*Wave Detail:.*$", RegexOption.IGNORE_CASE), "")
    var lo: Int? = null
    var hi: Int? = null
    var gust: Int? = null
    for (m in WIND.findAll(t)) {
        val a = m.groupValues[1].toInt()
        val b = m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: a
        val before = t.substring(maxOf(0, m.range.first - 18), m.range.first)
        when {
            GUST_BEFORE.containsMatchIn(before) -> gust = maxOf(gust ?: 0, b)
            LESS_BEFORE.containsMatchIn(before) -> { lo = maxOf(lo ?: 0, 0); hi = maxOf(hi ?: 0, a - 1) }
            else -> { lo = maxOf(lo ?: 0, a); hi = maxOf(hi ?: 0, b) }
        }
    }
    var seasLo: Int? = null
    var seasHi: Int? = null
    var seasMid: Double? = null
    for (m in SEAS.findAll(t) + BUILDING.findAll(t)) {
        val a = m.groupValues[1].toInt()
        val b = m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: a
        seasLo = maxOf(seasLo ?: 0, a)
        seasHi = maxOf(seasHi ?: 0, b)
        seasMid = maxOf(seasMid ?: 0.0, (a + b) / 2.0)
    }
    return Marine(
        lo, hi, gust, seasLo, seasHi, seasMid,
        dirs = DIR.findAll(t).map { DIRS.getValue(it.groupValues[1]) }.toList(),
        fog = Regex("\\bfog\\b", RegexOption.IGNORE_CASE).containsMatchIn(t),
        spray = Regex("freezing spray", RegexOption.IGNORE_CASE).containsMatchIn(t),
    )
}

/**
 * The boat app's five-level ride rating: seas set the motion, sustained wind builds the chop, gusts matter when strong,
 * and a southerly has the long reach across open water. Marine alerts at sailing time raise it. The tier, and whether
 * the southerly raised it.
 */
fun rideTier(s: Double?, g: Double?, seasMid: Double?, dir: Double?, alerts: List<String>): Pair<Int, Boolean> {
    val tS = if (s == null) 1 else if (s < 8) 1 else if (s < 13) 2 else if (s < 19) 3 else if (s < 27) 4 else 5
    val tG = if (g == null) 1 else if (g < 18) 1 else if (g < 24) 2 else if (g < 32) 3 else if (g < 42) 4 else 5
    val tW = if (seasMid == null) 1 else if (seasMid <= 1.25) 1 else if (seasMid <= 2.5) 2 else if (seasMid <= 3.5) 3 else if (seasMid < 6.5) 4 else 5
    var tier = maxOf(tS, tG, tW)
    var south = false
    if (dir != null && dir >= 135 && dir <= 248 && s != null && s >= 15 && (seasMid == null || seasMid >= 3) && tier < 4) {
        tier++
        south = true
    }
    for (a in alerts) {
        val e = a.lowercase()
        if (Regex("gale|storm|hurricane|hazardous seas").containsMatchIn(e)) tier = 5
        else if (Regex("small craft|special marine").containsMatchIn(e)) tier = maxOf(tier, 4)
    }
    return tier to south
}
