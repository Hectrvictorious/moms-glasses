package com.macedonga.visor.phone

import com.macedonga.visor.core.assistant.CallAsk
import com.macedonga.visor.core.assistant.ChatLine
import com.macedonga.visor.core.assistant.Conversation
import com.macedonga.visor.core.assistant.Dialed
import com.macedonga.visor.core.assistant.Handset
import com.macedonga.visor.core.assistant.HandsetDone
import com.macedonga.visor.core.assistant.HandsetTools
import com.macedonga.visor.core.assistant.Messaging
import com.macedonga.visor.core.assistant.PhoneChat
import com.macedonga.visor.core.assistant.StoredText
import com.macedonga.visor.core.assistant.soundsVisual
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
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

    private class Told(val texts: List<StoredText>?) : Handset {
        override suspend fun call(who: String, kind: String, whatsApp: Boolean) = no
        override suspend fun dial(ask: CallAsk) = Dialed(Dialed.Outcome.FAILED)
        override suspend fun text(who: String, kind: String, message: String) = no
        override suspend fun texts(from: String) = texts?.filter { from.isEmpty() || it.who.contains(from, true) }
        override suspend fun recentCalls(count: Int, missed: Boolean) = no
        override suspend fun findPhone(stop: Boolean) = no
        override suspend fun location() = no
        override suspend fun weather(town: String) = no
        override fun status() = no
        override suspend fun calendar(from: Int, days: Int) = no

        private val no get() = HandsetDone("no", failed = true)
    }

    private inner class Chats(vararg lines: String) : Messaging {
        private val all = lines.map { PhoneChat(Conversation(it, "Josh Greene", "Messages"), false, listOf(ChatLine("Josh Greene", it, now)), true) }
        override fun lastAnnounced(): Conversation? = null
        override fun reply(conversation: Conversation, text: String): String? = null
        override fun chats() = all
    }

    private fun messages(texts: List<StoredText>?, chats: Messaging?, from: String = "") = runBlocking {
        checkNotNull(HandsetTools(Told(texts)) { chats }.run("messages", JSONObject().put("from", from))).first
    }

    @Test
    fun aTextAlreadySeenIsStillRead() {
        val r = messages(listOf(StoredText("Josh Greene", "Dinner at six", now, false)), Chats())
        assertFalse(r.isError)
        assertTrue(r.text, "Josh Greene: Dinner at six" in r.text && "likely seen already" in r.text)
        assertFalse(r.text, "New, in" in r.text)
        // Said as a clock is read aloud here, not 18:02.
        assertTrue(r.text, Regex("\\d:\\d\\d [AP]M").containsMatchIn(r.text))
    }

    @Test
    fun aNewTextIsReadOnce() {
        val r = messages(listOf(StoredText("Josh Greene", "Dinner at six", now, false), StoredText("Ruth", "Thank you", now, false)), Chats("Dinner at six"))
        assertEquals(r.text, 1, Regex("Dinner at six").findAll(r.text).count())
        assertTrue(r.text, "Ruth: Thank you" in r.text)
    }

    @Test
    fun noMessagesAndNotAllowedAreToldApart() {
        assertEquals("No messages found.", messages(emptyList(), Chats()).text)
        assertEquals("No messages from Ruth found.", messages(emptyList(), Chats(), "Ruth").text)
        val part = messages(null, Chats())
        assertFalse(part.isError)
        assertTrue(part.text, "Josh can turn on Text messages" in part.text)
        val none = messages(null, null)
        assertTrue(none.isError)
        assertTrue(none.text, "Notification access" in none.text && "Visor" !in none.text)
    }
}
