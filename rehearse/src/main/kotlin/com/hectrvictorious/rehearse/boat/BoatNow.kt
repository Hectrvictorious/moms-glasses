package com.hectrvictorious.rehearse.boat

import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What the phone knows about the boat: the weather and notices from the boat app's site, and the family's news; when
 * it last heard ([checked], 0 never), and what went wrong the last time it looked.
 */
data class BoatDay(val conditions: Conditions?, val news: FamilyNews?, val linked: Boolean, val checked: Long = 0, val trouble: String? = null)

/** One boat as the glasses tell of it: how long until it goes, the ride, the car reservations, who planned to take it. */
data class Sailing(
    val date: LocalDate,
    val leg: Leg,
    /** 0 today, 1 tomorrow. */
    val day: Int,
    val wait: Int,
    val ride: Ride?,
    val reserved: Reserved?,
    /** Getting on with a car, 1 Roomy to 4 Tight, when the counts are in. */
    val space: Int?,
    /** "Planned · Josh", "Return · Sarah". */
    val trips: List<String>,
) {
    /** "2:15 PM · in 10m · be there", "6:45 AM tomorrow". */
    val title: String get() = Timetable.fmt(leg.t) + when {
        day == 1 -> " tomorrow"
        day > 1 -> " " + date.format(DateTimeFormatter.ofPattern("EEEE", Locale.US))
        wait <= 30 -> " · in ${Timetable.fmtDur(wait)} · be there"
        else -> " · in ${Timetable.fmtDur(wait)}"
    }

    /** "Choppy · SW 13 kt, gusts 25 · 2–3 ft". */
    val weather: String? get() = ride?.let { r -> listOf(r.chip, r.wind, r.seas).filter(String::isNotEmpty).joinToString(" · ") }

    /** "2/4 cars · Roomy · 25′ of truck", "FULL · Tight". */
    val cars: String? get() = reserved?.let { r ->
        listOfNotNull(
            if (r.full) "Cars FULL" else "${minOf(r.cars, 9)}/${BoatNow.CAR_RES} cars",
            space?.let { BoatNow.SPACE[it] },
            r.truck.takeIf { it > 0 }?.let { "$it′ of truck" },
        ).joinToString(" · ")
    }
}

object BoatNow {
    val ET: ZoneId = ZoneId.of("America/New_York")
    const val CAR_RES = 4
    private const val CAR_SPACES = 16
    private const val FT_PER_SPACE = 18
    val SPACE = listOf("", "Roomy", "Filling up", "Busy", "Tight")

    /**
     * The boat after the next [skip] ones a person can take from [from], as of [now], going on into the next days when
     * today's are gone.
     */
    fun next(from: Port, now: ZonedDateTime, skip: Int, day: BoatDay): Sailing? {
        var left = skip
        for (d in 0..2) {
            val plan = Timetable.day(now.toLocalDate().plusDays(d.toLong()))
            val after = if (d == 0) now.hour * 60 + now.minute else -1
            for (leg in plan.legs) {
                if (leg.from != from || !leg.ride || leg.t <= after) continue
                if (left-- == 0) return sailing(plan, leg, d, now, day)
            }
        }
        return null
    }

    fun sailing(plan: DayPlan, leg: Leg, d: Int, now: ZonedDateTime, day: BoatDay): Sailing {
        val at = Conditions.at(plan.date, leg.t)
        val reserved = day.news?.reserved(plan.date, leg.from, leg.t)
        return Sailing(
            date = plan.date,
            leg = leg,
            day = d,
            wait = Duration.between(now.toInstant(), at).toMinutes().toInt(),
            ride = day.conditions?.rideAt(at, now.toInstant()),
            reserved = reserved,
            space = reserved?.let { space(it, plan) },
            trips = day.news?.tripsOn(plan.date).orEmpty().mapNotNull { trip ->
                val who = if (trip.who == "Both") "Both" else trip.who
                when {
                    trip.from == leg.from && trip.t == leg.t -> "Planned · $who"
                    trip.back == leg.t && trip.from != leg.from -> "Return · $who"
                    else -> null
                }
            },
        )
    }

    /**
     * Getting a car on, as the boat app has it: about 16 cars fit, a truck takes a space per 18 feet, all four car
     * reservations gone makes it at least Busy, and summer and a Frenchboro day each add a notch.
     */
    fun space(r: Reserved, plan: DayPlan): Int {
        val spaces = r.cars + r.truck.toDouble() / FT_PER_SPACE
        var level = if (spaces <= 2.5) 1 else if (spaces <= 5) 2 else if (spaces <= 8) 3 else 4
        if (r.full || r.cars >= CAR_RES) level = maxOf(level, 3)
        val bump = (if (plan.summer) 1 else 0) + (if (plan.frenchboroDay) 1 else 0)
        return minOf(4, level + bump)
    }

