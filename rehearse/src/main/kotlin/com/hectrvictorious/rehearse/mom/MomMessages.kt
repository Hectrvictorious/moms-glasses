package com.hectrvictorious.rehearse.mom

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

// What goes between Josh's Glasses and Super Twila on Mom's phone, as Super Twila writes it
// (app/.../bridge/BridgeMessages.kt and ScreenVisit.kt). Fields either side doesn't know are left alone.

/** One message from her phone: a status report, an answer to an ask, a part of her log, or a note on a look. */
data class MomReport(
    val kind: String,
    val t: Long,
    val app: String? = null,
    /** "connected", "connecting", "off" or "none" (no glasses set up). */
    val link: String? = null,
    /** When her glasses were last connected, while they aren't; null when never, or from an older Super Twila. */
    val linkedAt: Long? = null,
    /** Bluetooth is on in her phone. */
    val bluetooth: Boolean? = null,
    val worn: Boolean? = null,
    /** Hearing help: "on", "paused" or "off". */
    val focus: String? = null,
    /** What keeping hearing help on is doing, such as "held_off" or "refused". */
    val keep: String? = null,
    val boost: Int? = null,
    /** Her glasses' model, such as "Ray-Ban Meta (Gen 2)". */
    val model: String? = null,
    /** How hearing help sounds, "standard" or "boosted". */
    val style: String? = null,
    /** Whether her pair could run Meta's all-around hearing: "chip" (its sound chip can't), "off", "offered" or "unknown". */
    val allAround: String? = null,
    val battery: Int? = null,
    val charging: Boolean? = null,
    /** Her phone's own battery. */
    val phone: Int? = null,
    val newer: String? = null,
    val installs: Boolean? = null,
    val install: String? = null,
    val calls: String? = null,
    val sound: String? = null,
    val callTrouble: String? = null,
    val callTroubleAt: Long? = null,
    val ai: String? = null,
    val background: String? = null,
    /** Her voice questions over the last day, in numbers. */
    val voice: VoiceDay? = null,
    /** The wake phrases her glasses listen for. */
    val wake: String? = null,
    /** Her settings that aren't as she needs them ("voice,search"), empty when all are; null from an older Super Twila. */
    val settings: String? = null,
    /** What Android doesn't allow Super Twila yet ("mic,sms"), empty when all is; null from an older Super Twila. */
    val needs: String? = null,
    val lines: List<String> = emptyList(),
    /** The ask a log part or an answer is for; for a look's note or end, the look. */
    val ask: String? = null,
    val ok: Boolean? = null,
    val words: String? = null,
    val part: Int? = null,
    val parts: Int? = null,
) {
    companion object {
        const val STATUS = "status"
        const val LOG = "log"
        const val DONE = "done"
        const val SCREEN_NOTE = "screen_note"
        const val SCREEN_END = "screen_end"

        fun read(json: String): MomReport? = obj(json)?.let { o ->
            MomReport(
                kind = o.text("kind") ?: return null, t = o.long("t") ?: return null, app = o.text("app"), link = o.text("link"),
                linkedAt = o.long("linkedAt"), bluetooth = o.bool("bluetooth"),
                worn = o.bool("worn"), focus = o.text("focus"), keep = o.text("keep"), boost = o.int("boost"),
                model = o.text("model"), style = o.text("style"), allAround = o.text("allAround"), battery = o.int("battery"),
                charging = o.bool("charging"), phone = o.int("phone"), newer = o.text("newer"), installs = o.bool("installs"),
                install = o.text("install"), calls = o.text("calls"), sound = o.text("sound"), callTrouble = o.text("callTrouble"),
                callTroubleAt = o.long("callTroubleAt"), ai = o.text("ai"), background = o.text("background"),
                voice = runCatching { o["voice"]?.jsonObject }.getOrNull()?.let(VoiceDay::read), wake = o.text("wake"),
                settings = o.text("settings"), needs = o.text("needs"),
                lines = runCatching { o["lines"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrNull().orEmpty(),
                ask = o.text("ask"), ok = o.bool("ok"), words = o.text("words"), part = o.int("part"), parts = o.int("parts"),
            )
        }
    }
}

/** Her questions in a day, as her phone counts them; [trouble] is why the last one failed, null once one worked. */
data class VoiceDay(
    val woke: Int = 0,
    /** Of [woke], how often no question followed. */
    val silent: Int = 0,
    val answered: Int = 0,
    val failed: Int = 0,
    val seconds: Int? = null,
    val trouble: String? = null,
    val troubleAt: Long? = null,
) {
    companion object {
        fun read(o: JsonObject) = VoiceDay(
            o.int("woke") ?: 0, o.int("silent") ?: 0, o.int("answered") ?: 0, o.int("failed") ?: 0, o.int("seconds"), o.text("trouble"), o.long("troubleAt"),
        )
    }
}

/** One ask for her phone. A tap or swipe carries where, as fractions of her screen, and the picture it was made on. */
data class MomAsk(
    val id: String,
    val t: Long,
    val act: String,
    val x: Double? = null,
    val y: Double? = null,
    val x2: Double? = null,
    val y2: Double? = null,
    val hold: Boolean? = null,
    val text: String? = null,
    val visit: String? = null,
    val frame: Int? = null,
) {
    fun json(): String = buildJsonObject {
        put("id", id)
        put("t", t)
        put("act", act)
        x?.let { put("x", it) }
        y?.let { put("y", it) }
        x2?.let { put("x2", it) }
        y2?.let { put("y2", it) }
        hold?.let { put("hold", it) }
        text?.let { put("text", it) }
        visit?.let { put("visit", it) }
        frame?.let { put("frame", it) }
    }.toString()

    companion object {
        fun read(json: String): MomAsk? = obj(json)?.let { o ->
            MomAsk(
                id = o.text("id") ?: return null, t = o.long("t") ?: return null, act = o.text("act") ?: return null,
                x = o.double("x"), y = o.double("y"), x2 = o.double("x2"), y2 = o.double("y2"), hold = o.bool("hold"),
                text = o.text("text"), visit = o.text("visit"), frame = o.int("frame"),
            )
        }
    }
}

/** A picture's note: the look it belongs to ([v]), its number [n] of at most [max], when, its size, and the app on top. */
data class FrameNote(val v: String, val n: Int, val max: Int, val t: Long, val w: Int, val h: Int, val app: String? = null) {
    fun json(): String = buildJsonObject {
        put("v", v)
        put("n", n)
        put("max", max)
        put("t", t)
        put("w", w)
        put("h", h)
        app?.let { put("app", it) }
    }.toString()

    companion object {
        fun read(json: String): FrameNote? = obj(json)?.let { o ->
            FrameNote(
                v = o.text("v") ?: return null, n = o.int("n") ?: return null, max = o.int("max") ?: 0, t = o.long("t") ?: 0,
                w = o.int("w") ?: 0, h = o.int("h") ?: 0, app = o.text("app"),
            )
        }
    }
}

/** One line of ntfy's JSON: a message, or for a picture, its file's name and where to fetch it. */
data class NtfyEvent(val id: String = "", val time: Long = 0, val event: String = "", val message: String? = null, val file: String? = null, val url: String? = null) {
    companion object {
        fun read(json: String): NtfyEvent? = obj(json)?.let { o ->
            val a = runCatching { o["attachment"]?.jsonObject }.getOrNull()
            NtfyEvent(o.text("id").orEmpty(), o.long("time") ?: 0, o.text("event").orEmpty(), o.text("message"), a?.text("name"), a?.text("url"))
        }
    }
}

private val momJson = Json { ignoreUnknownKeys = true }

private fun obj(json: String): JsonObject? = runCatching { momJson.parseToJsonElement(json).jsonObject }.getOrNull()

private fun JsonObject.prim(k: String): JsonPrimitive? = runCatching { this[k]?.jsonPrimitive }.getOrNull()
private fun JsonObject.text(k: String) = prim(k)?.takeIf { it.isString }?.content
private fun JsonObject.long(k: String) = prim(k)?.longOrNull
private fun JsonObject.int(k: String) = prim(k)?.intOrNull
private fun JsonObject.double(k: String) = prim(k)?.doubleOrNull
private fun JsonObject.bool(k: String) = prim(k)?.booleanOrNull

/** What Josh can ask, as Super Twila names it (Acts in BridgeMessages.kt). */
object Act {
    const val CHECK = "check"
    const val FOCUS_ON = "focus_on"
    const val BOOST_UP = "boost_up"
    const val BOOST_DOWN = "boost_down"
    const val RECONNECT = "reconnect"
    const val SEND_LOG = "send_log"
    const val UPDATE = "update"
    const val SCREEN_START = "screen_start"
    const val SCREEN_STOP = "screen_stop"
    const val SCREEN_STILL = "screen_still"
    const val SCREEN_TAP = "screen_tap"
    const val SCREEN_SWIPE = "screen_swipe"
    const val SCREEN_KEY = "screen_key"
    const val SCREEN_TYPE = "screen_type"

    /** A new Claude API key for her assistant, in the ask's text. Her phone keeps it only if Claude takes it. */
    const val AI_KEY = "ai_key"

    /** Every setting of Super Twila as she needs it. */
    const val GET_READY = "get_ready"

    /** During a look, opens a page on her screen, named in the ask's text. */
    const val SCREEN_OPEN = "screen_open"

    /** Answered only when they fail: hands on her screen, and "still looking". */
    val QUIET = setOf(SCREEN_TAP, SCREEN_SWIPE, SCREEN_KEY, SCREEN_TYPE, SCREEN_STILL)

    /** How each shows in what happened. */
    val NAMES = mapOf(
        CHECK to "Check now",
        FOCUS_ON to "Turn hearing help on",
        BOOST_UP to "Voice boost up",
        BOOST_DOWN to "Voice boost down",
        RECONNECT to "Reconnect the glasses",
        SEND_LOG to "Get her log",
        UPDATE to "Install the latest update",
        SCREEN_START to "See her screen",
        SCREEN_STOP to "Stop looking",
        SCREEN_TAP to "Tap on her screen",
        SCREEN_SWIPE to "Swipe on her screen",
        SCREEN_KEY to "Button on her screen",
        SCREEN_TYPE to "Typing on her screen",
        AI_KEY to "New AI key",
        GET_READY to "Get her phone ready",
        SCREEN_OPEN to "Open a page on her phone",
        "screen_end" to "Her screen",
    )
}

/** A Claude API key as the console hands it out, or null: one word, starting sk-ant- (BridgeRules.claudeKey). */
fun claudeKey(text: String?): String? =
    text?.trim()?.takeIf { it.startsWith("sk-ant-") && it.length in 40..400 && it.none(Char::isWhitespace) }
