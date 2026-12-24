package com.hectrvictorious.rehearse.mom

/** The one button that puts a trouble right. */
sealed interface Fix {
    val label: String

    /** An ask to her phone, one of [Act]. */
    data class Ask(override val label: String, val act: String) : Fix

    /** A look at her screen, with [page] opened there (Acts.PAGES in Super Twila's BridgeMessages.kt). */
    data class Look(override val label: String, val page: String?) : Fix

    /** A new Claude key, pasted here and sent to her phone. */
    data class NewKey(override val label: String) : Fix

    /** A page in this phone's browser. */
    data class Web(override val label: String, val url: String) : Fix
}

/** Mom's glasses in a line, what it means, and the button for it, when there is one. */
data class Verdict(val words: String, val tone: Tone, val note: String = "", val fix: Fix? = null)

/** What matters most right now, worst first. */
fun verdict(r: MomReport?, now: Long): Verdict {
    if (r == null) {
        return Verdict("Waiting for her phone", Tone.PLAIN, "It reports soon after it hears from this app, while it is on and online.", CHECK)
    }
    // Her phone reports every hour even when nothing changes.
    if (now - r.t > SILENT_MS) {
        return Verdict("Her phone has gone quiet", Tone.BAD, "Last heard ${ago(r.t, now)}. It may be off, or have no internet. A call to her is quickest.", CHECK)
    }
    val missing = r.needs?.split(',')?.filter { it.isNotBlank() }.orEmpty()
    // Super Twila before this button knows no pages, and says nothing of its settings.
    val page = { name: String -> name.takeIf { r.needs != null } }
    val allow = if (r.needs != null) "Tap Allow what's missing there." else "In Super Twila there: Settings > Phone access."
    val v = r.voice
    return when {
        r.link == "none" -> Verdict("No glasses are set up on her phone", Tone.BAD, "They need pairing again in Super Twila.", Fix.Look("See her screen", page("home")))
        r.bluetooth == false ->
            Verdict("Bluetooth is off on her phone", Tone.BAD, "Her glasses can't connect until it is on. Her Super Twila home screen has a button for it.", Fix.Look("Open it on her phone", page("home")))
        v?.trouble == "key" || r.ai == "none" ->
            Verdict("Her glasses can't answer questions", Tone.BAD, if (r.ai == "none") "No AI key is set. Calls still work." else "Claude refused her key. Calls still work.", Fix.NewKey("Send her a new key"))
        v?.trouble == "credit" ->
            Verdict("Her glasses can't answer questions", Tone.BAD, "The Claude account is out of credit. Calls still work. This clears once a question of hers is answered.", Fix.Web("Add credit", BILLING))
        r.link == "connected" && r.keep in setOf("refused", "gave_up", "bouncing") ->
            Verdict("Hearing help won't stay on", Tone.BAD, "Turn it on from here. If it fails again, she can put the glasses in their case for a minute.", Fix.Ask("Turn hearing help on", Act.FOCUS_ON))
        r.calls != null && ("calls" in r.calls.split(',') || "contacts" in r.calls.split(',')) ->
            Verdict("She can't call by voice yet", Tone.BAD, "Her phone has to allow it. $allow", Fix.Look("Open it on her phone", page("access")))
        r.newer != null && r.installs != true ->
            Verdict("Her app can't update itself", Tone.WARN, "${r.newer} is out, but her phone doesn't let Super Twila install it. The card on her home screen has the button.", Fix.Look("Open it on her phone", page("home")))
        r.newer != null && r.install != null -> Verdict("An update didn't go on", Tone.WARN, r.install, Fix.Ask("Update her now", Act.UPDATE))
        // An older Super Twila has no buttons for the rest: the update brings them.
        r.newer != null && r.needs == null -> waiting(r.newer)
        !r.settings.isNullOrEmpty() ->
            Verdict("Her app isn't set up as she needs it", Tone.WARN, "One tap puts every setting right.", Fix.Ask("Get her phone ready", Act.GET_READY))
        r.link == "connected" && r.sound == "phone" ->
            Verdict("Calls ring on her phone, not in her glasses", Tone.WARN, "Tap her glasses in her phone's Bluetooth list.", Fix.Look("Open it on her phone", page("bluetooth")))
        missing.isNotEmpty() ->
            Verdict("Her phone still has to allow a few things", Tone.WARN, "Tap Allow what's missing there: ${missing.joinToString(", ") { NEEDS[it] ?: it }}.", Fix.Look("Open it on her phone", page("access")))
        r.background == "restricted" || r.background == "optimized" ->
            Verdict("Her phone may put the app to sleep", Tone.WARN, if (r.needs != null) allow else "On her phone: Settings > Apps > Super Twila > Battery > Unrestricted.", Fix.Look("Open it on her phone", page("access")))
        v != null && v.failed >= 3 && v.failed > v.answered ->
            Verdict("Most of her questions got no answer", Tone.WARN, "Last time: ${VOICE_TROUBLE[v.trouble] ?: "the reason is not known."}", CHECK)
        // It needs nobody, so it comes after whatever does.
        r.newer != null -> waiting(r.newer)
        r.link != "connected" -> Verdict(
            "Her glasses aren't connected", Tone.PLAIN,
            (r.linkedAt?.let { "Last connected ${ago(it, now)}. " } ?: "") + "They connect by themselves when she puts them on. If she's wearing them now, try Reconnect.",
            Fix.Ask("Reconnect", Act.RECONNECT),
        )
        r.worn == false -> Verdict("All set", Tone.GOOD, "She isn't wearing them. Hearing help starts by itself when she does.")
        r.focus == "on" -> Verdict("All set", Tone.GOOD, "She's wearing them, and hearing help is on.")
        r.keep == "held_off" -> Verdict("Hearing help is off", Tone.WARN, KEEP[r.keep].orEmpty(), Fix.Ask("Turn hearing help on", Act.FOCUS_ON))
        else -> Verdict("All set", Tone.GOOD, KEEP[r.keep] ?: "Her glasses are connected.")
    }
}

