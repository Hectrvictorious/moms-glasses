package com.macedonga.visor.features

import com.macedonga.visor.core.assistant.HearingCause
import com.macedonga.visor.core.assistant.HearingMode
import com.macedonga.visor.core.assistant.HearingRefusal
import com.macedonga.visor.core.assistant.HearingRun
import org.junit.Assert.assertEquals
import org.junit.Test

/** Keep it on, played out second by second against what the glasses would say. */
class FocusRulesTest {

    /** A pair of glasses on a timeline: [view] is what the keeper sees at [now]. */
    private class World {
        val rules = FocusRules()
        var now = 1_000_000L
        var view = KeepView(
            now = now, ready = true, worn = false, open = true, keepOn = true,
            run = HearingRun.UNKNOWN, cause = HearingCause.NONE, mode = HearingMode.UNSET, refusal = null,
            heardAt = 0L, soundAt = 0L, stoppedAt = 0L, touchedAt = 0L,
            standing = Standing.ON, configRead = true, busy = false, phoneBusy = false, streaming = false,
        )
        val steps = mutableListOf<Pair<Long, KeepStep>>()

        /** One step now. */
        fun step(): KeepStep = rules.step(view.copy(now = now)).also { if (it != KeepStep.WAIT) steps += now to it }

        /** Steps every second for [ms], answering a start or resume as [answer] says. */
        fun run(ms: Long, answer: (KeepStep) -> Unit = {}) {
            val end = now + ms
            while (now < end) {
                val s = step()
                if (s == KeepStep.START || s == KeepStep.RESUME) answer(s)
                now += 1_000L
            }
        }

        /** The glasses report the hearing app. */
        fun report(run: HearingRun, cause: HearingCause = HearingCause.NONE, refusal: HearingRefusal? = null) {
            view = view.copy(run = run, cause = cause, mode = HearingMode.FOCUS, refusal = refusal, heardAt = now)
        }

        fun sends(): List<KeepStep> = steps.map { it.second }.filter { it == KeepStep.START || it == KeepStep.RESUME }

        fun clearSteps() = steps.clear()
    }

    /** Answers every start with focus on, a few seconds later in real life but at once here. */
    private fun World.startsTurnItOn(): (KeepStep) -> Unit = { report(HearingRun.ON) }

    @Test
    fun startsOnceWhenTheGlassesGoOn() {
        val w = World()
        w.run(10_000)
        assertEquals("nothing while they sit off a face", emptyList<KeepStep>(), w.sends())
        w.view = w.view.copy(worn = true)
        w.run(60_000, w.startsTurnItOn())
        assertEquals(listOf(KeepStep.START), w.sends())
        assertEquals(KeepNote.ON, w.rules.note)
        // The start waited out the settle after they went on.
        val first = w.steps.first { it.second == KeepStep.START }.first
        assertEquals(true, first >= 1_000_000L + 10_000L + FocusRules.SETTLE_WORN_MS)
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
        // No answer at all for five minutes: a first start, then 25 s, then a minute, then two.
        w.run(5 * 60_000L)
        assertEquals(4, w.sends().size)
        assertEquals(KeepNote.RETRYING, w.rules.note)
    }

