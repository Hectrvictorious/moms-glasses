package com.macedonga.visor.core.assistant

import com.macedonga.visor.core.assistant.mcp.ToolAction
import com.macedonga.visor.core.assistant.mcp.ToolResult
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone's own things the model may use for the wearer. Each answer is in words for the model: [HandsetDone.failed]
 * when it did not work, with why.
 */
interface Handset {
    /**
     * Calls [who]: a contact's name, with [kind] (mobile, home, work) when the wearer said it, or a number; on WhatsApp
     * when [whatsApp].
     */
    suspend fun call(who: String, kind: String, whatsApp: Boolean): HandsetDone

    /**
     * A call asked for in so many words ([CallAsks]), placed with no model: how it went, for the glasses to say. A
     * contact is matched by its whole name or a whole word of it, never by its first letters alone.
     */
    suspend fun dial(ask: CallAsk): Dialed

    /**
     * Texts [message] to [who], named as for [call], with the newest [photos] photos and [videos] videos the glasses took
     * as picture messages. [message] may be empty when they go.
     */
    suspend fun text(who: String, kind: String, message: String, photos: Int = 0, videos: Int = 0): HandsetDone

    /**
     * The newest texts in the phone's store, newest first, those with [from] (a contact's name or a number) only when
     * given; null when Super Twila may not read them.
     */
    suspend fun texts(from: String): List<StoredText>?

    /** The last [count] calls in the phone's call log, newest first; only missed ones when [missed]. */
    suspend fun recentCalls(count: Int, missed: Boolean): HandsetDone

    /** Rings the phone so the wearer can find it, or stops it when [stop]. */
    suspend fun findPhone(stop: Boolean): HandsetDone

    /** Where the phone is: its address and coordinates. */
    suspend fun location(): HandsetDone

    /** The forecast for [town], or for where the phone is when empty. */
    suspend fun weather(town: String): HandsetDone

    /** The phone's battery, connection and sound: ringing, vibrate or silent, and Do not disturb. */
    fun status(): HandsetDone

    /** The events on the phone's calendars for [days] days from [from] days after today (0 today, 1 tomorrow). */
    suspend fun calendar(from: Int, days: Int): HandsetDone
}

/**
 * What a phone action did: the words the model reads, whether it failed, and whom it was for, for the diary. [asked]:
 * nothing was done, the wearer has to choose first.
 */
data class HandsetDone(val text: String, val failed: Boolean = false, val subject: String = "", val asked: Boolean = false)

/**
 * [Handset], the phone's notifications ([messaging]) and the glasses' hearing help as tools for the model. [hearingHelp]
 * does what is asked of it and says how it went. [own]: the wearer looks after this phone themselves.
 */
