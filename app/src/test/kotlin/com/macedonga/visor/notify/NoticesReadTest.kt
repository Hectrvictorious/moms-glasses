package com.macedonga.visor.notify

import com.macedonga.visor.core.assistant.Notice
import com.macedonga.visor.core.assistant.asksNotifications
import com.macedonga.visor.core.assistant.noticesRead
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoticesReadTest {
    private val now = System.currentTimeMillis()
    private val mail = Notice("Outlook", "Center report", "The numbers\nare in", now)
    private val chat = Notice("Messages", "Sarah", "Sarah: Dinner at six", now - 1)
    private val sync = Notice("OneSync", "Synced", "3 files", now, quiet = true)

    @Test
    fun everyAppIsRead() {
        val told = noticesRead(listOf(mail, chat, sync), "")
        assertFalse(told.isError)
        assertTrue(told.text, told.text.startsWith("2 on the phone now"))
        assertTrue(told.text, "Center report: The numbers are in" in told.text && "Dinner at six" in told.text)
        assertTrue(told.text, "3 files" !in told.text && "from: OneSync" in told.text)
    }

    @Test
    fun oneAppByName() {
        val told = noticesRead(listOf(mail, chat, sync), "onesync").text
        assertTrue(told, "3 files" in told && "Outlook" !in told)
        assertEquals("No notifications from Gmail on the phone now.", noticesRead(listOf(mail), "Gmail").text)
    }

    @Test
    fun noneAndNoAccess() {
        assertEquals("No notifications on the phone now.", noticesRead(emptyList(), "").text)
        assertTrue(noticesRead(null, "").isError)
        assertTrue("Josh can turn on Notification access" in noticesRead(null, "").text)
        assertTrue("Tell the wearer to turn on Notification access" in noticesRead(null, "", own = true).text)
        val many = noticesRead(List(20) { mail }, "").text
        assertTrue(many, "20 on the phone now" in many && "5 older ones are not listed." in many)
    }

    @Test
    fun askedForInWords() {
        for (said in listOf("Read my notifications", "read the notifications that came through", "Do I have any new notifications?", "check my phone's alerts"))
            assertTrue(said, asksNotifications(said))
        for (said in listOf("read this sign", "what am I looking at", "read my messages")) assertFalse(said, asksNotifications(said))
    }
}
