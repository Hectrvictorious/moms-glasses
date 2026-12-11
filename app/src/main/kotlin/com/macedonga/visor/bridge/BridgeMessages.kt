package com.macedonga.visor.bridge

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
    val worn: Boolean? = null,
    /** Conversation focus: "on", "paused" or "off". */
    val focus: String? = null,
    /** What Keep it on is doing, a [com.macedonga.visor.features.KeepNote] in lower case. */
    val keep: String? = null,
    /** How much louder the voice is, -2 to 2. */
    val boost: Int? = null,
    val battery: Int? = null,
    val charging: Boolean? = null,
    /** The phone's own battery. */
    val phone: Int? = null,
    /** A release newer than [app], when the phone has seen one. */
    val newer: String? = null,
    /** Whether Android lets the app install its own updates without a tap. */
    val installs: Boolean? = null,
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
    }
}

/** One ask from Josh's page. Sealed with [Seal.DOWN]. */
@Serializable
data class Ask(val id: String, val t: Long, val act: String)

/** What the page may ask. Nothing else is done, whatever arrives. */
object Acts {
    const val CHECK = "check"
    const val FOCUS_ON = "focus_on"
    const val BOOST_UP = "boost_up"
    const val BOOST_DOWN = "boost_down"
    const val RECONNECT = "reconnect"
    const val SEND_LOG = "send_log"
    const val UPDATE = "update"
    val ALL = setOf(CHECK, FOCUS_ON, BOOST_UP, BOOST_DOWN, RECONNECT, SEND_LOG, UPDATE)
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