class HandsetTools(
    private val handset: Handset, private val own: Boolean = false, private val hearingHelp: ((HearingAsk) -> String)? = null,
    private val messaging: () -> Messaging?,
) {

    val prompt = " On the phone you can also call a contact or a number with call, at once when the wearer asks, and send a " +
        "text message with send_text, with the newest photos or videos the glasses took when the wearer asks. messages reads the " +
        "newest texts and chats and reply_message answers one. notifications reads everything in the phone's notifications, from every " +
        "app: use it when the wearer asks for their notifications or alerts, then say how many there are and each in a few words. " +
        "recent_calls says who called, find_phone rings the phone, location says where the wearer is, weather " +
        "gives the forecast there or in a town (use it for the weather, not a web search), phone_status gives " +
        "the phone's battery and sound mode, calendar reads the wearer's events." + if (own) "" else hints()

    /** For a wearer who hints at what they want. */
    private fun hints() = " \"Ring Josh\" means call him. The wearer may hint at what they want instead of asking for it. Work out what they " +
        "need and use the tool: \"I seem to have lost my phone\" is find_phone, \"has anyone been trying to get hold of me\" " +
        "is recent_calls and messages, \"I wonder if I need a coat\" is weather, \"do I have to be anywhere\" is calendar, " +
        "\"I'm all turned around\" is location" +
        (if (hearingHelp != null) ", \"it's all so noisy with these on\" is hearing_help" else "") +
        ". Look things up or ring their own phone right away, without asking. A call " +
        "or a message they only hinted at, such as \"I haven't heard from Josh in a while\", offer in one short yes or no " +
        "question, and do it when they say yes. When you can't tell what they mean, ask one short question with your best " +
        "guess in it, never only that you can't help. If they may be hurt, ill or in danger, first tell them to dial 911 on " +
        "their phone, then offer to call $HELPER."

    val tools: List<Triple<String, String, JSONObject>> = listOfNotNull(
        if (hearingHelp == null) null else Triple(
            "hearing_help",
            "Change how strongly the wearer's glasses amplify the person they face: softer when it is too loud or too much, louder " +
                "when they can't hear people, on or off. Not for the volume of your own voice or of music. Say what the result says.",
            schema("do" to text("What to do.", *HearingAsk.entries.map { it.name.lowercase() }.toTypedArray()), required = listOf("do")),
        ),
        Triple(
            "call",
            "Call a contact or a number from the wearer's phone. When several contacts or numbers match, the result lists them: " +
                "ask the wearer which, then call again. Never say a call started unless this tool says so.",
            schema(
                "who" to text("The contact's name as the wearer said it, or a number the wearer said or a search gave."),
                "kind" to text("The number's kind, only when the wearer said it.", "mobile", "home", "work", "other"),
                "app" to text("whatsapp only when the wearer asked for a WhatsApp call.", "phone", "whatsapp"),
                required = listOf("who"),
            ),
        ),
        Triple(
            "send_text",
            "Send a text message (SMS) from the wearer's phone to a contact or a number, and the newest photos or videos " +
                "the glasses took when the wearer asks to send them: they go as picture messages, a video made smaller to " +
                "fit. Send the wearer's own words. When the recipient, the words or which photos or videos are unclear, ask " +
                "first. Never say it was sent unless this tool says so.",
            schema(
                "to" to text("The contact's name as the wearer said it, or the number."),
                "text" to text("The message, as the wearer dictated it. Empty only when photos or videos go without words."),
                "kind" to text("The number's kind, only when the wearer said it.", "mobile", "home", "work", "other"),
                "photos" to prop(
                    "integer",
                    "How many of the newest photos the glasses took to send, 1 to 10, when the wearer asks to send photos; " +
                        "left out otherwise.",
                ),
                "videos" to prop(
                    "integer",
                    "How many of the newest videos the glasses took to send, 1 to 3, when the wearer asks to send a video; " +
                        "left out otherwise.",
                ),
                required = listOf("to", "text"),
            ),
        ),
        Triple(
            "messages",
            "Read the wearer's messages: the new ones waiting in the phone's notifications (texts, WhatsApp, Messenger and other " +
                "chats) and the latest texts, already seen or not, newest first. Say who each is from; say which are new.",
            schema("from" to text("A person, group or app to keep only their conversations; empty for all.")),
        ),
        Triple(
            "notifications",
            "Read the notifications on the wearer's phone now, from every app (mail, news, deliveries, reminders, chats and the " +
                "rest), newest first. Use it whenever they ask to read or check their notifications or alerts.",
            schema("app" to text("The app or sender the wearer named; empty for all.")),
        ),
        Triple(
            "reply_message",
            "Reply in a conversation from the phone's notifications, through its own app. Send the wearer's own words; ask " +
                "first when they are unclear. Never say it was sent unless this tool says so.",
            schema(
                "to" to text("The conversation's name, as messages lists it or the wearer says it."),
                "app" to text("The app, only when the wearer named it."),
                "text" to text("The reply, as the wearer dictated it."),
                required = listOf("to", "text"),
            ),
        ),
        Triple(
            "recent_calls",
            "The calls in the phone's call log, newest first: who called the wearer, whom they called, and the missed ones.",
            schema(
                "count" to prop("integer", "How many, 1 to 20; 5 when the wearer did not say."),
                "missed" to prop("boolean", "True for missed calls only: who called while the wearer was away."),
            ),
        ),
        Triple(
            "find_phone",
            "Ring the wearer's phone loudly, even on silent, so they can find it. It stops by itself when the phone's screen turns on. " +
                "Not for ringing a person: \"ring Josh\" is a call.",
            schema("stop" to prop("boolean", "True to stop the ringing.")),
        ),
        Triple(
            "location",
            "Where the wearer is now, from the phone: the street address and coordinates. Use it for questions about " +
                "here, such as where am I or what is near.",
            schema(),
        ),
        Triple(
            "weather",
            "The National Weather Service's forecast for the week, with this hour's weather and any warnings, for the United " +
                "States. Use it for every question about the weather. Say which place the forecast is for, and only what was asked, in a sentence or two.",
            schema("town" to text("The town the wearer named, with the state when they said it; empty for where they are now.")),
        ),
        Triple(
            "phone_status",
            "The phone's own battery and charging, its internet connection, and whether it rings, vibrates or is silent, with Do not disturb.",
            schema(),
        ),
        Triple(
            "calendar",
            "The events on the wearer's calendars, in time order, for today or the days they ask about.",
            schema(
                "from" to prop("integer", "The first day, in days from today: 0 today, 1 tomorrow. 0 when the wearer did not say."),
                "days" to prop("integer", "How many days, 1 to 14. 1 when the wearer did not say."),
            ),
        ),
    )

    /** Runs [name] when it is one of these tools: what the model is told, and the diary's line for it. Null for another tool. */
    suspend fun run(name: String, input: JSONObject): Pair<ToolResult, ToolAction?>? = when (name) {
        "call" -> {
            val who = input.optString("who").trim()
            if (who.isEmpty()) ToolResult("no one to call", true) to null
            else acted(handset.call(who, input.optString("kind").trim(), input.optString("app").trim().equals("whatsapp", true)), "Call", "call", who)
        }
        "send_text" -> {
            val to = input.optString("to").trim()
            val message = input.optString("text").trim()
            val photos = input.optInt("photos", 0).coerceIn(0, MAX_PHOTOS)
            val videos = input.optInt("videos", 0).coerceIn(0, MAX_VIDEOS)
            when {
                to.isEmpty() -> ToolResult("no one to text", true) to null
                message.isEmpty() && photos == 0 && videos == 0 -> ToolResult("no message; ask the wearer what to say", true) to null
                else -> acted(
                    handset.text(to, input.optString("kind").trim(), message, photos, videos),
                    when {
                        videos > 0 -> "Video"
                        photos > 0 -> "Photos"
                        else -> "Text"
                    },
                    "send_text", to,
                )
            }
        }
        "hearing_help" -> {
            val ask = HearingAsk.entries.firstOrNull { it.name.equals(input.optString("do").trim(), ignoreCase = true) }
            when {
                hearingHelp == null -> null
                ask == null -> ToolResult("nothing to do named", true) to null
                else -> ToolResult(hearingHelp.invoke(ask), false) to null
            }
        }
        "messages" -> messages(input.optString("from").trim()) to null
        "notifications" -> noticesRead(messaging()?.notices(), input.optString("app").trim(), own) to null
        "location" -> handset.location().let { ToolResult(it.text, it.failed) to null }
        "weather" -> handset.weather(input.optString("town").trim()).let { ToolResult(it.text, it.failed) to null }
        "phone_status" -> handset.status().let { ToolResult(it.text, it.failed) to null }
        "calendar" -> handset.calendar(input.optInt("from", 0).coerceIn(-7, 365), input.optInt("days", 1).coerceIn(1, 14)).let {
            ToolResult(it.text, it.failed) to null
        }
        "find_phone" -> {
            val stop = input.optBoolean("stop")
            val done = handset.findPhone(stop)
            ToolResult(done.text, done.failed) to if (stop) null else ToolAction("", "Ring the phone", !done.failed, kind = "find_phone")
        }
        "recent_calls" -> handset.recentCalls(input.optInt("count", 5).coerceIn(1, 20), input.optBoolean("missed")).let {
            ToolResult(it.text, it.failed) to null
        }
        "reply_message" -> {
            val to = input.optString("to").trim()
            val message = input.optString("text").trim()
            when {
                to.isEmpty() -> ToolResult("no conversation named", true) to null
                message.isEmpty() -> ToolResult("no reply; ask the wearer what to say", true) to null
                else -> reply(to, input.optString("app").trim(), message)
            }
        }
        else -> null
    }

    private suspend fun messages(from: String): ToolResult = messagesRead(messaging()?.chats(), handset.texts(from), from, own)

    private fun reply(to: String, app: String, message: String): Pair<ToolResult, ToolAction?> {
        val phone = messaging() ?: return ToolResult(noListener(own), true) to null
        val found = phone.chats().filter { matches(it, to) && (app.isEmpty() || plain(it.conversation.app).contains(plain(app))) }
        val chat = found.singleOrNull() ?: found.singleOrNull { plain(it.conversation.sender) == plain(to) }
            ?: return if (found.isEmpty()) {
                ToolResult("No conversation with $to in the phone's notifications. For a text message, use send_text.", false) to null
            } else {
                ToolResult("Several conversations match: ${found.joinToString("; ") { "${it.conversation.sender} on ${it.conversation.app}" }}. Ask the wearer which one.", false) to null
            }
        val c = chat.conversation
        if (!chat.canReply) return ToolResult("${c.app} takes no reply from its notification.", true) to null
        val why = phone.reply(c, message)
        val ok = why == null
        return ToolResult(if (ok) "Sent to ${c.sender} on ${c.app}: \"$message\"." else "The reply to ${c.sender} did not go: $why.", !ok) to
            ToolAction("", "Reply · ${c.sender}", ok, kind = "reply_message", subject = c.sender)
    }

    /** The result, and the diary's line "[what] · whom" for an action that went or failed; none when the wearer has to choose. */
    private fun acted(done: HandsetDone, what: String, kind: String, asked: String): Pair<ToolResult, ToolAction?> {
        if (done.asked) return ToolResult(done.text, false) to null
        val whom = done.subject.ifEmpty { asked }
        return ToolResult(done.text, done.failed) to ToolAction("", "$what · $whom", !done.failed, kind = kind, subject = whom)
    }

    private companion object {
        const val MAX_PHOTOS = 10
        const val MAX_VIDEOS = 3

        fun prop(type: String, help: String): JSONObject = JSONObject().put("type", type).put("description", help)

        fun text(help: String, vararg options: String): JSONObject = JSONObject().put("type", "string").put("description", help)
            .apply { if (options.isNotEmpty()) put("enum", JSONArray(options.toList())) }

        fun schema(vararg fields: Pair<String, JSONObject>, required: List<String> = emptyList()): JSONObject = JSONObject().put("type", "object")
            .put("properties", JSONObject().apply { fields.forEach { (k, v) -> put(k, v) } })
            .put("required", JSONArray(required))
    }
}

