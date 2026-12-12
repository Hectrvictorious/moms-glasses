package com.hectrvictorious.rehearse.landing

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

// What this phone holds of The Landing, kept the way its phone app keeps it (site/app.js): the last edition that came
// (the "base"), every tap since, and the sealed taps still waiting to go out. Editions come from the repository's
// editions branch, taps from the other devices through the relay, and the site's sealed copy covers what the relay
// has forgotten. GitHub and the relay only ever see ciphertext.

/** Where editions and taps travel. */
data class Ends(val edition: String, val relay: String, val archive: String) {
    companion object {
        val LIVE = Ends(
            edition = "https://raw.githubusercontent.com/Hectrvictorious/the-landing/editions/edition.json",
            relay = "https://ntfy.sh/",
            archive = "https://hectrvictorious.github.io/the-landing/data/sync.json",
        )
    }
}

/** The network, as the book needs it. */
interface Net {
    /** The body of a GET that answered 200, or null. */
    suspend fun get(url: String): String?

    /** A POST's status, or -1 when it didn't reach the server. */
    suspend fun post(url: String, body: String): Int
}

/** Where the book keeps itself between runs: small named texts. */
interface Shelf {
    fun read(name: String): String?

    fun write(name: String, text: String)

    fun delete(name: String)
}

/** One tap: a write to one document, as every device makes them. [mine] for this phone's own. */
class Op(val id: String, val ts: Long, val w: String, val p: String, val d: JsonObject?, val mine: Boolean = false) {
    fun json(withMine: Boolean = false): JsonObject = JsonObject(
        buildMap {
            put("id", JsonPrimitive(id))
            put("ts", JsonPrimitive(ts))
            put("w", JsonPrimitive(w))
            put("p", JsonPrimitive(p))
            if (d != null) put("d", d)
            if (withMine && mine) put("mine", JsonPrimitive(true))
        },
    )

    companion object {
        /** A tap as another device sent it, checked as the phone app checks one; null for anything else. */
        fun read(o: JsonObject?): Op? {
            o ?: return null
            val id = o.str("id").takeIf { (o["id"] as? JsonPrimitive)?.isString == true && it.length <= 40 } ?: return null
            val ts = (o["ts"] as? JsonPrimitive)?.wholeOrNull() ?: return null
            val w = o.str("w").takeIf { it == "set" || it == "upd" || it == "del" } ?: return null
            val p = o.str("p").takeIf { (o["p"] as? JsonPrimitive)?.isString == true && it.length < 300 } ?: return null
            val d = o["d"] as? JsonObject
            if (w != "del" && d == null) return null
            return Op(id, ts, w, p, if (w == "del") null else d, (o["mine"] as? JsonPrimitive)?.content == "true")
        }
    }
}

/** How the book stands, for the app's screen. */
data class BookStatus(
    val baseAt: String = "",
    val waiting: Int = 0,
    val lastOk: Long = 0,
    val error: String = "",
)

