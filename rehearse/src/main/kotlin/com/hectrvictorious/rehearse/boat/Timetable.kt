package com.hectrvictorious.rehearse.boat

import java.time.DayOfWeek
import java.time.LocalDate

// The Bass Harbor - Swan's Island ferry's timetable, as Josh's boat app has it (site/index.html in
// Hectrvictorious/swans-island-boat, its schedule engine): the state's winter and summer tables, the holiday pattern,
// the third-Tuesday fuel run and the Frenchboro legs. Times are minutes after midnight, Maine time. When the boat
// app's tables change, these change with them: testphone/boat_golden.js compares the two.

enum class Port(val id: String, val place: String) {
    SI("si", "Swan's Island"),
    BH("bh", "Bass Harbor"),
    FB("fb", "Frenchboro"),
}

/** One crossing: when it leaves, from where to where, and when it gets in. [nopax]: a fuel run. [soft]: only if booked. */
data class Leg(val t: Int, val from: Port, val to: Port, val arr: Int, val nopax: Boolean = false, val soft: Boolean = false) {
    /** A boat a person can take between Swan's Island and Bass Harbor. */
    val ride: Boolean get() = !nopax && from != Port.FB && to != Port.FB
}

/** A day's boats. [assumed]: past the published schedules, so this year's pattern. */
data class DayPlan(
    val date: LocalDate,
    val label: String,
    val holiday: String?,
    val legs: List<Leg>,
    val notes: List<String>,
    val assumed: Boolean,
    /** The Frenchboro runs that day, and whether each happens only if booked. */
    val frenchboro: List<Boolean>,
) {
    /** The next boat a person can take from [from] after minute [now]. */
    fun next(from: Port, now: Int): Leg? = legs.firstOrNull { it.from == from && it.t > now && it.ride }

    /** Busy: summer fills the car deck, and a Frenchboro run (one that's sure to go) thins out the boats. */
    val busy: Boolean get() = summer || frenchboroDay
    val summer: Boolean get() = (date.monthValue == 6 && date.dayOfMonth >= 15) || date.monthValue == 7 || date.monthValue == 8
    val frenchboroDay: Boolean get() = frenchboro.isNotEmpty() && !frenchboro.all { it }

    /** How early to be at the terminal: half an hour on a busy day. */
    val lineUp: Int get() = if (busy) 30 else Timetable.BOARD
}

object Timetable {
    const val CROSS = 40
    const val CROSS_FB = 50
    const val BOARD = 15

    private class Times(val si: List<Int>, val bh: List<Int>)

    private class Table(
        val label: String,
        val mtf: Times, val sat: Times, val w13: Times, val w245: Times, val thu: Times, val sun: Times,
        val gasBh: Int, val gasSi: Int,
        val fbWedAll: List<Pair<Int, Int>>, val fbWed13: List<Pair<Int, Int>>, val fbThu: List<Pair<Int, Int>>, val fbSun: List<Pair<Int, Int>>,
    )

    // Winter 11/01/2026 - 4/11/2027 (published). Summer 2027 is posted as "not yet finalized".
    private val WINTER = Table(
        label = "Winter schedule",
        mtf = Times(listOf(405, 495, 585, 765, 855, 945), listOf(450, 540, 660, 810, 900, 990)),
        sat = Times(listOf(405, 495, 585, 855, 945), listOf(450, 540, 660, 900, 990)),
        w13 = Times(listOf(405, 495, 795, 1005), listOf(450, 660, 960, 1050)),
        w245 = Times(listOf(405, 495, 855, 945), listOf(450, 660, 900, 990)),
        thu = Times(listOf(405, 495, 585, 795, 1005), listOf(450, 540, 660, 960, 1050)),
        sun = Times(listOf(450, 540, 735, 945), listOf(495, 585, 900, 990)),
        gasBh = 660, gasSi = 855,
        fbWedAll = listOf(540 to 600), fbWed13 = listOf(840 to 900), fbThu = listOf(840 to 900), fbSun = listOf(780 to 840),
    )
    private val SUMMER = Table(
        label = "Summer schedule",
        mtf = Times(listOf(405, 495, 585, 810, 900, 990), listOf(450, 540, 660, 855, 945, 1035)),
        sat = Times(listOf(405, 495, 585, 810, 900, 990), listOf(450, 540, 660, 855, 945, 1035)),
        w13 = Times(listOf(405, 495, 795, 1005), listOf(450, 660, 960, 1050)),
        w245 = Times(listOf(405, 495, 810, 900, 990), listOf(450, 660, 855, 945, 1035)),
        thu = Times(listOf(405, 495, 585, 795, 1005), listOf(450, 540, 660, 960, 1050)),
        sun = Times(listOf(450, 540, 630, 780, 990), listOf(495, 585, 675, 945, 1035)),
        gasBh = 660, gasSi = 810,
        fbWedAll = listOf(540 to 600), fbWed13 = listOf(840 to 900), fbThu = listOf(840 to 900), fbSun = listOf(825 to 885),
    )

    // Thanksgiving, Christmas, New Year's: one round in the morning and one in the afternoon.
    private val HOLIDAY = Times(listOf(405, 990), listOf(570, 1035))
    private val HOLIDAY_FB = listOf(450 to 510)

    private class Season(val from: String, val to: String, val summer: Boolean, val note: String)

