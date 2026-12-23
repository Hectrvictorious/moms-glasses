@file:OptIn(KitInternal::class)

import com.hectrvictorious.rehearse.boat.BoatBook
import com.hectrvictorious.rehearse.boat.BoatEnds
import com.hectrvictorious.rehearse.boat.BoatNow
import com.hectrvictorious.rehearse.boat.FamilyKey
import com.hectrvictorious.rehearse.glasses.BoatScreen
import com.hectrvictorious.rehearse.glasses.BoatWindow
import com.hectrvictorious.rehearse.glasses.CardView
import com.hectrvictorious.rehearse.glasses.ClaudeScreen
import com.hectrvictorious.rehearse.glasses.GlassesTools
import com.hectrvictorious.rehearse.glasses.LandingScreen
import com.hectrvictorious.rehearse.glasses.ListDay
import com.hectrvictorious.rehearse.glasses.ListWindow
import com.hectrvictorious.rehearse.glasses.Picture
import com.hectrvictorious.rehearse.glasses.Pictures
import com.hectrvictorious.rehearse.glasses.Sermon
import com.hectrvictorious.rehearse.glasses.SermonShelf
import com.hectrvictorious.rehearse.glasses.Teleprompter
import com.hectrvictorious.rehearse.glasses.TextWindow
import com.hectrvictorious.rehearse.glasses.TodayCard
import com.hectrvictorious.rehearse.glasses.WebPictures
import com.hectrvictorious.rehearse.landing.Ends
import com.hectrvictorious.rehearse.landing.HttpNet
import com.hectrvictorious.rehearse.landing.Item
import com.hectrvictorious.rehearse.landing.Landing
import com.hectrvictorious.rehearse.landing.LandingBook
import com.hectrvictorious.rehearse.landing.LandingKey
import com.hectrvictorious.rehearse.landing.FileShelf
import com.hectrvictorious.rehearse.landing.Today
import com.macedonga.visor.kit.protocol.BriefingCard
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.KitJson
import com.macedonga.visor.kit.protocol.LayoutNode
import com.macedonga.visor.kit.protocol.LayoutType
import com.macedonga.visor.kit.protocol.problem
import java.io.File
import com.hectrvictorious.rehearse.mom.Act
import com.hectrvictorious.rehearse.mom.MomCode
import com.hectrvictorious.rehearse.mom.MomLink
import com.hectrvictorious.rehearse.mom.MomState
import com.hectrvictorious.rehearse.mom.NtfyRelay
import com.hectrvictorious.rehearse.mom.rows
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Josh's phone at a desk: the app's own code for The Landing, the Display card and Claude's tools, run with no phone.
// Each run is one step, and the book keeps itself in --dir between runs as the phone keeps it in its files.
//
//   desk --dir D --key-file K [--edition URL] [--relay URL] [--archive URL] [--sermons DIR] [--now MS]
//        [--boat-site URL] [--boat-relay URL] [--boat-key-file F] COMMAND
//   sync | today | flush | tick KEY [undo] | add WORDS | card | click ID | tool NAME [ARGS_JSON] | specs | simulator DIR
//
// Each prints one line of JSON.
//
//   desk mom --code-file F [--ntfy URL]
//
// The Mom tab's link to her phone through ntfy.sh, kept open: one command a line on stdin, one line of JSON back
// (see momDesk below).

