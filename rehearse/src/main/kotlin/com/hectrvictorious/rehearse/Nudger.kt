package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.boat.BoatDay
import com.hectrvictorious.rehearse.glasses.Nudges
import com.hectrvictorious.rehearse.landing.Landing
import com.hectrvictorious.rehearse.landing.Today
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Shows each of the day's [Nudges] on the Display once, as a notification of ours, while the glasses are connected. */
class Nudger(
    private val on: () -> Boolean,
    /** A sermon is on the Display: nothing comes over it. */
    private val quiet: () -> Boolean,
    private val today: () -> Today?,
    private val boat: () -> BoatDay?,
    /** The ids shown already, kept over a restart. */
    private val shown: () -> Set<String>,
    private val keep: (Set<String>) -> Unit,
    private val post: suspend (id: String, title: String, text: String) -> Unit,
    private val say: (String) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun run() {
        while (true) {
            look()
            val now = clock()
            delay(60_000 - now % 60_000)
        }
    }

    /** One look at the clock. One held back or not taken is tried again, until it is a quarter of an hour late. */
    suspend fun look() {
        if (!on() || quiet()) return
        val now = clock()
        // Yesterday's are over.
        val before = shown().filter { it.startsWith(Landing.ymd(now)) }.toSet()
        for (n in Nudges.due(Nudges.of(today(), boat(), now), before, now)) {
            try {
                post(n.id, n.title, n.text)
            } catch (x: CancellationException) {
                throw x
            } catch (x: Exception) {
                say("nudge not shown: ${x.message}")
                return
            }
            keep(shown().filter { it.startsWith(Landing.ymd(now)) }.toSet() + n.id)
            say("nudge shown: ${n.id}")
        }
    }
}
