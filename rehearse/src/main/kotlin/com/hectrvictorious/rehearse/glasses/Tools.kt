package com.hectrvictorious.rehearse.glasses

import com.hectrvictorious.rehearse.boat.BoatBook
import com.hectrvictorious.rehearse.boat.BoatDay
import com.hectrvictorious.rehearse.boat.BoatNow
import com.hectrvictorious.rehearse.landing.Item
import com.hectrvictorious.rehearse.landing.Landing
import com.hectrvictorious.rehearse.landing.LandingBook
import com.hectrvictorious.rehearse.landing.Today
import com.macedonga.visor.kit.protocol.ToolSpec
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

// What Claude can do for Josh through his glasses, offered to Visor's assistant as tools: read The Landing's list for
// today, check a line off (or put it back), send it something new, open the list in its own window on the Display,
// put a sermon on the Display's teleprompter, put words of its own or pictures from the web there, and tell of the Swan's Island boat or show it on the Display.
// Visor waits 15 seconds for an answer, so the network gets a few seconds and the rest waits for the next sync.

/** A manuscript on Rehearse's shelf. */
data class Sermon(val id: String, val title: String, val words: Int)

/** Rehearse's shelf, newest first. */
interface SermonShelf {
    fun list(): List<Sermon>

    fun text(id: String): String?
}

/** The Display's teleprompter. */
interface Teleprompter {
    suspend fun show(title: String, text: String)

    suspend fun close()
}

/** The Landing's list in a window of its own on the Display, where he checks lines off with the band. */
interface LandingScreen {
    /** Puts today's list on the Display; throws with the reason when it can't. */
    suspend fun show()

    suspend fun close()
}

/** The boat app's window on the Display: the next boat each way, later ones a swipe away. */
interface BoatScreen {
    /** Puts the boat on the Display; throws with the reason when it can't. */
    suspend fun show()

    suspend fun close()
}

/** What a tool tells Claude; [error] when it couldn't do it, and [text] says why. */
data class ToolReply(val text: String, val error: Boolean = false)