fun main(args: Array<String>) = runBlocking {
    if (args.firstOrNull() == "mom") return@runBlocking momDesk(args.drop(1))
    val opts = mutableMapOf<String, String>()
    val rest = mutableListOf<String>()
    var i = 0
    while (i < args.size) {
        val a = args[i]
        if (a.startsWith("--")) { opts[a.removePrefix("--")] = args.getOrElse(i + 1) { "" }; i += 2 } else { rest += a; i++ }
    }
    val dir = File(opts["dir"] ?: fail("--dir is needed")).apply { mkdirs() }
    val key = LandingKey.from(File(opts["key-file"] ?: fail("--key-file is needed")).readText()) ?: fail("no key in the key file")
    val ends = Ends(
        edition = opts["edition"] ?: Ends.LIVE.edition,
        relay = opts["relay"] ?: Ends.LIVE.relay,
        archive = opts["archive"] ?: Ends.LIVE.archive,
    )
    val now: () -> Long = opts["now"]?.toLong()?.let { fixed -> { fixed } } ?: System::currentTimeMillis
    val book = LandingBook(key, FileShelf(dir), HttpNet("desk"), ends, now)
    val shown = File(dir, "prompter.txt")
    val listed = File(dir, "window.txt")
    // The boat app: its live site unless told otherwise, and its family's news with a family link in --boat-key-file.
    val boatEnds = BoatEnds(opts["boat-site"] ?: BoatEnds.LIVE.site, opts["boat-relay"] ?: BoatEnds.LIVE.relay)
    val boat = BoatBook(FileShelf(File(dir, "boat")), HttpNet("desk"), { boatEnds }, now)
    opts["boat-key-file"]?.let { boat.use(FamilyKey.from(File(it).readText()) ?: fail("no family link in the boat key file")) }
    val boated = File(dir, "boat.txt")
    val written = File(dir, "screen.txt")
    val pictures = Pictures(WebPictures(), CoroutineScope(SupervisorJob() + Dispatchers.IO))
    val tools = GlassesTools(
        book = { book },
        shelf = DirShelf(opts["sermons"]?.let(::File)),
        prompter = { FilePrompter(shown) },
        scope = this,
        clock = now,
        window = { FileList(listed, book) },
        boat = { boat },
        boatWindow = { FileBoat(boated, boat, now) },
        screen = { FileScreen(written, pictures) },
        pictures = pictures,
    )
    val out: JsonElement = when (rest.firstOrNull()) {
        "sync" -> { book.sync(); obj("status" to status(book), "today" to today(book.today())) }
        "today" -> today(book.today())
        "flush" -> { book.flush(); status(book) }
        "tick" -> {
            val today = book.today() ?: fail("no edition yet")
            val writes = Landing.tick(book.docs.value, today, rest.getOrElse(1) { fail("tick needs a key") }, rest.getOrNull(2) != "undo", now())
            book.write(writes)
            book.flush()
            obj("wrote" to JsonArray(writes.map { w -> obj("w" to JsonPrimitive(w.w), "p" to JsonPrimitive(w.p), "d" to (w.d ?: JsonNull)) }), "status" to status(book))
        }
        "add" -> {
            val write = Landing.add(rest.drop(1).joinToString(" "), now()) ?: fail("add needs words")
            book.write(listOf(write))
            book.flush()
            obj("wrote" to JsonArray(listOf(obj("w" to JsonPrimitive(write.w), "p" to JsonPrimitive(write.p), "d" to (write.d ?: JsonNull)))), "status" to status(book))
        }
        "card" -> {
            val card = TodayCard.build(CardView(book.today(), linked = true, book.status.value.waiting, book.status.value.lastOk, now() / 60_000 * 60_000))
            obj("problem" to (card.problem()?.let(::JsonPrimitive) ?: JsonNull), "card" to KitJson.encodeToJsonElement(BriefingCard.serializer(), card))
        }
        "click" -> {
            val id = rest.getOrElse(1) { fail("click needs an id") }
            val hit = TodayCard.read(id, book.today())
            if (hit == null) obj("ignored" to JsonPrimitive(true))
            else {
                val writes = Landing.tick(book.docs.value, book.today()!!, hit.first.key, hit.second, now())
                book.write(writes)
                book.flush()
                obj("item" to JsonPrimitive(hit.first.key), "done" to JsonPrimitive(hit.second), "wrote" to JsonPrimitive(writes.size), "status" to status(book))
            }
        }
        "tool" -> {
            val name = rest.getOrElse(1) { fail("tool needs a name") }
            val reply = tools.answer(name, rest.getOrNull(2)?.let { Json.parseToJsonElement(it) } ?: JsonObject(emptyMap()))
            obj(
                "text" to JsonPrimitive(reply.text), "error" to JsonPrimitive(reply.error),
                "prompter" to (shown.takeIf { it.exists() }?.readText()?.let(::JsonPrimitive) ?: JsonNull),
                "window" to (listed.takeIf { it.exists() }?.readLines()?.let { JsonArray(it.map(::JsonPrimitive)) } ?: JsonNull),
                "boat" to (boated.takeIf { it.exists() }?.readLines()?.let { JsonArray(it.map(::JsonPrimitive)) } ?: JsonNull),
            )
        }
        "simulator" -> {
            // The Display simulator's own drawing code, from kit-fake, for a browser to draw the card with.
            val to = File(rest.getOrElse(1) { fail("simulator needs a folder") }).apply { mkdirs() }
            val names = listOf("renderer.js", "display.css")
            names.forEach { name ->
                val res = Thread.currentThread().contextClassLoader.getResourceAsStream("com/macedonga/visor/kit/testing/display/$name") ?: fail("$name is missing from kit-fake")
                res.use { File(to, name).writeBytes(it.readBytes()) }
            }
            JsonArray(names.map(::JsonPrimitive))
        }
        "specs" -> JsonArray(tools.specs.map { KitJson.encodeToJsonElement(com.macedonga.visor.kit.protocol.ToolSpec.serializer(), it) })
        else -> fail("say what to do: sync, today, flush, tick, add, card, click, tool or specs")
    }
    println(out)
}

