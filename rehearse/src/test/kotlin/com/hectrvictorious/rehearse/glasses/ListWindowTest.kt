package com.hectrvictorious.rehearse.glasses

import com.hectrvictorious.rehearse.landing.Item
import com.hectrvictorious.rehearse.landing.OneThing
import com.hectrvictorious.rehearse.landing.Today
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.LayoutNode
import com.macedonga.visor.kit.protocol.LayoutType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The list's own window, as drawn: its lines in the phone's order, the mark, and what four rows at a time show. */
@OptIn(KitInternal::class)
class ListWindowTest {
    private fun item(key: String, title: String, done: Boolean = false, time: String = "", tickable: Boolean = true) =
        Item(key, title, time, "", done, tickable)

    private val today = Today(
        date = "2026-12-18",
        isToday = true,
        name = "A day for small steps.",
        items = listOf(
            item("i/t1", "Coffee", done = true, time = "8:30 AM"),
            item("i/t2", "Walk the dog", time = "3:00 PM"),
            item("i/t3", "Draft Sunday's sermon outline", time = "1:00 PM"),
            item("i/t4", "Staff call", time = "11:00 AM", tickable = false),
            item("i/t5", "Keyboard practice", time = "Evening"),
        ),
        reminders = listOf(item("r/R1", "Call the plumbing supply", done = true, time = "10:30 AM"), item("r/R3", "Return the library books")),
        one = OneThing("Draft Sunday's sermon outline", "Open last week's notes", "25", "i/t3", false),
        asOf = "",
    )

    private fun texts(node: LayoutNode): List<LayoutNode> =
        (if (node.type == LayoutType.TEXT) listOf(node) else emptyList()) + node.children.flatMap(::texts)

    private fun drawn(view: ListView) = texts(ListWindow.layout(view).root)

    @Test
    fun theLinesComeInThePhonesOrderTheOneThingFirst() {
        assertEquals(
            listOf("Draft Sunday's sermon outline", "Call the plumbing supply", "Return the library books", "Coffee", "Walk the dog", "Keyboard practice"),
            ListWindow.lines(today).map { it.title },
        )
    }

    @Test
    fun theMarkStartsOnTheFirstLineNotDoneAndStaysWithItsLine() {
        val view = ListWindow.view(ListDay(today, 0), key = null, was = -1)
        assertEquals("Draft Sunday's sermon outline", view.marked?.title)
        val second = ListWindow.view(ListDay(today, 0), key = "r/R3", was = 0)
        assertEquals(2, second.mark)
        // A new edition without that line: the mark stays where it was.
        val without = today.copy(reminders = today.reminders.take(1))
        assertEquals(2, ListWindow.view(ListDay(without, 0), key = "r/R3", was = 2).mark)
        // Everything done: the first line.
        val done = today.copy(items = today.items.map { it.copy(done = true) }, reminders = today.reminders.map { it.copy(done = true) })
        assertEquals(0, ListWindow.view(ListDay(done, 0), key = null, was = -1).mark)
    }

    @Test
    fun fourRowsAtATimeOneAboveTheMark() {
        val lines = ListWindow.lines(today)
        fun at(mark: Int) = ListWindow.shown(ListView(today, lines, mark, 0))
        assertEquals(0 until 4, at(0))
        assertEquals(0 until 4, at(1))
        assertEquals(1 until 5, at(2))
        assertEquals(2 until 6, at(3))
        assertEquals(2 until 6, at(5))
    }

    @Test
    fun theWindowSaysWhereHeIsAndWhatAPinchDoes() {
        val view = ListWindow.view(ListDay(today, 2), key = null, was = -1)
        val shown = drawn(view)
        assertEquals("Today, Friday, December 18", shown[0].text)
        assertEquals("4 to go · 1 of 6", shown[1].text)
        assertEquals("2 taps wait on the phone for a connection.", shown[2].text)
        val amber = shown.single { it.color?.id == ListWindow.AMBER }
        assertEquals("Draft Sunday's sermon outline", amber.text)
        assertEquals("The one thing · 1:00 PM · Pinch to check off", shown[shown.indexOf(amber) + 1].text)
        // A line already done is grey, and its row says it's a reminder.
        assertEquals("secondary", shown.first { it.text == "Call the plumbing supply" }.color?.id)
        assertTrue(shown.any { it.text == "Reminder · 10:30 AM" })

        val onDone = drawn(ListWindow.view(ListDay(today, 0), key = "r/R1", was = 0))
        val marked = onDone.single { it.color?.id == ListWindow.AMBER }
        assertEquals("Reminder · 10:30 AM · Done · pinch to undo", onDone[onDone.indexOf(marked) + 1].text)
    }

    @Test
    fun yesterdaysListAndAnEmptyDaySaySo() {
        val yesterday = drawn(ListWindow.view(ListDay(today.copy(isToday = false), 0), null, -1))
        assertEquals("Friday, December 18", yesterday[0].text)
        assertEquals("Yesterday's list · 4 to go · 1 of 6", yesterday[1].text)
        val empty = drawn(ListWindow.view(ListDay(today.copy(items = emptyList(), reminders = emptyList(), one = null), 0), null, -1))
        assertEquals(listOf("Today, Friday, December 18", "Nothing to check off today."), empty.map { it.text })
    }
}
