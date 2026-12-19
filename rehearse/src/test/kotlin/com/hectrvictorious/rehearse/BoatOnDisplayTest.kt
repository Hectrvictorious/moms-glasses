package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.boat.BoatDay
import com.hectrvictorious.rehearse.boat.BoatNow
import com.hectrvictorious.rehearse.boat.FamilyNews
import com.hectrvictorious.rehearse.boat.Sealer
import com.hectrvictorious.rehearse.glasses.ListWindow
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.LayoutNode
import com.macedonga.visor.kit.protocol.LayoutType
import com.macedonga.visor.kit.testing.FakeVisor
import java.time.LocalDate
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The boat in its own window against FakeVisor: the next boat each way in amber, the cars and the trips on them, a
 * swipe for the later boats and back, a pinch that looks for news, and back on the glasses that closes it.
 */
@OptIn(KitInternal::class)
class BoatOnDisplayTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val said: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val fake = FakeVisor()
    private var visor: Visor? = null

    // Friday, December 18, 2026, 2:05 PM in Maine.
    private val now = LocalDate.of(2026, 12, 18).atTime(14, 5).atZone(BoatNow.ET).toInstant().toEpochMilli()
    private val days = MutableStateFlow(BoatDay(null, null, linked = false, checked = now))
    private val looks = AtomicInteger()
    private val forced = AtomicInteger()

    private val window = BoatOnDisplay({ visor }, days, { force ->
        looks.incrementAndGet()
        if (force) forced.incrementAndGet()
    }, scope, { said += it }, clock = { now })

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

    private fun shown(): List<String> = fake.display.layout.value?.root?.let(::texts).orEmpty().map { it.text.orEmpty() }

    /** The boats' times: the amber lines. */
    private fun times(): List<String> = fake.display.layout.value?.root?.let(::texts).orEmpty().filter { it.color?.id == ListWindow.AMBER }.map { it.text.orEmpty() }

    private suspend fun until(what: String, ms: Long = 5_000, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + ms
        while (!ok()) {
            if (System.currentTimeMillis() > end) fail("$what. The window: ${shown()}. Said: $said")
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
        fail("$action didn't $what: ${shown()}")
    }

    @Test
    fun theNextBoatEachWayAndTheLaterOnesASwipeAway() = runBlocking {
        connect()
        window.show()
        until("the boats") { times().size == 2 }
        assertEquals(listOf("2:15 PM · in 10m · be there", "3:00 PM · in 55m"), times())
        assertEquals("Swan's Island Boat", shown()[0])
        assertEquals("Friday · Winter schedule", shown()[1])
        assertEquals(listOf("From Swan's Island", "From Bass Harbor"), shown().filter { it.startsWith("From ") })
        assertTrue(shown().toString(), shown().contains("Link the boat app for the cars."))
        assertTrue(window.showing.value)
        gesture(InputSource.BAND, InputAction.NAV_DOWN, "show the later boats") { times().firstOrNull()?.startsWith("3:45 PM") == true }
        assertEquals(listOf("3:45 PM · in 1h 40m", "4:30 PM · in 2h 25m"), times())
        assertEquals("Later boats · swipe back for the next", shown()[1])
        gesture(InputSource.TOUCHPAD, InputAction.NAV_UP, "come back to the next ones") { times().firstOrNull()?.startsWith("2:15 PM") == true }
    }

    @Test
    fun theCarsAndTripsComeWhenTheyComeAndAPinchLooksForNews() = runBlocking {
        connect()
        window.show()
        until("the boats") { times().size == 2 }
        val k = Sealer()
        val news = FamilyNews.read(
            k.key,
            listOf(
                k.seal("x", """{"date":"2026-12-18","rows":[{"sec":"bh","t":900,"truck":25,"cars":2}],"at":$now}""", ts = now),
                k.seal("t", """{"tid":"a","date":"2026-12-18","from":"bh","t":900,"who":"Josh","car":true,"at":$now}""", ts = now),
                k.seal("b", """{"boat":"philbrook","src":"auto","at":$now}""", ts = now),
            ),
        )
        days.value = BoatDay(null, news, linked = true, checked = now)
        until("the cars on the 3:00") { shown().contains("2/4 cars · Filling up · 25′ of truck · Planned · Josh") }
        assertEquals("Friday · Winter schedule · the Philbrook", shown()[1])
        assertFalse(shown().contains("Link the boat app for the cars."))
        val before = forced.get()
        gesture(InputSource.BAND, InputAction.SELECT, "look for news") { forced.get() > before }
        assertTrue(looks.get() >= 2)
    }

    @Test
    fun backOnTheGlassesClosesItAndCloseTakesItOff() = runBlocking {
        connect()
        window.show()
        until("the boats") { times().size == 2 }
        fake.display.back()
        until("off the Display") { !window.showing.value }
        window.show()
        until("on again") { times().size == 2 && window.showing.value }
        window.close()
        assertFalse(window.showing.value)
        assertEquals(null, fake.display.layout.value)
    }
}
