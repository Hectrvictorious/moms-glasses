package com.hectrvictorious.rehearse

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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Claude's words in their own window against FakeVisor: shown, replaced, paged with a swipe, closed by back or by Claude. */
@OptIn(KitInternal::class)
class TextOnDisplayTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val said: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val fake = FakeVisor()
    private var visor: Visor? = null
    private val window = TextOnDisplay({ visor }, scope) { said += it }

    @After
    fun done() {
        runBlocking { runCatching { window.close() } }
        visor?.close()
        fake.close()
        scope.cancel()
    }

    private fun texts(node: LayoutNode): List<String> =
        (if (node.type == LayoutType.TEXT) listOf(node.text.orEmpty()) else emptyList()) + node.children.flatMap(::texts)

    private fun shown(): List<String> = fake.display.layout.value?.root?.let(::texts).orEmpty()

    private suspend fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok()) {
            if (System.currentTimeMillis() > end) fail("$what. The window: ${shown()}. Said: $said")
            delay(20)
        }
    }

    /** A swipe, again until the window shows [then]: the swipes are heard a moment after the window shows. */
    private suspend fun swipe(action: InputAction, then: () -> Boolean) {
        repeat(10) {
            fake.glasses.input(InputSource.BAND, action)
            val end = System.currentTimeMillis() + 500
            while (System.currentTimeMillis() < end) {
                if (then()) return
                delay(20)
            }
        }
        fail("$action didn't turn the page: ${shown()}")
    }

    @Test
    fun wordsShowAreReplacedAndClose() = runBlocking {
        visor = Visor.connect(fake.dispatcher, fake.caller)
        assertEquals(1, window.show("To: My Love, in Spanish", "Para: Mi Amor"))
        assertEquals(listOf("To: My Love, in Spanish", "Para: Mi Amor"), shown())
        assertTrue(window.showing.value)
        window.show("", "Te quiero")
        assertEquals(listOf("Te quiero"), shown())
        assertTrue(window.showing.value)
        fake.display.back()
        until("back closes it") { !window.showing.value }
        window.show("", "Te quiero")
        window.close()
        assertFalse(window.showing.value)
        assertEquals(null, fake.display.layout.value)
        assertFalse("the words stay out of the log", said.any { "quiero" in it || "Amor" in it })
    }

    @Test
    fun aSwipeTurnsThePage() = runBlocking {
        visor = Visor.connect(fake.dispatcher, fake.caller)
        val pages = window.show("", (1..20).joinToString("\n") { "Step $it" })
        assertEquals(3, pages)
        swipe(InputAction.NAV_DOWN) { "Step 10" in shown() }
        swipe(InputAction.NAV_UP) { "Step 1" in shown() }
    }

    @Test
    fun withoutTheGlassesItSaysWhy() = runBlocking {
        val x = runCatching { window.show("", "Hola") }.exceptionOrNull()
        assertEquals("Visor isn't connected", x?.message)
        assertFalse(window.showing.value)
    }
}
