package com.macedonga.visor.bridge

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.update.SelfInstall
import com.macedonga.visor.update.Updates
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/** What her screen shows of the bridge. */
data class BridgeState(
    /** The build carries the key of Josh's page. Without it the bridge stays quiet. */
    val hasKey: Boolean = false,
    /** When an ask from Josh's page last arrived: proof the page holds this phone's code. */
    val heardAt: Long = 0,
    /** When a status last went out. */
    val sentAt: Long = 0,
)

/**
 * The bridge to Josh's page: always on, with nothing for her to set up. The phone introduces itself to the page with a
 * [Hello], sends a sealed status when something changes, listens on ntfy for the few asks in [Acts], and installs
 * new releases by itself while the glasses are off. What crosses it: link, power, hearing help and the glasses' part
 * of the event log ([BridgeRules.shared]), never what she says, hears or asks.
 */
@Singleton
class Bridge @Inject constructor(
    @ApplicationContext private val context: Context,
    real: RealGlasses,
    private val log: EventLog,
    private val updates: Updates,
    private val installer: SelfInstall,
) {
    private val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    // Her glasses; a test phone swaps in pretend ones.
    @Volatile
    private var glasses: GlassesPort = real

    // Read when the bridge starts, so a test phone can be handed its page's key first.
    @Volatile
    private var joshKey: ByteArray? = pageKey()

    // Made once, on the first run, and kept: Josh's page learns it from the hello and holds on to it.
    private val code: BridgeCode = BridgeCode.parse(prefs.getString(CODE, null))
        ?: BridgeCode.fresh().also { prefs.edit().putString(CODE, it.text()).apply() }

    private val reporter = Reporter()
    private val seen = LinkedHashSet(prefs.getString(SEEN, "").orEmpty().split(',').filter { it.isNotBlank() })

    private val _state = MutableStateFlow(BridgeState(joshKey != null, prefs.getLong(HEARD, 0), 0))
    val state: StateFlow<BridgeState> = _state.asStateFlow()

    private var job: Job? = null

    @Volatile
    private var quietUntil = 0L

    // Asks run one at a time, off the stream's thread: an install takes minutes.
    private val asks = Channel<String>(capacity = 16)

    /** Runs for as long as [scope] does: the glasses service's. */
    fun keep(scope: CoroutineScope) {
        if (job?.isActive == true) return
        joshKey = pageKey()
        _state.update { it.copy(hasKey = joshKey != null) }
        if (joshKey == null) {
            log.add("Bridge: this build carries no key for Josh's page, so the bridge stays quiet")
            return
        }
        job = scope.launch(Dispatchers.IO) {
            launch { listen() }
            launch { for (sealed in asks) take(sealed) }
            var tick = 0L
            while (isActive) {
                try {
                    step(tick++)
                } catch (e: Exception) {
                    log.add("Bridge: skipped a step, ${e.javaClass.simpleName}: ${e.message}")
                }
                delay(TICK_MS)
            }
        }
    }

    private fun step(tick: Long) {
        if (tick % UPDATE_EVERY_TICKS == 0L) installWhileOff()
        val now = System.currentTimeMillis()
        // After a refusal (ntfy's daily allowance, or no network), a pause before trying again.
        if (now < quietUntil) return
        // Until the page has answered, the hello goes every few hours (ntfy keeps a message 12 hours); then daily.
        val every = if (_state.value.heardAt == 0L) HELLO_WAITING_MS else HELLO_KNOWN_MS
        if (now - prefs.getLong(HELLO_AT, 0) >= every && !hello(now)) return
        val report = status(now)
        if (reporter.due(report, now) && allowed(report) && send(report)) {
            reporter.sent(report, now)
            counted()
        }
    }

    private fun hello(now: Long): Boolean {
        val key = joshKey ?: return false
        val note = HelloNote(code.text(), Build.MODEL, BuildConfig.VERSION_NAME, now)
        val ok = post(Hello.topic(key), Hello.make(key, bridgeJson.encodeToString(HelloNote.serializer(), note)))
        if (ok) prefs.edit().putLong(HELLO_AT, now).apply()
        return ok
    }

    private fun status(now: Long): Report {
        val g = glasses.now()
        return Report(
            kind = Report.STATUS,
            t = now,
            app = BuildConfig.VERSION_NAME,
            link = g.link,
            worn = g.worn,
            focus = g.focus,
            keep = g.keep,
            boost = g.boost,
            battery = g.battery,
            charging = g.charging,
            phone = context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            newer = updates.newer.value?.version,
            installs = installer.allowed(),
            lines = BridgeRules.shared(log.lines.value).takeLast(STATUS_LINES).map { it.take(LINE_CHARS) },
        )
    }

    private fun send(report: Report): Boolean {
        val ok = post(code.up, Seal.seal(code.key, Seal.UP, bridgeJson.encodeToString(Report.serializer(), report)))
        if (ok) _state.update { it.copy(sentAt = report.t) }
        return ok
    }

    /** ntfy.sh takes 250 messages a day from one address: ordinary reports stop at [Reporter.DAILY], trouble later. */
    private fun allowed(report: Report): Boolean {
        val count = sentToday()
        return count < Reporter.DAILY || (report.keep in Reporter.TROUBLE && count < Reporter.DAILY_MAX)
    }

    private fun sentToday(): Int =
        if (prefs.getString(DAY, null) == LocalDate.now().toString()) prefs.getInt(DAY_COUNT, 0) else 0

    private fun counted() {
        prefs.edit().putString(DAY, LocalDate.now().toString()).putInt(DAY_COUNT, sentToday() + 1).apply()
    }

    private fun done(ask: Ask, ok: Boolean, words: String) {
        send(Report(kind = Report.DONE, t = System.currentTimeMillis(), ask = ask.id, ok = ok, words = words))
    }

    /** A new release goes on by itself when it can't cut into her hearing help: the glasses off or away. */
    private fun installWhileOff() {
        if (!installer.allowed()) return
        val newer = updates.checkNow() ?: return
        if (glasses.now().wearing) return
        installer.install(newer)
    }

    // --- asks ------------------------------------------------------------------------------------------------------

    /** ntfy's stream of Josh's asks, opened again whenever it drops. */
    private suspend fun listen() {
        while (coroutineContext.isActive) {
            try {
                stream()
            } catch (e: Exception) {
                // Offline, or ntfy closed the stream: the next try is shortly.
            }
            delay(LISTEN_AGAIN_MS)
        }
    }

    private suspend fun stream() = coroutineScope {
        val since = prefs.getString(LAST_ID, null) ?: "10m"
        val http = URL("$NTFY/${code.down}/json?since=${URLEncoder.encode(since, "UTF-8")}").openConnection() as HttpURLConnection
        // A blocked read doesn't see the service stop; closing the connection under it does.
        val closer = launch {
            try {
                awaitCancellation()
            } finally {
                http.disconnect()
            }
        }
        try {
            http.connectTimeout = 20_000
            // ntfy sends a keepalive about once a minute; a longer silence is a dead stream.
            http.readTimeout = 150_000
            http.setRequestProperty("User-Agent", "Super Twila")
            if (http.responseCode != 200) return@coroutineScope
            http.inputStream.bufferedReader().useLines { lines ->
                for (line in lines) {
                    val event = runCatching { bridgeJson.decodeFromString(NtfyLine.serializer(), line) }.getOrNull() ?: continue
                    if (event.event != "message") continue
                    prefs.edit().putString(LAST_ID, event.id).apply()
                    event.message?.let { asks.trySend(it) }
                }
            }
        } finally {
            closer.cancel()
            http.disconnect()
        }
    }

    private suspend fun take(sealed: String) {
        val plain = Seal.open(code.key, Seal.DOWN, sealed) ?: return
        val ask = runCatching { bridgeJson.decodeFromString(Ask.serializer(), plain) }.getOrNull() ?: return
        val now = System.currentTimeMillis()
        val verdict = BridgeRules.judge(ask, now, seen)
        if (verdict != BridgeRules.Verdict.RUN) {
            if (verdict == BridgeRules.Verdict.STALE) log.add("Bridge: an ask from Josh came too late to run (${ask.act})")
            return
        }
        remember(ask.id)
        prefs.edit().putLong(HEARD, now).apply()
        _state.update { it.copy(heardAt = now) }
        log.add("Bridge: Josh asked to ${words(ask.act)}")
        try {
            run(ask)
        } catch (e: Exception) {
            log.add("Bridge: ${ask.act} failed, ${e.javaClass.simpleName}: ${e.message}")
            done(ask, false, "It failed on her phone: ${e.message}")
        }
    }

    private suspend fun run(ask: Ask) {
        val g = glasses.now()
        when (ask.act) {
            Acts.CHECK -> {
                val report = status(System.currentTimeMillis())
                if (send(report)) reporter.sent(report, report.t)
                done(ask, true, "Sent the latest.")
            }
            Acts.FOCUS_ON -> when {
                !g.linked -> done(ask, false, "The glasses aren't connected to her phone.")
                g.focus == "on" -> done(ask, true, "Hearing help was already on.")
                else -> {
                    glasses.startFocus()
                    done(ask, true, "Asked the glasses to turn hearing help on.")
                    tell(g, Spoken.FOCUS_ON)
                }
            }
            Acts.BOOST_UP, Acts.BOOST_DOWN -> {
                val up = ask.act == Acts.BOOST_UP
                val wanted = (g.boost + if (up) 1 else -1).coerceIn(Hearing.MIN_VOLUME, Hearing.MAX_VOLUME)
                if (wanted == g.boost) {
                    done(ask, true, "Voice boost is already at ${signed(g.boost)}, as far as it goes.")
                } else {
                    glasses.setBoost(wanted)
                    done(ask, true, "Voice boost is now ${signed(wanted)}" + if (g.linked) "." else ", for when the glasses connect.")
                    tell(g, if (up) Spoken.BOOST_UP else Spoken.BOOST_DOWN)
                }
            }
            Acts.RECONNECT -> {
                if (g.linked) {
                    done(ask, true, "The glasses are already connected.")
                } else {
                    glasses.reconnect()
                    done(ask, true, "Asked her phone to try the glasses again.")
                }
            }
            Acts.SEND_LOG -> {
                val parts = BridgeRules.parts(BridgeRules.shared(log.lines.value).takeLast(LOG_LINES))
                parts.forEachIndexed { i, lines ->
                    send(Report(kind = Report.LOG, t = System.currentTimeMillis(), ask = ask.id, lines = lines, part = i + 1, parts = parts.size))
                }
                done(ask, true, if (parts.isEmpty()) "Her log is empty." else "Sent her log.")
            }
            Acts.UPDATE -> {
                val newer = updates.checkNow()
                if (newer == null) {
                    done(ask, true, "She already has the latest, ${BuildConfig.VERSION_NAME}.")
                } else if (!installer.allowed()) {
                    done(ask, false, "Her phone doesn't allow Super Twila to install updates yet (Install unknown apps).")
                } else {
                    // Said first: the install ends the app, and her hearing help with it, for about a minute.
                    tell(g, Spoken.UPDATE)
                    val (ok, words) = installer.install(newer)
                    done(ask, ok, words)
                }
            }
        }
    }

    /** A few words in her glasses, when she is wearing them, so nothing Josh does happens behind her back. */
    private suspend fun tell(before: GlassesNow, words: String) {
        if (!before.wearing) return
        if (glasses.say(words)) log.add("Bridge: told her \"$words\"") else log.add("Bridge: her glasses couldn't say \"$words\"")
    }

    /** The page's key: the build's, or on a debug build only a test page's, so a test phone never reaches Josh's page. */
    private fun pageKey(): ByteArray? =
        Hello.joshKey(if (BuildConfig.DEBUG) prefs.getString(TEST_KEY, null) else BuildConfig.BRIDGE_JOSH_KEY)

    /** Debug builds: the test page this phone says hello to. */
    internal fun useTestKey(key: String) {
        check(BuildConfig.DEBUG)
        prefs.edit().putString(TEST_KEY, key).remove(HELLO_AT).commit()
    }

    /** Debug builds: pretend glasses in place of hers. */
    internal fun useGlasses(port: GlassesPort) {
        check(BuildConfig.DEBUG)
        glasses = port
    }

    private fun remember(id: String) {
        seen += id
        while (seen.size > SEEN_KEPT) seen.remove(seen.first())
        prefs.edit().putString(SEEN, seen.joinToString(",")).apply()
    }

    /** A refusal (ntfy's daily allowance) or no network quiets the reports for [QUIET_MS]; answers to Josh still try. */
    private fun post(topic: String, body: String): Boolean {
        val ok = try {
            val http = URL("$NTFY/$topic").openConnection() as HttpURLConnection
            try {
                http.requestMethod = "POST"
                http.doOutput = true
                http.connectTimeout = 20_000
                http.readTimeout = 20_000
                http.setRequestProperty("User-Agent", "Super Twila")
                http.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                http.responseCode in 200..299
            } finally {
                http.disconnect()
            }
        } catch (e: Exception) {
            false
        }
        if (!ok) quietUntil = System.currentTimeMillis() + QUIET_MS
        return ok
    }

    private fun words(act: String) = when (act) {
        Acts.CHECK -> "check on the glasses"
        Acts.FOCUS_ON -> "turn hearing help on"
        Acts.BOOST_UP -> "turn the voice boost up"
        Acts.BOOST_DOWN -> "turn the voice boost down"
        Acts.RECONNECT -> "reconnect the glasses"
        Acts.SEND_LOG -> "see the glasses' log"
        Acts.UPDATE -> "install the latest update"
        else -> act
    }

    private fun signed(n: Int) = if (n > 0) "+$n" else "$n"

    private companion object {
        const val NTFY = "https://ntfy.sh"
        const val TICK_MS = 10_000L
        const val QUIET_MS = 10 * 60_000L
        const val LISTEN_AGAIN_MS = 15_000L
        const val UPDATE_EVERY_TICKS = 6 * 60L
        const val HELLO_WAITING_MS = 3 * 60 * 60_000L
        const val HELLO_KNOWN_MS = 24 * 60 * 60_000L
        const val STATUS_LINES = 8
        const val LINE_CHARS = 200
        const val LOG_LINES = 300
        const val SEEN_KEPT = 100
        const val CODE = "code"
        const val SEEN = "seen"
        const val HEARD = "heard"
        const val HELLO_AT = "hello_at"
        const val LAST_ID = "last_id"
        const val DAY = "day"
        const val DAY_COUNT = "day_count"
        const val TEST_KEY = "test_key"
    }
}

/** What her glasses say when Josh changes something. Short, and in his name. */
internal object Spoken {
    const val FOCUS_ON = "Josh turned your hearing help on."
    const val BOOST_UP = "Josh turned up the voice boost."
    const val BOOST_DOWN = "Josh turned down the voice boost."
    const val UPDATE = "Josh is updating your glasses app. Your hearing help will be back in about a minute."
}
