package com.macedonga.visor.features

import com.macedonga.visor.core.assistant.HearingCause
import com.macedonga.visor.core.assistant.HearingMode
import com.macedonga.visor.core.assistant.HearingRefusal
import com.macedonga.visor.core.assistant.HearingRun

/** The keeper's next move: nothing, read the glasses' configuration, allow focus on them, start it, or resume it. */
enum class KeepStep { WAIT, READ, ALLOW, START, RESUME }

/** Where Keep it on stands, for its line on the page and the event log. */
enum class KeepNote {
    SWITCHED_OFF, NO_LINK, NOT_WORN, ON, STARTING, HELD_OFF, OTHER_MODE,
    AFTER_SOUND, AFTER_VIDEO, AFTER_UNUSED, AFTER_WARM, BOUNCING, RETRYING, REFUSED, GAVE_UP,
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
    /** When someone last asked for it to be on: the wearer by voice, or a button. */
    val askedAt: Long,
    /** When the touchpad was last tapped, or held where a hold is for focus. */
    val touchedAt: Long,
    val standing: Standing,
    val configRead: Boolean,
    val busy: Boolean,
    /** A call, or sound playing on the phone. */
    val phoneBusy: Boolean,
    /** The glasses' assistant is listening or answering. */
    val talking: Boolean,
    /** The glasses are streaming or recording video. */
    val streaming: Boolean,
    /** Bluetooth is on in the phone. */
    val bluetooth: Boolean = true,
    /** A call ringing or under way. */
    val inCall: Boolean = false,
    /** A call under way on the phone's speaker, so not in the glasses. */
    val speaker: Boolean = false,
)

/** A wearing under way when the app last ran: whether focus was stopped by hand, and when they were last seen worn. */
data class Wearing(val heldOff: Boolean, val at: Long)

/**
 * Keeps conversation focus on while the glasses are worn. It starts focus when they go on, and brings it back after the
 * glasses end it for a call, sound, video, heat or a while unused, waiting longer each time it ends again soon. Stopped
 * by hand, from the touchpad or the phone, it stays off until the glasses come off or someone asks for it. A wearing
 * [kept] from before the app restarted goes on, so what the wearer turned down or off stays so. One caller only.
 */
class FocusRules(kept: Wearing? = null) {
    var note = KeepNote.NO_LINK
        private set

    /** Focus is on for the first time since the glasses went on, so its sound is due: true once per wearing. */
    fun soundDue(): Boolean = (soundOwed && note == KeepNote.ON).also { if (it) soundOwed = false }

    private var soundOwed = false
    private var ready = false
    private var readyAt = 0L
    private var lostAt = kept?.at ?: 0L

    // How long the link was down before the one now up.
    private var gap = Long.MAX_VALUE

    // Whether what the glasses last said still counts after the drop: a short one, and not Bluetooth switched off, which
    // ends focus on the glasses.
    private var trusted = false
    private var bluetoothWentOff = false

    // From the glasses going on until they come off; off counts once the sensor has said so for a few seconds.
    var wearing = kept != null
        private set
    private var offSince = 0L
    private var unsureSince = 0L
    var heldOff = kept?.heldOff ?: false
        private set
    private var gaveUp = false

    // The hearing app, as last taken in.
    private var heardAt = 0L
    private var stoppedAt = kept?.at ?: 0L
    private var askedAt = kept?.at ?: 0L
    private var wasOn = false
    private var onAt = 0L
    private var offAt = 0L
    private var endCause = HearingCause.NONE
    // Whether the assistant was listening or answering, or a call was on, when it ended, and when either last was.
    private var endTalking = false
    private var talkedAt = 0L
    private var refusal: HearingRefusal? = null
    private var refusalFor = 0L

    // Counts for this wearing: runs that ended soon after starting, refusals.
    private var bounces = 0
    private var bouncesBefore = 0
    private var refusals = 0

    // Not before: the link or the wearer settling, the glasses' own reason for ending it, a start with no answer yet.
    private var settleUntil = 0L
    private var holdUntil = 0L
    private var retryAt = 0L
    private var sends = 0
    private var sentAt = 0L
    private var resumed = false

    // Tries at having it back during a call on the phone's speaker: a few each call, for the glasses may not allow it.
    private var speakerTries = 0
    private var quietSince = 0L
    private var busySince = 0L

    private var readAt = 0L
    private var reads = 0
    private var allowAt = 0L
    private var allows = 0

