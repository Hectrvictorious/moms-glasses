package com.macedonga.visor.features

import com.macedonga.visor.core.assistant.HearingCause
import com.macedonga.visor.core.assistant.HearingMode
import com.macedonga.visor.core.assistant.HearingRefusal
import com.macedonga.visor.core.assistant.HearingRun

/** The keeper's next move: nothing, read the glasses' configuration, allow focus on them, start it, or resume it. */
enum class KeepStep { WAIT, READ, ALLOW, START, RESUME }

/** Where Keep it on stands, for its line on the page and the event log. */
enum class KeepNote {
    SWITCHED_OFF, NO_LINK, UNAVAILABLE, NOT_WORN, ON, STARTING, HELD_OFF, OTHER_MODE,
    AFTER_SOUND, AFTER_VIDEO, AFTER_UNUSED, AFTER_WARM, RETRYING, REFUSED,
}

/** Everything the keeper looks at, read again on every change and every few seconds. Times are the phone's millis. */
data class KeepView(
    val now: Long,
    /** The link is up. */
    val ready: Boolean,
    /** The wear sensor: true on a face, false off it, null when it says neither. */
    val worn: Boolean?,
    /** The frame: true unfolded, false folded, null not said yet. */
    val open: Boolean?,
    /** The Keep it on switch. */
    val keepOn: Boolean,
    val run: HearingRun,
    val cause: HearingCause,
    val mode: HearingMode,
    val refusal: HearingRefusal?,
    /** When the glasses last reported the hearing app. */
    val heardAt: Long,
    /** When the glasses last sent its sound level, which they send while it runs; 0 when they never have. */
    val soundAt: Long,
    /** When this phone last asked them to stop it: its Stop button, or "stop conversation focus". */
    val stoppedAt: Long,
    /** When the touchpad was last touched. */
    val touchedAt: Long,
    val standing: Standing,
    val configRead: Boolean,
    val busy: Boolean,
    /** A call, or sound playing on the phone. */
    val phoneBusy: Boolean,
    /** The glasses are streaming or recording video. */
    val streaming: Boolean,
)

/**
 * Keeps conversation focus on while the glasses are worn. It starts focus when they go on, and brings it back after the
 * glasses end it for a call, sound, video, heat or a while unused, waiting longer each time a quiet room ends it again.
 * Stopped by hand, from the touchpad or the phone, it stays off until the glasses come off. One caller only.
 */
class FocusRules {
    var note = KeepNote.NO_LINK
        private set

    private var ready = false
    private var readyAt = 0L
    private var lostAt = 0L

    // How long the link was down before the one now up.
    private var gap = Long.MAX_VALUE

    // From the glasses going on until they come off.
    private var wearing = false
    private var unsureSince = 0L
    private var heldOff = false

    // The hearing app, as last taken in.
    private var heardAt = 0L
    private var stoppedAt = 0L
    private var wasOn = false
    private var onAt = 0L
    private var endCause = HearingCause.NONE
    private var unused = 0
    private var refusal: HearingRefusal? = null
    private var refusalFor = 0L

    // What the keeper sent, and when it may send again.
    private var sends = 0
    private var sentAt = 0L
    private var resumed = false
    private var nextAt = 0L
    private var quietSince = 0L

    private var readAt = NEVER
    private var allowAt = NEVER
    private var allows = 0

