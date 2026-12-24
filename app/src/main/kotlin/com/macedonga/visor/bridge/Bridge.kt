package com.macedonga.visor.bridge

import android.app.ActivityManager
import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.assistant.ModelsError
import com.macedonga.visor.core.assistant.Provider
import com.macedonga.visor.core.assistant.listModels
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.phone.CallHealth
import com.macedonga.visor.phone.VoiceHealth
import com.macedonga.visor.update.SelfInstall
import com.macedonga.visor.update.Updates
import com.macedonga.visor.update.newerThan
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
    private val screenHelper: ScreenHelperClient,
    private val calls: CallHealth,
    private val voice: VoiceHealth,
    private val assistant: AssistantConfigStore,
) {
    private val prefs = context.getSharedPreferences("bridge", Context.MODE_PRIVATE)

    // Her glasses; a test phone swaps in pretend ones.
    @Volatile
    private var glasses: GlassesPort = real

    // Read when the bridge starts, so a test phone can be handed its pages' keys first.
    @Volatile
    private var joshKeys: List<ByteArray> = pageKeys()

    // Made once, on the first run, and kept: Josh's page learns it from the hello and holds on to it.
    private val code: BridgeCode = BridgeCode.parse(prefs.getString(CODE, null))
        ?: BridgeCode.fresh().also { prefs.edit().putString(CODE, it.text()).apply() }

    private val reporter = Reporter()
    private val seen = LinkedHashSet(prefs.getString(SEEN, "").orEmpty().split(',').filter { it.isNotBlank() })

    private val _state = MutableStateFlow(BridgeState(joshKeys.isNotEmpty(), prefs.getLong(HEARD, 0), 0))
    val state: StateFlow<BridgeState> = _state.asStateFlow()

    private var job: Job? = null

    @Volatile
    private var quietUntil = 0L

    @Volatile
    private var reaching = true

    // Asks run one at a time, off the stream's thread: an install takes minutes.
    private val asks = Channel<String>(capacity = 16)

    // The bridge's own coroutines, for a look at her screen to run beside the asks.
    @Volatile
    private var bridgeScope: CoroutineScope? = null

    private val visit = ScreenVisit(
        context,
        screenHelper,
        log,
        roomForPicture = { totalToday() < FRAMES_UNTIL },
        upload = ::uploadFrame,
        note = { key, words -> send(Report(kind = Report.SCREEN_NOTE, t = System.currentTimeMillis(), ask = key, words = words)) },
        ended = { key, words -> send(Report(kind = Report.SCREEN_END, t = System.currentTimeMillis(), ask = key, words = words)) },
    )

    /** Runs for as long as [scope] does: the glasses service's. */
    fun keep(scope: CoroutineScope) {
        if (job?.isActive == true) return
        joshKeys = pageKeys()
        _state.update { it.copy(hasKey = joshKeys.isNotEmpty()) }
        if (joshKeys.isEmpty()) {
            log.add("Bridge: this build carries no key for Josh's page, so the bridge stays quiet")
            return
        }
        // Nobody should have to go looking for these: set once on their own, then left as Josh leaves them.
        if (!prefs.getBoolean(READIED, false)) {
            prefs.edit().putBoolean(READIED, true).apply()
            putRight()
        }
        job = scope.launch(Dispatchers.IO) {
            bridgeScope = this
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

    private suspend fun step(tick: Long) {
        if (tick % UPDATE_EVERY_TICKS == 0L) installWhileOff()
        val now = System.currentTimeMillis()
        // After a refusal (ntfy's daily allowance, or no network), a pause before trying again.
        if (now < quietUntil) return
        // Until a page has answered, the hello goes every few hours (ntfy keeps a message 12 hours); then daily. A build
        // with a page key the last hello didn't go to says hello at once.
        val every = if (_state.value.heardAt == 0L) HELLO_WAITING_MS else HELLO_KNOWN_MS
        val due = now - prefs.getLong(HELLO_AT, 0) >= every || prefs.getString(HELLO_TO, null) != helloTo()
        if (due && !hello(now)) return
        val report = status(now)
        if (reporter.due(report, now) && allowed(report) && send(report)) {
            reporter.sent(report, now)
            counted()
        }
    }

    /** A hello to each of Josh's pages: one for every browser he uses it in. */
    private fun hello(now: Long): Boolean {
        val keys = joshKeys
        if (keys.isEmpty()) return false
        val note = bridgeJson.encodeToString(HelloNote.serializer(), HelloNote(code.text(), Build.MODEL, BuildConfig.VERSION_NAME, now))
        val ok = keys.map { key -> post(Hello.topic(key), Hello.make(key, note)) }.all { it }
        if (ok) prefs.edit().putLong(HELLO_AT, now).putString(HELLO_TO, helloTo()).apply()
        return ok
    }

    /** Which pages the hellos go to, to notice a build that adds one. */
    private fun helloTo(): String = joshKeys.joinToString(",") { Hello.topic(it) }

    private fun status(now: Long): Report {
        val g = glasses.now()
        val trouble = calls.trouble()
        if (g.linked && now - prefs.getLong(LINKED_AT, 0) >= LINKED_EVERY_MS) prefs.edit().putLong(LINKED_AT, now).apply()
        return Report(
            kind = Report.STATUS,
            t = now,
            app = BuildConfig.VERSION_NAME,
            link = g.link,
            linkedAt = if (g.linked) null else prefs.getLong(LINKED_AT, 0).takeIf { it > 0 },
            bluetooth = g.bluetooth,
            worn = g.worn,
            focus = g.focus,
            keep = g.keep,
            boost = g.boost,
            model = g.model?.take(MODEL_CHARS),
            style = g.style,
            allAround = g.allAround,
            battery = g.battery,
            charging = g.charging,
            phone = context.getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY),
            newer = updates.newer.value?.version,
            installs = installer.allowed(),
            install = installer.trouble,
            calls = calls.missing().joinToString(",").ifEmpty { "ready" },
            sound = calls.sound().name.lowercase(),
            callTrouble = trouble?.first,
            callTroubleAt = trouble?.second,
            ai = if (assistant.config.value.hasModel) "ready" else "none",
            background = background(),
            voice = voice.today(now),
            wake = VoiceHealth.phrases(context).joinToString(", ").take(WAKE_CHARS).ifEmpty { null },
            settings = Readiness.settings(assistant.config.value, keepOn = g.keepOn).joinToString(","),
            needs = Readiness.needs(context).joinToString(","),
            lines = BridgeRules.shared(log.lines.value).takeLast(STATUS_LINES).map { it.take(LINE_CHARS) },
        )
    }

    /** Whether Android may stop Super Twila in the background, and with it her glasses' link. */
    private fun background(): String = when {
        context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true -> "restricted"
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true -> "free"
        else -> "optimized"
    }

    private fun send(report: Report): Boolean {
        val ok = post(code.up, Seal.seal(code.key, Seal.UP, bridgeJson.encodeToString(Report.serializer(), report)))
        if (ok) _state.update { it.copy(sentAt = report.t) }
        return ok
    }

    /** ntfy.sh takes 250 messages a day from one address: ordinary reports stop at [Reporter.DAILY], trouble later. */
    private fun allowed(report: Report): Boolean {
        val count = sentToday()
        if (totalToday() >= TOTAL_MAX) return false
        return count < Reporter.DAILY || (report.keep in Reporter.TROUBLE && count < Reporter.DAILY_MAX)
    }

    // Two counts a day: status reports, and everything this phone sends (pictures of her screen included).
    @Synchronized
    private fun rollDay() {
        val today = LocalDate.now().toString()
        if (prefs.getString(DAY, null) != today) prefs.edit().putString(DAY, today).putInt(DAY_COUNT, 0).putInt(DAY_TOTAL, 0).apply()
    }

    @Synchronized
    private fun sentToday(): Int {
        rollDay()
        return prefs.getInt(DAY_COUNT, 0)
    }

    @Synchronized
    private fun totalToday(): Int {
        rollDay()
        return prefs.getInt(DAY_TOTAL, 0)
    }

    @Synchronized
    private fun counted() {
        rollDay()
        prefs.edit().putInt(DAY_COUNT, prefs.getInt(DAY_COUNT, 0) + 1).apply()
    }

    @Synchronized
    private fun countedAll() {
        rollDay()
        prefs.edit().putInt(DAY_TOTAL, prefs.getInt(DAY_TOTAL, 0) + 1).apply()
    }

    /** One picture of her screen, sealed with its note in front, up to ntfy as a file. */
    private fun uploadFrame(note: FrameNote, jpeg: ByteArray): Boolean =
        post(code.up, Seal.sealBytes(code.key, Seal.FRAME, framePlain(note, jpeg)), file = "f${note.n}.bin")

    /** The answer to one of Josh's asks. ntfy.sh can refuse a burst of messages for a few seconds, so it tries again. */
    private suspend fun done(ask: Ask, ok: Boolean, words: String) {
        val answer = Report(kind = Report.DONE, t = System.currentTimeMillis(), ask = ask.id, ok = ok, words = words)
        for (wait in ANSWER_RETRIES_MS) {
            if (send(answer)) return
            delay(wait)
        }
        send(answer)
    }

    /**
     * A new release goes on by itself when it can't cut into her hearing help: the glasses off or away. The screen
     * helper follows the releases too, once Super Twila has installed it, but never during a look at her screen.
     */
    private suspend fun installWhileOff() {
        if (!installer.allowed()) return
        val newer = updates.checkNow()
        if (newer != null) {
            if (!glasses.now().wearing && installer.worthTrying(newer.version)) installer.install(newer)
            return
        }
        if (visit.active || !screenHelper.installed() || !screenHelper.ours()) return
        val latest = updates.latestNow() ?: return
        val have = screenHelper.version() ?: return
        if (latest.helper != null && newerThan(latest.version, have) && installer.worthTrying(latest.version)) installer.installHelper(latest)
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
        // His page saying it is still open on her screen, once a minute, is not worth a line.
        if (ask.act != Acts.SCREEN_STILL) log.add("Bridge: Josh asked to ${words(ask.act)}")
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
                    tellSoon(g, Spoken.FOCUS_ON)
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
                    tellSoon(g, if (up) Spoken.BOOST_UP else Spoken.BOOST_DOWN)
                }
            }
            Acts.RECONNECT -> {
                if (g.linked) {
                    done(ask, true, "The glasses are already connected.")
                } else if (!g.bluetooth) {
                    done(ask, false, "Bluetooth is off on her phone, so nothing can connect until it is on.")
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
                    // Answered and said once the download checks out, before the install ends the app (and her hearing
                    // help with it, for about a minute).
                    var answered = false
                    val (ok, words) = installer.install(newer) {
                        done(ask, true, "Installing ${newer.version}. Her app restarts and reconnects to the glasses in about a minute.")
                        answered = true
                        if (tell(g, Spoken.UPDATE)) delay(SPEECH_MS)
                    }
                    if (!ok || !answered) done(ask, ok, words)
                }
            }
            Acts.SCREEN_START -> {
                val blocker = visit.blocker()
                val scope = bridgeScope
                when {
                    blocker != null -> done(ask, false, blocker)
                    scope == null -> done(ask, false, "Her phone's bridge is starting up. Try again in a minute.")
                    else -> {
                        val already = visit.active
                        visit.start(scope, ask.id)
                        done(ask, true, if (already) "Still looking at her screen." else "Looking at her screen. A new picture comes whenever it changes.")
                        if (!already) tellSoon(g, Spoken.SCREEN)
                    }
                }
            }
            Acts.SCREEN_STOP -> {
                if (visit.active) visit.stop("Josh stopped looking.")
                done(ask, true, "Stopped looking at her screen.")
            }
            Acts.SCREEN_STILL -> if (visit.active) visit.heard()
            Acts.SCREEN_TAP, Acts.SCREEN_SWIPE, Acts.SCREEN_KEY, Acts.SCREEN_TYPE -> hands(ask)
            Acts.AI_KEY -> aiKey(ask)
            Acts.GET_READY -> getReady(ask)
            Acts.SCREEN_OPEN -> openPage(ask)
        }
    }

    /**
     * A new Claude key from Josh: tried with Claude first (its list of models), and kept only if Claude takes it, so a
     * wrong one never replaces a key that works. The key itself is never logged or sent back, only its last four.
     */
    private suspend fun aiKey(ask: Ask) {
        val key = BridgeRules.claudeKey(ask.text)
        if (key == null) {
            done(ask, false, "That doesn't look like a Claude API key (one word starting sk-ant-). Her key is unchanged.")
            return
        }
        val before = assistant.config.value
        val trouble = try {
            listModels(before.copy(provider = Provider.CLAUDE, apiKey = key))
            null
        } catch (e: ModelsError) {
            if (e.refused) "Claude refused that key (${e.message})." else "Claude couldn't check that key (${e.message})."
        } catch (e: java.io.IOException) {
            "Her phone couldn't reach Claude to check the key (${e.javaClass.simpleName})."
        }
        if (trouble != null) {
            log.add("Bridge: a new Claude key from Josh didn't work, so her key is unchanged")
            done(ask, false, "$trouble Her key is unchanged.")
            return
        }
        if (before.provider != Provider.CLAUDE) assistant.switchProvider(Provider.CLAUDE)
        val old = before.apiKey.takeIf { before.provider == Provider.CLAUDE && it.isNotBlank() }
        assistant.update { it.copy(apiKey = key) }
        voice.keyTook()
        log.add("Bridge: Josh set a new Claude key, ending ${key.takeLast(4)}")
        val report = status(System.currentTimeMillis())
        if (send(report)) reporter.sent(report, report.t)
        done(
            ask, true,
            "Her phone took the key ending ${key.takeLast(4)}, and Claude answered with it." +
                (old?.let { " It replaced the key ending ${it.takeLast(4)}." } ?: ""),
        )
    }

    /** Her settings as she needs them; what was wrong before. */
    private fun putRight(): List<String> {
        val wrong = Readiness.settings(assistant.config.value, keepOn = glasses.now().keepOn)
        if (wrong.isEmpty()) return wrong
        assistant.update(Readiness::ready)
        if ("keep" in wrong) glasses.hearingReady()
        log.add("Bridge: set her settings right (${wrong.joinToString()})")
        return wrong
    }

    /** Every setting as she needs it, and what is left that only a tap on her phone can allow. */
    private suspend fun getReady(ask: Ask) {
        val softer = glasses.now().let { it.boost < Hearing.MAX_VOLUME || it.style == "standard" }
        val wrong = putRight()
        if (softer) glasses.hearingReady()
        // Louder than she may have left it, so it comes with the way back.
        if (softer) tellSoon(glasses.now(), Spoken.LOUDER) else if (wrong.isNotEmpty()) tellSoon(glasses.now(), Spoken.READY)
        val report = status(System.currentTimeMillis())
        if (send(report)) reporter.sent(report, report.t)
        val left = Readiness.needs(context).size
        done(
            ask, true,
            (if (wrong.isEmpty() && !softer) "Her settings were already right." else "Her settings are right now.") +
                (if (softer) " Hearing help is all the way up." else "") +
                if (left == 0) "" else " $left ${if (left == 1) "thing" else "things"} still to allow on her phone.",
        )
    }

    /** One of [Acts.PAGES] on her screen, opened by the helper so that Josh doesn't have to find the way there. */
    private suspend fun openPage(ask: Ask) {
        val page = ask.text.orEmpty()
        val why = when {
            page !in Acts.PAGES -> "Her phone doesn't know that page."
            !visit.active -> "You're not looking at her screen right now. Press See her screen first."
            else -> {
                val answer = screenHelper.call("open", page)
                visit.touched()
                when {
                    answer?.getBoolean("ok") == true -> null
                    answer?.getString("error")?.startsWith("unknown") == true -> "Her screen helper is older than her app and can't open pages yet. It updates by itself."
                    else -> "That page didn't open on her phone."
                }
            }
        }
        done(ask, why == null, why ?: "Opened it on her screen.")
    }

    /** A tap, swipe, key or typing on her screen. Only a failure is answered: the next picture shows the rest. */
    private suspend fun hands(ask: Ask) {
        if (!visit.active) {
            done(ask, false, "You're not looking at her screen right now. Press See her screen first.")
            return
        }
        // A tap, drag or typing made on a picture goes only if her screen still looks that way. Back, Home and the other
        // keys don't depend on where, so a picture his page hasn't shown yet doesn't stop them.
        val visitId = ask.visit
        val frame = ask.frame
        if (ask.act != Acts.SCREEN_KEY && visitId != null && frame != null && !visit.stillShows(visitId, frame, ask.x, ask.y)) {
            visit.touched()
            done(ask, false, "Her screen changed before that arrived, so it wasn't done. Try again on the new picture.")
            return
        }
        if (BuildConfig.DEBUG && frame != null) log.add("Test phone: her screen still looks like picture $frame there, so it goes")
        val extras = Bundle()
        val method = when (ask.act) {
            Acts.SCREEN_TAP -> {
                extras.putFloat("x", ask.x?.toFloat() ?: -1f)
                extras.putFloat("y", ask.y?.toFloat() ?: -1f)
                extras.putBoolean("long", ask.hold == true)
                "tap"
            }
            Acts.SCREEN_SWIPE -> {
                extras.putFloat("x", ask.x?.toFloat() ?: -1f)
                extras.putFloat("y", ask.y?.toFloat() ?: -1f)
                extras.putFloat("x2", ask.x2?.toFloat() ?: -1f)
                extras.putFloat("y2", ask.y2?.toFloat() ?: -1f)
                extras.putLong("ms", SWIPE_MS)
                "swipe"
            }
            Acts.SCREEN_KEY -> "global"
            else -> "type"
        }
        val arg = if (ask.act == Acts.SCREEN_KEY || ask.act == Acts.SCREEN_TYPE) ask.text.orEmpty() else null
        val answer = screenHelper.call(method, arg, extras)
        visit.touched()
        if (answer?.getBoolean("ok") != true) {
            val why = answer?.getString("error")
            done(ask, false, if (why != null) "Her screen didn't take that: $why." else "Her screen didn't take that.")
        }
    }

    /** A few words in her glasses, when she is wearing them, so nothing Josh does happens behind her back. */
    private suspend fun tell(before: GlassesNow, words: String): Boolean {
        if (!before.wearing) return false
        val said = glasses.say(words)
        log.add(if (said) "Bridge: told her \"$words\"" else "Bridge: her glasses couldn't say \"$words\"")
        return said
    }

    /** [tell] without holding up Josh's next ask, such as Stop: the words can wait for an answer she is hearing. */
    private fun tellSoon(before: GlassesNow, words: String) {
        bridgeScope?.launch { tell(before, words) }
    }

    /** The pages' keys: the build's, or on a debug build only test pages', so a test phone never reaches Josh's page. */
    private fun pageKeys(): List<ByteArray> =
        Hello.joshKeys(if (BuildConfig.DEBUG) prefs.getString(TEST_KEY, null) else BuildConfig.BRIDGE_JOSH_KEY)

    /** Debug builds: the test pages this phone says hello to, comma separated. */
    internal fun useTestKey(key: String) {
        check(BuildConfig.DEBUG)
        prefs.edit().putString(TEST_KEY, key).remove(HELLO_AT).commit()
    }

    /** Debug builds: pretend glasses in place of hers. */
    internal fun useGlasses(port: GlassesPort) {
        check(BuildConfig.DEBUG)
        glasses = port
        pretending = true
    }

    /** Debug builds: the glasses are pretend ones. */
    @Volatile
    var pretending = false
        private set

    // Her home screen reads the glasses and asks things of them as Josh's buttons do.
    fun glassesNow(): GlassesNow = glasses.now()

    fun startFocus() = glasses.startFocus()

    fun reconnect() = glasses.reconnect()

    /** She opened Get help from Josh: he gets the glasses as they are now, for the call that follows. */
    fun freshen() {
        val scope = bridgeScope ?: return
        scope.launch {
            val now = System.currentTimeMillis()
            if (now - _state.value.sentAt < FRESH_MS) return@launch
            val report = status(now)
            if (allowed(report) && send(report)) {
                reporter.sent(report, now)
                counted()
            }
        }
    }

    private fun remember(id: String) {
        seen += id
        while (seen.size > SEEN_KEPT) seen.remove(seen.first())
        prefs.edit().putString(SEEN, seen.joinToString(",")).apply()
    }

    /**
     * One message to ntfy: text, or with [file] named, bytes sent as a file. A refusal (ntfy's daily allowance) or no
     * network quiets the reports for [QUIET_MS]; answers to Josh still try.
     */
    private fun post(topic: String, body: String): Boolean = post(topic, body.toByteArray(Charsets.UTF_8), file = null)

    private fun post(topic: String, body: ByteArray, file: String?): Boolean {
        val code = try {
            val http = URL("$NTFY/$topic").openConnection() as HttpURLConnection
            try {
                http.requestMethod = if (file != null) "PUT" else "POST"
                http.doOutput = true
                http.connectTimeout = 20_000
                http.readTimeout = 30_000
                http.setRequestProperty("User-Agent", "Super Twila")
                if (file != null) {
                    http.setRequestProperty("Filename", file)
                    http.setRequestProperty("Content-Type", "application/octet-stream")
                    http.setFixedLengthStreamingMode(body.size)
                }
                http.outputStream.use { it.write(body) }
                http.responseCode
            } finally {
                http.disconnect()
            }
        } catch (e: Exception) {
            0
        }
        val ok = code in 200..299
        // One line when ntfy.sh stops taking messages and one when it takes them again, for Josh to read in her log.
        if (ok != reaching) {
            reaching = ok
            log.add(
                when {
                    ok -> "Bridge: ntfy.sh takes messages again"
                    code == 429 -> "Bridge: ntfy.sh refused a message (too many for now, 429)"
                    code > 0 -> "Bridge: ntfy.sh refused a message ($code)"
                    else -> "Bridge: couldn't reach ntfy.sh (no internet?)"
                },
            )
        }
        if (ok) countedAll() else quietUntil = System.currentTimeMillis() + QUIET_MS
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
        Acts.SCREEN_START -> "look at her screen"
        Acts.SCREEN_STOP -> "stop looking at her screen"
        Acts.SCREEN_STILL -> "keep looking at her screen"
        Acts.SCREEN_TAP -> "tap her screen"
        Acts.SCREEN_SWIPE -> "scroll her screen"
        Acts.SCREEN_KEY -> "press a button on her screen"
        Acts.SCREEN_TYPE -> "type on her screen"
        Acts.AI_KEY -> "set a new Claude key"
        Acts.GET_READY -> "get her settings right"
        Acts.SCREEN_OPEN -> "open a page on her screen"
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
        const val WAKE_CHARS = 60
        const val MODEL_CHARS = 40
        const val FRESH_MS = 60_000L
        const val LINKED_AT = "linked_at"
        const val LINKED_EVERY_MS = 60_000L
        const val READIED = "readied"
        const val SEEN_KEPT = 100
        const val CODE = "code"
        const val SEEN = "seen"
        const val HEARD = "heard"
        const val HELLO_AT = "hello_at"
        const val HELLO_TO = "hello_to"
        const val LAST_ID = "last_id"
        const val DAY = "day"
        const val DAY_COUNT = "day_count"
        const val TEST_KEY = "test_key"
        const val DAY_TOTAL = "day_total"

        // ntfy.sh takes 250 messages a day from one address. Reports stop short of it; pictures of her screen sooner,
        // so a long look never costs the day's reports and answers.
        const val TOTAL_MAX = 240
        const val FRAMES_UNTIL = 210
        const val SWIPE_MS = 350L

        // Long enough for the glasses to finish a sentence before the app goes away for an update.
        const val SPEECH_MS = 7_000L

        // ntfy.sh gives an address a burst of requests, then one more every 5 seconds.
        val ANSWER_RETRIES_MS = longArrayOf(6_000L, 15_000L)
    }
}

/** What her glasses say when Josh changes something. Short, and in his name. */
internal object Spoken {
    const val FOCUS_ON = "Josh turned your hearing help on."
    const val BOOST_UP = "Josh turned up the voice boost."
    const val BOOST_DOWN = "Josh turned down the voice boost."
    const val UPDATE = "Josh is updating your glasses app. Your hearing help will be back in about a minute."
    const val READY = "Josh put your glasses app's settings right."
    const val LOUDER = "Josh turned your hearing help all the way up. If it's too loud, just ask me to turn it down."
    const val SCREEN = "Josh is looking at your phone screen, to help."
}