    @Test
    fun stoppedOnTheTouchpadStaysOffUntilTheyComeOffAndGoOnAgain() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(30_000, w.startsTurnItOn())
        w.clearSteps()
        // A tap and hold, and the glasses end it with no reason of their own.
        w.view = w.view.copy(touchedAt = w.now)
        w.now += 1_000
        w.report(HearingRun.OFF)
        w.run(10 * 60_000L, w.startsTurnItOn())
        assertEquals("never started again while worn", emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.HELD_OFF, w.rules.note)
        // Off and on again: a new wearing, so it starts.
        w.view = w.view.copy(worn = false)
        w.run(5_000)
        w.view = w.view.copy(worn = true)
        w.run(30_000, w.startsTurnItOn())
        assertEquals(listOf(KeepStep.START), w.sends())
    }

    @Test
    fun stoppedFromThePhoneStaysOff() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(30_000, w.startsTurnItOn())
        w.clearSteps()
        w.view = w.view.copy(stoppedAt = w.now)
        w.run(2_000)
        w.report(HearingRun.OFF)
        w.run(5 * 60_000L, w.startsTurnItOn())
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.HELD_OFF, w.rules.note)
    }

    @Test
    fun endedByTheGlassesWithNoTouchComesBack() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(30_000, w.startsTurnItOn())
        w.clearSteps()
        w.run(60_000)
        w.report(HearingRun.OFF)
        w.run(60_000, w.startsTurnItOn())
        assertEquals(listOf(KeepStep.START), w.sends())
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun aCallPausesItAndItResumesOnceThePhoneIsQuiet() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(30_000, w.startsTurnItOn())
        w.clearSteps()
        w.view = w.view.copy(phoneBusy = true)
        w.report(HearingRun.PAUSED, HearingCause.PHONE_CALL)
        w.run(5 * 60_000L)
        assertEquals("nothing during the call", emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.AFTER_SOUND, w.rules.note)
        w.view = w.view.copy(phoneBusy = false)
        w.run(5_000)
        assertEquals("a moment of quiet first", emptyList<KeepStep>(), w.sends())
        w.run(60_000, w.startsTurnItOn())
        assertEquals(listOf(KeepStep.RESUME), w.sends())
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun aResumeThatDoesNotTakeBecomesAStart() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(30_000, w.startsTurnItOn())
        w.clearSteps()
        w.report(HearingRun.PAUSED, HearingCause.MUSIC)
        // The resume is ignored; the start that follows takes.
        w.run(2 * 60_000L) { s -> if (s == KeepStep.START) w.report(HearingRun.ON) }
        assertEquals(listOf(KeepStep.RESUME, KeepStep.START), w.sends())
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun theGlassesTheirOwnPausesComeBackLaterEachTimeInAQuietRoom() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(30_000, w.startsTurnItOn())
        w.clearSteps()
        // Each resume runs for a minute, then the glasses pause it again as unused.
        val times = mutableListOf<Long>()
        repeat(3) {
            w.run(60_000)
            w.report(HearingRun.PAUSED, HearingCause.TIMEOUT)
            val pausedAt = w.now
            w.run(15 * 60_000L) { _ ->
                if (times.size < it + 1) times += w.now - pausedAt
                w.report(HearingRun.ON)
            }
        }
        assertEquals(3, times.size)
        assertEquals(true, times[0] in 20_000L..22_000L)
        assertEquals(true, times[1] in 120_000L..122_000L)
        assertEquals(true, times[2] in 300_000L..302_000L)
    }

    @Test
    fun warmGlassesAreLeftToCool() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(30_000, w.startsTurnItOn())
        w.clearSteps()
        w.report(HearingRun.PAUSED, HearingCause.THERMAL)
        w.run(9 * 60_000L)
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.AFTER_WARM, w.rules.note)
        w.run(2 * 60_000L, w.startsTurnItOn())
        assertEquals(listOf(KeepStep.RESUME), w.sends())
    }

    @Test
    fun aRefusalForAccessAllowsItThenTriesAgain() {
        val w = World()
        w.view = w.view.copy(worn = true)
        var refused = false
        w.run(2 * 60_000L) { _ ->
            if (!refused) {
                refused = true
                w.report(HearingRun.OFF, refusal = HearingRefusal.NO_ACCESS)
            } else {
                w.report(HearingRun.ON)
            }
        }
        val moves = w.steps.map { it.second }
        assertEquals(listOf(KeepStep.START, KeepStep.ALLOW, KeepStep.START), moves)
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
    fun theSwitchOffMeansNothingIsSent() {
        val w = World()
        w.view = w.view.copy(keepOn = false, worn = true, standing = Standing.OFF)
        w.run(10 * 60_000L)
        assertEquals(emptyList<Pair<Long, KeepStep>>(), w.steps)
        assertEquals(KeepNote.SWITCHED_OFF, w.rules.note)
    }

    @Test
    fun aShortDropWhileItRunsDoesNotStartItAgain() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(30_000, w.startsTurnItOn())
        w.clearSteps()
        w.view = w.view.copy(ready = false)
        w.run(20_000)
        w.view = w.view.copy(ready = true)
        w.run(5 * 60_000L)
        assertEquals(emptyList<KeepStep>(), w.sends())
        assertEquals(KeepNote.ON, w.rules.note)
    }

    @Test
    fun aShortDropWhereTheSoundLevelStopsStartsItAgain() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(30_000) { w.report(HearingRun.ON) }
        // The glasses send their sound level while it runs.
        w.view = w.view.copy(soundAt = w.now)
        w.run(1_000)
        w.clearSteps()
        w.view = w.view.copy(ready = false)
        w.run(20_000)
        // Back, but no sound level: it did not run through the drop.
        w.view = w.view.copy(ready = true)
        w.run(60_000, w.startsTurnItOn())
        assertEquals(listOf(KeepStep.START), w.sends())
    }

    @Test
    fun aLongDropIsANewWearingEvenIfItWasStoppedByHand() {
        val w = World()
        w.view = w.view.copy(worn = true)
        w.run(30_000, w.startsTurnItOn())
        w.view = w.view.copy(stoppedAt = w.now)
        w.run(1_000)
        w.report(HearingRun.OFF)
        w.run(10_000)
        assertEquals(KeepNote.HELD_OFF, w.rules.note)
        w.clearSteps()
        w.view = w.view.copy(ready = false)
        w.run(15 * 60_000L)
        w.view = w.view.copy(ready = true)
        w.run(60_000, w.startsTurnItOn())
        assertEquals(listOf(KeepStep.START), w.sends())
    }

    @Test
    fun anUnfoldedFrameCountsAsWornWhenTheSensorSaysNothing() {
        val w = World()
        w.view = w.view.copy(worn = null, open = true)
        w.run(20_000)
        assertEquals(emptyList<KeepStep>(), w.sends())
        w.run(40_000, w.startsTurnItOn())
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
