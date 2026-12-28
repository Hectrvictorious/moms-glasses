package com.macedonga.visor.features

import com.macedonga.visor.core.assistant.HearingCause
import com.macedonga.visor.core.assistant.HearingMode
import com.macedonga.visor.core.assistant.HearingRefusal
import com.macedonga.visor.core.assistant.HearingRun
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Keep it on, played out second by second against what the glasses would say. */
class FocusRulesTest {

    /** A pair of glasses on a timeline: [view] is what the keeper sees at [now]. */
    private class World(kept: Wearing? = null) {
        val rules = FocusRules(kept)
        var now = 1_000_000L
        var view = KeepView(
            now = now, ready = true, worn = false, open = true, keepOn = true,
            run = HearingRun.UNKNOWN, cause = HearingCause.NONE, mode = HearingMode.UNSET, refusal = null,
            heardAt = 0L, soundAt = 0L, stoppedAt = 0L, askedAt = 0L, touchedAt = 0L,
            standing = Standing.ON, configRead = true, busy = false, phoneBusy = false, talking = false, streaming = false,
        )
        val steps = mutableListOf<Pair<Long, KeepStep>>()
        private val later = mutableListOf<Pair<Long, () -> Unit>>()

        /** Something the glasses do [ms] from now. */
        fun after(ms: Long, what: () -> Unit) {
            later += (now + ms) to what
        }

        /** One step now. */
        fun step(): KeepStep = rules.step(view.copy(now = now)).also { if (it != KeepStep.WAIT) steps += now to it }

        /** Steps every second for [ms], answering a start or resume as [answer] says, with [each] run every second first. */
        fun run(ms: Long, each: () -> Unit = {}, answer: (KeepStep) -> Unit = {}) {
            val end = now + ms
            while (now < end) {
                later.filter { it.first <= now }.forEach { later.remove(it); it.second() }
                each()
                val s = step()
                if (s == KeepStep.START || s == KeepStep.RESUME) answer(s)
                now += 1_000L
            }
        }

        /** Steps until a start or resume is sent, at most [ms]: how long it took, or -1. */
        fun untilSend(ms: Long, answer: (KeepStep) -> Unit = {}): Long {
            val from = now
            while (now - from < ms) {
                val s = step()
                now += 1_000L
                if (s == KeepStep.START || s == KeepStep.RESUME) {
                    answer(s)
                    return now - 1_000L - from
                }
            }
            return -1L
        }

        /** The glasses report the hearing app. */
        fun report(run: HearingRun, cause: HearingCause = HearingCause.NONE, refusal: HearingRefusal? = null) {
            view = view.copy(run = run, cause = cause, mode = HearingMode.FOCUS, refusal = refusal, heardAt = now)
        }

        fun sends(): List<KeepStep> = steps.map { it.second }.filter { it == KeepStep.START || it == KeepStep.RESUME }

        fun clearSteps() = steps.clear()

        /** Answers every start or resume with focus on. */
        val turnsOn: (KeepStep) -> Unit = { report(HearingRun.ON) }

        /** On their face, connected, focus on: where most stories start. */
        fun wornAndOn() {
            view = view.copy(worn = true)
            run(30_000, answer = turnsOn)
            assertEquals(KeepNote.ON, rules.note)
            clearSteps()
        }
    }

