package com.hectrvictorious.rehearse.glasses

import com.hectrvictorious.rehearse.boat.BoatDay
import com.hectrvictorious.rehearse.boat.Conditions
import com.hectrvictorious.rehearse.boat.Port
import com.hectrvictorious.rehearse.boat.Timetable
import com.hectrvictorious.rehearse.landing.Landing
import com.hectrvictorious.rehearse.landing.Today
import java.time.Instant
import java.time.LocalDate
import kotlin.math.roundToLong

/** A line that comes up on the Display by itself at [at] (ms): a timed line of The Landing, or a boat he planned to take. */
data class Nudge(val id: String, val title: String, val text: String, val at: Long)

/**
 * Which nudges are due. A line to do comes at its time, something on the calendar ten minutes before, a planned boat
 * three quarters of an hour before it leaves. A line already checked off, or with only a time of day ("Evening"), never.
 */
object Nudges {
    /** Every nudge of the day it is at [now], past ones too. */
    fun of(today: Today?, boat: BoatDay?, now: Long): List<Nudge> {
        val date = LocalDate.parse(Landing.ymd(now))
        return landing(today, date) + boats(boat, date, now)
    }

    /** The ones to show at [now]: their time came within the last quarter of an hour, and they are not among [shown]. */
    fun due(all: List<Nudge>, shown: Set<String>, now: Long): List<Nudge> =
        all.filter { now - it.at in 0 until LATE_MS && it.id !in shown }.sortedBy { it.at }

    private fun landing(today: Today?, date: LocalDate): List<Nudge> {
        // Until the morning's edition comes the page is yesterday's, whose list is not today's.
        val list = if (today?.isToday == true) today.items else emptyList()
        return (today?.reminders.orEmpty() + list).filter { !it.done }.mapNotNull { item ->
            val clock = Landing.clockOf(item.time) ?: return@mapNotNull null
            val lead = if (item.tickable) 0L else EVENT_LEAD_MS
            val at = Conditions.at(date, (clock * 60).roundToLong().toInt()).toEpochMilli() - lead
            val text = listOf(if (lead > 0) "In 10 minutes, ${item.time}" else item.time, item.note).filter { it.isNotBlank() }.joinToString(" · ")
            Nudge("$date/${item.key}", item.title, text, at)
        }
    }

    private fun boats(day: BoatDay?, date: LocalDate, now: Long): List<Nudge> =
        day?.news?.tripsOn(date).orEmpty().filter { it.who != "Sarah" }.flatMap { trip ->
            val there = if (trip.from == Port.SI) Port.BH else Port.SI
            listOfNotNull(trip.from to trip.t, trip.back?.let { there to it })
        }.distinct().map { (from, t) ->
            val leaves = Conditions.at(date, t)
            val ride = day?.conditions?.rideAt(leaves, Instant.ofEpochMilli(now))
            Nudge(
                "$date/boat/${from.id}/$t",
                "Boat at ${Timetable.fmt(t)} from ${from.place}",
                listOfNotNull("Leaves in 45 minutes", ride?.chip).joinToString(" · "),
                leaves.toEpochMilli() - BOAT_LEAD_MS,
            )
        }

    private const val LATE_MS = 15 * 60_000L
    private const val EVENT_LEAD_MS = 10 * 60_000L
    private const val BOAT_LEAD_MS = 45 * 60_000L
}
