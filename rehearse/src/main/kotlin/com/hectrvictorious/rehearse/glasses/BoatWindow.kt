package com.hectrvictorious.rehearse.glasses

import com.hectrvictorious.rehearse.boat.BoatDay
import com.hectrvictorious.rehearse.boat.BoatNow
import com.hectrvictorious.rehearse.boat.FamilyNews
import com.hectrvictorious.rehearse.boat.Port
import com.hectrvictorious.rehearse.boat.Sailing
import com.hectrvictorious.rehearse.boat.Timetable
import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.LayoutBox
import com.macedonga.visor.kit.protocol.LayoutColor
import com.macedonga.visor.kit.protocol.LayoutIconName
import com.macedonga.visor.kit.protocol.LayoutStyle
import com.macedonga.visor.kit.protocol.header
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

// The boat app in a window of its own on the Display: the next boat each way, how long until it goes, the ride the
// forecast gives it, the island's car reservations on it and whether one of them planned to take it. A swipe forward
// shows the boats after those, a swipe back the earlier ones again.

object BoatWindow {
    /** How far a swipe goes: a dozen boats on, well into the next day. */
    const val MOST = 12

    /** The next boats each way as of [now], or the ones [skip] boats after them. */
    fun sailings(now: ZonedDateTime, day: BoatDay, skip: Int): List<Pair<Port, Sailing?>> =
        listOf(Port.SI, Port.BH).map { it to BoatNow.next(it, now, skip, day) }

    fun layout(now: ZonedDateTime, day: BoatDay, skip: Int): Layout = Layout {
        padding = PADDING
        gap = GAP
        header(LayoutIconName.CLOCK, "Swan's Island Boat")
        text(summary(now, day, skip)) { style = LayoutStyle.META; maxLines = 1 }
        for ((from, s) in sailings(now, day, skip)) boat(from, s)
        day.conditions?.notices?.firstOrNull()?.let { n ->
            text("511: " + (n.texts.firstOrNull() ?: n.status)) {
                style = LayoutStyle.META
                maxLines = 2
                if (n.bad) color = LayoutColor.RED
            }
        }
        footer(now, day)?.let { text(it) { style = LayoutStyle.META; maxLines = 2 } }
    }

    /** "Saturday · Winter schedule · the Philbrook", or for later boats, how to get back to the next ones. */
    private fun summary(now: ZonedDateTime, day: BoatDay, skip: Int): String {
        if (skip > 0) return "Later boats · swipe back for the next"
        val plan = Timetable.day(now.toLocalDate())
        val boat = day.news?.takeIf { now.toInstant().toEpochMilli() - it.boatAt < BOAT_FRESH_MS }?.boat?.let { FamilyNews.BOATS[it] }
        return listOfNotNull(now.format(DateTimeFormatter.ofPattern("EEEE", Locale.US)), plan.label, boat).joinToString(" · ")
    }

    private fun LayoutBox.boat(from: Port, s: Sailing?) {
        column {
            card = true
            padding = ROW_PADDING
            gap = ROW_GAP
            text("From ${from.place}") { style = LayoutStyle.META; maxLines = 1 }
            if (s == null) {
                text("No boats in the next days.") { maxLines = 1 }
                return@column
            }
            text(s.title) {
                maxLines = 1
                color = LayoutColor(ListWindow.AMBER)
            }
            s.weather?.let { w ->
                text(w) {
                    style = LayoutStyle.META
                    maxLines = 1
                    if ((s.ride?.tier ?: 0) >= 4) color = LayoutColor.RED
                }
            }
            val cars = listOfNotNull(s.cars, s.trips.joinToString(" · ").ifEmpty { null }).joinToString(" · ")
            if (cars.isNotEmpty()) text(cars) { style = LayoutStyle.META; maxLines = 1 }
        }
    }

    /** When the phone last heard, and anything it couldn't get: said only when it matters. */
    private fun footer(now: ZonedDateTime, day: BoatDay): String? {
        val parts = mutableListOf<String>()
        val ms = now.toInstant().toEpochMilli()
        when {
            day.checked == 0L -> parts += "Not checked yet: the phone hasn't reached the boat app."
            ms - day.checked > STALE_MS -> parts += "Checked " + Instant.ofEpochMilli(day.checked).atZone(BoatNow.ET).let {
                it.format(DateTimeFormatter.ofPattern(if (it.toLocalDate() == now.toLocalDate()) "h:mm a" else "EEE h:mm a", Locale.US))
            } + "."
        }
        if (!day.linked) parts += "Link the boat app for the cars."
        day.trouble?.takeIf { day.checked == 0L || ms - day.checked > STALE_MS }?.let { parts += it }
        return parts.joinToString(" ").ifEmpty { null }
    }

    private const val PADDING = 24
    private const val GAP = 10
    private const val ROW_PADDING = 12
    private const val ROW_GAP = 4

    /** The boat of the day, as long as it's this day's word. */
    private const val BOAT_FRESH_MS = 20 * 3_600_000L

    /** Older than this, the window says when it last heard. */
    private const val STALE_MS = 45 * 60_000L
}
