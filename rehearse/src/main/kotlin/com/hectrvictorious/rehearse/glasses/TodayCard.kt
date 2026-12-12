package com.hectrvictorious.rehearse.glasses

import com.hectrvictorious.rehearse.landing.Item
import com.hectrvictorious.rehearse.landing.Landing
import com.hectrvictorious.rehearse.landing.Today
import com.hectrvictorious.rehearse.landing.sha256
import com.hectrvictorious.rehearse.landing.hex
import com.macedonga.visor.kit.protocol.BriefingCard
import com.macedonga.visor.kit.protocol.LayoutAlign
import com.macedonga.visor.kit.protocol.LayoutBox
import com.macedonga.visor.kit.protocol.LayoutCard
import com.macedonga.visor.kit.protocol.LayoutColor
import com.macedonga.visor.kit.protocol.LayoutIconName
import com.macedonga.visor.kit.protocol.LayoutStyle
import com.macedonga.visor.kit.protocol.header
import com.macedonga.visor.kit.protocol.stat
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

// The Landing on the Display: a card on the Briefing with what's left today, and, when he opens it, the whole list,
// where a tap on a line checks it off (or puts it back). The Display shows an open card as it was when he opened it,
// so each line's tap says what it does ("d-" done, "u-" undo) and names the line by a hash of its key: a second tap on
// a line already checked off changes nothing.

/** What the card shows: the day, whether The Landing is linked, and how fresh the phone's copy is. */
data class CardView(
    val today: Today?,
    val linked: Boolean,
    /** Taps waiting for a connection. */
    val waiting: Int,
    /** When the phone last heard from the relay, 0 for never. */
    val lastOk: Long,
    /** The time, to the minute: the card changes only when what it says does. */
    val now: Long,
)

object TodayCard {
    const val ID = "landing-today"
    const val NAME = "The Landing"
    val ICON: LayoutIconName = LayoutIconName.CHECKMARK_CIRCLE

    private const val STALE_MS = 2 * 3_600_000L

    fun build(view: CardView): BriefingCard = BriefingCard(ID, NAME, ICON) { draw(view) }

    /** The card, for [com.macedonga.visor.kit.DisplayCards.keep]. */
    fun LayoutCard.draw(view: CardView) {
        val today = view.today
        when {
            !view.linked -> {
                header(ICON, "The Landing")
                text("Not linked yet. Open Josh's Glasses on your phone and paste The Landing's link.") { maxLines = 4 }
                return
            }
            today == null -> {
                header(ICON, "The Landing")
                text("Waiting for The Landing's first edition.") { maxLines = 3 }
                fresh(view)?.let { text(it) { style = LayoutStyle.META; maxLines = 2 } }
                return
            }
        }
        today!!
        val left = today.left
        val next = today.next(view.now) ?: left.firstOrNull()
        header(ICON, if (today.isToday) "Today" else dayName(today.date))
        if (left.isEmpty()) {
            stat("All done", "${today.all.size} checked off")
        } else {
            stat("${left.size} to go", buildString {
                val done = today.all.size - left.size
                if (done > 0) append("$done done")
                if (next != null && next.time.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append("next ${next.time}")
                }
                if (isEmpty()) append("Tap to see the list")
            })
            next?.let { text(it.title) { maxLines = 2 } }
        }
        (if (!today.isToday) "Yesterday's list. Today's comes with the morning edition." else fresh(view))
            ?.let { text(it) { style = LayoutStyle.META; maxLines = 2 } }
        detail { list(today, view) }
    }

    /** The open card: every line, a tap to check one off. */
    private fun LayoutBox.list(today: Today, view: CardView) {
        gap = 12
        header(ICON, if (today.isToday) "Today, ${dayName(today.date)}" else dayName(today.date))
        text(
            when {
                today.all.isEmpty() -> "Nothing to check off."
                today.left.isEmpty() -> "All done. Tap one to put it back."
                else -> "${today.left.size} to go. Tap one to check it off."
            },
        ) { style = LayoutStyle.META; maxLines = 2 }
        val one = today.one?.takeIf { !it.done && it.itemKey != null }
        if (one != null) {
            today.find(one.itemKey!!)?.let { row(it, "The one thing") }
        }
        if (today.reminders.isNotEmpty()) {
            text("Reminders") { style = LayoutStyle.META }
            today.reminders.forEach { row(it, null) }
        }
        val lines = today.items.filter { it.tickable && it.key != one?.itemKey }
        if (lines.isNotEmpty()) {
            text("The day's list") { style = LayoutStyle.META }
            lines.forEach { row(it, null) }
        }
        (view.waiting.takeIf { it > 0 }?.let { "$it ${if (it == 1) "tap" else "taps"} waiting for a connection." } ?: fresh(view))
            ?.let { text(it) { style = LayoutStyle.META; maxLines = 2 } }
    }

    private fun LayoutBox.row(item: Item, label: String?) {
        row {
            id = clickId(item)
            toast = if (item.done) "Back on the list" else "Checked off"
            card = true
            padding = 16
            gap = 16
            crossAlign = LayoutAlign.CENTER
            icon(LayoutIconName.CHECKMARK_CIRCLE) {
                size = 32
                if (item.done) color = LayoutColor.GREEN else { style = LayoutStyle.OUTLINE; color = LayoutColor.SECONDARY }
            }
            column {
                shrink = 1.0
                grow = 1.0
                if (label != null) text(label) { style = LayoutStyle.META; maxLines = 1 }
                text(item.title) {
                    maxLines = 2
                    if (item.done) color = LayoutColor.SECONDARY
                }
                val meta = listOf(item.time, item.note).filter { it.isNotBlank() }.joinToString(" · ")
                if (meta.isNotEmpty()) text(meta) { style = LayoutStyle.META; maxLines = 1 }
            }
        }
    }

    /** The tap on [item]'s line: check it off, or, done already, put it back. */
    fun clickId(item: Item): String = (if (item.done) "u-" else "d-") + hash(item.key)

    /** What a tap with [id] asks for on [today]: the line, and true to check it off. Null when it names no line now. */
    fun read(id: String, today: Today?): Pair<Item, Boolean>? {
        today ?: return null
        val done = when (id.take(2)) {
            "d-" -> true
            "u-" -> false
            else -> return null
        }
        val item = today.all.firstOrNull { hash(it.key) == id.drop(2) } ?: return null
        return item to done
    }

    private fun hash(key: String): String = hex(sha256(key.encodeToByteArray())).take(12)

    /** How fresh the phone's copy is, when that's worth saying. */
    private fun fresh(view: CardView): String? = when {
        view.lastOk == 0L -> "Not updated yet: the phone hasn't reached The Landing."
        view.now - view.lastOk > STALE_MS -> "Not updated since ${clock(view.lastOk, view.now)}."
        else -> null
    }

    private fun clock(ms: Long, now: Long): String {
        val at = Instant.ofEpochMilli(ms).atZone(Landing.ZONE)
        val time = at.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
        return if (at.toLocalDate() == Instant.ofEpochMilli(now).atZone(Landing.ZONE).toLocalDate()) time
        else at.format(DateTimeFormatter.ofPattern("EEEE", Locale.US)) + " at " + time
    }

    /** "Saturday, December 12". */
    fun dayName(ymd: String): String = runCatching {
        LocalDate.parse(ymd).format(DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US))
    }.getOrDefault(ymd)
}