private fun waiting(version: String) = Verdict(
    "An update is waiting", Tone.PLAIN,
    "$version goes on by itself once her glasses are off. Or put it on now: hearing help stops for about a minute.", Fix.Ask("Update her now", Act.UPDATE),
)

/** A trouble worth a notification: [key] tells one kind from another, so each is said once a day. */
data class Alarm(val key: String, val title: String, val text: String)

/** What Josh should hear of with the app closed. [heardAt]: when her phone last reported, as far as this phone remembers. */
fun alarm(r: MomReport?, heardAt: Long, now: Long): Alarm? {
    if (heardAt > 0 && now - heardAt > DAY_MS) return Alarm("quiet", "Nothing from Mom's phone for a day", "It may be off, or have no internet.")
    if (r == null) return null
    val v = r.voice
    return when {
        r.bluetooth == false -> Alarm("bluetooth", "Bluetooth is off on Mom's phone", "Her glasses can't connect until it is on.")
        // Said for the first day only: she may simply not be using them.
        r.link != "connected" && r.linkedAt != null && now - r.linkedAt in DAY_MS..2 * DAY_MS ->
            Alarm("away", "Mom's glasses haven't connected for a day", "They may need charging, or she isn't wearing them.")
        v?.trouble == "key" -> Alarm("key", "Mom's glasses can't answer questions", "Claude refused her key. Send her a new one from the Mom tab.")
        v?.trouble == "credit" -> Alarm("credit", "Mom's glasses can't answer questions", "The Claude account is out of credit.")
        // It tries again by itself first: only a refusal that lasts is worth a word.
        r.link == "connected" && r.worn == true && (r.keep == "gave_up" || r.keep == "refused" && now - r.t > REFUSED_MS) ->
            Alarm("hearing", "Mom's hearing help won't start", "Her glasses refuse it. Try Turn hearing help on in the Mom tab.")
        else -> null
    }
}

private val CHECK = Fix.Ask("Check now", Act.CHECK)
private const val BILLING = "https://platform.claude.com/settings/billing"
private const val SILENT_MS = 3 * 60 * 60_000L
private const val DAY_MS = 24 * 60 * 60_000L
private const val REFUSED_MS = 10 * 60_000L
