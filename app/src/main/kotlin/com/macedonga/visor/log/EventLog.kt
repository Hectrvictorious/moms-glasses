package com.macedonga.visor.log

import android.app.ActivityManager
import android.content.Context
import android.util.Log
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.connection.DataFetcher
import com.macedonga.visor.connection.PhoneInternet
import com.macedonga.visor.connection.words
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.ChatGptPlan
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.assistant.SVC_ASSISTANT
import com.macedonga.visor.core.assistant.Timers
import com.macedonga.visor.core.assistant.mcp.McpHub
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesWifi
import com.macedonga.visor.core.connection.GlassesState
import com.macedonga.visor.core.connection.Shutter
import com.macedonga.visor.core.media.Albums
import com.macedonga.visor.core.media.LiveStream
import com.macedonga.visor.core.media.MediaImport
import com.macedonga.visor.core.media.SVC_HN_SCREENCAST
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.settings.GlassesSettings
import com.macedonga.visor.core.transport.LeKeeper
import com.macedonga.visor.phone.PhoneActions
import com.macedonga.visor.phone.PodcastPlayer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

/** What happened, in order. It outlives the process: what ended it is often the question. */
@Singleton
class EventLog @Inject constructor(@ApplicationContext context: Context) {

    private val kept = File(context.filesDir, "log.txt")
    private val writer = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private var written = 0

    private val _lines = MutableStateFlow(runCatching { kept.readLines().takeLast(LIMIT) }.getOrDefault(emptyList()))
    val lines: StateFlow<List<String>> = _lines.asStateFlow()

    // Debug builds keep the log in a file too: the logcat buffer is gone in minutes.
    private val file = if (BuildConfig.DEBUG) File(context.filesDir, "events.log") else null

    init {
        add("Started on ${LocalDate.now()}" + lastExit(context))
    }

    /** Why Android ended the app the last time, when it says. */
    private fun lastExit(context: Context): String = runCatching {
        val exit = context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull()
            ?: return@runCatching ""
        val at = Instant.ofEpochMilli(exit.timestamp).atZone(ZoneId.systemDefault()).toLocalDateTime().withNano(0)
        "; last ended $at, reason ${exit.reason}${exit.description?.let { " ($it)" }.orEmpty()}"
    }.getOrDefault("")

    fun add(text: String) {
        // Debug builds mirror the log to logcat, so a run can be followed over adb.
        if (BuildConfig.DEBUG) Log.i("Visor", text)
        // One entry, one line: read back from the file, the rest of it would pass for an entry of its own.
        val line = LocalTime.now().format(TIME) + "  " + text.replace(BREAKS, " ")
        // As it is now: a line added before the file is written is appended after it, not written twice.
        val all = _lines.updateAndGet { (it + line).takeLast(LIMIT) }
        writer.launch {
            runCatching {
                // Appended line by line, and cut back to what the log holds every so often.
                if (written++ % LIMIT == 0) kept.writeText(all.joinToString("\n", postfix = "\n")) else kept.appendText(line + "\n")
            }
        }
        file?.let { synchronized(it) { runCatching { it.appendText("${LocalDate.now()} $line\n") } } }
    }

    fun clear() {
        _lines.value = emptyList()
        writer.launch { runCatching { kept.delete() } }
    }

    fun text(): String = _lines.value.joinToString("\n")

    private companion object {
        const val LIMIT = 1000
        val BREAKS = Regex("[\\r\\n]+")
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss.SSS")
    }
}

/**
 * The log's lines for the glasses' messages, one a second per service and type with how many came since the last: a
 * stream (the glasses' audio, 50 a second) would push everything else out of the log.
 */
class MessageLines(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private val heard = HashMap<Pair<Int, Int>, LongArray>()

    /** The line for a message, or null while one like it was written less than a second ago. */
    fun line(service: Int, type: Int, bytes: Int): String? {
        val now = clock()
        val seen = heard.getOrPut(service to type) { longArrayOf(now - EVERY_MS, 0) }
        if (now - seen[0] < EVERY_MS) {
            seen[1]++
            return null
        }
        val since = if (seen[1] > 0) " (${seen[1]} more since)" else ""
        seen[0] = now
        seen[1] = 0
        return "Message from service $service, type $type, $bytes bytes$since"
    }

    private companion object {
        const val EVERY_MS = 1_000L
    }
}

