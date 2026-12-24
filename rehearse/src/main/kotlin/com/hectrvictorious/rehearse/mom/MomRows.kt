package com.hectrvictorious.rehearse.mom

/** How a row reads: fine, worth a look, or trouble. */
enum class Tone { PLAIN, GOOD, WARN, BAD }

/** One line of her phone's status: what, how it stands, and a note on what it means or how to fix it. */
data class Row(val name: String, val value: String, val tone: Tone = Tone.PLAIN, val note: String = "")

/** Her report as rows, in the words of Josh's page (bridge/app.js). [now] says how long ago things were. */
fun rows(r: MomReport, now: Long): List<Row> {
    val out = mutableListOf<Row>()
    val link = when (r.link) {
        "connected" -> "Connected" to Tone.GOOD
        "connecting" -> "Connecting" to Tone.WARN
        "off" -> "Not connected" to Tone.BAD
        "none" -> "No glasses set up" to Tone.BAD
        else -> "Unknown" to Tone.PLAIN
    }
    val away = r.linkedAt?.let { "Last connected ${ago(it, now)}." }
    out += Row("Glasses", link.first, link.second, listOfNotNull(if (r.bluetooth == false) "Bluetooth is off on her phone." else null, away).joinToString(" "))
    r.worn?.let { out += Row("Wearing them", if (it) "Yes" else "No") }
    val focus = when (r.focus) {
        "on" -> "On" to Tone.GOOD
        "paused" -> "Paused" to Tone.WARN
        "off" -> "Off" to Tone.PLAIN
        else -> "Unknown" to Tone.PLAIN
    }
    out += Row("Hearing help", focus.first, if (r.keep in KEEP_TROUBLE) Tone.BAD else focus.second, KEEP[r.keep].orEmpty())
    r.boost?.let { out += Row("Voice boost", if (it > 0) "+$it" else "$it", note = STYLES[r.style].orEmpty()) }
    r.model?.let { out += Row("Her glasses", it, note = ALL_AROUND[r.allAround].orEmpty()) }
    r.battery?.let {
        out += Row("Glasses battery", "$it%" + if (r.charging == true) ", charging" else "", if (it <= 15 && r.charging != true) Tone.BAD else Tone.PLAIN)
    }
    r.phone?.let { out += Row("Phone battery", "$it%", if (it <= 15) Tone.BAD else Tone.PLAIN) }
    val updates = if (r.installs == true) " Updates install themselves." else " Updates need \"Install unknown apps\" allowed on her phone."
    out += Row("App", "Super Twila ${r.app ?: "?"}", if (r.newer != null) Tone.WARN else Tone.PLAIN,
        (if (r.newer != null) "${r.newer} is out." else "Up to date.") + updates)
    r.install?.let { out += Row("Last install", it, Tone.BAD) }
    out += callRows(r, now)
    return out
}