    fun step(v: KeepView): KeepStep {
        val now = v.now
        if (!v.ready) {
            if (!v.bluetooth) bluetoothWentOff = true
            if (ready) {
                ready = false
                lostAt = now
                // Taken off, then folded away before off had counted: off it is.
                if (offSince != 0L) wearing = false
            }
            return wait(KeepNote.NO_LINK)
        }
        if (!ready) {
            ready = true
            readyAt = now
            gap = if (lostAt == 0L) Long.MAX_VALUE else now - lostAt
            trusted = gap < SHORT_GAP_MS && !bluetoothWentOff
            bluetoothWentOff = false
            // Out of touch for hours: the next time they are worn counts as new. A walk out of range does not.
            if (gap > FORGET_MS) wearing = false
            // Starts sent before the drop are not waited on; the glasses get a moment to say where focus stands.
            sends = 0
            retryAt = 0L
            resumed = false
            allows = 0
            settleUntil = now + SETTLE_LINK_MS
        }
        takeIn(v)
        if (!v.keepOn) return wait(KeepNote.SWITCHED_OFF)

        // Focus needs Meta's switches on the glasses: read them, and allow it where it is not allowed. Glasses whose
        // configuration cannot be read are only started.
        val configurable = v.standing != Standing.UNAVAILABLE
        if (configurable && !v.configRead && !v.busy && now >= readAt) {
            reads++
            readAt = now + READ_MS[minOf(reads, READ_MS.size) - 1]
            return KeepStep.READ
        }
        if (configurable && v.configRead && !v.busy && v.standing in ALLOWABLE && allows < MAX_ALLOWS && now >= allowAt) {
            allows++
            allowAt = now + ALLOW_EVERY_MS
            return KeepStep.ALLOW
        }

        when (sensor(v)) {
            // Not said yet: whether this is the same wearing waits for the glasses.
            null -> return wait(KeepNote.NOT_WORN)
            false -> {
                if (offSince == 0L) offSince = now
                if (wearing && now - offSince >= OFF_MS) wearing = false
                return wait(KeepNote.NOT_WORN)
            }
            true -> {
                offSince = 0L
                if (!wearing) newWearing(now)
            }
        }
        if (heldOff) return wait(KeepNote.HELD_OFF)
        if (gaveUp) return wait(KeepNote.GAVE_UP)
        // Hearing correction, or the test that sets it up, has the hearing app.
        val current = v.heardAt >= readyAt || (trusted && now - readyAt < STALE_TRUST_MS)
        if (current && v.mode !in FOCUS && (v.run == HearingRun.ON || v.run.paused)) return wait(KeepNote.OTHER_MODE)

        if (running(v)) {
            sends = 0
            retryAt = 0L
            resumed = false
            refusals = 0
            return wait(KeepNote.ON)
        }

        // Refused during a speaker call: it waits for the call to end, and nothing is held against it.
        if (speakerTries > 0 && refusal != null) {
            refusal = null
            speakerTries = MAX_SPEAKER_TRIES
        }
        refusal?.let { why ->
            refusal = null
            refusals++
            // Meta's switches may be what is missing: allow it, reading the configuration first if need be, then try again.
            if (why in ACCESS && configurable && refusals <= MAX_ALLOWS) {
                retryAt = now + AFTER_ALLOW_MS
                if (v.configRead && !v.busy) {
                    allowAt = now + ALLOW_EVERY_MS
                    note = KeepNote.STARTING
                    return KeepStep.ALLOW
                }
                if (!v.configRead) readAt = 0L
                return wait(KeepNote.STARTING)
            }
            // A refusal nothing here can fix is not tried again until they are next put on, as the glasses may say it aloud.
            if (why in ACCESS || refusals >= MAX_REFUSALS) {
                gaveUp = true
                return wait(KeepNote.GAVE_UP)
            }
            retryAt = maxOf(retryAt, now + if (why == HearingRefusal.BT_REQUIRED) LINK_RETRY_MS else REFUSED_MS)
            return wait(KeepNote.REFUSED)
        }

        // A touch that reached the phone just after focus ended still counts as stopping it by hand.
        if (offAt != 0L && !endTalking && endCause == HearingCause.NONE && v.touchedAt in (offAt - BY_HAND_MS)..(offAt + LATE_TOUCH_MS)) {
            heldOff = true
            return wait(KeepNote.HELD_OFF)
        }

        val until = maxOf(settleUntil, holdUntil, retryAt)
        if (now < until) return wait(waitingFor(now, until))
        // The configuration is being read or written, and the start may need it.
        if (configurable && v.busy) return wait(KeepNote.STARTING)

        val fresh = v.heardAt >= readyAt
        val cause = if (fresh && v.run != HearingRun.ON) v.cause else HearingCause.NONE
        // The phone in a call or playing sound, or the assistant talking: back once all is quiet a moment.
        // A call on the phone's speaker leaves the glasses free, and helps her hear it.
        val onSpeaker = v.speaker && speakerTries < MAX_SPEAKER_TRIES
        val loud = (v.phoneBusy && !onSpeaker) || v.talking
        if (loud) {
            if (busySince == 0L) busySince = now
        } else {
            busySince = 0L
        }
        // A phone stuck in call mode does not keep focus off for good.
        val waitsForQuiet = loud && (v.talking || now - busySince < MAX_BUSY_MS)
        if (waitsForQuiet) {
            quietSince = 0L
            return wait(if (cause in VIDEO) KeepNote.AFTER_VIDEO else KeepNote.AFTER_SOUND)
        }
        if (cause in SOUND) {
            if (quietSince == 0L) quietSince = now
            if (now - quietSince < if (onSpeaker) SPEAKER_QUIET_MS else QUIET_MS) return wait(KeepNote.AFTER_SOUND)
        }
        if (cause in VIDEO && v.streaming) return wait(KeepNote.AFTER_VIDEO)

        // A pause takes a resume first; a resume that did not take, a start.
        val step = if (fresh && v.run.paused && v.mode in FOCUS && !resumed) KeepStep.RESUME else KeepStep.START
        resumed = step == KeepStep.RESUME
        sends++
        sentAt = now
        if (onSpeaker) speakerTries++
        retryAt = now + if (onSpeaker) SPEAKER_RETRY_MS else RETRY_MS[minOf(sends, RETRY_MS.size) - 1]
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
        if (v.askedAt > askedAt) {
            askedAt = v.askedAt
            // Asked for since: what stopped it before no longer counts, nor do the waits.
            if (askedAt >= stoppedAt) {
                heldOff = false
                gaveUp = false
                refusals = 0
                bounces = 0
                bouncesBefore = 0
                holdUntil = 0L
                offAt = 0L
            }
        }
        if (!v.inCall && speakerTries > 0) {
            // The call is over: it starts afresh.
            speakerTries = 0
            sends = 0
            retryAt = 0L
            resumed = false
        }
        // A tap that answers or ends a call is no stop by hand, and a call no bounce.
        if (v.talking || v.inCall) {
            talkedAt = now
            // The assistant's own state, or the call's, can come just after the end it caused.
            if (offAt != 0L && !endTalking && now - offAt < TALK_MS) {
                endTalking = true
                bounces = bouncesBefore
                holdUntil = offAt + afterEnd(endCause)
            }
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
            // On again by hand or by voice, unless it is the glasses catching up on a stop asked just now.
            if (now - stoppedAt > STOP_HOLD_MS) heldOff = false
            gaveUp = false
            endCause = HearingCause.NONE
            offAt = 0L
        } else if (wasOn) {
            offAt = now
            endCause = v.cause
            endTalking = talkedAt != 0L && now - talkedAt < TALK_MS
            // Ended with no reason of the glasses' own, just after a touch or a stop asked here: by hand.
            val byHand = v.run == HearingRun.PAUSED_BY_USER ||
                (v.cause == HearingCause.NONE && ((now - v.touchedAt < BY_HAND_MS && !endTalking) || now - stoppedAt < BY_HAND_MS))
            if (byHand && wearing) heldOff = true
            // Ending again soon after each start, for any reason of the glasses' own: wait longer each time, so it never loops.
            bouncesBefore = bounces
            // One the assistant ended to take a question is no bounce, or a few questions in a row would leave it off for minutes.
            if (!byHand && !endTalking) bounces = if (now - onAt < SHORT_RUN_MS) bounces + 1 else 0
            val bounce = if (bounces > 0 && !endTalking) BOUNCE_MS[minOf(bounces, BOUNCE_MS.size) - 1] else 0L
            holdUntil = maxOf(holdUntil, now + maxOf(afterEnd(v.cause), bounce))
            sends = 0
            retryAt = 0L
            resumed = false
        }
        wasOn = on
    }