class GlassesTools(
    /** The Landing as this phone holds it, or null before it is linked. */
    private val book: () -> LandingBook?,
    private val shelf: SermonShelf,
    /** Null when the glasses have no display. */
    private val prompter: () -> Teleprompter?,
    /** Where a sync or a send carries on when Claude can't wait for it. */
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Opens the Claude app on Josh's phone and says how it went; null where this app can't (offered only then). */
    private val phone: () -> (() -> String)? = { null },
    /** The same for the Claude Duet app, which is an app of its own. */
    private val duet: () -> (() -> String)? = { null },
    /** The list's own window on the Display; null when the glasses have no display or the app may not use it. */
    private val window: () -> LandingScreen? = { null },
    /** The boat app as this phone holds it: the timetable needs nothing more, the weather and the cars need it. */
    private val boat: () -> BoatBook? = { null },
    /** The boat's window on the Display; null when the glasses have no display or the app may not use it. */
    private val boatWindow: () -> BoatScreen? = { null },
    /** The phone's own screen's window on the Display; null when it can't show now. */
    private val phoneWindow: () -> PhoneScreenWindow? = { null },
    /** Whether this app can show the phone's screen at all (offered only then). */
    private val phoneOffered: () -> Boolean = { false },
    /** Claude's own words and pictures on the Display; null when the glasses have no display or the app may not use it. */
    private val screen: () -> ClaudeScreen? = { null },
    /** Finds pictures on the web. */
    private val pictures: Pictures? = null,
) {
    /** The tools offered now: the phone's Claude and the phone's screen only inside the glasses app. */
    val specs: List<ToolSpec>
        get() = base + listOfNotNull(phoneSpec.takeIf { phone() != null }, duetSpec.takeIf { duet() != null }) + if (phoneOffered()) screenSpecs else emptyList()

    private val screenSpecs = listOf(
        ToolSpec {
            name = PHONE_SCREEN_SHOW
            description = "Shows Josh's phone screen on his glasses' Display, a picture at a time, so he can look at his " +
                "phone and tap things on it without taking it out: he swipes on the band to move a box from one button to " +
                "the next and pinches to tap it; Scroll, Back and Home come after the screen's buttons. Use it when he " +
                "asks to see, show, open or mirror his phone or its screen on his glasses."
        },
        ToolSpec {
            name = PHONE_SCREEN_CLOSE
            description = "Closes the window with Josh's phone screen on the Display."
        },
    )

    private val phoneSpec = ToolSpec {
        name = PHONE_CLAUDE
        description = "Opens the Claude app on Josh's phone, listening where it can, so he can talk to Claude there on " +
            "his own Claude plan. Use it when he asks to talk to Claude on his phone, open Claude, or continue there. For Duet, use phone_duet."
    }

    private val duetSpec = ToolSpec {
        name = PHONE_DUET
        description = "Opens the Claude Duet app on Josh's phone, so he can talk to Duet there through his glasses, on his " +
            "own Claude plan. Use it when he asks to talk to Duet, open Duet, or ask Duet something. You can't pass a " +
            "message to Duet or read its answers: tell him what this tool says to do next."
    }

    private val base: List<ToolSpec> = listOf(
        ToolSpec {
            name = TODAY
            description = "Josh's list for today from The Landing, his daily page: the reminders, the day's list, the one " +
                "thing, and which are done. Use it when he asks what's next, what's left, or what's on his list today."
        },
        ToolSpec {
            name = CHECK_OFF
            description = "Checks a line off Josh's list for today in The Landing (a reminder, a task or a line of the day's " +
                "list), or with undo puts it back. Give the line in his words or its title from landing_today. When " +
                "several lines fit, it lists them so you can ask which."
            schema = schema(
                "item" to prop("string", "The line, in Josh's words or as landing_today gave it."),
                "undo" to prop("boolean", "True to put a checked-off line back on the list."),
                required = listOf("item"),
            )
        },
        ToolSpec {
            name = ADD
            description = "Sends something new to The Landing in Josh's words, a task, a reminder or a note, for its next " +
                "pass to file. Use it when he says to add or remember something for The Landing or his list."
            schema = schema("text" to prop("string", "What to add, in Josh's words."), required = listOf("text"))
        },
        ToolSpec {
            name = LANDING_SHOW
            description = "Opens Josh's list for today from The Landing on his glasses' Display, in a window of its own: he " +
                "swipes on the band to move from line to line and pinches to check one off or put it back. Use it when he " +
                "asks to see, show or open his list or The Landing on his glasses."
        },
        ToolSpec {
            name = LANDING_CLOSE
            description = "Closes the window with Josh's Landing list on the Display."
        },
        ToolSpec {
            name = SERMON_SHOW
            description = "Puts one of Josh's sermon manuscripts from his phone on the Display's teleprompter, where it " +
                "keeps his place as he reads aloud. Without a title it shows the one he opened last."
            schema = schema("title" to prop("string", "Words from the sermon's title. Leave out for the last one opened."))
        },
        ToolSpec {
            name = SERMON_CLOSE
            description = "Takes the sermon off the Display's teleprompter."
        },
        ToolSpec {
            name = BOAT_TIMES
            description = "The ferry between Bass Harbor and Swan's Island, from Josh's boat app: the next boats each way " +
                "and how long until they go, a day's timetable, the crossing's wind, seas and how rough it will be, the " +
                "island's car reservation counts, New England 511 notices, the boat on the run, and trips Josh or Sarah " +
                "planned. Use it when he asks about the boat or the ferry: when's the next boat, will it be rough, is there " +
                "room for the car."
            schema = schema("day" to prop("string", "Leave out for today. Otherwise tomorrow, a weekday, or the date as YYYY-MM-DD."))
        },
        ToolSpec {
            name = BOAT_SHOW
            description = "Opens the boat on Josh's glasses' Display, in a window of its own: the next boat each way with how " +
                "long until it goes, the ride and the car reservations; he swipes on the band for later boats. Use it " +
                "when he asks to see or show the boat, the ferry or the boat app on his glasses."
        },
        ToolSpec {
            name = BOAT_CLOSE
            description = "Closes the boat's window on the Display."
        },
        ToolSpec {
            name = TEXT_SHOW
            description = "Puts words you write on the screen in Josh's glasses, for him to read: you can show him text, not " +
                "only speak. Use it whenever he asks to see, show, write, spell out or put something on the screen, the " +
                "display or his glasses, and when he asks how a word or phrase is spelled or written, in any language. " +
                "It stays until he closes it. Then say a few words aloud; don't read it all out or spell it letter by letter."
            schema = schema(
                "text" to prop("string", "Exactly what he should read, plain text with its accents, no markdown. A new line for each line or step."),
                "title" to prop("string", "A few words shown small above it, such as To: My Love, in Spanish. Leave out when it needs none."),
                required = listOf("text"),
            )
        },
        ToolSpec {
            name = PICTURE_SHOW
            description = "Finds pictures on the internet and shows them on the screen in Josh's glasses, a swipe from one to the " +
                "next: you can show him pictures. Use it whenever he asks to see something or what it looks like, or for a " +
                "picture, photo or image of it. Give search words; for news, a product, a recipe or anything a web search " +
                "found, also give that page's address and its own picture comes first. The answer says what each picture " +
                "is: if none is what he asked for, say so or try other words."
            schema = schema(
                "search" to prop("string", "What the picture is of, in a few plain words, such as Atlantic puffin or Bass Harbor Head Light."),
                "page" to prop("string", "The https address of a web page about it, or of a picture, exactly as a web search gave it. Leave out without one."),
                required = listOf("search"),
            )
        },
        ToolSpec {
            name = SCREEN_CLEAR
            description = "Takes the words or pictures you put on Josh's Display with $TEXT_SHOW or $PICTURE_SHOW off it."
        },
    )

    suspend fun answer(tool: String, arguments: JsonElement): ToolReply {
        val args = arguments as? JsonObject ?: JsonObject(emptyMap())
        return try {
            when (tool) {
                TODAY -> today()
                CHECK_OFF -> checkOff(args.text("item"), args.flag("undo"))
                ADD -> add(args.text("text"))
                LANDING_SHOW -> landingShow()
                LANDING_CLOSE -> landingClose()
                SERMON_SHOW -> sermonShow(args.text("title"))
                SERMON_CLOSE -> sermonClose()
                BOAT_TIMES -> boatTimes(args.text("day"))
                BOAT_SHOW -> boatShow()
                BOAT_CLOSE -> boatWindow()?.let { it.close(); ToolReply("The boat is off the Display.") } ?: NO_DISPLAY
                TEXT_SHOW -> textShow(args.text("title"), args.text("text"))
                PICTURE_SHOW -> pictureShow(args.text("search"), args.text("page"))
                SCREEN_CLEAR -> screen()?.let { it.close(); ToolReply("The Display is clear.") } ?: NO_DISPLAY
                PHONE_SCREEN_SHOW -> phoneWindow()?.let {
                    it.show()
                    ToolReply("His phone's screen is on the Display. He swipes on the band to move the box, pinches to tap; back on the glasses closes it.")
                } ?: NO_DISPLAY
                PHONE_SCREEN_CLOSE -> phoneWindow()?.let { it.close(); ToolReply("The phone's screen is off the Display.") } ?: NO_DISPLAY
                PHONE_CLAUDE -> phone()?.let { ToolReply(it()) } ?: ToolReply("This app can't open Claude on the phone.", error = true)
                PHONE_DUET -> duet()?.let { ToolReply(it()) } ?: ToolReply("This app can't open Duet on the phone.", error = true)
                else -> ToolReply("No tool called $tool here.", error = true)
            }
        } catch (x: kotlinx.coroutines.CancellationException) {
            throw x
        } catch (x: Exception) {
            ToolReply("It didn't work: ${x.message ?: x.javaClass.simpleName}.", error = true)
        }
    }

    private suspend fun today(): ToolReply {
        val book = book() ?: return NOT_LINKED
        fresh(book)
        val today = book.today() ?: return NO_EDITION
        return ToolReply(describe(today, book))
    }

    private suspend fun checkOff(words: String, undo: Boolean): ToolReply {
        val book = book() ?: return NOT_LINKED
        if (words.isBlank()) return ToolReply("Say which line.", error = true)
        fresh(book)
        val today = book.today() ?: return NO_EDITION
        val candidates = if (undo) today.all.filter { it.done } else today.all.filter { !it.done }
        val item = when (val m = Match.find(words, candidates)) {
            is Match.One -> m.item
            is Match.Several -> return ToolReply(
                "Several lines fit \"$words\": " + m.items.joinToString("; ") { "\"${it.title}\"" } + ". Ask Josh which one.",
                error = true,
            )
            Match.None -> {
                val other = Match.find(words, if (undo) today.all.filter { !it.done } else today.all.filter { it.done })
                if (other is Match.One) {
                    return ToolReply(if (undo) "\"${other.item.title}\" isn't checked off." else "\"${other.item.title}\" is already checked off.")
                }
                return ToolReply(
                    "No line on today's list fits \"$words\". " +
                        if (candidates.isEmpty()) "There's nothing ${if (undo) "checked off" else "left"} to ${if (undo) "put back" else "check off"}."
                        else "The lines are: " + candidates.joinToString("; ") { "\"${it.title}\"" } + ".",
                    error = true,
                )
            }
        }
        val writes = Landing.tick(book.docs.value, today, item.key, !undo, clock())
        if (writes.isEmpty()) return ToolReply("\"${item.title}\" can't be changed from the glasses.", error = true)
        book.write(writes)
        val sent = send(book)
        val after = book.today()
        val left = after?.left.orEmpty()
        return ToolReply(
            buildString {
                append(if (undo) "Put \"${item.title}\" back on the list." else "Checked off \"${item.title}\".")
                append(if (left.isEmpty()) " Everything on today's list is done." else " ${left.size} to go.")
                after?.next(clock())?.let { append(" Next: \"${it.title}\" at ${it.time}.") }
                if (!sent) append(" It's saved on the phone and reaches The Landing when the phone has a connection.")
            },
        )
    }

    private suspend fun add(words: String): ToolReply {
        val book = book() ?: return NOT_LINKED
        val write = Landing.add(words, clock()) ?: return ToolReply("Say what to add.", error = true)
        book.write(listOf(write))
        val sent = send(book)
        return ToolReply(
            "Sent to The Landing: \"${words.trim()}\". Its next pass files it, ${nextPass(clock())}." +
                if (sent) "" else " For now it's saved on the phone, and goes when the phone has a connection.",
        )
    }

    private suspend fun landingShow(): ToolReply {
        val book = book() ?: return NOT_LINKED
        val screen = window() ?: return NO_DISPLAY
        fresh(book)
        screen.show()
        val left = book.today()?.left?.size
        return ToolReply(
            "His Landing list is on the Display now" + (left?.let { if (it == 0) ", all done" else ", $it to go" } ?: "") +
                ". He swipes on the band to move and pinches to check a line off; back on the glasses closes it.",
        )
    }

    private suspend fun landingClose(): ToolReply {
        val screen = window() ?: return NO_DISPLAY
        screen.close()
        return ToolReply("The list is off the Display.")
    }

    private suspend fun sermonShow(title: String): ToolReply {
        val screen = prompter() ?: return NO_DISPLAY
        // Listing checks his sermons folder first, which may mean a trip to OneDrive.
        val all = withContext(Dispatchers.IO) { shelf.list() }
        if (all.isEmpty()) return ToolReply("There are no sermons on the phone yet. Josh can add one in the app's Sermons tab.", error = true)
        val sermon = if (title.isBlank()) all.first() else when (val m = Match.find(title, all.map { Item(it.id, it.title, "", "", false, true) })) {
            is Match.One -> all.first { it.id == m.item.key }
            is Match.Several -> return ToolReply("Several manuscripts fit \"$title\": " + m.items.joinToString("; ") { "\"${it.title}\"" } + ".", error = true)
            Match.None -> return ToolReply("No manuscript fits \"$title\". There are: " + all.take(8).joinToString("; ") { "\"${it.title}\"" } + ".", error = true)
        }
        val text = shelf.text(sermon.id) ?: return ToolReply("That manuscript is gone from the phone.", error = true)
        screen.show(sermon.title, text)
        return ToolReply("On the Display's teleprompter now: \"${sermon.title}\", ${sermon.words} words. It keeps his place as he reads aloud.")
    }

    private suspend fun sermonClose(): ToolReply {
        val screen = prompter() ?: return NO_DISPLAY
        screen.close()
        return ToolReply("The teleprompter is closed.")
    }

    private suspend fun boatTimes(words: String): ToolReply {
        val now = Instant.ofEpochMilli(clock()).atZone(BoatNow.ET)
        val on = day(words, now.toLocalDate()) ?: return ToolReply("Give the day as tomorrow, a weekday or YYYY-MM-DD, not \"$words\".", error = true)
        val book = boat()
        book?.let { b ->
            val job = scope.async { b.refresh() }
            withTimeoutOrNull(SYNC_WAIT_MS) { job.await() }
        }
        val day = book?.day?.value ?: BoatDay(null, null, linked = false)
        return ToolReply(BoatNow.describe(now, day, on.takeIf { it != now.toLocalDate() }))
    }

    private suspend fun boatShow(): ToolReply {
        val screen = boatWindow() ?: return NO_DISPLAY
        screen.show()
        return ToolReply("The boat is on the Display now: the next boat each way. He swipes on the band for later boats; back on the glasses closes it.")
    }

    private suspend fun textShow(title: String, text: String): ToolReply {
        if (text.isBlank()) return ToolReply("Give the words to show.", error = true)
        if (text.length > TextWindow.MOST) return ToolReply("That's too long for the Display: at most ${TextWindow.MOST} characters.", error = true)
        val screen = screen() ?: return NO_DISPLAY
        val pages = screen.words(title, text)
        return ToolReply(
            "The words are on the Display now" + (if (pages > 1) ", $pages pages; he swipes on the band to turn them" else "") +
                ". Back on the glasses closes it.",
        )
    }

    private suspend fun pictureShow(search: String, page: String): ToolReply {
        if (search.isBlank() && page.isBlank()) return ToolReply("Say what the picture is of.", error = true)
        val screen = screen() ?: return NO_DISPLAY
        val found = pictures?.find(search, page).orEmpty()
        if (found.isEmpty()) return ToolReply("No pictures came back for \"$search\". Try other words, or the phone may have no connection.", error = true)
        val shown = screen.pictures(found)
        fun named(p: Picture) = "\"${p.title.ifBlank { "untitled" }.take(120)}\" from ${p.source}"
        return ToolReply(
            "On the Display now: ${named(shown[0])}." +
                (if (shown.size > 1) " A swipe on the band brings the next: " + shown.drop(1).joinToString("; ", postfix = ".", transform = ::named) else "") +
                " Back on the glasses closes it.",
        )
    }

    /** A sync first when the phone's copy is more than a couple of minutes old, given a few seconds. */
    private suspend fun fresh(book: LandingBook) {
        if (clock() - book.status.value.lastOk < FRESH_MS) return
        val job = scope.async { book.sync() }
        withTimeoutOrNull(SYNC_WAIT_MS) { job.await() }
    }

    /** Sends what waits, given a few seconds; true when nothing waits after. */
    private suspend fun send(book: LandingBook): Boolean {
        val job = scope.async { book.flush() }
        withTimeoutOrNull(SEND_WAIT_MS) { job.await() }
        return book.status.value.waiting == 0
    }

    private fun describe(today: Today, book: LandingBook): String = buildString {
        append("The Landing, ${TodayCard.dayName(today.date)}")
        append(if (today.isToday) ", today's edition" else ", yesterday's edition (today's hasn't come yet)")
        book.status.value.lastOk.takeIf { it > 0 }?.let { append(", checked ${clockText(it)}") }
        append(".\n")
        if (today.name.isNotBlank()) append("The day's name: ${today.name}\n")
        today.one?.let { one ->
            append("The one thing: ${one.title}${if (one.done) " (done)" else ""}")
            if (one.firstStep.isNotBlank() && !one.done) append(". First step: ${one.firstStep}")
            append(".\n")
        }
        fun line(it: Item, kind: String) = "- ${it.title}" + listOf(kind, it.time, it.note).filter(String::isNotBlank).joinToString(", ", " (", ")")
        val left = today.left
        append(if (left.isEmpty()) "Nothing left to do.\n" else "Left (${left.size}):\n")
        left.forEach { append(line(it, if (it.key.startsWith("i/")) "" else "reminder")).append('\n') }
        val done = today.all.filter { it.done }
        if (done.isNotEmpty()) append("Done (${done.size}): ").append(done.joinToString("; ") { it.title }).append(".\n")
        val events = today.items.filter { !it.tickable }
        if (events.isNotEmpty()) append("On the calendar: ").append(events.joinToString("; ") { listOf(it.title, it.time).filter(String::isNotBlank).joinToString(" at ") }).append(".\n")
        today.next(clock())?.let { append("Next on the clock: ${it.title} at ${it.time}.\n") }
        if (book.status.value.waiting > 0) append("${book.status.value.waiting} change(s) wait on the phone for a connection.\n")
    }.trim()

    private fun clockText(ms: Long): String = Instant.ofEpochMilli(ms).atZone(Landing.ZONE).format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))

    companion object {
        const val TODAY = "landing_today"
        const val CHECK_OFF = "landing_check_off"
        const val ADD = "landing_add"
        const val LANDING_SHOW = "landing_show"
        const val LANDING_CLOSE = "landing_close"
        const val SERMON_SHOW = "sermon_show"
        const val SERMON_CLOSE = "sermon_close"
        const val PHONE_CLAUDE = "phone_claude"
        const val PHONE_DUET = "phone_duet"
        const val BOAT_TIMES = "boat_times"
        const val BOAT_SHOW = "boat_show"
        const val BOAT_CLOSE = "boat_close"
        const val TEXT_SHOW = "text_show"
        const val PICTURE_SHOW = "picture_show"
        const val SCREEN_CLEAR = "screen_clear"
        const val PHONE_SCREEN_SHOW = "phone_screen_show"
        const val PHONE_SCREEN_CLOSE = "phone_screen_close"

        private const val FRESH_MS = 2 * 60_000L
        private const val SYNC_WAIT_MS = 5_000L
        private const val SEND_WAIT_MS = 3_000L

        private val NOT_LINKED = ToolReply(
            "The Landing isn't linked on Josh's phone yet. In Josh's Glasses he pastes the link from The Landing (Horizon, This device, Copy the link).",
            error = true,
        )
        private val NO_EDITION = ToolReply("No edition of The Landing has reached the phone yet.", error = true)
        private val NO_DISPLAY = ToolReply("The Display isn't available: these glasses have no display, or Josh's Glasses may not use it.", error = true)

        /** When The Landing's next pass runs, as its page says it. */
        fun nextPass(nowMs: Long): String {
            val c = Landing.clockNow(nowMs)
            return if (c < 8) "before 9 this morning" else if (c < 13) "about 1:15 this afternoon" else "before 9 tomorrow morning"
        }

        /** The day Josh means: today when he names none, tomorrow, a weekday (the next one, today's own included), a date. */
        fun day(words: String, today: LocalDate): LocalDate? {
            val w = words.trim().lowercase().removeSuffix(".").removePrefix("this ").trim()
            if (w.isEmpty() || w in setOf("today", "tonight", "now", "morning", "afternoon", "evening")) return today
            if (w == "tomorrow") return today.plusDays(1)
            runCatching { return LocalDate.parse(w) }
            Regex("^(\\d{1,2})/(\\d{1,2})(?:/(\\d{2}|\\d{4}))?$").find(w)?.destructured?.let { (m, d, y) ->
                val year = when (y.length) { 0 -> today.year; 2 -> 2000 + y.toInt(); else -> y.toInt() }
                val date = runCatching { LocalDate.of(year, m.toInt(), d.toInt()) }.getOrNull() ?: return null
                return if (y.isEmpty() && date.isBefore(today.minusDays(1))) date.plusYears(1) else date
            }
            val next = w.startsWith("next ")
            val name = w.removePrefix("next ").trim().removeSuffix("s")
            val weekday = DayOfWeek.entries.firstOrNull { name.length >= 3 && it.name.lowercase().startsWith(name) } ?: return null
            val date = today.with(TemporalAdjusters.nextOrSame(weekday))
            return if (next && date == today) date.plusWeeks(1) else date
        }

        private fun prop(type: String, description: String) = JsonObject(mapOf("type" to JsonPrimitive(type), "description" to JsonPrimitive(description)))

        private fun schema(vararg props: Pair<String, JsonObject>, required: List<String> = emptyList()) = JsonObject(
            buildMap {
                put("type", JsonPrimitive("object"))
                put("properties", JsonObject(props.toMap()))
                if (required.isNotEmpty()) put("required", JsonArray(required.map(::JsonPrimitive)))
            },
        )

        private fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.contentOrNull.orEmpty()

        private fun JsonObject.flag(name: String): Boolean = (this[name] as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.contentOrNull == "true") } ?: false
    }
}