// Calls by voice, the sound of calls, the AI, and whether Android lets Super Twila run: what "not connected" and calls
// that don't go come down to. Super Twila before 1.1.0 sends none of these.
private fun callRows(r: MomReport, now: Long): List<Row> {
    val out = mutableListOf<Row>()
    r.calls?.let { calls ->
        val missing = if (calls == "ready") emptyList() else calls.split(',').filter { it.isNotBlank() }
        out += if (missing.isEmpty()) {
            Row("Calls by voice", "Ready", Tone.GOOD, "She says her wake word, then \"call\" and the name.")
        } else {
            val tone = if ("calls" in missing || "contacts" in missing) Tone.BAD else Tone.WARN
            Row("Calls by voice", if ("calls" in missing) "Not allowed yet" else "Partly set up", tone,
                "On her phone: Super Twila > Settings > Phone access, turn on ${missing.joinToString(", ") { CALL_NEEDS[it] ?: it }}.")
        }
    }
    when (r.sound) {
        "glasses" -> out += Row("Call sound", "In her glasses", Tone.GOOD)
        "headset" -> out += Row("Call sound", "Another Bluetooth device", Tone.WARN,
            "Calls go to a Bluetooth device that isn't her glasses, such as hearing aids or a speaker.")
        "phone" -> out += if (r.link == "connected") {
            Row("Call sound", "On the phone itself", Tone.BAD,
                "Her glasses are connected to Super Twila but not for calls. On her phone: Settings > Connections > Bluetooth, " +
                    "tap her glasses. If they aren't listed, they need pairing again.")
        } else {
            Row("Call sound", "On the phone itself", Tone.PLAIN, "Her glasses are away, so calls ring on the phone.")
        }
    }
    r.callTrouble?.let { trouble ->
        val (what, fix) = CALL_TROUBLE[trouble] ?: ("It did not go." to "")
        val note = listOfNotNull(r.callTroubleAt?.let { "${ago(it, now)}." }, fix.ifEmpty { null }).joinToString(" ")
        out += Row("Last voice call that didn't go", what, Tone.WARN, note)
    }
    when (r.ai) {
        "ready" -> out += Row("AI answers", "Set up", Tone.GOOD)
        null -> {}
        else -> out += Row("AI answers", "Not set up", Tone.WARN, "Her wake word places calls only. Anything else gets \"I can't answer questions yet.\"")
    }
    r.voice?.let { v ->
        val asked = v.answered + v.failed
        if (v.woke + asked > 0) {
            val note = listOfNotNull(
                if (v.woke > 0) "Her glasses woke ${times(v.woke)}${if (v.silent > 0) ", ${times(v.silent)} with no question after it" else ""}." else null,
                v.seconds?.let { "The AI usually takes $it s." },
                v.trouble?.let { "The last one failed ${ago(v.troubleAt ?: r.t, now)}: ${VOICE_TROUBLE[it] ?: "the reason is not known."}" },
            ).joinToString(" ")
            out += Row("Questions in the last day", if (asked > 0) "${v.answered} of $asked answered" else "None", if (v.trouble != null) Tone.BAD else Tone.PLAIN, note)
        }
    }
    r.wake?.let { out += Row("Wake word on her glasses", it) }
    r.settings?.takeIf { it.isNotEmpty() }?.let { s ->
        out += Row("Settings", "Not as she needs them", Tone.WARN, "${s.split(',').joinToString(". ") { SETTINGS[it] ?: it }}.")
    }
    r.needs?.let { n ->
        out += if (n.isEmpty()) Row("Allowed on her phone", "Everything", Tone.GOOD)
        else Row("Allowed on her phone", "Not everything", Tone.WARN, "On her phone: Super Twila > Settings > Phone access, turn on ${n.split(',').joinToString(", ") { NEEDS[it] ?: it }}.")
    }
    when (r.background) {
        "free" -> out += Row("Runs in the background", "Yes", Tone.GOOD, SAMSUNG_SLEEP)
        "optimized" -> out += Row("Runs in the background", "Battery saver may stop it", Tone.WARN,
            "On her phone: Settings > Apps > Super Twila > Battery > Unrestricted. $SAMSUNG_SLEEP")
        "restricted" -> out += Row("Runs in the background", "Restricted", Tone.BAD,
            "Android stops it in the background, and her glasses lose it. On her phone: Settings > Apps > Super Twila > Battery > Unrestricted.")
    }
    return out
}

private fun times(n: Int) = when (n) { 1 -> "once"; 2 -> "twice"; else -> "$n times" }

/** "just now", "5 min ago", "3 h ago", or the day. */
fun ago(t: Long, now: Long): String {
    val s = ((now - t) / 1000).coerceAtLeast(0)
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${(s + 30) / 60} min ago"
        s < 86_400 -> "${(s + 1800) / 3600} h ago"
        else -> java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(t))
    }
}

private val STYLES = mapOf("boosted" to "Boosted style, the strongest.", "standard" to "Standard style, softer than Boosted.")

// Whether her pair could run Meta's own all-around hearing.
private val ALL_AROUND = mapOf(
    "chip" to "This pair can't do all-around hearing: its sound chip doesn't allow it.",
    "off" to "Meta leaves all-around hearing off for this pair.",
    "offered" to "Meta offers all-around hearing on this pair, as a paid feature.",
)

internal val KEEP = mapOf(
    "switched_off" to "Keep it on is switched off.",
    "no_link" to "Waiting for the glasses to connect.",
    "not_worn" to "Starts by itself when the glasses go on.",
    "on" to "On, and kept on.",
    "starting" to "Turning it on.",
    "held_off" to "Stopped by hand. Back on the next time the glasses go on.",
    "other_mode" to "Hearing correction is running.",
    "after_sound" to "Back on when the call or the sound ends.",
    "after_video" to "Back on when the video ends.",
    "after_unused" to "The glasses paused it after a while unused. Back on shortly.",
    "after_warm" to "Paused while the glasses are warm. Back on in a few minutes.",
    "bouncing" to "It keeps ending soon after it starts, so it waits longer before the next try.",
    "retrying" to "The glasses did not answer. Trying again shortly.",
    "refused" to "The glasses refused it. Trying again in a few minutes.",
    "gave_up" to "The glasses refused it. It tries again the next time they go on.",
)
private val KEEP_TROUBLE = setOf("bouncing", "retrying", "refused", "gave_up")

