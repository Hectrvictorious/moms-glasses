package com.hectrvictorious.rehearse.glasses

import com.hectrvictorious.rehearse.landing.Item
import com.hectrvictorious.rehearse.landing.Today
import com.macedonga.visor.kit.protocol.Layout
import com.macedonga.visor.kit.protocol.LayoutAlign
import com.macedonga.visor.kit.protocol.LayoutBox
import com.macedonga.visor.kit.protocol.LayoutColor
import com.macedonga.visor.kit.protocol.LayoutIconName
import com.macedonga.visor.kit.protocol.LayoutStyle
import com.macedonga.visor.kit.protocol.header

// The Landing in a window of its own on the Display: today's lines, a few at a time, the one he's on in amber. A swipe
// moves the mark, a pinch checks that line off or puts it back, and the marked line says which a pinch will do.

/** The Landing as the window takes it: the day, and the taps that wait on the phone for a connection. */
data class ListDay(val today: Today?, val waiting: Int)

/** What the window shows: the day, its lines, the one he's on (-1 with none), and the taps that wait. */
data class ListView(val today: Today?, val lines: List<Item>, val mark: Int, val waiting: Int) {
    val marked: Item? get() = lines.getOrNull(mark)
}

object ListWindow {
    /** His own amber, for the line he's on. */
    const val AMBER = "#F2A541"

    /** The most lines on the screen at once: 600 pixels hold four with room to spare. */
    const val ROWS = 4

    /** The lines he can check off, in the phone's order: the one thing first, then the reminders, then the day's list. */
    fun lines(today: Today): List<Item> {
        val one = today.one?.itemKey?.let(today::find)
        return listOfNotNull(one) + today.reminders + today.items.filter { it.tickable && it.key != one?.key }
    }

    /** [day] as the window shows it, the mark on [key] while that line is there, else near [was], else on the first line not done. */
    fun view(day: ListDay, key: String?, was: Int): ListView {
        val lines = day.today?.let(::lines).orEmpty()
        val mark = when {
            lines.isEmpty() -> -1
            key != null && lines.any { it.key == key } -> lines.indexOfFirst { it.key == key }
            was >= 0 -> was.coerceAtMost(lines.size - 1)
            else -> lines.indexOfFirst { !it.done }.takeIf { it >= 0 } ?: 0
        }
        return ListView(day.today, lines, mark, day.waiting)
    }

    /** The first and the end of the lines on the screen: one above the mark where there is one, the rest below. */
    fun shown(view: ListView): IntRange {
        if (view.lines.isEmpty()) return IntRange.EMPTY
        val end = minOf(view.lines.size, maxOf(view.mark - 1, 0) + ROWS)
        return maxOf(0, end - ROWS) until end
    }

    fun layout(view: ListView): Layout = Layout {
        padding = PADDING
        gap = GAP
        val today = view.today
        header(LayoutIconName.CHECKMARK_CIRCLE, title(today))
        summary(view)?.let { text(it) { style = LayoutStyle.META; maxLines = 1 } }
        if (view.waiting > 0) {
            text("${view.waiting} ${if (view.waiting == 1) "tap waits" else "taps wait"} on the phone for a connection.") {
                style = LayoutStyle.META
                maxLines = 1
            }
        }
        if (view.lines.isEmpty()) {
            text(if (today == null) "Waiting for The Landing's first edition." else "Nothing to check off today.") { maxLines = 2 }
        }
        val one = today?.one?.itemKey
        for (i in shown(view)) {
            val item = view.lines[i]
            line(item, i == view.mark, label(item, item.key == one))
        }
    }

    private fun title(today: Today?): String = when {
        today == null -> "The Landing"
        today.isToday -> "Today, ${TodayCard.dayName(today.date)}"
        else -> TodayCard.dayName(today.date)
    }

    /** How many are left, and where he is among them: "3 to go · 2 of 9". */
    private fun summary(view: ListView): String? {
        val today = view.today ?: return null
        if (view.lines.isEmpty()) return null
        val left = view.lines.count { !it.done }
        return listOfNotNull(
            "Yesterday's list".takeIf { !today.isToday },
            if (left == 0) "All done" else "$left to go",
            "${view.mark + 1} of ${view.lines.size}",
        ).joinToString(" · ")
    }

    /** What sits under a line's title: which kind it is, and when. */
    private fun label(item: Item, isOne: Boolean): String = listOf(
        when {
            isOne -> "The one thing"
            !item.key.startsWith("i/") -> "Reminder"
            else -> ""
        },
        item.time,
        item.note,
    ).filter { it.isNotBlank() }.joinToString(" · ")

    private fun LayoutBox.line(item: Item, marked: Boolean, label: String) {
        row {
            card = marked
            padding = ROW_PADDING
            gap = ROW_GAP
            crossAlign = LayoutAlign.CENTER
            icon(LayoutIconName.CHECKMARK_CIRCLE) {
                size = ICON
                if (item.done) color = LayoutColor.GREEN else { style = LayoutStyle.OUTLINE; color = LayoutColor.SECONDARY }
            }
            column {
                grow = 1.0
                shrink = 1.0
                text(item.title) {
                    maxLines = if (marked) 2 else 1
                    color = when {
                        marked -> LayoutColor(AMBER)
                        item.done -> LayoutColor.SECONDARY
                        else -> LayoutColor.PRIMARY
                    }
                }
                // The line he's on says what a pinch does there.
                val under = if (marked) listOf(label, if (item.done) "Done · pinch to undo" else "Pinch to check off").filter(String::isNotEmpty).joinToString(" · ")
                else label
                if (under.isNotEmpty()) text(under) { style = LayoutStyle.META; maxLines = 1 }
            }
        }
    }

    private const val PADDING = 24
    private const val GAP = 10
    private const val ROW_PADDING = 12
    private const val ROW_GAP = 14
    private const val ICON = 32
}