/**
 * What the model reads for "read my messages": the [chats] in the phone's notifications (null when they can't be seen)
 * and the [stored] texts (null when they may not be read), those of [from] only when given.
 */
fun messagesRead(chats: List<PhoneChat>?, stored: List<StoredText>?, from: String, own: Boolean = false): ToolResult {
    val theirs = chats.orEmpty().filter { from.isEmpty() || matches(it, from) }
    val new = theirs.joinToString("\n") { chat ->
        val c = chat.conversation
        "[${c.app}] ${c.sender}${if (chat.group) " (group)" else ""}${if (chat.canReply) "" else " (no reply from here)"}: " +
            chat.lines.joinToString(" / ") { "${clock(it.time)} ${it.sender.ifEmpty { "the wearer" }}: ${it.text}" }
    }
    // A text she has opened or swept away has no notification left, but she may still ask what it said.
    val shown = theirs.flatMap { c -> c.lines.map { it.text.trim() } }.toSet()
    val older = stored.orEmpty().filter { it.text.trim() !in shown }
        .joinToString("\n") { "${clock(it.time)}, ${if (it.mine) "the wearer to ${it.who}" else it.who}: ${it.text}" }
    val parts = listOfNotNull(
        new.takeIf { it.isNotEmpty() }?.let { "New, in the phone's notifications:\n$it" },
        older.takeIf { it.isNotEmpty() }?.let { "Texts without a notification, likely seen already (answer these with send_text):\n$it" },
        noListener(own).takeIf { chats == null },
        noTexts(own).takeIf { stored == null },
    )
    if (new.isEmpty() && older.isEmpty()) {
        // With neither to read, it failed; with one, there is none.
        val none = "No messages${if (from.isEmpty()) "" else " from $from"} found."
        return ToolResult((listOf(none) + parts).joinToString(" "), chats == null && stored == null)
    }
    return ToolResult(parts.joinToString("\n"), false)
}

/** A conversation named [what]: by its name, a sender in it, or its app. */
private fun matches(chat: PhoneChat, what: String): Boolean {
    val w = plain(what)
    return plain(chat.conversation.sender).contains(w) || plain(chat.conversation.app).contains(w) ||
        chat.lines.any { plain(it.sender).contains(w) }
}

private fun noListener(own: Boolean) = "${appName(own)} can't see new messages in the phone's notifications yet; ${turnsOn(own)} " +
    "Notification access in ${appName(own)}${if (own) "," else "'s"} Settings > Phone access."
private fun noTexts(own: Boolean) = "${appName(own)} may not read the phone's texts yet; ${turnsOn(own)} Text messages in " +
    "${appName(own)}${if (own) "," else "'s"} Settings > Phone access."
private fun turnsOn(own: Boolean) = if (own) "the wearer can turn on" else "$HELPER can turn on"

private fun plain(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

/** "2:02 PM" today, else "Mon 9 Nov 2:02 PM". */
private fun clock(time: Long): String {
    val at = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault())
    val pattern = if (at.toLocalDate() == LocalDate.now()) "h:mm a" else "EEE d MMM h:mm a"
    return at.format(DateTimeFormatter.ofPattern(pattern, Locale.US))
}
