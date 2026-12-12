package com.hectrvictorious.rehearse.landing

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

// Today's page of The Landing, read the way its own page reads it (site/page.js): the day's list, its reminders and
// the one thing, on the owner's clock (Eastern). And the writes a tick makes, the same ones the page makes, which the
// morning pass checks against its list of what a tap may change (tools/landing_sync.py, check_op).

/** One line Josh can tick: [key] says what it is ("i" a line of the day's list, "r" a reminder, "p" one still being filed). */
data class Item(
    val key: String,
    val title: String,
    val time: String,
    val note: String,
    val done: Boolean,
    val tickable: Boolean,
)

/** The day's one thing: what the page puts first. */
data class OneThing(val title: String, val firstStep: String, val minutes: String, val itemKey: String?, val done: Boolean)

/** A page of The Landing: the newest day's, [isToday] when it is today's. */
data class Today(
    val date: String,
    val isToday: Boolean,
    val name: String,
    val items: List<Item>,
    val reminders: List<Item>,
    val one: OneThing?,
    val asOf: String,
) {
    /** Everything that can be ticked: the reminders first, as the page shows them, then the list. */
    val all: List<Item> get() = reminders + items.filter { it.tickable }

    /** What is still to do. */
    val left: List<Item> get() = all.filter { !it.done }

    fun find(key: String): Item? = all.firstOrNull { it.key == key }

    /** The next thing on the clock that isn't done, from a quarter of an hour ago on. */
    fun next(nowMs: Long): Item? {
        val now = Landing.clockNow(nowMs)
        return left.mapNotNull { item -> Landing.clockOf(item.time)?.let { item to it } }
            .filter { (_, at) -> at > now - 0.25 }
            .minByOrNull { (_, at) -> at }?.first
    }
}

/** A write the page would make: what the device saves, seals and sends. */
data class Write(val w: String, val p: String, val d: JsonObject?)

object Landing {
    val ZONE: ZoneId = ZoneId.of("America/New_York")
    private val YMD = Regex("^\\d{4}-\\d{2}-\\d{2}$")
    private val ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

    /** The day it is for the owner. */
    fun ymd(ms: Long): String = Instant.ofEpochMilli(ms).atZone(ZONE).toLocalDate().toString()