    private fun newWearing(now: Long) {
        wearing = true
        soundOwed = true
        heldOff = false
        gaveUp = false
        bounces = 0
        bouncesBefore = 0
        refusals = 0
        sends = 0
        retryAt = 0L
        holdUntil = 0L
        offAt = 0L
        endCause = HearingCause.NONE
        resumed = false
        // A quick adjustment does not count.
        settleUntil = maxOf(settleUntil, now + SETTLE_WORN_MS)
    }

    /**
     * Running. A report since the link came up decides. Before one comes, its sound level coming in says it runs, and an
     * "on" said just before a short drop is trusted for a minute.
     */
    private fun running(v: KeepView): Boolean {
        if (v.heardAt >= readyAt) return v.run == HearingRun.ON && v.mode in FOCUS
        if (v.soundAt >= readyAt && v.now - v.soundAt < SOUND_MS) return true
        return v.run == HearingRun.ON && v.mode in FOCUS && trusted && v.now - readyAt < STALE_TRUST_MS
    }

    /** The wear sensor. When it says neither, an unfolded frame for a while counts as worn, so focus is not left off. */
    private fun sensor(v: KeepView): Boolean? {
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
        HearingCause.TIMEOUT -> AFTER_UNUSED_MS
        HearingCause.THERMAL -> WARM_MS
        HearingCause.CRASH -> CRASH_MS
        HearingCause.SHUTDOWN -> SHUTDOWN_MS
        in SOUND -> 0L
        else -> AFTER_END_MS
    }

