package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.glasses.ListDay
import com.hectrvictorious.rehearse.glasses.ListWindow
import com.hectrvictorious.rehearse.landing.Item
import com.hectrvictorious.rehearse.landing.Today
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.LayoutNode
import com.macedonga.visor.kit.protocol.LayoutType
import com.macedonga.visor.kit.testing.FakeVisor
import java.util.Collections
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The Landing's list in its own window against FakeVisor: the first line not done in amber, a swipe moves the mark, a
 * pinch checks the line off (once, though heard twice; the band's own tap does nothing), the list follows The Landing,
 * and back closes it.
 */
@OptIn(KitInternal::class)
class LandingWindowTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val said: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val fake = FakeVisor()
    private var visor: Visor? = null
    @Volatile private var now = 1_000_000_000L

    private val today = Today(
        date = "2026-12-18",
        isToday = true,
        name = "",
        items = listOf(
            Item("i/t1", "Coffee", "8:30 AM", "", true, true),
            Item("i/t2", "Walk the dog", "3:00 PM", "", false, true),
            Item("i/t5", "Keyboard practice", "Evening", "", false, true),
        ),
        reminders = listOf(Item("r/R3", "Return the library books", "", "", false, true)),
        one = null,
        asOf = "",
    )
    private val days = MutableStateFlow<ListDay?>(ListDay(today, 0))
    private val ticks: MutableList<Pair<String, Boolean>> = Collections.synchronizedList(mutableListOf())

    // As the book does it: the tap shows on the page a moment later.
    private val window = LandingWindow({ visor }, days, { key, done ->
        ticks += key to done
        days.update { d ->
            d?.copy(today = d.today?.let { t ->
                t.copy(items = t.items.map { if (it.key == key) it.copy(done = done) else it }, reminders = t.reminders.map { if (it.key == key) it.copy(done = done) else it })
            })
        }
    }, scope, { said += it }, clock = { now }, waitingAfterMs = 1_000)

    @After
    fun done() {
        runBlocking { runCatching { window.close() } }
        visor?.close()
        fake.close()
        scope.cancel()
    }

    private suspend fun connect(): Visor = Visor.connect(fake.dispatcher, fake.caller).also { visor = it }

    private fun texts(node: LayoutNode): List<LayoutNode> =
        (if (node.type == LayoutType.TEXT) listOf(node) else emptyList()) + node.children.flatMap(::texts)

    private fun shown(): List<LayoutNode> = fake.display.layout.value?.root?.let(::texts).orEmpty()

    /** The line he's on: the amber one. */
    private fun amber(): String? = shown().firstOrNull { it.color?.id == ListWindow.AMBER }?.text

    /** What the marked line says a pinch does. */
    private fun hint(): String? = shown().let { s -> s.indexOfFirst { it.color?.id == ListWindow.AMBER }.takeIf { it >= 0 }?.let { s.getOrNull(it + 1)?.text } }

    private suspend fun until(what: String, ms: Long = 5_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > end) fail("$what. The window: ${shown().map { "${it.text} ${it.color?.id}" }}. Said: $said")
            delay(20)
        }
    }

    /** A gesture, again until the window shows [then]: the gestures are heard a moment after the window shows. */
    private suspend fun gesture(source: InputSource, action: InputAction, what: String, then: () -> Boolean) {
        repeat(10) {
            fake.glasses.input(source, action)
            val end = System.currentTimeMillis() + 500
            while (System.currentTimeMillis() < end) {
                if (then()) return
                delay(20)
            }
        }
        fail("$action didn't $what: ${shown().map { "${it.text} ${it.color?.id}" }}")
    }

    @Test
    fun theListInItsOwnWindowTheFirstLineNotDoneInAmber() = runBlocking {
        connect()
        window.show()
        until("the list") { amber() != null }
        assertEquals("Return the library books", amber())
        assertEquals("Reminder · Pinch to check off", hint())
        assertEquals("Today, Friday, December 18", shown().first().text)
        assertEquals("3 to go · 1 of 4", shown()[1].text)
        assertTrue(window.showing.value)
    }

    @Test
    fun aSwipeMovesTheMarkAndAPinchChecksTheLineOffOnce() = runBlocking {
        connect()
        window.show()
        until("the list") { amber() != null }
        gesture(InputSource.BAND, InputAction.NAV_DOWN, "move to Coffee") { amber() == "Coffee" }
        assertEquals("Done · pinch to undo", hint()?.substringAfter("8:30 AM · "))
        gesture(InputSource.BAND, InputAction.NAV_DOWN, "move to the dog") { amber() == "Walk the dog" }
        // The band's own tap comes for back too: it checks nothing off.
        fake.glasses.input(InputSource.BAND, InputAction.TAP)
        delay(200)
        assertEquals(emptyList<Pair<String, Boolean>>(), ticks.toList())
        // A pinch is the Display's select. Heard twice, it checks the line off once.
        fake.glasses.input(InputSource.BAND, InputAction.SELECT)
        fake.glasses.input(InputSource.BAND, InputAction.SELECT)
        until("the dog walked") { hint() == "3:00 PM · Done · pinch to undo" }
        delay(200)
        assertEquals(listOf("i/t2" to true), ticks.toList())
        assertEquals("2 to go · 3 of 4", shown()[1].text)
        // Another pinch, a moment later, puts it back.
        now += 1_000
        gesture(InputSource.TOUCHPAD, InputAction.SELECT, "put it back") { hint() == "3:00 PM · Pinch to check off" }
        assertEquals(listOf("i/t2" to true, "i/t2" to false), ticks.toList())
        gesture(InputSource.TOUCHPAD, InputAction.NAV_UP, "move back to Coffee") { amber() == "Coffee" }
    }

    @Test
    fun theListFollowsTheLandingAndTheMarkStaysOnItsLine() = runBlocking {
        connect()
        window.show()
        until("the list") { amber() == "Return the library books" }
        // Checked off by voice, and a new reminder above it.
        days.update { d ->
            d!!.copy(
                today = d.today!!.copy(reminders = listOf(Item("r/R9", "Email the deacons", "", "", false, true)) + d.today!!.reminders.map { it.copy(done = true) }),
                waiting = 1,
            )
        }
        until("the new line above, the mark where it was") { shown().any { it.text == "Email the deacons" } && hint() == "Reminder · Done · pinch to undo" }
        assertEquals("Return the library books", amber())
        // A tap on its way doesn't jolt the list: the window says it waits only once it has waited a while.
        val waits = "1 tap waits on the phone for a connection."
        assertFalse(shown().any { it.text == waits })
        until("the tap that waits, said") { shown().getOrNull(2)?.text == waits }
        days.update { it!!.copy(waiting = 0) }
        until("and gone when it has gone") { shown().none { it.text == waits } }
    }

    @Test
    fun backOnTheGlassesClosesItAndCloseTakesItOff() = runBlocking {
        connect()
        window.show()
        until("the list") { amber() != null }
        fake.display.back()
        until("off the Display") { !window.showing.value }
        window.show()
        until("on again") { amber() != null && window.showing.value }
        window.close()
        assertFalse(window.showing.value)
        assertEquals(null, fake.display.layout.value)
    }

    @Test
    fun withoutTheLandingItSaysSo() = runBlocking {
        connect()
        days.value = null
        val why = runCatching { window.show() }.exceptionOrNull()?.message
        assertEquals("The Landing isn't linked yet.", why)
        assertFalse(window.showing.value)
    }
}
