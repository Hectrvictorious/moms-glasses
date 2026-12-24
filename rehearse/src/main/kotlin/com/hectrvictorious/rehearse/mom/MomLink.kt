package com.hectrvictorious.rehearse.mom

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** One ask and what came of it; [words] is null until her phone answers. */
data class Answer(val id: String, val act: String, val t: Long, val ok: Boolean? = null, val words: String? = null)

/**
 * A look at her screen. [key] is the ask that started it, and every picture of it carries it. [picture] is the newest
 * picture shown, null until one comes; [words] says what's happening when there is no picture to say it.
 */
data class Look(val key: String, val askedAt: Long, val note: FrameNote? = null, val jpeg: ByteArray? = null, val words: String = "") {
    // A picture is never changed once shown: the same one is the same bytes.
    override fun equals(other: Any?) =
        other is Look && key == other.key && askedAt == other.askedAt && note == other.note && jpeg === other.jpeg && words == other.words

    override fun hashCode() = key.hashCode() * 31 + (note?.n ?: 0)
}

data class MomState(
    /** Her phone's newest status report. */
    val report: MomReport? = null,
    /** This app's asks, newest first. */
    val answers: List<Answer> = emptyList(),
    /** Her log, once all its parts came. */
    val log: List<String>? = null,
    /** Why ntfy.sh can't be reached, or empty. */
    val trouble: String = "",
    val look: Look? = null,
)

/**
 * Mom's phone as Josh's Glasses reaches it, the way his page did before ntfy.sh stopped taking a web page's sends: her
 * reports read from her topic, his asks sealed and sent to hers, and her answers matched to them. A slow read now and
 * then ([refresh]); after an ask, and while a look at her screen lasts, her topic as one long request, so answers and
 * pictures arrive as she sends them.
 */