    private fun waitingFor(now: Long, until: Long): KeepNote = when {
        until == retryAt && sends > 0 -> if (now - sentAt < ANSWER_MS) KeepNote.STARTING else KeepNote.RETRYING
        until == holdUntil -> when (endCause) {
            HearingCause.TIMEOUT -> KeepNote.AFTER_UNUSED
            HearingCause.THERMAL -> KeepNote.AFTER_WARM
            in SOUND -> KeepNote.AFTER_SOUND
            in VIDEO -> KeepNote.AFTER_VIDEO
            else -> if (bounces > 0) KeepNote.BOUNCING else KeepNote.STARTING
        }
        else -> KeepNote.STARTING
    }

    private fun wait(why: KeepNote): KeepStep {
        note = why
        return KeepStep.WAIT
    }

    companion object {
        private val FOCUS = setOf(HearingMode.FOCUS, HearingMode.UNSET)
        private val ALLOWABLE = setOf(Standing.OFF, Standing.PARTLY, Standing.REFUSED)
        private val ACCESS = setOf(
            HearingRefusal.NUX_REQUIRED, HearingRefusal.NO_ACCESS, HearingRefusal.INVALID_DEVICE, HearingRefusal.GEOGATED,
            HearingRefusal.FREE_TRIAL_ENDED, HearingRefusal.SUBSCRIPTION_EXPIRED, HearingRefusal.OUTSIDE_GRACE_PERIOD,
        )
        private val SOUND = setOf(HearingCause.PHONE_CALL, HearingCause.MUSIC, HearingCause.STREAMING_AUDIO)
        private val VIDEO = setOf(HearingCause.LIVE_STREAMING, HearingCause.CAPTURING_VIDEO)

        const val FORGET_MS = 4 * 60 * 60_000L
        const val SHORT_GAP_MS = 2 * 60_000L
        const val STALE_TRUST_MS = 60_000L
        const val SOUND_MS = 3_000L
        const val SETTLE_LINK_MS = 6_000L
        const val SETTLE_WORN_MS = 1_000L
        const val OFF_MS = 8_000L
        const val UNSURE_MS = 30_000L
        const val ANSWER_MS = 25_000L
        const val QUIET_MS = 10_000L
        const val MAX_SPEAKER_TRIES = 2
        const val SPEAKER_QUIET_MS = 3_000L
        const val SPEAKER_RETRY_MS = 8_000L
        const val MAX_BUSY_MS = 2 * 60 * 60_000L
        const val BY_HAND_MS = 10_000L
        const val LATE_TOUCH_MS = 5_000L
        const val TALK_MS = 3_000L
        const val STOP_HOLD_MS = 30_000L
        const val SHORT_RUN_MS = 60_000L
        const val ALLOW_EVERY_MS = 10 * 60_000L
        const val AFTER_ALLOW_MS = 10_000L
        const val MAX_ALLOWS = 2
        const val MAX_REFUSALS = 3
        const val REFUSED_MS = 5 * 60_000L
        const val LINK_RETRY_MS = 30_000L
        const val AFTER_END_MS = 6_000L
        const val CRASH_MS = 15_000L
        const val SHUTDOWN_MS = 60_000L
        const val WARM_MS = 10 * 60_000L

        /** After each start that brought no answer: 25 s, then a minute, 2, 5, and every 10 minutes after. */
        val RETRY_MS = longArrayOf(25_000L, 60_000L, 2 * 60_000L, 5 * 60_000L, 10 * 60_000L)

        /** After the glasses pause it as unused: back on in 20 seconds, every time, so it is off as little as can be. */
        const val AFTER_UNUSED_MS = 20_000L

        /** After each run that ended within a minute: 30 s, then 2, 5, 10, and every 30 minutes. */
        val BOUNCE_MS = longArrayOf(30_000L, 2 * 60_000L, 5 * 60_000L, 10 * 60_000L, 30 * 60_000L)

        /** Reading the configuration again when it did not come: in 10 minutes, then 30, then every hour. */
        val READ_MS = longArrayOf(10 * 60_000L, 30 * 60_000L, 60 * 60_000L)
    }
}