class LandingBook(
    val key: LandingKey,
    private val shelf: Shelf,
    private val net: Net,
    private val ends: Ends = Ends.LIVE,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()

    /** One send at a time: two at once would both send the first tap that waits. */
    private val sending = Mutex()
    private var base: JsonObject? = null
    private var ops = mutableListOf<Op>()
    private var out = mutableListOf<JsonObject>()
    private var seen = mutableMapOf<String, Long>()
    private var lastOk = 0L
    private val parts = mutableMapOf<String, MutableMap<Int, Envelope>>()
    private val bad = mutableSetOf<String>()
    private var refused = 0
    private var backoffUntil = 0L
    private var archived: Set<String>? = null
    private val resent = mutableMapOf<String, Long>()

    private val _docs = MutableStateFlow<Map<String, JsonObject>>(emptyMap())

    /** Every document, as the last edition left it with every tap since applied: what the page would show. */
    val docs: StateFlow<Map<String, JsonObject>> = _docs.asStateFlow()

    private val _status = MutableStateFlow(BookStatus())
    val status: StateFlow<BookStatus> = _status.asStateFlow()

    init {
        base = shelf.read(BASE)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() }?.takeIf(::validBase)
        ops = shelf.read(OPS).let { text -> list(text).mapNotNull { Op.read(it as? JsonObject) }.toMutableList() }
        out = list(shelf.read(OUT)).mapNotNull { it as? JsonObject }.toMutableList()
        seen = (shelf.read(SEEN)?.let { runCatching { Json.parseToJsonElement(it).jsonObject }.getOrNull() } ?: JsonObject(emptyMap()))
            .mapNotNull { (g, v) -> (v as? JsonPrimitive)?.wholeOrNull()?.let { g to it } }.toMap().toMutableMap()
        lastOk = shelf.read(OK)?.toLongOrNull() ?: 0L
        rebuild()
    }

    /** The edition's time, empty before the first. */
    val baseAt: String get() = base?.str("asOf").orEmpty()

    /** Today's page now. */
    fun today(): Today? = Landing.today(_docs.value, clock(), baseAt)

    /**
     * Saves [writes] as this phone's taps: they show at once, then go out sealed. Returns false when there was
     * nothing to write.
     */
    suspend fun write(writes: List<Write>): Boolean {
        if (writes.isEmpty()) return false
        lock.withLock {
            writes.forEach { wr ->
                // Taps apply in time order everywhere. After every tap the phone holds, so a tap here lands after the
                // ones it has seen, even in the same millisecond or with this phone's clock behind another device's.
                val ts = maxOf(clock(), (ops.maxOfOrNull { it.ts } ?: 0L) + 1)
                val op = Op(rid(12), ts, wr.w, wr.p, wr.d, mine = true)
                ops += op
                queue(op)
            }
            rebuild()
            save()
        }
        return true
    }

    /** Fetches what's new (the edition, others' taps, the site's copy) and sends what waits. */
    suspend fun sync() {
        loadEdition()
        poll()
        loadArchive()
        flush()
    }

    /** Sends the taps that wait, until the relay says not now. A tap, a sync and Claude can each start one: they take turns. */
    suspend fun flush() = sending.withLock {
        while (true) {
            val next = lock.withLock {
                if (clock() < backoffUntil) null else out.firstOrNull()
            } ?: break
            val status = net.post(ends.relay + key.topic, next.toString())
            val goOn = lock.withLock {
                when {
                    status == 429 -> {
                        // The relay allows each address so many messages: wait a little longer each time.
                        backoffUntil = clock() + REFUSED_WAIT[minOf(refused, REFUSED_WAIT.size - 1)]
                        refused++
                        false
                    }
                    status < 0 || status >= 500 -> false
                    else -> {
                        refused = 0
                        out.remove(next)
                        save(OUT)
                        true
                    }
                }
            }
            publish()
            if (!goOn) break
        }
    }

    /** When to try sending again, or null when nothing waits. */
    fun retryAt(): Long? = if (out.isEmpty()) null else maxOf(backoffUntil, clock())

    private suspend fun loadEdition() {
        val body = net.get(ends.edition) ?: return
        val events = runCatching { Json.parseToJsonElement(body).jsonObject["events"] as? JsonArray }.getOrNull() ?: return
        ingest(events.mapNotNull { it as? JsonObject }.filter { it.str("k") == "s" })
    }

    private suspend fun poll() {
        val body = net.get(ends.relay + key.topic + "/json?poll=1&since=12h") ?: return
        val envelopes = body.lineSequence().filter { it.isNotBlank() }.mapNotNull { line ->
            runCatching {
                val m = Json.parseToJsonElement(line).jsonObject
                if (m.str("event") == "message") Json.parseToJsonElement(m.str("message")).jsonObject else null
            }.getOrNull()
        }.toList()
        ingest(envelopes)
        lock.withLock {
            lastOk = clock()
            shelf.write(OK, lastOk.toString())
        }
        publish()
    }

    private suspend fun loadArchive() {
        val body = net.get(ends.archive) ?: return
        val events = runCatching { Json.parseToJsonElement(body).jsonObject["events"] as? JsonArray }.getOrNull() ?: return
        val list = events.mapNotNull { it as? JsonObject }
        lock.withLock { archived = list.mapNotNull { it.str("g").takeIf(String::isNotEmpty) }.toSet() }
        ingest(list)
        keepAlive()
    }

    /** A tap of ours the site's copy still lacks three hours on goes out again, so the relay forgetting it loses nothing. */
    private suspend fun keepAlive() = lock.withLock {
        val have = archived ?: return@withLock
        val now = clock()
        var added = false
        for (op in ops) {
            if (!op.mine || now - op.ts < RESEND_MS || op.id in have || (resent[op.id]?.let { now - it < RESEND_MS } == true) ||
                out.any { it.str("g") == op.id }
            ) continue
            resent[op.id] = now
            queue(op)
            added = true
        }
        if (added) save(OUT)
    }

    private fun queue(op: Op) {
        val bytes = op.json().toString().encodeToByteArray()
        Seal.group(key, "o", bytes, op.id, op.ts).forEach { out += it.json() }
    }

    private suspend fun ingest(list: List<JsonObject>) {
        var changed = false
        lock.withLock {
            for (o in list) {
                val e = Envelope.read(o, key) ?: continue
                if (e.g in seen || e.g in bad) continue
                val group = parts.getOrPut(e.g) { mutableMapOf() }
                val first = group.values.firstOrNull()
                if (first != null && (first.n != e.n || first.k != e.k || first.ts != e.ts)) continue
                group[e.i] = e
                if (group.size < e.n) continue
                parts.remove(e.g)
                try {
                    val bytes = Seal.openGroup(key, group.values.toList())
                    if (e.k == "s") {
                        val next = Json.parseToJsonElement(Seal.gunzip(bytes).decodeToString()).jsonObject
                        if (validBase(next) && (base == null || next.str("asOf") > base!!.str("asOf"))) {
                            base = next
                            changed = true
                        }
                    } else {
                        val op = Op.read(Json.parseToJsonElement(bytes.decodeToString()) as? JsonObject)
                        val folded = folded()
                        if (op != null && op.id == e.g && ops.none { it.id == op.id } && op.id !in folded) {
                            ops += Op(op.id, op.ts, op.w, op.p, op.d)
                            changed = true
                        }
                    }
                    seen[e.g] = clock()
                } catch (x: Exception) {
                    bad += e.g
                }
            }
            if (changed) {
                val cut = clock() - SEEN_DAYS * DAY
                seen.entries.removeAll { it.value < cut }
                rebuild()
                save()
            }
        }
        if (changed) publish()
    }

    private fun folded(): Set<String> = (base?.get("folded") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content }.toSet()

    private fun rebuild() {
        val docs = LinkedHashMap<String, JsonObject>()
        (base?.get("docs") as? JsonObject)?.forEach { (p, d) -> (d as? JsonObject)?.let { docs[p] = it } }
        val folded = folded()
        // An edition names the taps it has taken in for about a week; nothing waits longer than two.
        val old = clock() - 14 * DAY
        ops = ops.filter { it.id !in folded && it.ts > old }.sortedWith(compareBy<Op>({ it.ts }, { it.id })).toMutableList()
        ops.forEach { apply(docs, it) }
        _docs.value = docs
        publish()
    }

    private fun publish() {
        _status.value = BookStatus(baseAt, out.size, lastOk, "")
    }

    private fun save(only: String? = null) {
        if (only == null || only == BASE) base?.let { shelf.write(BASE, it.toString()) }
        if (only == null || only == OPS) shelf.write(OPS, JsonArray(ops.map { it.json(withMine = true) }).toString())
        if (only == null || only == OUT) shelf.write(OUT, JsonArray(out).toString())
        if (only == null || only == SEEN) shelf.write(SEEN, JsonObject(seen.mapValues { JsonPrimitive(it.value) }).toString())
    }

    companion object {
        private const val BASE = "base"
        private const val OPS = "ops"
        private const val OUT = "out"
        private const val SEEN = "seen"
        private const val OK = "ok"
        private const val DAY = 86_400_000L
        private const val SEEN_DAYS = 12
        private const val RESEND_MS = 3 * 3_600_000L
        private val REFUSED_WAIT = longArrayOf(20_000, 60_000, 300_000, 600_000)

        /** Forgets everything this phone held of The Landing. */
        fun wipe(shelf: Shelf) = listOf(BASE, OPS, OUT, SEEN, OK).forEach(shelf::delete)

        private fun list(text: String?): JsonArray = text?.let { runCatching { Json.parseToJsonElement(it) as? JsonArray }.getOrNull() } ?: JsonArray(emptyList())

        private fun validBase(b: JsonObject): Boolean =
            (b["sid"] as? JsonPrimitive)?.isString == true && (b["asOf"] as? JsonPrimitive)?.isString == true && b["docs"] is JsonObject &&
                (b["folded"] == null || b["folded"] is JsonArray)

        /** One tap applied to [docs], as every device applies it. */
        fun apply(docs: MutableMap<String, JsonObject>, op: Op) {
            when (op.w) {
                "set" -> docs[op.p] = op.d ?: JsonObject(emptyMap())
                "upd" -> docs[op.p]?.let { docs[op.p] = merge(it, op.d ?: JsonObject(emptyMap())) }
                "del" -> docs.remove(op.p)
            }
        }

        /** [b] laid over [a]: objects inside objects merge, anything else is replaced. */
        fun merge(a: JsonObject, b: JsonObject): JsonObject {
            val m = LinkedHashMap<String, JsonElement>(a)
            b.forEach { (k, v) ->
                val was = m[k]
                m[k] = if (v is JsonObject && was is JsonObject) merge(was, v) else v
            }
            return JsonObject(m)
        }
    }
}