    private val SEASONS = listOf(
        Season("2026-04-14", "2026-10-31", true, ""),
        Season("2026-11-01", "2027-04-11", false, ""),
        Season("2027-04-12", "2027-10-31", true, "Summer 2027 times are the state’s provisional table (posted as not yet final)."),
    )
    private const val ASSUMED = "This date is past the published schedules; times shown follow this year’s pattern and should be confirmed."

    fun day(date: LocalDate): DayPlan {
        val key = date.toString()
        val season = SEASONS.firstOrNull { key >= it.from && key <= it.to }
        val m = date.monthValue
        val d = date.dayOfMonth
        val summer = season?.summer ?: !((m >= 11) || (m <= 3) || (m == 4 && d <= 11))
        val table = if (summer) SUMMER else WINTER
        val wd = date.dayOfWeek
        val nth = (d + 6) / 7
        val notes = mutableListOf<String>()
        val si: List<Int>
        val bh: List<Int>
        var fb = listOf<Triple<Int, Int, Boolean>>()
        val label: String
        val holiday = holidayName(date)
        if (holiday != null) {
            si = HOLIDAY.si
            bh = HOLIDAY.bh
            fb = HOLIDAY_FB.map { Triple(it.first, it.second, false) }
            label = "$holiday schedule"
            notes += "$holiday: one morning round and one afternoon round. The 7:30 from Bass Harbor goes to Frenchboro first; " +
                "Swan’s Island passengers board the 9:30. Confirm with the terminal before you go."
        } else {
            val times = when (wd) {
                DayOfWeek.SUNDAY -> table.sun
                DayOfWeek.SATURDAY -> table.sat
                DayOfWeek.THURSDAY -> table.thu
                DayOfWeek.WEDNESDAY -> if (nth == 1 || nth == 3) table.w13 else table.w245
                else -> table.mtf
            }
            si = times.si
            bh = times.bh
            label = table.label
            when (wd) {
                DayOfWeek.WEDNESDAY -> {
                    fb = table.fbWedAll.map { Triple(it.first, it.second, false) } +
                        if (nth == 1 || nth == 3) table.fbWed13.map { Triple(it.first, it.second, false) } else emptyList()
                    notes += (if (nth == 1 || nth == 3) "1st & 3rd Wednesday: " else "Wednesday: ") +
                        "the boat makes the Frenchboro run mid-day, which is why there is a gap in the Swan’s Island times."
                }
                DayOfWeek.THURSDAY -> {
                    fb = table.fbThu.map { Triple(it.first, it.second, true) }
                    notes += "Thursday: the 2:00 Frenchboro run only happens if someone books it with Bass Harbor (207-244-3254) " +
                        "by 4 pm Wednesday. Either way the 1:15 from Swan’s Island and the 4:00 from Bass Harbor run as listed."
                }
                DayOfWeek.SUNDAY -> {
                    fb = table.fbSun.map { Triple(it.first, it.second, false) }
                    notes += "Sunday: the boat makes the Frenchboro run early afternoon, which is why there is a gap in the " +
                        "mid-day Swan’s Island times."
                }
                else -> Unit
            }
        }
        // The third Tuesday's fuel run carries no passengers.
        val gas = holiday == null && wd == DayOfWeek.TUESDAY && nth == 3
        if (gas) {
            notes.add(0, "3rd Tuesday: the ${fmt(table.gasBh)} from Bass Harbor and the ${fmt(table.gasSi)} from Swan’s Island are fuel runs with no passengers.")
        }
        val note = season?.note ?: ASSUMED
        if (note.isNotEmpty()) notes += note
        val legs = buildList {
            si.forEach { add(Leg(it, Port.SI, Port.BH, it + CROSS, nopax = gas && table.gasSi == it)) }
            bh.forEach { add(Leg(it, Port.BH, Port.SI, it + CROSS, nopax = gas && table.gasBh == it)) }
            fb.forEach { (out, back, soft) ->
                add(Leg(out, Port.BH, Port.FB, out + CROSS_FB, soft = soft))
                add(Leg(back, Port.FB, Port.BH, back + CROSS_FB, soft = soft))
            }
        }.sortedBy { it.t }
        return DayPlan(date, label, holiday, legs, notes, assumed = season == null, frenchboro = fb.map { it.third })
    }

    fun holidayName(date: LocalDate): String? = when {
        date.monthValue == 12 && date.dayOfMonth == 25 -> "Christmas Day"
        date.monthValue == 1 && date.dayOfMonth == 1 -> "New Year’s Day"
        date.monthValue == 11 && date.dayOfWeek == DayOfWeek.THURSDAY && (date.dayOfMonth + 6) / 7 == 4 -> "Thanksgiving"
        else -> null
    }

    /** "6:45 AM", as the boat app writes times. */
    fun fmt(min: Int): String {
        val h = min / 60
        val m = min % 60
        val hh = (h + 11) % 12 + 1
        return "$hh:${m.toString().padStart(2, '0')}" + if (h < 12) " AM" else " PM"
    }

    /** "now", "25m", "1h 05m", as the boat app writes a wait. */
    fun fmtDur(min: Int): String {
        if (min < 1) return "now"
        val h = min / 60
        val m = min % 60
        return if (h == 0) "${m}m" else "${h}h ${m.toString().padStart(2, '0')}m"
    }
}