private fun fail(why: String): Nothing {
    System.err.println(why)
    exitProcess(2)
}

private fun obj(vararg pairs: Pair<String, JsonElement>) = JsonObject(pairs.toMap())

private fun status(book: LandingBook) = book.status.value.let {
    obj("baseAt" to JsonPrimitive(it.baseAt), "waiting" to JsonPrimitive(it.waiting), "lastOk" to JsonPrimitive(it.lastOk))
}

private fun item(it: Item) = obj(
    "key" to JsonPrimitive(it.key), "title" to JsonPrimitive(it.title), "time" to JsonPrimitive(it.time),
    "done" to JsonPrimitive(it.done), "tickable" to JsonPrimitive(it.tickable),
)

private fun today(t: Today?): JsonElement = t?.let {
    obj(
        "date" to JsonPrimitive(it.date), "isToday" to JsonPrimitive(it.isToday),
        "items" to JsonArray(it.items.map(::item)), "reminders" to JsonArray(it.reminders.map(::item)),
        "one" to (it.one?.let { o -> obj("title" to JsonPrimitive(o.title), "itemKey" to (o.itemKey?.let(::JsonPrimitive) ?: JsonNull), "done" to JsonPrimitive(o.done)) } ?: JsonNull),
        "left" to JsonPrimitive(it.left.size),
    )
} ?: JsonNull

/** Manuscripts as .txt files in a folder, newest first. */
private class DirShelf(private val dir: File?) : SermonShelf {
    private fun files() = dir?.listFiles { f -> f.isFile && f.name.endsWith(".txt") }.orEmpty().sortedByDescending { it.lastModified() }

    override fun list(): List<Sermon> = files().map { f ->
        val text = f.readText()
        Sermon(f.name.removeSuffix(".txt"), text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: "Untitled", Regex("[\\p{L}\\p{N}]+").findAll(text).count())
    }

    override fun text(id: String): String? = files().firstOrNull { it.name == "$id.txt" }?.readText()
}

/** The Display's teleprompter as a file: what it shows, or nothing once closed. */
private class FilePrompter(private val file: File) : Teleprompter {
    override suspend fun show(title: String, text: String) = file.writeText("$title\n\n$text")

    override suspend fun close() {
        file.delete()
    }
}

/** The list's own window as a file: its texts as the Display would show them, top to bottom, or nothing once closed. */
private class FileList(private val file: File, private val book: LandingBook) : LandingScreen {
    override suspend fun show() {
        val view = ListWindow.view(ListDay(book.today(), book.status.value.waiting), key = null, was = -1)
        fun texts(n: LayoutNode): List<String> = (if (n.type == LayoutType.TEXT) listOfNotNull(n.text) else emptyList()) + n.children.flatMap(::texts)
        file.writeText(texts(ListWindow.layout(view).root).joinToString("\n"))
    }

    override suspend fun close() {
        file.delete()
    }
}

/** The boat's own window as a file: its texts as the Display would show them, top to bottom, or nothing once closed. */
private class FileBoat(private val file: File, private val boat: BoatBook, private val now: () -> Long) : BoatScreen {
    override suspend fun show() {
        boat.refresh()
        val at = java.time.Instant.ofEpochMilli(now()).atZone(BoatNow.ET)
        fun texts(n: LayoutNode): List<String> = (if (n.type == LayoutType.TEXT) listOfNotNull(n.text) else emptyList()) + n.children.flatMap(::texts)
        file.writeText(texts(BoatWindow.layout(at, boat.day.value, 0).root).joinToString("\n"))
    }

    override suspend fun close() {
        file.delete()
    }
}

/** What Claude shows as a file: its words, page after page, or its pictures, one a line; nothing once closed. */
private class FileScreen(private val file: File, private val web: Pictures) : ClaudeScreen {
    override suspend fun words(title: String, text: String): Int {
        val pages = TextWindow.pages(title, text)
        file.writeText((listOf(title) + pages.flatMap { it.lines }).joinToString("\n"))
        return pages.size
    }

    override suspend fun pictures(found: List<Picture>): List<Picture> {
        val left = found.dropWhile { web.bytes(it) == null }
        check(left.isNotEmpty()) { "none of the pictures loaded" }
        file.writeText(left.joinToString("\n") { "${it.source}\t${it.title}\t${it.url}" })
        return left
    }

    override suspend fun close() {
        file.delete()
    }
}

