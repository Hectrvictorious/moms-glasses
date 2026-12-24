package com.hectrvictorious.rehearse

import com.hectrvictorious.rehearse.glasses.Picture
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.LayoutNode
import com.macedonga.visor.kit.protocol.LayoutType
import com.macedonga.visor.kit.testing.FakeVisor
import java.util.concurrent.CopyOnWriteArrayList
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

/** Claude's words and pictures in their own window against FakeVisor: shown, replaced, paged with a swipe, closed by back or by Claude. */
@OptIn(KitInternal::class)
class ClaudeOnDisplayTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val said: MutableList<String> = CopyOnWriteArrayList()
    private val fake = FakeVisor()
    private var visor: Visor? = null
    private val window = ClaudeOnDisplay({ visor }, { p -> "data:image/jpeg;base64,AAAA".takeIf { "broken" !in p.url } }, scope) { said += it }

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

    private fun images(node: LayoutNode? = fake.display.layout.value?.root): List<String> =
        if (node == null) emptyList() else (if (node.type == LayoutType.IMAGE) listOf(node.url.orEmpty()) else emptyList()) + node.children.flatMap { images(it) }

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
        assertEquals(1, window.words("To: My Love, in Spanish", "Para: Mi Amor"))
        assertEquals(listOf("To: My Love, in Spanish", "Para: Mi Amor"), shown())
        assertTrue(window.showing.value)
        window.words("", "Te quiero")
        assertEquals(listOf("Te quiero"), shown())
        assertTrue(window.showing.value)
        fake.display.back()
        until("back closes it") { !window.showing.value }
        window.words("", "Te quiero")
        window.close()
        assertFalse(window.showing.value)
        assertEquals(null, fake.display.layout.value)
        assertFalse("the words stay out of the log", said.any { "quiero" in it || "Amor" in it })
    }

    @Test
    fun aSwipeTurnsThePage() = runBlocking {
        visor = Visor.connect(fake.dispatcher, fake.caller)
        val pages = window.words("", (1..20).joinToString("\n") { "Step $it" })
        assertEquals(3, pages)
        swipe(InputAction.NAV_DOWN) { "Step 10" in shown() }
        swipe(InputAction.NAV_UP) { "Step 1" in shown() }
    }

    @Test
    fun picturesShowTheFirstThatLoadsAndTheRestASwipeAway() = runBlocking {
        visor = Visor.connect(fake.dispatcher, fake.caller)
        val found = listOf("broken1", "puffin", "broken2", "colony").map { Picture("https://example.org/$it", it, "Wikipedia") }
        assertEquals(listOf("puffin", "broken2", "colony"), window.pictures(found).map { it.title })
        assertEquals(listOf("puffin", "Wikipedia · 1 of 3 · swipe for more"), shown())
        assertTrue(images().single().startsWith("data:image/jpeg"))
        swipe(InputAction.NAV_RIGHT) { "broken2" in shown() || "colony" in shown() }
        swipe(InputAction.NAV_RIGHT) { "colony" in shown() }
        assertEquals(1, images().size)
        assertTrue(runCatching { window.pictures(found.take(1)) }.exceptionOrNull()?.message == "none of the pictures loaded")
    }

    @Test
    fun withoutTheGlassesItSaysWhy() = runBlocking {
        val x = runCatching { window.words("", "Hola") }.exceptionOrNull()
        assertEquals("The glasses aren't connected", x?.message)
        assertFalse(window.showing.value)
    }
}