    fun step(v: KeepView): KeepStep {
        val now = v.now
        if (!v.ready) {
            if (ready) {
                ready = false
                lostAt = now
            }
            return wait(KeepNote.NO_LINK)
        }
        if (!ready) {
            ready = true
            readyAt = now
            gap = if (lostAt == 0L) Long.MAX_VALUE else now - lostAt
            // Out of touch long enough to have come off unseen: the next time they are worn counts as new.
            if (gap > FORGET_MS) wearing = false
            // A moment for the glasses to say where focus stands.
            nextAt = maxOf(nextAt, now + SETTLE_LINK_MS)
        }
        takeIn(v)
        if (!v.keepOn) return wait(KeepNote.SWITCHED_OFF)
        if (v.standing == Standing.UNAVAILABLE) return wait(KeepNote.UNAVAILABLE)

        // Focus needs Meta's switches on the glasses: read them, and allow it where it is not allowed.
        if (!v.configRead && !v.busy && now - readAt >= READ_EVERY_MS) {
            readAt = now
            return KeepStep.READ
        }
        if (v.configRead && !v.busy && v.standing in ALLOWABLE && now - allowAt >= ALLOW_EVERY_MS) {
            allowAt = now
            return KeepStep.ALLOW
        }

        when (worn(v)) {
            // Not said yet: whether this is the same wearing waits for the glasses.
            null -> return wait(KeepNote.NOT_WORN)
            false -> {
                wearing = false
                return wait(KeepNote.NOT_WORN)
            }
            true -> if (!wearing) {
                wearing = true
                heldOff = false
                sends = 0
                unused = 0
                allows = 0
                refusal = null
                resumed = false
                // A new wearing drops the old waits; a quick adjustment does not count.
                nextAt = maxOf(readyAt + SETTLE_LINK_MS, now + SETTLE_WORN_MS)
            }
        }
        if (heldOff) return wait(KeepNote.HELD_OFF)
        // Hearing correction, or the test that sets it up, has the hearing app.
        val current = v.heardAt >= readyAt || gap < SHORT_GAP_MS
        if (current && v.mode !in FOCUS && (v.run == HearingRun.ON || v.run.paused)) return wait(KeepNote.OTHER_MODE)

        if (running(v)) {
            sends = 0
            resumed = false
            refusal = null
            return wait(KeepNote.ON)
        }

        refusal?.let { why ->
            refusal = null
            // Meta's switches may be what is missing: allow it once more, then try again.
            if (why in ACCESS && v.configRead && !v.busy && allows < MAX_ALLOWS) {
                allows++
                allowAt = now
                nextAt = now + AFTER_ALLOW_MS
                note = KeepNote.STARTING
                return KeepStep.ALLOW
            }
            nextAt = maxOf(nextAt, now + if (why == HearingRefusal.BT_REQUIRED) LINK_RETRY_MS else REFUSED_MS)
            return wait(KeepNote.REFUSED)
        }

        if (now < nextAt) {
            val answering = sends > 0 && now - sentAt < ANSWER_MS
            return wait(if (answering) KeepNote.STARTING else if (sends > 0) KeepNote.RETRYING else waiting())
        }
        val fresh = v.heardAt >= readyAt
        val cause = if (fresh && v.run != HearingRun.ON) v.cause else HearingCause.NONE
        // Paused for a call or sound: back once the phone has been quiet a moment.
        if (cause in SOUND) {
            if (v.phoneBusy) {
                quietSince = 0L
                return wait(KeepNote.AFTER_SOUND)
            }
            if (quietSince == 0L) quietSince = now
            if (now - quietSince < QUIET_MS) return wait(KeepNote.AFTER_SOUND)
        }
        if (cause in VIDEO && v.streaming) return wait(KeepNote.AFTER_VIDEO)

        // A pause takes a resume first; a resume that did not take, a start.
        val step = if (fresh && v.run.paused && v.mode in FOCUS && !resumed) KeepStep.RESUME else KeepStep.START
        resumed = step == KeepStep.RESUME
        sends++
        sentAt = now
        nextAt = now + RETRY_MS[minOf(sends, RETRY_MS.size) - 1]
        quietSince = 0L
        note = KeepNote.STARTING
        return step
    }

    /** What happened since the last step: a stop asked here, a refusal, focus starting or ending. */
    private fun takeIn(v: KeepView) {
        val now = v.now
        if (v.stoppedAt > stoppedAt) {
            stoppedAt = v.stoppedAt
            // Stopped from the phone, by its button or by voice: off for as long as they stay on.
            if (wearing) heldOff = true
        }
        if (v.heardAt <= heardAt) return
        heardAt = v.heardAt
        val on = v.run == HearingRun.ON && v.mode in FOCUS
        // A refusal counts once, and only as the answer to a start sent here.
        if (v.refusal != null && !on && sentAt != 0L && refusalFor != sentAt) {
            refusal = v.refusal
            refusalFor = sentAt
        }
        if (on) {
            if (!wasOn) onAt = now
            heldOff = false
            endCause = HearingCause.NONE
        } else if (wasOn) {
            endCause = v.cause
            // Ended with no reason of the glasses' own, just after a touch or a stop asked here: by hand.
            val byHand = v.run == HearingRun.PAUSED_BY_USER ||
                (v.cause == HearingCause.NONE && (now - v.touchedAt < BY_HAND_MS || now - v.stoppedAt < BY_HAND_MS))
            if (byHand && wearing) heldOff = true
            if (v.cause == HearingCause.TIMEOUT) {
                // A long run in between means it was in use: the count starts again.
                if (now - onAt > IN_USE_MS) unused = 0
                unused++
            }
            nextAt = maxOf(nextAt, now + afterEnd(v.cause))
            sends = 0
            resumed = false
        }
        wasOn = on
    }