// Why her last question got no answer.
internal val VOICE_TROUBLE = mapOf(
    "key" to "Claude refused her key. Send her a new one.",
    "credit" to "the Claude account is out of credit. Add some at platform.claude.com.",
    "busy" to "Claude was too busy.",
    "offline" to "her phone had no internet.",
    "slow" to "the answer took too long.",
    "no_model" to "no AI key is set.",
    "other" to "the reason is not known.",
)

private val SETTINGS = mapOf(
    "assistant" to "Her assistant is switched off",
    "voice" to "Answers use the glasses' own voice, which is slow",
    "search" to "Web search is off, so no news or store hours",
    "keep" to "Keep it on is switched off",
)

// What Android asks for, as Super Twila's Settings > Phone access names it.
internal val NEEDS = mapOf(
    "nearby" to "Nearby devices", "listener" to "Notification access", "notify" to "Notifications", "mic" to "Microphone",
    "contacts" to "Contacts", "sms" to "Text messages", "calls" to "Call history", "call_control" to "Place and answer calls",
    "calendar" to "Calendar", "location" to "Location", "location_always" to "Location, all the time", "companion" to "Companion device",
)

// What Super Twila needs for calls by voice, as its Settings > Phone access names them.
private val CALL_NEEDS = mapOf("calls" to "Place and answer calls", "contacts" to "Contacts", "history" to "Call history (for \"call them back\")")

// How her last call by voice that didn't go went, and what fixes it. Never whom she asked for.
private val CALL_TROUBLE = mapOf(
    "not_found" to ("No contact matched the name she said." to "Check how the person is saved in her Contacts. A nickname works too: add one such as \"son\" to your contact."),
    "several_people" to ("More than one contact matched the name." to "She can say the full name, or answer \"which one?\" when asked."),
    "several_numbers" to ("That contact has more than one number and none is the main one." to "In her Contacts, open the person and set one number as the default."),
    "no_such_number" to ("That contact has no number of the kind she asked for." to ""),
    "no_calls" to ("Super Twila was not allowed to place calls." to "On her phone: Super Twila > Settings > Phone access > Place and answer calls."),
    "no_contacts" to ("Super Twila could not see her contacts." to "On her phone: Super Twila > Settings > Phone access > Contacts."),
    "no_call_log" to ("Super Twila could not see her recent calls, to call one back." to "On her phone: Super Twila > Settings > Phone access > Call history."),
    "no_caller" to ("There was no recent call to call back." to ""),
    "hidden_caller" to ("The call to return came from a hidden number." to ""),
    "busy" to ("A call was already under way." to ""),
    "failed" to ("The phone did not place the call." to "If it keeps happening, look at her screen right after she tries."),
)

private const val SAMSUNG_SLEEP =
    "On a Samsung, also check Settings > Battery > Background usage limits: Super Twila must not be in Sleeping apps or Deep sleeping apps."

/** Apps she is likely to have open, by the names she knows them by. */
val APP_NAMES = mapOf(
    "com.android.settings" to "Settings",
    "com.android.systemui" to "Phone menus",
    "com.sec.android.app.launcher" to "Home screen",
    "com.google.android.apps.nexuslauncher" to "Home screen",
    "com.samsung.android.messaging" to "Messages",
    "com.google.android.apps.messaging" to "Messages",
    "com.samsung.android.dialer" to "Phone",
    "com.google.android.dialer" to "Phone",
    "com.samsung.android.app.contacts" to "Contacts",
    "com.hectrvictorious.momsglasses" to "Super Twila",
    "com.hectrvictorious.momsglasses.helper" to "Screen helper",
    "com.facebook.stella" to "Meta AI",
    "com.google.android.gm" to "Gmail",
    "com.android.chrome" to "Chrome",
    "com.sec.android.app.sbrowser" to "Samsung Internet",
)
