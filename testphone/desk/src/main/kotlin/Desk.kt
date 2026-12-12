@file:OptIn(KitInternal::class)

import com.hectrvictorious.rehearse.glasses.CardView
import com.hectrvictorious.rehearse.glasses.GlassesTools
import com.hectrvictorious.rehearse.glasses.Sermon
import com.hectrvictorious.rehearse.glasses.SermonShelf
import com.hectrvictorious.rehearse.glasses.Teleprompter
import com.hectrvictorious.rehearse.glasses.TodayCard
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
import com.macedonga.visor.kit.protocol.problem
import java.io.File
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

// Josh's phone at a desk: the app's own code for The Landing, the Display card and Claude's tools, run with no phone.
// Each run is one step, and the book keeps itself in --dir between runs as the phone keeps it in its files.
//
//   desk --dir D --key-file K [--edition URL] [--relay URL] [--archive URL] [--sermons DIR] [--now MS] COMMAND
//   sync | today | flush | tick KEY [undo] | add WORDS | card | click ID | tool NAME [ARGS_JSON] | specs | simulator DIR
//
// Each prints one line of JSON.

fun main(args: Array<String>) = runBlocking {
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
    val tools = GlassesTools(
        book = { book },
        shelf = DirShelf(opts["sermons"]?.let(::File)),
        prompter = { FilePrompter(shown) },
        scope = this,
        clock = now,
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
            obj("text" to JsonPrimitive(reply.text), "error" to JsonPrimitive(reply.error), "prompter" to (shown.takeIf { it.exists() }?.readText()?.let(::JsonPrimitive) ?: JsonNull))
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