    /**
     * Running: its sound level is coming in, or it said it is on since the link came up. Said before a short drop, it
     * is taken as still on; where the glasses send a sound level, it has to come within a moment.
     */
    private fun running(v: KeepView): Boolean {
        if (v.soundAt >= readyAt && v.now - v.soundAt < SOUND_MS) return true
        if (v.run != HearingRun.ON || v.mode !in FOCUS) return false
        if (v.heardAt >= readyAt) return true
        if (gap >= SHORT_GAP_MS) return false
        return v.soundAt == 0L || v.now - readyAt < STALE_TRUST_MS
    }

    /** On a face. When the sensor says neither, an unfolded frame for a while counts, so focus is not left off. */
    private fun worn(v: KeepView): Boolean? {
        v.worn?.let {
            unsureSince = 0L
            return it
        }
        when (v.open) {
            null -> return null
            false -> {
                unsureSince = 0L
                return false
            }
            true -> {
                if (unsureSince == 0L) unsureSince = v.now
                return if (v.now - unsureSince >= UNSURE_MS) true else null
            }
        }
    }

    /** How long to leave it after the glasses ended it for [cause]. */
    private fun afterEnd(cause: HearingCause): Long = when (cause) {
        HearingCause.TIMEOUT -> UNUSED_MS[minOf(unused, UNUSED_MS.size) - 1]
        HearingCause.THERMAL -> WARM_MS
        HearingCause.CRASH -> CRASH_MS
        HearingCause.SHUTDOWN -> SHUTDOWN_MS
        in SOUND -> 0L
        else -> AFTER_END_MS
    }

    private fun waiting(): KeepNote = when (endCause) {
        HearingCause.TIMEOUT -> KeepNote.AFTER_UNUSED
        HearingCause.THERMAL -> KeepNote.AFTER_WARM
        in SOUND -> KeepNote.AFTER_SOUND
        in VIDEO -> KeepNote.AFTER_VIDEO
        else -> KeepNote.STARTING
    }

    private fun wait(why: KeepNote): KeepStep {
        note = why
        return KeepStep.WAIT
    }

    companion object {
        private const val NEVER = Long.MIN_VALUE / 2
        private val FOCUS = setOf(HearingMode.FOCUS, HearingMode.UNSET)
        private val ALLOWABLE = setOf(Standing.OFF, Standing.PARTLY, Standing.REFUSED)
        private val ACCESS = setOf(
            HearingRefusal.NUX_REQUIRED, HearingRefusal.NO_ACCESS, HearingRefusal.INVALID_DEVICE, HearingRefusal.GEOGATED,
            HearingRefusal.FREE_TRIAL_ENDED, HearingRefusal.SUBSCRIPTION_EXPIRED, HearingRefusal.OUTSIDE_GRACE_PERIOD,
        )
        private val SOUND = setOf(HearingCause.PHONE_CALL, HearingCause.MUSIC, HearingCause.STREAMING_AUDIO)
        private val VIDEO = setOf(HearingCause.LIVE_STREAMING, HearingCause.CAPTURING_VIDEO)

        const val FORGET_MS = 10 * 60_000L
        const val SHORT_GAP_MS = 2 * 60_000L
        const val STALE_TRUST_MS = 30_000L
        const val SOUND_MS = 3_000L
        const val SETTLE_LINK_MS = 6_000L
        const val SETTLE_WORN_MS = 3_000L
        const val UNSURE_MS = 30_000L
        const val ANSWER_MS = 25_000L
        const val QUIET_MS = 10_000L
        const val BY_HAND_MS = 10_000L
        const val IN_USE_MS = 30 * 60_000L
        const val READ_EVERY_MS = 10 * 60_000L
        const val ALLOW_EVERY_MS = 10 * 60_000L
        const val AFTER_ALLOW_MS = 10_000L
        const val MAX_ALLOWS = 2
        const val REFUSED_MS = 5 * 60_000L
        const val LINK_RETRY_MS = 30_000L
        const val AFTER_END_MS = 5_000L
        const val CRASH_MS = 15_000L
        const val SHUTDOWN_MS = 60_000L
        const val WARM_MS = 10 * 60_000L

        /** After each start that brought no answer: 25 s, then a minute, 2, 5, and every 10 minutes after. */
        val RETRY_MS = longArrayOf(25_000L, 60_000L, 2 * 60_000L, 5 * 60_000L, 10 * 60_000L)

        /** After each "a while unused" in a row: 20 s, then 2, 5, and every 10 minutes. */
        val UNUSED_MS = longArrayOf(20_000L, 2 * 60_000L, 5 * 60_000L, 10 * 60_000L)
    }
}