    /** A moment as JavaScript writes one: 2026-12-12T15:04:05.123Z. */
    fun iso(ms: Long): String = ISO.format(Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.MILLIS))

    /** The owner's clock as a number: 13.25 is a quarter past one in the afternoon. */
    fun clockNow(ms: Long): Double = Instant.ofEpochMilli(ms).atZone(ZONE).let { it.hour + it.minute / 60.0 }

    /** "3:00 PM" as 15.0, as the page reads a time; null for a time of day such as "morning". 24-hour "15:00" too. */
    fun clockOf(text: String): Double? {
        Regex("(\\d{1,2})(?::(\\d{2}))?\\s*([AaPp])\\.?[Mm]").find(text)?.let { m ->
            var h = m.groupValues[1].toInt() % 12
            if (m.groupValues[3].equals("p", ignoreCase = true)) h += 12
            return h + (m.groupValues[2].toIntOrNull() ?: 0) / 60.0
        }
        return Regex("^(\\d{1,2}):(\\d{2})$").find(text.trim())?.let { m -> (m.groupValues[1].toInt() % 24) + m.groupValues[2].toInt() / 60.0 }
    }

    /** "15:00" as "3:00 PM" and "morning" as "Morning", as the page shows a reminder's time. */
    fun timeText(t: String): String {
        Regex("^(\\d{1,2}):(\\d{2})$").find(t)?.let { m ->
            val h = m.groupValues[1].toInt() % 24
            return "${if (h % 12 == 0) 12 else h % 12}:${m.groupValues[2]} ${if (h < 12) "AM" else "PM"}"
        }
        return when (t.lowercase()) {
            "morning" -> "Morning"
            "afternoon" -> "Afternoon"
            "evening" -> "Evening"
            else -> t
        }
    }

    /** Today's page from the documents a device holds, or null before the first edition. [asOf] is the edition's time. */
    fun today(docs: Map<String, JsonObject>, nowMs: Long, asOf: String = ""): Today? {
        val t = ymd(nowMs)
        // The page opens on the newest day it has, which is yesterday's until the morning's edition comes.
        val d = docs.filterKeys { it.startsWith("days/") }.values.filter { YMD.matches(it.str("date")) }.maxByOrNull { it.str("date") } ?: return null
        val date = d.str("date")
        val loops = docs.filterKeys { it.startsWith("loops/") }.mapKeys { it.key.removePrefix("loops/") }
        val ticks = d["ticks"] as? JsonObject
        val lines = (d["today"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.filter { it.str("title").isNotBlank() }
        val items = lines.map {
            val id = it.str("id")
            val loop = it.str("loopId").takeIf { l -> l.isNotEmpty() }?.let(loops::get)
            val kind = it.str("kind")
            Item(
                key = "i/$id",
                title = it.str("title"),
                time = it.str("time"),
                note = it.str("note"),
                done = if (loop != null) loop.str("status") == "done" else ticked(ticks?.get(id)),
                tickable = kind != "event" && kind != "holiday" && id.isNotEmpty(),
            )
        }
        // A reminder the day's list already carries shows there, not twice.
        val listed = if (date == t) lines.map { it.str("loopId") }.filter(String::isNotEmpty).toSet() else emptySet()
        val reminders = reminders(docs, loops, t).filter { r -> !(r.key.startsWith("r/") && r.key.removePrefix("r/") in listed) }
        val one = (d["oneThing"] as? JsonObject)?.takeIf { it.str("title").isNotBlank() }?.let { o ->
            val loopId = o.str("loopId")
            val line = lines.firstOrNull { loopId.isNotEmpty() && it.str("loopId") == loopId }
            OneThing(
                title = o.str("title"),
                firstStep = o.str("firstStep"),
                minutes = o.str("minutes"),
                itemKey = line?.let { "i/" + it.str("id") },
                done = loopId.isNotEmpty() && loops[loopId]?.str("status") == "done",
            )
        }
        return Today(date, date == t, d.str("nameTheDay"), items, reminders, one, asOf)
    }

    /** A tick in the day's ticks, as the page reads one: a time when it was ticked; false, empty or nothing when not. */
    private fun ticked(v: JsonElement?): Boolean = when (v) {
        null, is kotlinx.serialization.json.JsonNull -> false
        is JsonPrimitive -> if (v.isString) v.content.isNotEmpty() else v.content != "false" && v.content.toDoubleOrNull() != 0.0
        else -> true
    }

    private class Reminder(val item: Item, val on: String, val time: String, val rep: String)

    /**
     * Today's reminders: due today, or a one-time one still open from an earlier day. The filed ones are tasks of kind
     * "reminder"; one added since the last pass still waits in the inbox.
     */
    private fun reminders(docs: Map<String, JsonObject>, loops: Map<String, JsonObject>, t: String): List<Item> {
        val out = mutableListOf<Reminder>()
        loops.forEach { (id, l) ->
            val due = l.str("due")
            val status = l.str("status")
            if (l.str("kind") != "reminder" || l.str("title").isBlank() || !YMD.matches(due) || (status != "open" && status != "done")) return@forEach
            val rep = l.str("repeat")
            val on = nextOn(due, rep, t)
            val doneDay = if (status == "done") dayOf(l.str("doneAt")).ifEmpty { t } else ""
            val done = doneDay.isNotEmpty() && (rep.isEmpty() || doneDay >= on)
            out += Reminder(Item("r/$id", l.str("title"), timeText(l.str("time")), "", done, true), on, l.str("time"), rep)
        }
        val inbox = docs.filterKeys { it.startsWith("inbox/") }.mapKeys { it.key.removePrefix("inbox/") }
        inbox.filter { (_, x) -> x.str("ref") == "add/reminder" && x["deleted"] == null }.forEach { (id, x) ->
            val v = runCatching { Json.parseToJsonElement(x.str("value")) as? JsonObject }.getOrNull() ?: return@forEach
            val rep = v.str("repeat").takeIf { it in REPEATS }.orEmpty()
            val title = v.str("t").trim()
            val due = v.str("due")
            if (title.isEmpty() || !YMD.matches(due)) return@forEach
            val on = nextOn(due, rep, t)
            val doneDay = inbox.values.filter { it.str("ref") == "add/done/$id" }.map { it.str("day").ifEmpty { dayOf(it.str("at")) } }.maxOrNull().orEmpty()
            val done = doneDay.isNotEmpty() && (rep.isEmpty() || doneDay >= on)
            out += Reminder(Item("p/$id", title, timeText(v.str("time")), "", done, true), on, v.str("time"), rep)
        }
        return out.filter { it.on == t || (it.on < t && it.rep.isEmpty() && !it.item.done) }
            .sortedWith(compareBy<Reminder>({ it.on }, { timeSort(it.time) }, { it.item.title }))
            .map { it.item }
    }

    private val REPEATS = setOf("", "daily", "weekdays", "weekly", "monthly")

    private fun timeSort(t: String): Double = Regex("^(\\d{1,2}):(\\d{2})$").find(t)?.let { it.groupValues[1].toInt() + it.groupValues[2].toInt() / 60.0 }
        ?: clockOf(t)
        ?: when {
            Regex("morn", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 9.0
            Regex("after", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 14.0
            Regex("even|night", RegexOption.IGNORE_CASE).containsMatchIn(t) -> 19.0
            else -> 24.0
        }

    /** The day a reminder next falls on, on or after [from]. A one-time reminder keeps its own day. */
    fun nextOn(due: String, rep: String, from: String): String {
        if (!YMD.matches(due)) return ""
        if (rep.isEmpty() || due >= from) return due
        val f = LocalDate.parse(from)
        return when (rep) {
            "daily" -> from
            "weekdays" -> generateSequence(f) { it.plusDays(1) }.first { it.dayOfWeek.value < 6 }.toString()
            "weekly" -> {
                val d = LocalDate.parse(due)
                val days = ChronoUnit.DAYS.between(d, f)
                d.plusDays((days + 6) / 7 * 7).toString()
            }
            "monthly" -> {
                val want = due.substring(8).toInt()
                var y = f.year
                var m = f.monthValue
                repeat(3) {
                    val last = LocalDate.of(y, m, 1).lengthOfMonth()
                    val d = LocalDate.of(y, m, minOf(want, last)).toString()
                    if (d >= from) return d
                    m++
                    if (m > 12) { m = 1; y++ }
                }
                due
            }
            else -> due
        }
    }

    private fun dayOf(iso: String): String = runCatching { ymd(Instant.parse(iso).toEpochMilli()) }.getOrDefault("")

    /**
     * The writes that mark [key] done (or, with [done] false, not done), as the page's own buttons make them: a task
     * or a filed reminder changes its status, a line of the day's list gets a tick, and a reminder still being filed
     * gets a note saying it was done. Empty when [key] names nothing on [today], or it is already that way.
     */
    fun tick(docs: Map<String, JsonObject>, today: Today, key: String, done: Boolean, nowMs: Long): List<Write> {
        val item = today.find(key) ?: return emptyList()
        if (item.done == done) return emptyList()
        val now = iso(nowMs)
        val (kind, id) = key.split('/', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        fun loopWrite(loopId: String): Write {
            val fields = when {
                done -> listOf("status" to "done", "doneAt" to now, "doneVia" to "glasses")
                // Back on the list, as the page's Undo puts a task back: a day it was set down for goes too.
                kind == "i" -> listOf("status" to "open", "doneAt" to "", "snoozeUntil" to "")
                else -> listOf("status" to "open", "doneAt" to "")
            }
            return Write("upd", "loops/$loopId", obj(fields + listOf("updatedAt" to now, "by" to "glasses")))
        }
        return when (kind) {
            "i" -> {
                val line = (docs["days/${today.date}"]?.get("today") as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.firstOrNull { it.str("id") == id }
                    ?: return emptyList()
                val loopId = line.str("loopId")
                if (loopId.isNotEmpty() && docs["loops/$loopId"] != null) return listOf(loopWrite(loopId))
                val tick = Write("upd", "days/${today.date}", JsonObject(mapOf("ticks" to JsonObject(mapOf(id to (if (done) JsonPrimitive(now) else JsonPrimitive(false)))))))
                // The habit being built may be one of the day's lines: ticking that line says yes for the habit too.
                val habit = if (done && today.date == ymd(nowMs)) building(docs)?.takeIf { (_, h) -> h.str("rhythmId") == id } else null
                val said = (habit?.second?.get("days") as? JsonObject)?.str(today.date)
                if (habit == null || said == "yes") listOf(tick)
                else {
                    val (hid, h) = habit
                    val fields = buildMap<String, JsonElement> {
                        put("days", JsonObject(mapOf(today.date to JsonPrimitive("yes"))))
                        if (said != "no" && (h["miss"] as? JsonObject)?.str(today.date).orEmpty().isNotEmpty()) put("miss", JsonObject(mapOf(today.date to JsonPrimitive(""))))
                        put("updatedAt", JsonPrimitive(now))
                        put("by", JsonPrimitive("glasses"))
                    }
                    listOf(tick, Write("upd", "habits/$hid", JsonObject(fields)))
                }
            }
            "r" -> if (docs["loops/$id"] != null) listOf(loopWrite(id)) else emptyList()
            "p" -> if (done) {
                listOf(Write("set", "inbox/" + rid(15), capture("I finished: ${item.title.take(200)} (a reminder)", "add/done/$id", nowMs)))
            } else {
                docs.filter { (p, d) -> p.startsWith("inbox/") && d.str("ref") == "add/done/$id" }.keys.map { Write("del", it, null) }
            }
            else -> emptyList()
        }
    }

    /** The habit being built, as the page picks it: the newest started, then by name. */
    private fun building(docs: Map<String, JsonObject>): Pair<String, JsonObject>? = docs
        .filter { (p, h) -> p.startsWith("habits/") && h.str("status") == "building" && h.str("deleted") != "true" && (h.str("title").isNotEmpty() || h.str("tiny").isNotEmpty()) }
        .map { (p, h) -> p.removePrefix("habits/") to h }
        .sortedWith(compareByDescending<Pair<String, JsonObject>> { it.second.str("startedOn") }.thenBy { it.first })
        .firstOrNull()

    /** Something new for The Landing in Josh's words, for the next pass to file, as the page's "Something else" sends it. */
    fun add(words: String, nowMs: Long): Write? {
        val text = words.trim().replace(Regex("\\s+"), " ").take(600)
        if (text.isEmpty()) return null
        return Write("set", "inbox/" + rid(15), capture("New for The Landing (said to my glasses): $text", "add/other", nowMs, value = ""))
    }

    private fun capture(text: String, ref: String, nowMs: Long, value: String? = null): JsonObject = JsonObject(
        buildMap {
            put("at", JsonPrimitive(iso(nowMs)))
            put("day", JsonPrimitive(ymd(nowMs)))
            put("handled", JsonPrimitive(false))
            put("kind", JsonPrimitive("capture"))
            put("text", JsonPrimitive(text))
            put("ref", JsonPrimitive(ref))
            if (value != null) put("value", JsonPrimitive(value))
        },
    )

    private fun obj(pairs: List<Pair<String, String>>) = JsonObject(pairs.associate { (k, v) -> k to JsonPrimitive(v) })
}

/** A field as text: a string as it is, a number as written, anything else empty. */
internal fun JsonObject.str(name: String): String = (this[name] as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.contentOrNull.orEmpty()
