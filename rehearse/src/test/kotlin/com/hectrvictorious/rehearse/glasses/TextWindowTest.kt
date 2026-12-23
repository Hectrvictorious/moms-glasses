package com.hectrvictorious.rehearse.glasses

import com.macedonga.visor.kit.protocol.LayoutNode
import com.macedonga.visor.kit.protocol.LayoutStyle
import com.macedonga.visor.kit.protocol.LayoutType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Claude's words as the Display gets them: a few large on one page, more in pages with none lost. */
class TextWindowTest {
    private fun texts(page: TextPage): List<LayoutNode> {
        fun all(n: LayoutNode): List<LayoutNode> = (if (n.type == LayoutType.TEXT) listOf(n) else emptyList()) + n.children.flatMap(::all)
        return all(TextWindow.layout(page).root)
    }

    @Test
    fun aFewWordsAreLargeOnOnePage() {
        val page = TextWindow.pages("To: My Love, in Spanish", "Para: Mi Amor").single()
        assertTrue(page.large)
        assertEquals(listOf("To: My Love, in Spanish", "Para: Mi Amor"), texts(page).map { it.text })
        assertEquals(LayoutStyle.HEADING, texts(page)[1].style)
        assertEquals(listOf("Para: Mi Amor"), texts(TextWindow.pages("", " Para:  Mi Amor\n\n").single()).map { it.text })
    }

    @Test
    fun moreComesInPagesWithNoWordLost() {
        val text = (1..12).joinToString("\n") { p -> (1..25).joinToString(" ") { "w$p-$it" } }
        val pages = TextWindow.pages("", text)
        assertTrue(pages.size > 3)
        assertFalse(pages.any { it.large })
        assertEquals(text.split(Regex("\\s+")), pages.flatMap { it.lines }.flatMap { it.split(' ') })
        assertTrue(pages.all { p -> p.lines.none(String::isEmpty) })
        assertEquals("1 of ${pages.size} · swipe for more", texts(pages[0]).last().text)
    }

    @Test
    fun aLongWordIsNotLargeAndNothingIsNoPage() {
        assertFalse(TextWindow.pages("", "Donaudampfschifffahrtsgesellschaft").single().large)
        assertEquals(emptyList<TextPage>(), TextWindow.pages("Title", " \n "))
    }
}