    /** Everything Claude needs to answer about the boat [on] a day (today when null), as of [now]. */
    fun describe(now: ZonedDateTime, day: BoatDay, on: LocalDate? = null): String {
        val date = on ?: now.toLocalDate()
        val plan = Timetable.day(date)
        val today = date == now.toLocalDate()
        val out = mutableListOf<String>()
        out += "It is ${now.format(DateTimeFormatter.ofPattern("EEEE, MMMM d, h:mm a", Locale.US))} in Maine."
        out += "${if (today) "Today" else date.format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US))}: ${plan.label}."
        if (today) {
            for (from in listOf(Port.SI, Port.BH)) {
                val next = next(from, now, 0, day) ?: continue
                val then = next(from, now, 1, day)
                out += "Next from ${from.place}: ${describe(next)}" + (then?.let { " Then the ${Timetable.fmt(it.leg.t)}${if (it.day == 1) " tomorrow" else ""}." } ?: "")
            }
        }
        for (from in listOf(Port.SI, Port.BH)) {
            val boats = plan.legs.filter { it.from == from && it.ride }
            out += "Boats ${if (today) "today" else "that day"} from ${from.place}: " + (boats.joinToString(", ") { Timetable.fmt(it.t) }.ifEmpty { "none" }) + "."
        }
        if (!today) {
            // Another day: the ride and the counts for each boat that's close enough to know; one line when they're all alike.
            val d = Duration.between(now.toLocalDate().atStartOfDay(), date.atStartOfDay()).toDays().toInt()
            val each = plan.legs.filter { it.ride }.map { leg ->
                val s = sailing(plan, leg, d, now, day)
                leg to listOfNotNull(s.weather, s.cars, s.trips.joinToString(", ").ifEmpty { null }).joinToString("; ")
            }.filter { it.second.isNotEmpty() }
            if (each.size > 1 && each.size == plan.legs.count { it.ride } && each.all { it.second == each[0].second }) out += "Every boat that day: ${each[0].second}."
            else each.forEach { (leg, extra) -> out += "The ${Timetable.fmt(leg.t)} from ${leg.from.place}: $extra." }
        }
        plan.notes.forEach { out += it }
        day.conditions?.notices?.forEach { n -> out += "New England 511, ${n.route}${n.status.takeIf(String::isNotBlank)?.let { ": $it" } ?: ""}. ${n.texts.joinToString(" ")}" }
        day.news?.boat?.let { FamilyNews.BOATS[it] }?.let { out += "The boat running: ${it}." }
        when {
            !day.linked -> out += "Car reservation counts and planned trips aren't here: Josh's Glasses isn't linked to the boat app's family link."
            day.news?.traffic?.containsKey(date.toString()) != true -> out += "The island's car reservation counts for that day aren't in yet."
        }
        if (day.conditions == null) out += "The weather for the crossing isn't here: the boat app's site didn't answer."
        day.trouble?.takeIf { day.conditions != null || "site" !in it }?.let { out += "Trouble reading the boat app: $it" }
        return out.joinToString("\n")
    }

    private fun describe(s: Sailing): String {
        val parts = mutableListOf<String>()
        parts += "the ${Timetable.fmt(s.leg.t)}" + when (s.day) {
            0 -> " (in ${Timetable.fmtDur(s.wait)})"
            1 -> " tomorrow"
            else -> " on ${s.date.format(DateTimeFormatter.ofPattern("EEEE", Locale.US))}"
        } + ", arriving ${s.leg.to.place} at ${Timetable.fmt(s.leg.arr)}."
        s.ride?.let { r ->
            parts += "Ride: ${r.chip}" + listOf(r.wind, r.seas.takeIf(String::isNotEmpty)?.let { "seas $it" }.orEmpty()).filter(String::isNotEmpty)
                .joinToString("; ").let { if (it.isEmpty()) "." else " ($it)." } +
                (if (r.alerts.isNotEmpty()) " ${r.alerts.joinToString(", ")} in effect." else "") +
                (if (r.fog) " Fog." else "") + (if (r.spray) " Freezing spray." else "")
        }
        s.reserved?.let { r ->
            parts += (if (r.full) "Car reservations full" else "${r.cars} of $CAR_RES car reservations taken") +
                (if (r.truck > 0) ", ${r.truck} feet of truck" else "") + "; getting on with a car: ${SPACE[s.space ?: 1]}."
        }
        if (s.trips.isNotEmpty()) parts += s.trips.joinToString("; ") + "."
        return parts.joinToString(" ")
    }
}
