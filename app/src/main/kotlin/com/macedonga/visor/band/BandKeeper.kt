package com.macedonga.visor.band

/** What is known at one look at a band that should be on the glasses. */
internal data class BandLook(
    // The Display holds its band itself.
    val held: Boolean,
    // The person has sharing on, though it is paused for now.
    val wantsShare: Boolean,
    // How many times in a row the relay itself failed: the band was there, its link through the phone was not.
    val relayFailures: Int = 0,
    // Looks in a row, before this one, at which the Display did not hold the band.
    val misses: Int = 0,
    // Times the phone already took the band to wake it, since it was last held.
    val borrows: Int = 0,
    // The phone has to reach the band whoever holds it: its manifest is not the glasses' one, or their links keep failing.
    val needsPhone: Boolean = false,
    // Millis since sharing paused.
    val pausedFor: Long = Long.MAX_VALUE,
)

internal enum class BandStep {
    WAIT,

    /** Send the Display its band rule and CONNECT. */
    NUDGE,

    /** The phone reaches the band, checks its manifest and hands it to the Display: what turning sharing on and off does. */
    BORROW,

    /** Sharing goes on again. */
    SHARE,
}

/** The next step for a band; [heard], asked only when it matters, is whether the band is advertising, so free and near. */
internal suspend fun bandStep(look: BandLook, heard: suspend () -> Boolean): BandStep {
    if (look.wantsShare && look.pausedFor >= sharePause(look.relayFailures) && (look.held || heard())) return BandStep.SHARE
    if (look.needsPhone && look.borrows < MAX_BORROWS && (look.held || heard())) return BandStep.BORROW
    if (look.held) return BandStep.WAIT
    if (!look.wantsShare && look.misses >= NUDGES_FIRST && look.borrows < MAX_BORROWS && heard()) return BandStep.BORROW
    return BandStep.NUDGE
}

// A relay that fails with the band there takes a working band off the glasses on every try, so it is tried less and less.
internal fun sharePause(relayFailures: Int): Long = if (relayFailures == 0) 0 else minOf(relayFailures * 5L, 30L) * 60_000

/**
 * The Display's failed links to its band, by when they came. It can list the band as connected all the while: the radio
 * link is up, and the band turns down what comes on it, about every 30 s. One failure is nothing: a hand-over has some.
 */
internal class BandFailures {
    private val bursts = ArrayDeque<Long>()

    /** True for the first of a burst. */
    @Synchronized
    fun add(now: Long): Boolean {
        if (bursts.isNotEmpty() && now - bursts.last() < BURST_MS) return false
        bursts.addLast(now)
        while (bursts.size > 8) bursts.removeFirst()
        return true
    }

    @Synchronized
    fun recent(now: Long): Int = bursts.count { now - it <= WINDOW_MS }

    fun keepFailing(now: Long): Boolean = recent(now) >= 2

    /** The phone changed something: what came before says nothing any more. */
    @Synchronized
    fun clear() = bursts.clear()

    private companion object {
        const val BURST_MS = 5_000L
        const val WINDOW_MS = 90_000L
    }
}

/** How long until the next look, after [misses] in a row. */
internal fun lookAfter(misses: Int): Long = when {
    misses == 0 -> 60_000L
    misses <= 2 -> 30_000L
    misses <= 12 -> 60_000L
    else -> 5 * 60_000L
}

private const val NUDGES_FIRST = 2
private const val MAX_BORROWS = 3