/** Finds the line Josh means from a few of his words. */
internal object Match {
    sealed interface Result
    class One(val item: Item) : Result
    class Several(val items: List<Item>) : Result
    data object None : Result

    private val SKIP = setOf(
        "a", "an", "the", "my", "to", "for", "of", "and", "on", "about", "with", "in", "at", "up", "i", "it", "that", "this",
        "off", "check", "checked", "done", "mark", "item", "line", "task", "reminder", "list", "please", "today", "today's",
    )
    private val WORD = Regex("[\\p{L}\\p{N}']+")

    fun words(text: String): Set<String> = WORD.findAll(text.lowercase()).map { it.value.trim('\'').removeSuffix("'s") }
        .filter { it.isNotEmpty() && it !in SKIP }.map(::stem).toSet()

    private fun stem(w: String): String = when {
        w.length > 5 && w.endsWith("ing") -> w.dropLast(3)
        w.length > 4 && w.endsWith("ed") -> w.dropLast(2)
        w.length > 3 && w.endsWith("s") && !w.endsWith("ss") -> w.dropLast(1)
        else -> w
    }

    private fun same(a: String, b: String) = a == b || (a.length >= 4 && b.length >= 4 && (a.startsWith(b) || b.startsWith(a)))

    fun find(query: String, items: List<Item>): Result {
        val norm = query.trim().lowercase()
        items.filter { it.title.trim().lowercase() == norm }.let { if (it.size == 1) return One(it[0]) }
        val q = words(query)
        if (q.isEmpty() || items.isEmpty()) return None
        // How many of his words the title has, then how much of the title his words cover.
        val scored = items.map { item ->
            val t = words(item.title)
            val hits = q.count { w -> t.any { same(w, it) } }
            Triple(item, hits.toDouble() / q.size, if (t.isEmpty()) 0.0 else t.count { w -> q.any { same(w, it) } }.toDouble() / t.size)
        }.filter { it.second >= 0.5 }.sortedWith(compareByDescending<Triple<Item, Double, Double>> { it.second }.thenByDescending { it.third })
        if (scored.isEmpty()) return None
        val best = scored.first()
        val tied = scored.filter { it.second == best.second && it.third == best.third }
        return if (tied.size == 1) One(best.first) else Several(tied.map { it.first })
    }
}
