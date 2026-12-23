package com.macedonga.visor.mom

import androidx.annotation.StringRes
import com.macedonga.visor.R
import com.macedonga.visor.bridge.GlassesNow
import com.macedonga.visor.features.KeepNote

/** What a tap can do about a piece of [News]. */
enum class Fix(@StringRes val label: Int) {
    ALLOW(R.string.mom_fix_allow),
    BLUETOOTH(R.string.mom_fix_bluetooth),
    TRY_AGAIN(R.string.mom_fix_again),
    HEARING_ON(R.string.mom_fix_hearing),
}

/** How the news looks: all well, something under way or resting, or something she may want to do about it. */
enum class Tone { GOOD, WAITING, TROUBLE }

/** How her glasses are, in her words: one line to read, one line on what to do, and one button when a tap helps. */
enum class News(@StringRes val title: Int, @StringRes val body: Int?, val tone: Tone, val fix: Fix? = null) {
    GOOD(R.string.mom_good, null, Tone.GOOD),
    PUT_ON(R.string.mom_put_on, R.string.mom_put_on_body, Tone.WAITING),
    STARTING(R.string.mom_starting, R.string.mom_starting_body, Tone.WAITING),
    BREAK_SOUND(R.string.mom_break, R.string.mom_break_sound, Tone.WAITING),
    BREAK_WARM(R.string.mom_break, R.string.mom_break_warm, Tone.WAITING),
    BREAK_SHORT(R.string.mom_break, R.string.mom_break_short, Tone.WAITING),
    HEARING_OFF(R.string.mom_hearing_off, R.string.mom_hearing_off_body, Tone.TROUBLE, Fix.HEARING_ON),
    LOOKING(R.string.mom_looking, R.string.mom_looking_body, Tone.WAITING),
    AWAY(R.string.mom_away, R.string.mom_away_body, Tone.TROUBLE, Fix.TRY_AGAIN),
    BLUETOOTH_OFF(R.string.mom_bluetooth, R.string.mom_bluetooth_body, Tone.TROUBLE, Fix.BLUETOOTH),
    NOT_ALLOWED(R.string.mom_not_allowed, R.string.mom_not_allowed_body, Tone.TROUBLE, Fix.ALLOW),
    NOT_SET_UP(R.string.mom_not_set_up, R.string.mom_not_set_up_body, Tone.TROUBLE),
}

/**
 * The one thing to tell her. [patient]: the glasses went away, or were asked for, only moments ago, so they are still
 * being looked for. [asked]: she has just tapped Turn it on.
 */
fun newsOf(g: GlassesNow, setUp: Boolean, allowed: Boolean, bluetooth: Boolean, patient: Boolean, asked: Boolean): News {
    if (!g.linked) {
        return when {
            !setUp || g.link == "none" -> News.NOT_SET_UP
            !allowed -> News.NOT_ALLOWED
            !bluetooth -> News.BLUETOOTH_OFF
            patient -> News.LOOKING
            else -> News.AWAY
        }
    }
    if (g.worn == false) return News.PUT_ON
    if (g.focus == "on") return News.GOOD
    if (asked) return News.STARTING
    return when (KeepNote.entries.firstOrNull { it.name.equals(g.keep, ignoreCase = true) }) {
        KeepNote.NOT_WORN -> News.PUT_ON
        KeepNote.AFTER_SOUND, KeepNote.AFTER_VIDEO -> News.BREAK_SOUND
        KeepNote.AFTER_WARM -> News.BREAK_WARM
        KeepNote.AFTER_UNUSED, KeepNote.BOUNCING, KeepNote.RETRYING, KeepNote.OTHER_MODE -> News.BREAK_SHORT
        KeepNote.HELD_OFF, KeepNote.SWITCHED_OFF, KeepNote.REFUSED, KeepNote.GAVE_UP -> News.HEARING_OFF
        KeepNote.ON, KeepNote.STARTING, KeepNote.NO_LINK, null -> News.STARTING
    }
}

/** Low enough to say so, unless they are charging already. */
fun batteryLow(g: GlassesNow): Boolean = g.battery != null && g.battery <= LOW && g.charging != true

private const val LOW = 20
