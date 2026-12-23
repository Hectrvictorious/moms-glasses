package com.macedonga.visor.phone

import com.macedonga.visor.core.assistant.ChatLine
import com.macedonga.visor.core.assistant.Conversation
import com.macedonga.visor.core.assistant.PhoneChat
import com.macedonga.visor.core.assistant.StoredText
import com.macedonga.visor.core.assistant.messagesRead
import com.macedonga.visor.core.assistant.soundsVisual
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What she asks most: which questions need the camera, and her messages, new and already seen. */
class HerQuestionsTest {

    @Test
    fun readingWhatSheSeesTakesAPhoto() {
        for (s in listOf(
            "What does this say?", "What does that say", "What does it say?", "Read this for me", "Read me this", "Read the label",
            "Read me the menu", "What am I looking at?", "What\u2019s this?", "What does the sign say", "Is this a weed?",
            "Look at this", "Read my mail", "What's the expiration date", "Read the text on this box",
        )) assertTrue(s, soundsVisual(s))
    }

    @Test
    fun otherQuestionsDoNotWaitForThePhoto() {
        for (s in listOf(
            "Look up the library hours", "Read the news", "Read me the news", "Read my messages", "Read the last text", "Read the text from Josh",
            "Did you see any missed calls", "Read my new messages", "Read the weather forecast", "What time is it", "Look for a recipe",
            "Read me my texts", "Check the calendar", "It seems cold", "Text Josh I'm fine",
        )) assertFalse(s, soundsVisual(s))
    }

    private val now = System.currentTimeMillis()

    private fun new(vararg lines: String) =
        lines.map { PhoneChat(Conversation(it, "Josh Greene", "Messages"), false, listOf(ChatLine("Josh Greene", it, now)), true) }

    private fun messages(texts: List<StoredText>?, chats: List<PhoneChat>?, from: String = "") = messagesRead(chats, texts, from)

    @Test
    fun aTextAlreadySeenIsStillRead() {
        val r = messages(listOf(StoredText("Josh Greene", "Dinner at six", now, false)), new())
        assertFalse(r.isError)
        assertTrue(r.text, "Josh Greene: Dinner at six" in r.text && "likely seen already" in r.text)
        assertFalse(r.text, "New, in" in r.text)
        // Said as a clock is read aloud here, not 18:02.
        assertTrue(r.text, Regex("\\d:\\d\\d [AP]M").containsMatchIn(r.text))
    }

    @Test
    fun aNewTextIsReadOnce() {
        val r = messages(listOf(StoredText("Josh Greene", "Dinner at six", now, false), StoredText("Ruth", "Thank you", now, false)), new("Dinner at six"))
        assertEquals(r.text, 1, Regex("Dinner at six").findAll(r.text).count())
        assertTrue(r.text, "Ruth: Thank you" in r.text)
    }

    @Test
    fun noMessagesAndNotAllowedAreToldApart() {
        assertEquals("No messages found.", messages(emptyList(), new()).text)
        assertEquals("No messages from Ruth found.", messages(emptyList(), new(), "Ruth").text)
        val part = messages(null, new())
        assertFalse(part.isError)
        assertTrue(part.text, "Josh can turn on Text messages" in part.text)
        val none = messages(null, null)
        assertTrue(none.isError)
        assertTrue(none.text, "Notification access" in none.text && "Visor" !in none.text)
    }
}