/** A responder's scope: a failed job leaves the others running and logs "[name]: failed". */
fun responderScope(log: EventLog, name: String, dispatcher: CoroutineDispatcher = Dispatchers.IO) =
    CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> log.add("$name: failed: $e") })

/** Puts the notes of the connection, media, settings, assistant and phone parts in the event log. */
@Singleton
class LogFeed @Inject constructor(
    private val log: EventLog,
    private val connection: GlassesConnection,
    keeper: LeKeeper,
    media: MediaImport,
    albums: Albums,
    settings: GlassesSettings,
    wifi: GlassesWifi,
    live: LiveStream,
    assistant: Assistant,
    tools: McpHub,
    timers: Timers,
    hearing: Hearing,
    shutter: Shutter,
    phone: PhoneActions,
    podcast: PodcastPlayer,
    chatGpt: ChatGptPlan,
) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        scope.launch {
            var last = GlassesState()
            connection.state.collect { state ->
                describeChange(last, state)
                last = state
            }
        }
        scope.launch {
            val lines = MessageLines()
            connection.serviceData.collect { data ->
                // svc15 logs itself; the tunnel, the fetcher and screencast chunks are too many to list.
                if (data.serviceId in QUIET) return@collect
                lines.line(data.serviceId, data.messageType, data.payload.size)?.let(::add)
                // Debug builds also print the bytes, so a service Visor does not answer can be read over adb.
                if (BuildConfig.DEBUG) {
                    Log.i("VisorSvc", "svc ${data.serviceId} type ${data.messageType} " + data.payload.toHexString(0, minOf(400, data.payload.size)))
                }
            }
        }
        listOf(
            "Warning: " to connection.warnings,
            "Media: " to media.notes,
            "Albums: " to albums.notes,
            "Settings: " to settings.notes,
            "Wi-Fi networks: " to wifi.notes,
            "Live: " to live.notes,
            "Assistant: " to assistant.notes,
            "Tools: " to tools.notes,
            "" to keeper.notes,
            "Timers: " to timers.notes,
            "Hearing: " to hearing.notes,
            "Capture: " to shutter.notes,
            "Phone: " to phone.notes,
            "Phone: " to podcast.notes,
            "Custom wake word: " to assistant.wakeWord.notes,
            "ChatGPT: " to chatGpt.notes,
        ).forEach { (tag, notes) -> scope.launch { notes.collect { add(tag + it) } } }
    }

    private fun add(text: String) = log.add(text)

    private fun describeChange(before: GlassesState, now: GlassesState) {
        val t = now.target
        if (t != null && t != before.target) add("Glasses: ${t.serial} at ${t.link}")
        if (now.noGlasses && !before.noGlasses) add("No glasses set up")
        if (now.link != before.link) add("Link: ${now.link.words()} [${now.link}]")
        if (now.link == LinkState.READY && before.link != LinkState.READY) connection.handshake?.let { add("Link handshake: $it") }
        if (now.reason != before.reason && now.reason.isNotBlank()) add("Reason: ${now.reason}")
        if (now.failure != before.failure) now.failure?.let { add("Connect failed: ${it.words()} [$it]") }
        if (now.diagnosis != before.diagnosis) now.diagnosis?.let { add("Verdict: ${it.words()} [$it]") }
        if (now.info != before.info) now.info?.let { add("Glasses build: ${it.build}, model ${it.model}") }
        if (before.device == null && now.device != null) add("Device status arrived")
        val old = before.device
        val d = now.device
        if (d != null) {
            if (d.hinge != old?.hinge) add("Hinge: ${d.hinge}")
            d.battery?.let { b -> if (b.charging != old?.battery?.charging) add("Charging: ${b.charging} (${b.percent}%)") }
            if (d.deepSleepPending != old?.deepSleepPending || d.inDeepSleep != old?.inDeepSleep) {
                add("Power: deep sleep pending ${d.deepSleepPending}, in deep sleep ${d.inDeepSleep}")
            }
        }
    }

    private companion object {
        val QUIET = setOf(SVC_ASSISTANT, DataFetcher.SVC, PhoneInternet.SVC, SVC_HN_SCREENCAST)
    }
}