/**
 * The Mom tab's own code, kept open as the app keeps it while the tab is on view:
 *
 *   refresh | ask ACT | look | tap X Y [hold] | swipe X Y X2 Y2 | key NAME | type WORDS | still | stop | state |
 *   save FILE (the picture shown) | quit
 *
 * Fractions of her screen for X and Y. ask, and the hands on a look, print the ask's id; state prints what the tab shows.
 */
private suspend fun momDesk(args: List<String>) {
    val file = args.getOrNull(args.indexOf("--code-file") + 1)?.takeIf { "--code-file" in args } ?: fail("--code-file is needed")
    val code = MomCode.parse(File(file).readText()) ?: fail("no code in the code file")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val ntfy = args.getOrNull(args.indexOf("--ntfy") + 1)?.takeIf { "--ntfy" in args } ?: "https://ntfy.sh"
    val link = MomLink(code, NtfyRelay(ntfy, "desk"), scope)
    // As the tab does while on view: a look is kept going with a "still looking" once a minute.
    scope.launch {
        while (true) {
            delay(15_000)
            link.stillLooking()
        }
    }
    val input = System.`in`.bufferedReader()
    while (true) {
        val line = withContext(Dispatchers.IO) { input.readLine() }?.trim() ?: break
        if (line.isEmpty()) continue
        val words = line.split(Regex("\\s+"))
        fun num(i: Int) = words.getOrNull(i)?.toDoubleOrNull() ?: fail("$line: a number is missing")
        val out: JsonElement = when (words[0]) {
            "refresh" -> JsonPrimitive(link.refresh())
            "ask" -> JsonPrimitive(link.ask(words.getOrElse(1) { fail("ask needs an act") }))
            "aikey" -> JsonPrimitive(link.newAiKey(line.substringAfter(' ')))
            "look" -> JsonPrimitive(link.startLook())
            "tap" -> JsonPrimitive(link.hand(Act.SCREEN_TAP, num(1), num(2), hold = words.getOrNull(3) == "hold"))
            "swipe" -> JsonPrimitive(link.hand(Act.SCREEN_SWIPE, num(1), num(2), num(3), num(4)))
            "key" -> JsonPrimitive(link.hand(Act.SCREEN_KEY, text = words.getOrElse(1) { fail("key needs a name") }, anchored = false))
            "type" -> JsonPrimitive(link.hand(Act.SCREEN_TYPE, text = line.substringAfter(' ')))
            "still" -> {
                link.stillLooking()
                JsonPrimitive(true)
            }
            "stop" -> {
                link.stopLook()
                JsonPrimitive(true)
            }
            "state" -> momState(link.state.value)
            "save" -> {
                val jpeg = link.state.value.look?.jpeg
                jpeg?.let { File(words.getOrElse(1) { fail("save needs a file") }).writeBytes(it) }
                JsonPrimitive(jpeg != null)
            }
            "quit" -> break
            else -> JsonPrimitive("say one of: refresh, ask, look, tap, swipe, key, type, still, stop, state, save, quit")
        }
        println(out)
        System.out.flush()
    }
    link.quieten()
    scope.cancel()
}

private fun momState(s: MomState): JsonElement {
    val now = System.currentTimeMillis()
    return obj(
        "trouble" to JsonPrimitive(s.trouble),
        "report" to (s.report?.let { r -> obj("t" to JsonPrimitive(r.t), "app" to JsonPrimitive(r.app), "link" to JsonPrimitive(r.link)) } ?: JsonNull),
        // The status rows, in the tab's words.
        "rows" to JsonArray(s.report?.let { rows(it, now) }.orEmpty().map { row ->
            obj("name" to JsonPrimitive(row.name), "value" to JsonPrimitive(row.value), "tone" to JsonPrimitive(row.tone.name), "note" to JsonPrimitive(row.note))
        }),
        "answers" to JsonArray(s.answers.map { a ->
            obj("id" to JsonPrimitive(a.id), "act" to JsonPrimitive(a.act), "t" to JsonPrimitive(a.t), "ok" to JsonPrimitive(a.ok), "words" to JsonPrimitive(a.words))
        }),
        "look" to (s.look?.let { l ->
            obj(
                "key" to JsonPrimitive(l.key), "words" to JsonPrimitive(l.words),
                "n" to JsonPrimitive(l.note?.n), "app" to JsonPrimitive(l.note?.app), "w" to JsonPrimitive(l.note?.w), "h" to JsonPrimitive(l.note?.h),
                "bytes" to JsonPrimitive(l.jpeg?.size),
            )
        } ?: JsonNull),
        "log" to JsonArray((s.log ?: s.report?.lines.orEmpty()).map(::JsonPrimitive)),
    )
}
