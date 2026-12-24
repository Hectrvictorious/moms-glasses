package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.follow.Follower
import com.hectrvictorious.rehearse.follow.Manuscript
import com.hectrvictorious.rehearse.follow.PrompterLines
import com.hectrvictorious.rehearse.glasses.Teleprompter
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.InputsRequest
import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.LayoutColor
import com.macedonga.visor.kit.protocol.LayoutStyle
import com.macedonga.visor.kit.protocol.Methods
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.protocol.Topics
import com.macedonga.visor.kit.protocol.Transcript
import com.macedonga.visor.kit.protocol.TranscriptRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * The sermon on the Display in a window of our own, kept at his place by our own [Follower] instead of the glasses' own
 * voice-following, which jumped to words repeated elsewhere in the sermon. The Display hears him (its own recognition,
 * its own microphones) and the Follower looks near his place, so a phrase said twice can't pull the page away. The
 * window shows short lines: the one he is on in amber, the one before dimmed, and five more after it, so he reads on
 * while the glasses catch up. It moves a line at a time; a swipe on the touchpad or the band moves it a line too.
 * Shown again within the hour, the same sermon goes on from where it was, unless it was closed on purpose. Where the
 * Display stops hearing him, his phone can hear for it ([hear]). Where it can't draw the window or won't hear for
 * apps, [fallback] (Meta's own teleprompter) takes the sermon.
 */
class OwnPrompter(
    private val visor: () -> Visor?,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
    private val fallback: Teleprompter = VisorPrompter(visor, say),
    private val clock: () -> Long = System::currentTimeMillis,
    /** How long Meta's teleprompter counts as open for so many words: a slow reading of them, and some. */
    private val metaMs: (words: Int) -> Long = { 15 * 60_000L + it * 700L },
    private val ears: (Visor) -> Flow<Transcript> = { it.voice.transcripts(TranscriptRequest { partials = true }) },
) : Teleprompter {
    private val turns = Mutex()
    private var reading: Job? = null
    private var ours: Visor? = null
    private var onFallback = false

    /** Where the last reading got to, to go on from there when the same sermon is shown again soon. */
    private class Place(val text: String, val word: Int, val at: Long)

    @Volatile private var place: Place? = null

    private val _word = MutableStateFlow<Int?>(null)

    /** The word he has reached while our window is on the Display; null while it isn't. */
    val word: StateFlow<Int?> = _word.asStateFlow()

    private val _showing = MutableStateFlow(false)

    /** Whether the sermon is on the Display, in our window or Meta's teleprompter, as far as the phone knows. */
    val showing: StateFlow<Boolean> = _showing.asStateFlow()

    override suspend fun show(title: String, text: String) = turns.withLock {
        val v = visor() ?: throw IllegalStateException("The glasses aren't connected")
        stop()
        val manuscript = Manuscript.parse(text)
        val lines = PrompterLines.of(manuscript)
        if (lines.size == 0) throw IllegalStateException("There are no words in it.")
        refusal(v)?.let { why -> return@withLock onMeta(title, text, why) }
        // Refused, the Display is not asked again for a while: Meta's takes it at once, unless the phone does the hearing.
        val denied = denied?.takeIf { clock() - deniedAt < DENIED_MS }
        if (denied != null && !phoneHears()) {
            try {
                return@withLock onMeta(title, text, "the Display refused to hear for apps before")
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("prompter: Meta's own didn't show (${x.message}); ours it is, the phone hears")
                runCatching { fallback.close() }
            }
        }
        val from = resumeAt(text, manuscript.words.size)
        val next = Reader(v, title, text, manuscript, lines, from, denied)
        try {
            next.draw()
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            return@withLock onMeta(title, text, "the Display didn't draw our window (${x.message})")
        }
        open(v, next)
        say("prompter shows $title in our window, from word $from of ${manuscript.words.size}")
    }

    /** [next]'s window is drawn: it reads from here. */
    private fun open(v: Visor, next: Reader) {
        ours = v
        _word.value = next.at
        _showing.value = true
        _trouble.value = next.denied
        reader = next
        reading = scope.launch { next.run() }
    }

    @Volatile private var reader: Reader? = null

    // Why the glasses refuse to let us hear him, once they have.
    @Volatile private var denied: String? = null
    @Volatile private var deniedAt = 0L
    @Volatile private var phoneAt: Long? = null

    /** Whether the phone heard him a moment ago. */
    private fun phoneHears() = phoneAt?.let { clock() - it < PHONE_MS } == true

    private val _trouble = MutableStateFlow<String?>(null)

    /** Why the Display can't hear him now, or null while it can, for the phone to show. */
    val trouble: StateFlow<String?> = _trouble.asStateFlow()

    /** What the phone's own microphone heard him say; it moves the window in place of what the Display hears. */
    fun hear(text: String, final: Boolean) {
        phoneAt = clock()
        reader?.phoneHeard(text, final)
    }

    /** The glasses came back, perhaps after a restart: they may let us hear him now. */
    fun askAgain() {
        denied = null
    }

    override suspend fun close() = turns.withLock {
        stop()
        // Closed on purpose: the next time is from the top.
        place = null
        say("prompter closed")
    }

    /** Makes way for another window of ours, keeping his place for when the sermon comes back within the hour. */
    suspend fun leave() = turns.withLock {
        if (_showing.value) say("prompter makes way")
        stop()
    }

    private suspend fun onMeta(title: String, text: String, why: String) {
        say("prompter: Meta's own, as $why")
        fallback.show(title, text)
        onFallback = true
        _showing.value = true
        // The glasses never say when their own is closed there: taken as over once it must have been read.
        metaEnds = scope.launch {
            delay(metaMs(text.split(Regex("\\s+")).size))
            say("prompter: Meta's own counts as closed by now")
            _showing.value = false
        }
    }

    private var metaEnds: Job? = null

    private suspend fun handOver(from: Reader, title: String, text: String, why: String?) = turns.withLock {
        if (reader !== from) return@withLock
        denied = why ?: "not allowed"
        deniedAt = clock()
        stop()
        val at = place?.word ?: 0
        place = null
        try {
            onMeta(title, text, "the Display refused to hear for apps ($why)")
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            say("prompter: Meta's own didn't show (${x.message}); ours comes back, for the phone to hear")
            // It may only have been slow to say so.
            runCatching { fallback.close() }
            val v = visor() ?: return@withLock
            val next = from.again(v, at, denied)
            try {
                next.draw()
                open(v, next)
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("prompter: our window didn't come back (${x.message})")
            }
        }
    }

    private suspend fun stop() {
        reading?.cancelAndJoin()
        reading = null
        reader = null
        metaEnds?.cancel()
        metaEnds = null
        _trouble.value = null
        ours?.let { v -> runCatching { v.display.layout.close() } }
        ours = null
        if (onFallback) runCatching { fallback.close() }
        onFallback = false
        _word.value = null
        _showing.value = false
    }

    /** Why our window can't follow him on [v], or null when it can. */
    private suspend fun refusal(v: Visor): String? {
        // Asking for the scopes opens the connection, which also says what this Visor can do.
        val scopes = try {
            v.scopes()
        } catch (x: CancellationException) {
            throw x
        } catch (x: Exception) {
            return "Visor didn't say what it allows (${x.message})"
        }
        return when {
            !v.supports(Methods.DISPLAY_LAYOUT_SHOW) -> "these glasses can't show windows from this app"
            !v.supports(Topics.VOICE_TRANSCRIPTS) -> "these glasses don't share what they hear"
            Scope.MICROPHONE !in scopes -> "hearing him isn't allowed"
            else -> null
        }
    }

    /** The word to start [text] from: where it got to, if that was within the hour and not at its end. */
    private fun resumeAt(text: String, words: Int): Int {
        val last = place ?: return 0
        if (last.text != text || clock() - last.at > RESUME_MS || last.word >= words - END_WORDS) return 0
        return last.word.coerceIn(0, words)
    }

    /** What the window shows: the line he is on, and whether the Display has stopped hearing him. */
    private data class View(val line: Int, val deaf: Boolean)

    private inner class Reader(
        private val v: Visor,
        private val title: String,
        private val text: String,
        private val manuscript: Manuscript,
        private val lines: PrompterLines,
        from: Int,
        /** Why the Display won't hear him, when it is known not to: only the phone does. */
        val denied: String? = null,
    ) {
        private val follower = Follower(manuscript).apply { jumpTo(from) }
        private val view = MutableStateFlow(View(lines.lineOf(from), deaf = denied != null && !phoneHears()))
        @Volatile private var drawn: View? = null
        @Volatile private var gone = false
        @Volatile var at = from
            private set

        /** The same sermon in a new window on [v], from [word]. */
        fun again(v: Visor, word: Int, denied: String?) = Reader(v, title, text, manuscript, lines, word.coerceIn(0, manuscript.words.size), denied)

        suspend fun draw() = draw(view.value)

        private suspend fun draw(it: View) {
            v.display.layout.show(window(it))
            drawn = it
        }

        suspend fun run() {
            try {
                coroutineScope {
                    // A StateFlow hands over only the newest view: a draw never waits behind an older one.
                    launch {
                        view.collect { now ->
                            if (now == drawn) return@collect
                            try {
                                draw(now)
                            } catch (x: CancellationException) {
                                throw x
                            } catch (x: Exception) {
                                say("prompter: line ${now.line} not drawn (${x.message})")
                            }
                        }
                    }
                    if (denied == null) launch { hear() }
                    launch { swipes() }
                    // Back on the glasses, or another app's window over ours: this reading is over. The first state
                    // is the one now, so a back before this point still counts.
                    val end = v.display.layout.state.first { !it.showing }
                    gone = true
                    say("prompter: off the Display (${end.reason})")
                    coroutineContext.cancelChildren()
                }
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("prompter: stopped (${x.message})")
            } finally {
                gone = true
                place = Place(text, at, clock())
                _word.value = null
                _showing.value = false
                _trouble.value = null
            }
        }

        private suspend fun hear() {
            var failures = 0
            while (!gone) {
                try {
                    ears(v).collect { heard ->
                        failures = 0
                        hearing()
                        // One of the two at a time, or the same words would count twice.
                        if (!phoneHears()) heard(heard.text, final = !heard.partial)
                    }
                    if (gone) return
                    say("prompter: the Display stopped hearing; listening again")
                } catch (x: CancellationException) {
                    throw x
                } catch (x: Exception) {
                    if (gone) return
                    failures++
                    say("prompter: hearing failed (${x.message})")
                    // The Display won't let apps hear him: Meta's own teleprompter follows his voice without asking.
                    if (refused(x) && !phoneHears()) {
                        scope.launch { handOver(this@Reader, title, text, x.message) }
                        return
                    }
                    if (failures >= MAX_FAILURES) {
                        _trouble.value = x.message ?: x.javaClass.simpleName
                        if (!phoneHears()) view.update { it.copy(deaf = true) }
                    }
                }
                delay(RETRY_MS * failures.coerceIn(1, MAX_FAILURES))
            }
        }

        private fun refused(x: Exception): Boolean =
            (x as? KitException)?.reason == DENIED || x.message.orEmpty().let { "permission" in it && "denied" in it }

        private fun hearing() {
            _trouble.value = null
            if (view.value.deaf) view.update { it.copy(deaf = false) }
        }

        fun phoneHeard(text: String, final: Boolean) {
            if (gone) return
            if (view.value.deaf) view.update { it.copy(deaf = false) }
            heard(text, final)
        }

        private fun heard(text: String, final: Boolean) {
            val now = synchronized(follower) { follower.hear(text, final) }
            // A little ahead of the words heard: the recognizer runs behind his voice, and his eyes run ahead of it.
            moved(now, lines.lineOf(now + LEAD_WORDS))
        }

        private fun moved(word: Int, line: Int) {
            at = word
            _word.value = word
            view.update { it.copy(line = line) }
        }

        private suspend fun swipes() {
            try {
                v.glasses.inputs(InputsRequest { sources = listOf(InputSource.TOUCHPAD, InputSource.BAND) }).collect { input ->
                    when (input.action) {
                        in FORWARD -> nudge(1)
                        in BACKWARD -> nudge(-1)
                        else -> Unit
                    }
                }
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("prompter: no swipes (${x.message})")
            }
        }

        private fun nudge(by: Int) {
            val line = (view.value.line + by).coerceIn(0, lines.size - 1)
            val first = lines[line].firstWord
            synchronized(follower) { follower.jumpTo(first) }
            moved(first, line)
        }

        private fun window(it: View): Layout = Layout {
            padding = PADDING
            gap = GAP
            val now = it.line
            val start = (now - LINES_BEFORE).coerceAtLeast(0)
            val end = (now + LINES_AFTER).coerceAtMost(lines.size - 1)
            for (i in start..end) {
                val line = lines[i]
                val tint = when {
                    i < now -> SAID
                    i == now -> NOW
                    else -> LayoutColor.PRIMARY
                }
                // A new paragraph keeps a little space above it.
                column {
                    if (line.paragraphStart && i > start) paddingTop = PARAGRAPH_GAP
                    text(line.text) {
                        style = LayoutStyle.BODY
                        color = tint
                    }
                }
            }
            if (it.deaf) text("Not hearing you. Swipe, or press Listen on your phone.") { style = LayoutStyle.META }
        }
    }

    private companion object {
        const val LINES_BEFORE = 1
        const val LINES_AFTER = 5
        const val PADDING = 28
        const val GAP = 4
        const val PARAGRAPH_GAP = 14

        /** How far past the last word heard the window counts him. */
        const val LEAD_WORDS = 2
        const val MAX_FAILURES = 5
        const val RETRY_MS = 1_000L

        /** The reason of a refusal for want of a permission on the glasses. */
        const val DENIED = "permission_denied"

        /** How long after the phone last heard him the Display's own hearing counts again. */
        const val PHONE_MS = 10_000L

        /** How long a refusal to hear him stands before the Display is asked again. */
        const val DENIED_MS = 60 * 60_000L
        const val RESUME_MS = 60 * 60_000L

        /** Read to within this many words of the end: the next time is from the top. */
        const val END_WORDS = 10

        // On the Display a swipe comes as navigation while a window shows; elsewhere as a swipe.
        val FORWARD = setOf(InputAction.NAV_DOWN, InputAction.NAV_RIGHT, InputAction.SWIPE_FORWARD)
        val BACKWARD = setOf(InputAction.NAV_UP, InputAction.NAV_LEFT, InputAction.SWIPE_BACKWARD)

        // His own amber for the line he's on; the one just said, grey.
        val NOW = LayoutColor("#F2A541")
        val SAID = LayoutColor("#7A808A")
    }
}
