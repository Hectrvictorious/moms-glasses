package com.hectrvictorious.rehearse.boat

import com.hectrvictorious.rehearse.landing.Net
import com.hectrvictorious.rehearse.landing.Shelf
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/** Where the boat app's site and relay are. A debug build on the test phone may point them at a pretend site. */
data class BoatEnds(val site: String, val relay: String) {
    companion object {
        val LIVE = BoatEnds("https://hectrvictorious.github.io/swans-island-boat/", "https://ntfy.sh/sibferry-fpu8hwfns6miyy6d3c0z")
    }
}

/**
 * The boat app as this phone holds it: the site's conditions.json, and with the family link the family's sealed
 * messages from the site's archive and the relay. Kept on the [shelf], so the window has something with no signal at
 * the terminal; read again at most every [EVERY_MS].
 */
class BoatBook(
    private val shelf: Shelf,
    private val net: Net,
    private val ends: () -> BoatEnds = { BoatEnds.LIVE },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val lock = Mutex()
    private var envs = LinkedHashMap<String, JsonObject>()
    private var key: FamilyKey? = null

    /** When the conditions and the family's messages were last read, or 0. */
    var conditionsAt = 0L
        private set
    var newsAt = 0L
        private set

    private val _day = MutableStateFlow(BoatDay(null, null, linked = false))
    val day: StateFlow<BoatDay> = _day.asStateFlow()

    init {
        conditionsAt = shelf.read(AT)?.toLongOrNull() ?: 0L
        newsAt = shelf.read(NEWS_AT)?.toLongOrNull() ?: 0L
        val conditions = shelf.read(CONDITIONS)?.let { runCatching { Conditions.parse(Json.parseToJsonElement(it)) }.getOrNull() }
        (shelf.read(MESSAGES)?.let { runCatching { Json.parseToJsonElement(it) as? JsonArray }.getOrNull() }).orEmpty()
            .mapNotNull { it as? JsonObject }.forEach { env -> env.str("id")?.let { envs[it] = env } }
        _day.value = BoatDay(conditions, null, linked = false, checked = maxOf(conditionsAt, newsAt))
    }

    /** Uses [key] for the family's messages from now on (null: unlinked); what it opens shows at once. */
    fun use(key: FamilyKey?) {
        if (key != this.key) {
            this.key = key
            // Read at the next look. Another family's messages (an old link's) go; this one's, kept from before, stay.
            newsAt = 0
            if (envs.values.removeAll { it.str("fp") != key?.fp }) shelf.write(MESSAGES, JsonArray(envs.values.toList()).toString())
        }
        _day.update { it.copy(news = key?.let { k -> FamilyNews.read(k, envs.values) }, linked = key != null) }
    }

    /** Reads the site and the relay again when it's been a while, or now with [force]. Returns why it couldn't, or null. */
    suspend fun refresh(force: Boolean = false): String? = lock.withLock {
        val now = clock()
        var trouble: String? = null
        if (force || now - conditionsAt > EVERY_MS) {
            val at = ends()
            val text = net.get(at.site + "conditions.json")
            val c = text?.let { runCatching { Conditions.parse(Json.parseToJsonElement(it)) }.getOrNull() }
            if (c != null) {
                shelf.write(CONDITIONS, text)
                conditionsAt = now
                shelf.write(AT, now.toString())
                _day.update { it.copy(conditions = c) }
            } else {
                trouble = "The boat app's site didn't answer."
            }
        }
        val k = key
        if (k != null && (force || now - newsAt > EVERY_MS)) {
            val at = ends()
            val archive = net.get(at.site + "data/sync.json")?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            val relay = net.get(at.relay + "/json?poll=1&since=12h")
            var others = 0
            var ours = 0
            fun take(env: JsonObject?) {
                env?.str("id") ?: return
                if (env.str("fp") == k.fp) ours++ else others++
                add(env, k)
            }
            (archive?.get("events") as? JsonArray).orEmpty().forEach { take(it as? JsonObject) }
            relay?.lineSequence()?.forEach { line ->
                val m = runCatching { Json.parseToJsonElement(line) as? JsonObject }.getOrNull() ?: return@forEach
                if (m.str("event") == "message") take(m.str("message")?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() })
            }
            if (archive != null || relay != null) {
                prune(now)
                shelf.write(MESSAGES, JsonArray(envs.values.toList()).toString())
                newsAt = now
                shelf.write(NEWS_AT, now.toString())
            }
            val news = FamilyNews.read(k, envs.values)
            _day.update { it.copy(news = news, linked = true) }
            trouble = when {
                archive == null && relay == null -> trouble ?: "The boat app's shared messages didn't come."
                // The site keeps only the family's messages: none of them under this key means the link is an old one.
                ours == 0 && others > 0 || news.seen > 0 && news.opened == 0 ->
                    "That family link doesn't open the boat app's messages. Copy it again from the boat app."
                else -> trouble
            }
        }
        _day.update { it.copy(checked = maxOf(conditionsAt, newsAt), trouble = trouble) }
        trouble
    }

    // Only what the glasses read: trips, the reservation posts, the boat of the day and the daily check's problems.
    private fun add(env: JsonObject, k: FamilyKey) {
        val id = env.str("id") ?: return
        if (env.str("fp") == k.fp && env.str("k") in READ && id !in envs) envs[id] = env
    }

    // As the boat app keeps them: trips 400 days, the reservation posts three weeks, the last six boat and problem notes.
    private fun prune(now: Long) {
        fun ts(env: JsonObject) = (env["ts"] as? JsonPrimitive)?.longOrNull ?: 0L
        val last = envs.values.filter { it.str("k") == "b" || it.str("k") == "p" }.groupBy { it.str("k") }
            .values.flatMap { notes -> notes.sortedByDescending(::ts).take(6) }.toSet()
        envs.values.removeAll { env ->
            when (env.str("k")) {
                "t" -> now - ts(env) >= 400 * DAY
                "x" -> now - ts(env) >= 21 * DAY
                else -> env !in last
            }
        }
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        const val EVERY_MS = 15 * 60_000L
        private const val DAY = 86_400_000L
        private val READ = setOf("t", "x", "b", "p")
        private const val CONDITIONS = "boat-conditions"
        private const val AT = "boat-conditions-at"
        private const val MESSAGES = "boat-messages"
        private const val NEWS_AT = "boat-news-at"
    }
}