class MomLink(
    val code: MomCode,
    private val relay: Relay,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val _state = MutableStateFlow(MomState())
    val state: StateFlow<MomState> = _state.asStateFlow()

    private val taking = Mutex()
    @Volatile private var since = "12h"
    private val quiet = ConcurrentHashMap<String, Pair<String, Long>>()
    private val logs = mutableMapOf<String, MutableMap<Int, List<String>>>()
    private var streaming: Job? = null
    @Volatile private var quickUntil = 0L
    private var stillAt = 0L
    private val pictures = Channel<String>(Channel.CONFLATED)
    @Volatile private var opening: String? = null

    init {
        // Only the newest picture is fetched: any that came while one was on its way wait for the next round.
        scope.launch { for (url in pictures) show(url) }
    }

    /** Reads what her phone sent since the last read; false when ntfy couldn't be reached. */
    suspend fun refresh(): Boolean {
        if (streaming?.isActive == true) return true
        val events = relay.read(code.up, since)
        if (events == null) {
            trouble("Can't reach ntfy.sh right now.")
            return false
        }
        trouble("")
        for (e in events) take(e)
        return true
    }

    /**
     * Asks her phone to [act]; the ask's id. A tap or swipe made on a picture carries it ([anchored]), so her phone does
     * it only if her screen still looks that way.
     */
    suspend fun ask(
        act: String,
        x: Double? = null, y: Double? = null, x2: Double? = null, y2: Double? = null,
        hold: Boolean? = null, text: String? = null, anchored: Boolean = false, id: String = newId(),
    ): String {
        val on = _state.value.look?.note?.takeIf { anchored }
        val a = MomAsk(id, now(), act, x, y, x2, y2, hold, text, on?.v, on?.n)
        if (act in Act.QUIET) quiet[id] = act to a.t else remember(Answer(id, act, a.t))
        val status = relay.send(code.down, Sealing.seal(code.key, Sealing.DOWN, a.json()))
        if (status !in 200..299) {
            answered(id, false, if (status < 0) "Couldn't send it: ntfy.sh couldn't be reached." else "Couldn't send it: ntfy.sh answered $status.")
        } else if (act !in Act.QUIET) {
            listen(QUICK_MS)
        }
        return id
    }

    /**
     * Sends her phone a new Claude key, sealed like every ask; the ask's id, or null when [text] isn't a Claude key.
     * Only her phone's answer is kept here, never the key.
     */
    suspend fun newAiKey(text: String): String? = claudeKey(text)?.let { ask(Act.AI_KEY, text = it) }

    /**
     * Starts a look at her screen; the ask's id, or null when one is open. Her phone's first answer, and then her
     * pictures, come on the stream. With the first picture, [page] is opened on her screen.
     */
    suspend fun startLook(page: String? = null): String? {
        if (_state.value.look != null) return null
        val id = newId()
        opening = page
        _state.update { it.copy(look = Look(id, now(), words = "Asking her phone…")) }
        stillAt = now()
        return ask(Act.SCREEN_START, id = id)
    }

    suspend fun stopLook() {
        if (_state.value.look == null) return
        endLook()
        ask(Act.SCREEN_STOP)
    }

    /** On a tap, swipe, button or typing on the picture of her screen; the ask's id. Nothing while no look is open. */
    suspend fun hand(act: String, x: Double? = null, y: Double? = null, x2: Double? = null, y2: Double? = null, hold: Boolean? = null, text: String? = null, anchored: Boolean = true): String? {
        val look = _state.value.look ?: return null
        _state.update { it.copy(look = look.copy(words = if (act == Act.SCREEN_TYPE) "Typing it…" else "")) }
        return ask(act, x, y, x2, y2, hold, text, anchored)
    }

    /** Called now and then while the look is on screen: once a minute, "still looking" keeps it going on her phone. */
    suspend fun stillLooking() {
        val look = _state.value.look ?: return
        if (now() - stillAt < STILL_MS) return
        stillAt = now()
        if (look.note == null && now() - look.askedAt > STILL_MS) lookWords("No picture yet. Her phone may be offline or asleep.")
        ask(Act.SCREEN_STILL)
    }

    /** Her topic as one long request for [ms], and for as long as a look lasts. */
    @Synchronized
    fun listen(ms: Long) {
        quickUntil = maxOf(quickUntil, now() + ms)
        if (streaming?.isActive == true) return
        streaming = scope.launch {
            var wait = 1_000L
            while (isActive && wanted()) {
                // A look's stream is taken again every minute or so, so one that ends lets the stream end too.
                val left = if (_state.value.look != null) LOOK_STREAM_MS else (quickUntil - now()).coerceAtLeast(1)
                try {
                    val ended = withTimeoutOrNull(left) {
                        relay.stream(code.up, since).collect { e -> trouble(""); take(e) }
                        true
                    }
                    // ntfy ended it rather than the clock: a moment before asking again.
                    if (ended == true) delay(wait)
                    wait = 1_000L
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    trouble("Can't reach ntfy.sh right now (${e.message ?: e.javaClass.simpleName}). Trying again.")
                    if (_state.value.look?.note == null) lookWords("Her pictures can't get through right now. Trying again.")
                    delay(wait)
                    wait = (wait * 2).coerceAtMost(30_000)
                }
            }
        }
    }

    /** Stops listening, as when Josh's Glasses goes to the background. */
    @Synchronized
    fun quieten() {
        quickUntil = 0
        streaming?.cancel()
        streaming = null
    }

    private fun wanted() = _state.value.look != null || now() < quickUntil

    private suspend fun take(e: NtfyEvent) = taking.withLock {
        if (e.id.isNotEmpty()) since = e.id
        if (e.file != null) {
            // A picture for the look open now; not one from hours ago, read again with the rest.
            val look = _state.value.look
            if (PICTURE.matches(e.file) && e.url != null && look != null && e.time * 1000 >= look.askedAt - PICTURE_SLACK_MS) pictures.trySend(e.url)
            return@withLock
        }
        val plain = Sealing.open(code.key, Sealing.UP, e.message ?: return@withLock) ?: return@withLock
        val r = MomReport.read(plain) ?: return@withLock
        when (r.kind) {
            MomReport.STATUS -> _state.update { s -> if (s.report == null || r.t >= s.report.t) s.copy(report = r) else s }
            MomReport.DONE -> r.ask?.let { answered(it, r.ok, r.words) }
            MomReport.LOG -> r.ask?.let { id ->
                val parts = logs.getOrPut(id) { mutableMapOf() }
                parts[r.part ?: 1] = r.lines
                val count = r.parts ?: 1
                if (parts.size >= count) _state.update { it.copy(log = (1..count).flatMap { n -> parts[n].orEmpty() }) }
            }
            MomReport.SCREEN_NOTE -> if (r.ask == _state.value.look?.key) lookWords(r.words.orEmpty())
            MomReport.SCREEN_END -> if (r.ask == _state.value.look?.key) {
                remember(Answer("${r.ask}-end", "screen_end", r.t, true, r.words))
                endLook()
            }
        }
    }

    private fun answered(id: String, ok: Boolean?, words: String?) {
        val look = _state.value.look
        quiet.remove(id)?.let { (act, t) ->
            // A hand on her screen is answered only when it didn't go: it shows by the picture, and in what happened.
            if (look != null) lookWords(words.orEmpty())
            remember(Answer(id, act, t, ok, words))
            return
        }
        // Answers to asks from elsewhere (his page, another phone) aren't this app's to show.
        if (_state.value.answers.none { it.id == id }) return
        _state.update { s -> s.copy(answers = s.answers.map { if (it.id == id) it.copy(ok = ok, words = words) else it }) }
        if (look != null && id == look.key) {
            if (ok == false) endLook() else if (look.note == null) lookWords(words.orEmpty())
        }
    }

    private suspend fun show(url: String) {
        val key = _state.value.look?.key ?: return
        val bytes = relay.fetch(url)
        if (bytes == null) {
            lookWords("A picture didn't arrive.")
            return
        }
        val picture = Picture.split(Sealing.openBytes(code.key, Sealing.FRAME, bytes)) ?: return
        _state.update { s ->
            val look = s.look
            // Another look's picture, or an older one than shown.
            if (look == null || look.key != key || picture.note.v != key || (look.note != null && picture.note.n < look.note.n)) s
            else s.copy(look = look.copy(note = picture.note, jpeg = picture.jpeg, words = ""))
        }
        // Only now is her helper known to answer, and her screen to say that he is looking.
        opening?.let { page ->
            opening = null
            ask(Act.SCREEN_OPEN, text = page)
        }
    }

    private fun endLook() {
        _state.update { it.copy(look = null) }
        if (!wanted()) streaming?.cancel()
    }

    private fun lookWords(words: String) = _state.update { s -> s.look?.let { s.copy(look = it.copy(words = words)) } ?: s }

    private fun remember(a: Answer) = _state.update { s ->
        s.copy(answers = (listOf(a) + s.answers.filter { it.id != a.id }).sortedByDescending { it.t }.take(KEPT))
    }

    private fun trouble(words: String) {
        if (_state.value.trouble != words) _state.update { it.copy(trouble = words) }
    }

    companion object {
        /** How long after an ask her topic is listened to. */
        const val QUICK_MS = 90_000L
        const val STILL_MS = 60_000L
        const val LOOK_STREAM_MS = 60_000L
        const val KEPT = 20

        /** How far ntfy's clock and this phone's may differ, for telling a look's pictures from older ones. */
        const val PICTURE_SLACK_MS = 5 * 60_000L
        private val PICTURE = Regex("""f\d+\.bin""")
    }
}
