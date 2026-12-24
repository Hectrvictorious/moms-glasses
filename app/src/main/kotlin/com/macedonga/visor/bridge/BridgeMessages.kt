package com.macedonga.visor.bridge

import com.macedonga.visor.phone.VoiceDay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One message from her phone to Josh's page. Sealed with [Seal.UP] before it leaves the phone. */
@Serializable
data class Report(
    /** [STATUS], [LOG] (a part of the event log Josh asked for) or [DONE] (what came of an ask). */
    val kind: String,
    val t: Long,
    val app: String? = null,
    /** "connected", "connecting", "off" or "none" (no glasses set up). */
    val link: String? = null,
    /** When the glasses were last connected, while they aren't; null when never. */
    val linkedAt: Long? = null,
    /** Bluetooth is on in her phone. Off, nothing can connect. */
    val bluetooth: Boolean? = null,
    val worn: Boolean? = null,
    /** Conversation focus: "on", "paused" or "off". */
    val focus: String? = null,
    /** What Keep it on is doing, a [com.macedonga.visor.features.KeepNote] in lower case. */
    val keep: String? = null,
    /** How much louder the voice is, -2 to 2. */
    val boost: Int? = null,
    /** Her glasses' model, such as "Ray-Ban Meta (Gen 2)". */
    val model: String? = null,
    /** How hearing help sounds, "standard" or "boosted". */
    val style: String? = null,
    /** Whether her pair could run Meta's all-around hearing: "chip" (its sound chip can't), "off", "offered" or "unknown". */
    val allAround: String? = null,
    val battery: Int? = null,
    val charging: Boolean? = null,
    /** The phone's own battery. */
    val phone: Int? = null,
    /** A release newer than [app], when the phone has seen one. */
    val newer: String? = null,
    /** Whether Android lets the app install its own updates without a tap. */
    val installs: Boolean? = null,
    /** Why the last install (an update or the screen helper) didn't go; null once one goes. */
    val install: String? = null,
    /** Calls by voice: "ready", or what Super Twila still lacks for them, as "calls,contacts,history". */
    val calls: String? = null,
    /** Where a call would sound now: "glasses", "headset" (another Bluetooth one) or "phone". */
    val sound: String? = null,
    /** The last call asked for by voice that didn't go, as how it went ("not_found"), never whom; and when. */
    val callTrouble: String? = null,
    val callTroubleAt: Long? = null,
    /** "ready" with an AI model set up, "none" without: then only calls work by voice. */
    val ai: String? = null,
    /** Whether Android may stop the app in the background: "free", "optimized" (its battery saver may) or "restricted". */
    val background: String? = null,
    /** Her voice questions over the last day, in numbers. */
    val voice: VoiceDay? = null,
    /** The wake phrases her glasses really listen for, Meta's own left out. */
    val wake: String? = null,
    /** Her settings that aren't as she needs them ("voice,search"), empty when all are; [Acts.GET_READY] sets them. */
    val settings: String? = null,
    /** What Android doesn't allow Super Twila yet, as the names in Settings > Phone access ("mic,sms"), empty when all is. */
    val needs: String? = null,
    val lines: List<String> = emptyList(),
    /** The ask a [LOG] or [DONE] answers. */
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

        /**
         * A look at her screen ended; [words] says why, [ask] names the look (the ask that started it). The pictures
         * themselves go as files, see [FrameNote].
         */
        const val SCREEN_END = "screen_end"

        /** During the look [ask], why no picture is coming ([words]), such as her screen being off. */
        const val SCREEN_NOTE = "screen_note"
    }
}

/**
 * One ask from Josh's page. Sealed with [Seal.DOWN]. A tap or swipe on her screen carries where, as fractions of the
 * screen's width and height ([x], [y], to [x2], [y2]), and the picture Josh made it on ([visit] and [frame], from its
 * [FrameNote]); [hold] makes a tap a long press; [text] is a key or words to type.
 */
@Serializable
data class Ask(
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
)

/** What the page may ask. Nothing else is done, whatever arrives. */
object Acts {
    const val CHECK = "check"
    const val FOCUS_ON = "focus_on"
    const val BOOST_UP = "boost_up"
    const val BOOST_DOWN = "boost_down"
    const val RECONNECT = "reconnect"
    const val SEND_LOG = "send_log"
    const val UPDATE = "update"

    // Looking at her screen, through the screen helper.
    const val SCREEN_START = "screen_start"
    const val SCREEN_STOP = "screen_stop"

    /** Josh's page is still open on her screen: the look goes on. Answered only when it can't. */
    const val SCREEN_STILL = "screen_still"
    const val SCREEN_TAP = "screen_tap"
    const val SCREEN_SWIPE = "screen_swipe"

    /** back, home, recents, notifications or quick_settings, in [Ask.text]. */
    const val SCREEN_KEY = "screen_key"
    const val SCREEN_TYPE = "screen_type"

    /** A new Claude API key for her assistant, in [Ask.text]. Kept only if Claude takes it. */
    const val AI_KEY = "ai_key"

    /** Every setting of Super Twila as she needs it: answers in the phone's voice, web search, hearing help kept on and all the way up. */
    const val GET_READY = "get_ready"

    /** During a look at her screen, opens one of [PAGES] there, named in [Ask.text]. */
    const val SCREEN_OPEN = "screen_open"
    val PAGES = setOf("home", "access", "notifications", "app", "bluetooth")

    /** Meant for the picture Josh is looking at: done soon, or not at all. */
    val SCREEN_HANDS = setOf(SCREEN_TAP, SCREEN_SWIPE, SCREEN_KEY, SCREEN_TYPE, SCREEN_OPEN)
    val ALL = setOf(CHECK, FOCUS_ON, BOOST_UP, BOOST_DOWN, RECONNECT, SEND_LOG, UPDATE, SCREEN_START, SCREEN_STOP, SCREEN_STILL, AI_KEY, GET_READY) + SCREEN_HANDS
}

/** What her phone hands the page in a [Hello]. */
@Serializable
data class HelloNote(val code: String, val phone: String, val app: String, val t: Long)

/** One line of ntfy's JSON stream. */
@Serializable
data class NtfyLine(val id: String = "", val time: Long = 0, val event: String = "", val message: String? = null)

val bridgeJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = false
}