    @Test
    fun startsOnceWhenTheGlassesGoOn() {
        val w = World()
        w.run(10_000)
        assertEquals("nothing while they sit off a face", emptyList<KeepStep>(), w.sends())
        w.view = w.view.copy(worn = true)
        val wornAt = w.now
        w.run(60_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.START), w.sends())
        assertEquals(KeepNote.ON, w.rules.note)
        assertTrue("waits out the settle", w.steps.first().first >= wornAt + FocusRules.SETTLE_WORN_MS)
    }

    @Test
    fun theSoundIsSetOnceEachTimeTheyGoOn() {
        val w = World()
        var set = 0
        val count = { if (w.rules.soundDue()) set++ }
        w.run(10_000, each = count)
        assertEquals("not before focus is on", 0, set)
        w.view = w.view.copy(worn = true)
        w.run(30_000, each = count, answer = w.turnsOn)
        assertEquals(1, set)
        // A pause and back is the same wearing: turned down since, it stays down.
        w.report(HearingRun.PAUSED, HearingCause.TIMEOUT)
        w.run(60_000, each = count, answer = w.turnsOn)
        assertEquals(KeepNote.ON, w.rules.note)
        assertEquals(1, set)
        // Off and on again.
        w.view = w.view.copy(worn = false)
        w.report(HearingRun.OFF)
        w.run(20_000, each = count)
        w.view = w.view.copy(worn = true)
        w.run(30_000, each = count, answer = w.turnsOn)
        assertEquals(2, set)
    }

    @Test
    fun aQuickAdjustmentDoesNotStartIt() {
        val w = World()
        w.run(10_000)
        w.view = w.view.copy(worn = true)
        w.run(1_000)
        w.view = w.view.copy(worn = false)
        w.run(30_000)
        assertEquals(emptyList<KeepStep>(), w.sends())
    }

    @Test
    fun keepsTryingWhenTheGlassesDoNotAnswer() {
        val w = World()
        w.run(10_000)
        w.view = w.view.copy(worn = true)
        // No answer for five minutes: a first start, then 25 s, then a minute, then two.
        w.run(5 * 60_000L)
        assertEquals(4, w.sends().size)
        assertEquals(KeepNote.RETRYING, w.rules.note)
    }

    @Test
    fun waitsAreDroppedWhenTheLinkComesBack() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(5 * 60_000L)
        w.clearSteps()
        w.view = w.view.copy(ready = false)
        w.run(20_000)
        w.view = w.view.copy(ready = true)
        val took = w.untilSend(60_000)
        assertTrue("started again soon after the link came back, took $took", took in 0..10_000L)
    }

    @Test
    fun bluetoothSwitchedOffAndOnStartsItAgainAtOnce() {
        val w = World()
        w.wornAndOn()
        w.clearSteps()
        w.view = w.view.copy(ready = false, bluetooth = false)
        w.run(20_000)
        // Back, and the glasses have said nothing new: what they said before is not trusted.
        w.view = w.view.copy(ready = true, bluetooth = true)
        val took = w.untilSend(60_000)
        assertTrue("started again soon after Bluetooth came back, took $took", took in 0..10_000L)
    }

    @Test
    fun aShortDropWithBluetoothOnIsTrusted() {
        val w = World()
        w.wornAndOn()
        w.clearSteps()
        w.view = w.view.copy(ready = false)
        w.run(20_000)
        w.view = w.view.copy(ready = true)
        assertEquals("focus runs on through it", -1L, w.untilSend(30_000))
    }

    @Test
    fun stoppedOnTheTouchpadStaysOffUntilTheyComeOffAndGoOnAgain() {
        val w = World()
        w.wornAndOn()
        // A tap and hold, and the glasses end it with no reason of their own.
        w.view = w.view.copy(touchedAt = w.now)
        w.now += 1_000
        w.report(HearingRun.OFF)
        w.run(10 * 60_000L, answer = w.turnsOn)
        assertEquals("never started again while worn", emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.HELD_OFF, w.rules.note)
        // Off long enough to count, and on again: a new wearing, so it starts.
        w.view = w.view.copy(worn = false)
        w.run(10_000)
        w.view = w.view.copy(worn = true)
        w.run(30_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.START), w.sends())
    }

    @Test
    fun aTouchThatReachesThePhoneJustAfterTheEndStillCounts() {
        val w = World()
        w.wornAndOn()
        w.report(HearingRun.OFF)
        w.run(1_000)
        // The touch comes through a second after the hearing app's report.
        w.view = w.view.copy(touchedAt = w.now)
        w.run(10 * 60_000L, answer = w.turnsOn)
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.HELD_OFF, w.rules.note)
    }

    @Test
    fun aBriefSensorBlipDoesNotUndoAStop() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(stoppedAt = w.now)
        w.run(2_000)
        w.report(HearingRun.OFF)
        w.run(10_000)
        w.view = w.view.copy(worn = false)
        w.run(3_000)
        w.view = w.view.copy(worn = true)
        w.run(5 * 60_000L, answer = w.turnsOn)
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.HELD_OFF, w.rules.note)
    }

    @Test
    fun takenOffAndFoldedAwayCountsAsOffEvenBeforeTheSensorSettles() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(stoppedAt = w.now)
        w.run(2_000)
        w.report(HearingRun.OFF)
        w.run(10_000)
        // Off, and into the case two seconds later: the link drops before off has counted.
        w.view = w.view.copy(worn = false)
        w.run(2_000)
        w.view = w.view.copy(ready = false)
        w.run(60_000)
        w.view = w.view.copy(ready = true, worn = true)
        w.run(60_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.START), w.sends())
    }

    @Test
    fun stoppedFromThePhoneStaysOff() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(stoppedAt = w.now)
        w.run(2_000)
        w.report(HearingRun.OFF)
        w.run(5 * 60_000L, answer = w.turnsOn)
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.HELD_OFF, w.rules.note)
    }

    @Test
    fun aStopAskedDuringADropIsKeptWhenTheGlassesCatchUp() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(ready = false)
        w.run(5_000)
        // Stop pressed while out of touch; it goes out once the link is back.
        w.view = w.view.copy(stoppedAt = w.now)
        w.run(15_000)
        w.view = w.view.copy(ready = true)
        // The glasses first say it is still on, then that it stopped, more than ten seconds after the press.
        w.after(1_000) { w.report(HearingRun.ON) }
        w.after(15_000) { w.report(HearingRun.OFF) }
        w.run(5 * 60_000L, answer = w.turnsOn)
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.HELD_OFF, w.rules.note)
    }

    @Test
    fun endedByTheGlassesWithNoTouchComesBack() {
        val w = World()
        w.wornAndOn()
        w.run(60_000)
        w.report(HearingRun.OFF)
        w.run(60_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.START), w.sends())
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun endingSoonAfterEachStartBacksOff() {
        val w = World()
        w.view = w.view.copy(worn = true)
        // Every start takes, and two seconds later the glasses end it again.
        w.run(30 * 60_000L) {
            w.report(HearingRun.ON)
            w.after(2_000) { w.report(HearingRun.OFF) }
        }
        val n = w.sends().size
        assertTrue("$n starts in half an hour", n in 4..6)
    }

    @Test
    fun aCallPausesItAndItResumesOnceThePhoneIsQuiet() {
        val w = World()
        w.wornAndOn()
        w.run(2 * 60_000L)
        w.view = w.view.copy(phoneBusy = true)
        w.report(HearingRun.PAUSED, HearingCause.PHONE_CALL)
        w.run(5 * 60_000L)
        assertEquals("nothing during the call", emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.AFTER_SOUND, w.rules.note)
        w.view = w.view.copy(phoneBusy = false)
        w.run(5_000)
        assertEquals("a moment of quiet first", emptyList<KeepStep>(), w.sends())
        w.run(60_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.RESUME), w.sends())
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun aCallOnTheSpeakerBringsItBackDuringTheCall() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(phoneBusy = true, inCall = true)
        w.report(HearingRun.PAUSED, HearingCause.PHONE_CALL)
        w.run(60_000)
        assertEquals("not while the call is in the glasses", emptyList<KeepStep>(), w.sends())
        w.view = w.view.copy(speaker = true)
        val took = w.untilSend(60_000, w.turnsOn)
        assertTrue("soon after she presses Speaker, took $took", took in 0..5_000L)
        w.run(60_000)
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun aSpeakerCallTheGlassesRefuseIsTriedTwiceAndForgottenWhenItEnds() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(phoneBusy = true, inCall = true, speaker = true)
        w.report(HearingRun.PAUSED, HearingCause.PHONE_CALL)
        w.run(10 * 60_000L)
        assertEquals("two tries in ten minutes", listOf(KeepStep.RESUME, KeepStep.START), w.sends())
        w.report(HearingRun.OFF, HearingCause.PHONE_CALL, HearingRefusal.ENABLE_FAILED)
        w.run(10_000)
        w.clearSteps()
        w.view = w.view.copy(phoneBusy = false, inCall = false, speaker = false)
        val took = w.untilSend(60_000, w.turnsOn)
        assertTrue("soon after she hangs up, took $took", took in 0..15_000L)
    }

    @Test
    fun answeringACallWithATapIsNoStopByHand() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(phoneBusy = true, inCall = true, touchedAt = w.now)
        w.report(HearingRun.OFF)
        w.run(60_000)
        w.view = w.view.copy(phoneBusy = false, inCall = false)
        val took = w.untilSend(60_000, w.turnsOn)
        assertTrue("soon after she hangs up, took $took", took in 0..15_000L)
    }

    @Test
    fun aFewShortCallsDoNotKeepItOff() {
        val w = World()
        w.wornAndOn()
        repeat(4) {
            w.view = w.view.copy(phoneBusy = true, inCall = true)
            w.report(HearingRun.PAUSED, HearingCause.PHONE_CALL)
            w.run(10_000)
            w.view = w.view.copy(phoneBusy = false, inCall = false)
            val took = w.untilSend(5 * 60_000L, w.turnsOn)
            assertTrue("back soon after call $it, took $took", took in 0..15_000L)
            w.run(5_000)
        }
    }

    @Test
    fun aResumeThatDoesNotTakeBecomesAStart() {
        val w = World()
        w.wornAndOn()
        w.run(2 * 60_000L)
        w.report(HearingRun.PAUSED, HearingCause.MUSIC)
        // The resume is ignored; the start that follows takes.
        w.run(2 * 60_000L) { s -> if (s == KeepStep.START) w.report(HearingRun.ON) }
        assertEquals(listOf(KeepStep.RESUME, KeepStep.START), w.sends())
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun theAssistantTalkingHoldsItBack() {
        val w = World()
        w.wornAndOn()
        w.run(2 * 60_000L)
        w.view = w.view.copy(talking = true)
        w.report(HearingRun.PAUSED, HearingCause.STREAMING_AUDIO)
        w.run(60_000)
        assertEquals(emptyList<KeepStep>(), w.sends())
        w.view = w.view.copy(talking = false)
        w.run(60_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.RESUME), w.sends())
    }

    @Test
    fun aQuestionThatEndsItWithNoReasonGivenBringsItBack() {
        val w = World()
        w.wornAndOn()
        w.run(2 * 60_000L)
        // The assistant takes the microphones, and the glasses give no reason for ending focus.
        w.view = w.view.copy(talking = true)
        w.run(1_000)
        w.report(HearingRun.OFF)
        w.run(20_000)
        assertEquals("not while it talks", emptyList<KeepStep>(), w.sends())
        w.view = w.view.copy(talking = false)
        val took = w.untilSend(60_000, w.turnsOn)
        assertTrue("back soon after the answer, took $took", took in 0..10_000L)
    }

    @Test
    fun aTapToHushTheAssistantIsNotAStop() {
        val w = World()
        w.wornAndOn()
        w.run(2 * 60_000L)
        w.view = w.view.copy(talking = true)
        w.report(HearingRun.OFF)
        w.run(3_000)
        w.view = w.view.copy(touchedAt = w.now)
        w.run(2_000)
        w.view = w.view.copy(talking = false)
        w.run(60_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.START), w.sends())
    }

    @Test
    fun severalQuestionsInARowDoNotBackItOff() {
        val w = World()
        w.wornAndOn()
        w.run(2 * 60_000L)
        // Four questions, each soon after focus is back. The glasses say it ended a second before they say why.
        repeat(4) { n ->
            w.report(HearingRun.OFF)
            w.run(1_000)
            w.view = w.view.copy(talking = true)
            w.run(10_000)
            w.view = w.view.copy(talking = false)
            val took = w.untilSend(60_000, w.turnsOn)
            assertTrue("question ${n + 1}: back soon, took $took", took in 0..10_000L)
            w.run(15_000)
        }
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun aVideoRecordingIsWaitedOut() {
        val w = World()
        w.wornAndOn()
        w.run(2 * 60_000L)
        w.view = w.view.copy(streaming = true)
        w.report(HearingRun.PAUSED, HearingCause.CAPTURING_VIDEO)
        w.run(3 * 60_000L)
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.AFTER_VIDEO, w.rules.note)
        w.view = w.view.copy(streaming = false)
        w.run(60_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.RESUME), w.sends())
    }

    @Test
    fun aQuietRoomBringsItBackIn20SecondsEveryTime() {
        val w = World()
        w.wornAndOn()
        // Each time, it runs a few minutes and the glasses pause it as unused.
        val waits = (1..4).map {
            w.run(3 * 60_000L)
            w.report(HearingRun.PAUSED, HearingCause.TIMEOUT)
            w.untilSend(15 * 60_000L, w.turnsOn)
        }
        assertEquals(listOf(20_000L, 20_000L, 20_000L, 20_000L), waits)
        w.run(5_000)
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun aQuietRoomThatPausesItRightAwayBacksOff() {
        val w = World()
        w.view = w.view.copy(worn = true)
        // Every start takes, and five seconds later the glasses pause it as unused.
        w.run(30 * 60_000L) {
            w.report(HearingRun.ON)
            w.after(5_000) { w.report(HearingRun.PAUSED, HearingCause.TIMEOUT) }
        }
        val n = w.sends().size
        assertTrue("$n starts in half an hour", n in 4..6)
    }

    @Test
    fun aFreshPauseIsBelievedOverTheSoundLevel() {
        val w = World()
        w.wornAndOn()
        w.run(2 * 60_000L)
        w.report(HearingRun.PAUSED, HearingCause.TIMEOUT)
        // Sound levels keep coming in all the while.
        w.run(60_000, each = { w.view = w.view.copy(soundAt = w.now) }, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.RESUME), w.sends())
    }

    @Test
    fun warmGlassesAreLeftToCool() {
        val w = World()
        w.wornAndOn()
        w.report(HearingRun.PAUSED, HearingCause.THERMAL)
        w.run(9 * 60_000L)
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.AFTER_WARM, w.rules.note)
        w.run(2 * 60_000L, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.RESUME), w.sends())
    }

    @Test
    fun aRefusalForAccessAllowsItThenTriesAgain() {
        val w = World()
        w.view = w.view.copy(worn = true)
        var refused = false
        w.run(2 * 60_000L) {
            if (!refused) {
                refused = true
                w.report(HearingRun.OFF, refusal = HearingRefusal.NO_ACCESS)
            } else {
                w.report(HearingRun.ON)
            }
        }
        assertEquals(listOf(KeepStep.START, KeepStep.ALLOW, KeepStep.START), w.steps.map { it.second })
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun noStartWhileTheConfigurationIsBeingRead() {
        val w = World()
        w.view = w.view.copy(worn = true, configRead = false, standing = Standing.UNKNOWN)
        w.run(1_000)
        assertEquals(listOf(KeepStep.READ), w.steps.map { it.second })
        // The read is under way.
        w.view = w.view.copy(busy = true)
        w.run(20_000)
        assertEquals(listOf(KeepStep.READ), w.steps.map { it.second })
        // It finds focus not allowed: allowed first, then started.
        w.view = w.view.copy(configRead = true, standing = Standing.OFF, busy = false)
        w.run(2 * 60_000L) { if (it == KeepStep.START) w.report(HearingRun.ON) }
        assertEquals(listOf(KeepStep.READ, KeepStep.ALLOW, KeepStep.START), w.steps.map { it.second })
    }

    @Test
    fun aRefusalBeforeTheConfigurationIsReadReadsItFirst() {
        val w = World()
        // The first read came back with nothing, so the start goes out and is refused for access.
        w.view = w.view.copy(worn = true, configRead = false, standing = Standing.UNKNOWN)
        var refused = false
        w.run(10_000) {
            if (!refused) {
                refused = true
                w.report(HearingRun.OFF, refusal = HearingRefusal.NO_ACCESS)
            }
        }
        // The second read works.
        w.view = w.view.copy(configRead = true, standing = Standing.OFF)
        w.run(60_000) { w.report(HearingRun.ON) }
        assertEquals(
            listOf(KeepStep.READ, KeepStep.START, KeepStep.READ, KeepStep.ALLOW, KeepStep.START),
            w.steps.map { it.second },
        )
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun readsThenAllowsFocusOnGlassesThatWereReset() {
        val w = World()
        w.view = w.view.copy(configRead = false, standing = Standing.UNKNOWN)
        w.run(3_000)
        assertEquals(listOf(KeepStep.READ), w.steps.map { it.second })
        w.view = w.view.copy(configRead = true, standing = Standing.OFF)
        w.run(3_000)
        assertEquals(listOf(KeepStep.READ, KeepStep.ALLOW), w.steps.map { it.second })
        w.view = w.view.copy(standing = Standing.ON)
        w.run(10 * 60_000L)
        assertEquals("allowed once, not again and again", 1, w.steps.count { it.second == KeepStep.ALLOW })
    }

    @Test
    fun glassesWhoseConfigurationCannotBeReadAreStillStarted() {
        val w = World()
        w.view = w.view.copy(worn = true, configRead = false, standing = Standing.UNAVAILABLE)
        w.run(60_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.START), w.steps.map { it.second })
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun aRefusalNothingCanFixIsTriedOncePerWearing() {
        val w = World()
        w.view = w.view.copy(worn = true, configRead = false, standing = Standing.UNAVAILABLE)
        val refuse: (KeepStep) -> Unit = { w.report(HearingRun.OFF, refusal = HearingRefusal.NO_ACCESS) }
        w.run(30 * 60_000L, answer = refuse)
        assertEquals(listOf(KeepStep.START), w.sends())
        assertEquals(KeepNote.GAVE_UP, w.rules.note)
        w.view = w.view.copy(worn = false)
        w.run(10_000)
        w.view = w.view.copy(worn = true)
        w.run(30 * 60_000L, answer = refuse)
        assertEquals(listOf(KeepStep.START, KeepStep.START), w.sends())
    }

    @Test
    fun theSwitchOffMeansNothingIsSent() {
        val w = World()
        w.view = w.view.copy(keepOn = false, worn = true, standing = Standing.OFF)
        w.run(10 * 60_000L)
        assertEquals(emptyList<Pair<Long, KeepStep>>(), w.steps)
        assertEquals(KeepNote.SWITCHED_OFF, w.rules.note)
    }

    @Test
    fun aShortDropWithAFreshReportDoesNotStartItAgain() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(ready = false)
        w.run(20_000)
        w.view = w.view.copy(ready = true)
        w.after(2_000) { w.report(HearingRun.ON) }
        w.run(5 * 60_000L)
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun aShortDropWithSoundLevelsComingDoesNotStartItAgain() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(ready = false)
        w.run(20_000)
        w.view = w.view.copy(ready = true)
        w.run(5 * 60_000L, each = { w.view = w.view.copy(soundAt = w.now) })
        assertEquals(emptyList<KeepStep>(), w.sends())
    }

    @Test
    fun aShortDropWithSilenceAfterIsTrustedOnlyAMinute() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(ready = false)
        w.run(20_000)
        w.view = w.view.copy(ready = true)
        val took = w.untilSend(5 * 60_000L, w.turnsOn)
        assertTrue("started again after a minute of silence, took $took", took in FocusRules.STALE_TRUST_MS..FocusRules.STALE_TRUST_MS + 2_000L)
    }

    @Test
    fun onAgainAfterGivingUpIsOnAndLookedAfterAgain() {
        val w = World()
        w.view = w.view.copy(worn = true, configRead = false, standing = Standing.UNAVAILABLE)
        w.run(60_000, answer = { w.report(HearingRun.OFF, refusal = HearingRefusal.NO_ACCESS) })
        assertEquals(KeepNote.GAVE_UP, w.rules.note)
        // Started some other way.
        w.report(HearingRun.ON)
        w.run(2_000)
        assertEquals(KeepNote.ON, w.rules.note)
        assertTrue(w.rules.soundDue())
        w.clearSteps()
        w.report(HearingRun.PAUSED, HearingCause.TIMEOUT)
        w.run(60_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.RESUME), w.sends())
    }

    @Test
    fun askedForItComesBackAfterAStopByHandOrARefusal() {
        val w = World()
        w.wornAndOn()
        w.report(HearingRun.PAUSED_BY_USER)
        w.run(60_000, answer = w.turnsOn)
        assertEquals(KeepNote.HELD_OFF, w.rules.note)
        // Even when the first start brings no answer.
        w.view = w.view.copy(askedAt = w.now)
        w.run(30_000)
        assertEquals(listOf(KeepStep.RESUME, KeepStep.START), w.sends())
        w.run(60_000, answer = w.turnsOn)
        assertEquals(KeepNote.ON, w.rules.note)

        val r = World()
        r.view = r.view.copy(worn = true, configRead = false, standing = Standing.UNAVAILABLE)
        r.run(60_000, answer = { r.report(HearingRun.OFF, refusal = HearingRefusal.NO_ACCESS) })
        assertEquals(KeepNote.GAVE_UP, r.rules.note)
        r.view = r.view.copy(askedAt = r.now)
        r.run(30_000, answer = r.turnsOn)
        assertEquals(KeepNote.ON, r.rules.note)
        // Stopped after being asked for: stopped.
        r.view = r.view.copy(stoppedAt = r.now)
        r.report(HearingRun.OFF)
        r.run(60_000, answer = r.turnsOn)
        assertEquals(KeepNote.HELD_OFF, r.rules.note)
    }

    @Test
    fun outOfRangeForAWhileIsTheSameWearing() {
        val w = World()
        w.wornAndOn()
        w.rules.soundDue()
        w.view = w.view.copy(ready = false)
        w.run(20 * 60_000L)
        w.view = w.view.copy(ready = true)
        w.run(60_000, answer = w.turnsOn)
        assertEquals(KeepNote.ON, w.rules.note)
        assertTrue("turned down, it stays down", !w.rules.soundDue())
    }

    @Test
    fun aRestartOfTheAppIsTheSameWearing() {
        val stopped = World(Wearing(heldOff = true, at = 1_000_000L - 90_000))
        stopped.view = stopped.view.copy(worn = true, stoppedAt = 1_000_000L - 200_000)
        stopped.run(60_000, answer = stopped.turnsOn)
        assertEquals(KeepNote.HELD_OFF, stopped.rules.note)
        val softer = World(Wearing(heldOff = false, at = 1_000_000L - 90_000))
        softer.view = softer.view.copy(worn = true)
        softer.run(60_000, answer = softer.turnsOn)
        assertEquals(KeepNote.ON, softer.rules.note)
        assertTrue(!softer.rules.soundDue())
        // Taken off since: it starts fresh, as the glasses promised.
        stopped.view = stopped.view.copy(worn = false)
        stopped.run(10_000)
        stopped.view = stopped.view.copy(worn = true)
        stopped.run(60_000, answer = stopped.turnsOn)
        assertEquals(KeepNote.ON, stopped.rules.note)
        assertTrue(stopped.rules.soundDue())
    }

    @Test
    fun aLongDropIsANewWearingEvenIfItWasStoppedByHand() {
        val w = World()
        w.wornAndOn()
        w.view = w.view.copy(stoppedAt = w.now)
        w.run(1_000)
        w.report(HearingRun.OFF)
        w.run(10_000)
        assertEquals(KeepNote.HELD_OFF, w.rules.note)
        w.view = w.view.copy(ready = false)
        w.run(FocusRules.FORGET_MS + 60_000L)
        w.view = w.view.copy(ready = true)
        w.run(60_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.START), w.sends())
    }

    @Test
    fun anUnfoldedFrameCountsAsWornWhenTheSensorSaysNothing() {
        val w = World()
        w.view = w.view.copy(worn = null, open = true)
        w.run(20_000)
        assertEquals(emptyList<KeepStep>(), w.sends())
        w.run(40_000, answer = w.turnsOn)
        assertEquals(listOf(KeepStep.START), w.sends())
    }

    @Test
    fun nothingBeforeTheGlassesSayWhetherTheyAreWorn() {
        val w = World()
        w.view = w.view.copy(worn = null, open = null)
        w.run(5 * 60_000L)
        assertEquals(emptyList<KeepStep>(), w.sends())
    }

    @Test
    fun hearingCorrectionIsLeftAlone() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.report(HearingRun.ON)
        w.view = w.view.copy(mode = HearingMode.CORRECTION)
        w.run(5 * 60_000L)
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.OTHER_MODE, w.rules.note)
    }
}
