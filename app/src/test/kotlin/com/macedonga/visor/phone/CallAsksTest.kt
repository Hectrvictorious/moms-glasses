package com.macedonga.visor.phone

import com.macedonga.visor.core.assistant.CallAsk
import com.macedonga.visor.core.assistant.CallAsks
import com.macedonga.visor.core.assistant.Dialed
import com.macedonga.visor.core.assistant.Dialed.Outcome
import com.macedonga.visor.core.assistant.callWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallAsksTest {
    private fun parsed(said: String) = CallAsks.parse(said)

    @Test
    fun theWaysSheMightAsk() {
        assertEquals(CallAsk("josh"), parsed("Call Josh."))
        assertEquals(CallAsk("josh"), parsed("Hey Meta, call Josh"))
        assertEquals(CallAsk("josh"), parsed("hey meta call josh please"))
        assertEquals(CallAsk("josh"), parsed("Can you call Josh for me?"))
        assertEquals(CallAsk("josh"), parsed("Could you please phone Josh"))
        assertEquals(CallAsk("josh"), parsed("ring Josh now"))
        assertEquals(CallAsk("josh"), parsed("Give Josh a call"))
        assertEquals(CallAsk("josh"), parsed("Make a phone call to Josh"))
        assertEquals(CallAsk("josh"), parsed("call Josh back"))
        assertEquals(CallAsk("josh greene"), parsed("Call Josh Greene."))
        assertEquals(CallAsk("my son"), parsed("Call my son"))
        assertEquals(CallAsk("dr smith"), parsed("Call Dr. Smith"))
        assertEquals(CallAsk("home"), parsed("Call home"))
    }

    @Test
    fun herWakeWordAloneIsNoQuestion() {
        val wake = listOf("Super Twila")
        for (s in listOf("Super Twila", "super twyla.", "Supertwila!", "Super Tweela")) assertTrue(s, CallAsks.isWake(s, wake))
        for (s in listOf("", "Super Bowl", "Super Twila, call Josh", "What time is it?", "Twila")) assertFalse(s, CallAsks.isWake(s, wake))
        assertFalse(CallAsks.isWake("Super Twila", emptyList()))
    }

    @Test
    fun herOwnWakeWordFirst() {
        // Her glasses wake on "Super Twila", and the phone hears it as the start of what she says.
        val wake = listOf("Super Twila")
        assertEquals(CallAsk("josh"), CallAsks.parse("Super Twila, call Josh.", wake))
        assertEquals(CallAsk("josh"), CallAsks.parse("Super Twila, can you call Josh please", wake))
        assertEquals(CallAsk("josh"), CallAsks.parse("Super Twila, I want to call Josh", wake))
        assertEquals(CallAsk("my son"), CallAsks.parse("Super Twila call my son", wake))
        assertEquals(CallAsk("josh", "home"), CallAsks.parse("super twila call josh at home", wake))
        assertEquals(CallAsk("", back = true), CallAsks.parse("Super Twila, call them back", wake))
        assertEquals(CallAsk("", emergency = true), CallAsks.parse("Super Twila call the police", wake))
        // The phone's recogniser spells it its own way; enrolled as one word, it's heard as two, and the other way round.
        assertEquals(CallAsk("josh"), CallAsks.parse("super twyla call josh", wake))
        assertEquals(CallAsk("josh"), CallAsks.parse("Super Tweela, call Josh", wake))
        assertEquals(CallAsk("josh"), CallAsks.parse("supertwila call josh", wake))
        assertEquals(CallAsk("josh"), CallAsks.parse("Super Twila call Josh", listOf("SuperTwyla")))
        assertEquals(CallAsk("josh"), CallAsks.parse("Hey Claude, call Josh", listOf("Hey Claude")))
        // Without it, as before; a phrase like a call word doesn't swallow the call.
        assertEquals(CallAsk("josh"), CallAsks.parse("call Josh", wake))
        assertEquals(CallAsk("josh"), CallAsks.parse("call Josh", listOf("Carl")))
        // Only her phrase is passed over, and only at the start.
        assertNull(CallAsks.parse("Super Twila call Josh"))
        assertNull(CallAsks.parse("Super Bowl, call Josh", wake))
        assertNull(CallAsks.parse("Super Twila, what's the weather", wake))
        assertNull(CallAsks.parse("I don't want to call Josh", wake))
        assertNull(CallAsks.parse("Super Twila", wake))
        // "Which one?" answered after it, and a call given up.
        val several = Dialed(Outcome.SEVERAL_PEOPLE, "josh", listOf("Josh Greene", "Josh Smith"))
        assertEquals(CallAsk("Josh Smith"), CallAsks.followUp("Super Twila, Josh Smith", CallAsk("josh"), several, wake))
        assertTrue(CallAsks.cancels("Super Twila, never mind", wake))
        assertFalse(CallAsks.cancels("Super Twila, never mind"))
    }

    @Test
    fun heySuperTwilaRingJosh() {
        val wake = listOf("Super Twila")
        for (said in listOf(
            "Hey Supertwila - Ring Josh", "Hey Super Twila, ring Josh.", "hey super twyla ring josh", "Hi Super Twila ring Josh please",
            "OK Super Twila, can you ring Josh", "Hey, Super Twila — ring Josh", "Super Twila, Super Twila, ring Josh",
            "Hey Super Twila, hey Super Twila, call Josh", "Twila, ring Josh", "hey twila ring josh", "Hey super tequila, ring Josh",
            "Hey Super Twila, bring Josh", "Super Twila, wring Josh", "Super Twila, ring Josh, ring Josh", "Super Twila, give Josh a ring",
        )) {
            assertEquals(said, CallAsk("josh"), CallAsks.parse(said, wake))
        }
        assertEquals(CallAsk("my son"), CallAsks.parse("Hey Super Twila, ring my son", wake))
        assertEquals(CallAsk("", back = true), CallAsks.parse("Hey Super Twila, ring them back", wake))
        // Not calls, however they start.
        for (said in listOf(
            "Hey Super Twila", "Hey Super Twila, what's the weather", "Hey Super Twila, bring me my glasses", "Super Twila, ring my phone",
            "Super Twila, bring the car around", "Hey Super Bowl, ring Josh", "Super Twila, ring the doorbell and tell Josh",
        )) {
            assertNull(said, CallAsks.parse(said, wake))
        }
        assertTrue(CallAsks.isWake("Hey Super Twila", wake))
        assertTrue(CallAsks.isWake("Hey, Supertwila.", wake))
    }

    @Test
    fun herPhoneIsLost() {
        val wake = listOf("Super Twila")
        for (said in listOf(
            "Hey Supertwila, I seem to have lost my phone", "Hey Supertwila find my phone", "Find my phone.", "Where's my phone?",
            "Super Twila, I can't find my phone", "I can't seem to find my phone anywhere", "Oh dear, I've misplaced my phone again",
            "Where did I put my phone?", "I don't know where my phone is", "I don't remember where I put my phone",
            "Have you seen my phone?", "My phone is missing", "My phone seems to have disappeared", "I think I lost my phone",
            "Could you help me find my phone?", "I'm looking for my phone", "I've lost my cell phone, can you help me find it?",
            "Ring my phone", "Call my phone", "Can you make my phone ring", "Where could my phone be", "Where on earth is that phone",
            "I seem to have lost my phone. I can't find it.", "Do you know where my phone is?", "What did I do with my phone",
            "Where did my phone go", "I set my phone down somewhere", "My phone's missing", "Where has my phone gotten to",
        )) {
            assertTrue(said, CallAsks.lostPhone(said, wake))
            assertNull(said, CallAsks.parse(said, wake))
        }
        for (said in listOf(
            "", "Super Twila", "I lost my phone charger", "Josh lost his phone", "I found my phone", "What do I do if I lose my phone?",
            "I lost my phone yesterday but Josh found it", "How do I find my phone number?", "What's my phone's battery",
            "Call my phone company", "Is my phone on silent", "I've lost my glasses", "Where is Josh?", "Call Josh",
            "Read me what's on my phone", "I don't want to lose my phone",
        )) {
            assertFalse(said, CallAsks.lostPhone(said, wake))
        }
    }

    @Test
    fun askedForLessDirectly() {
        val wake = listOf("Super Twila")
        for (said in listOf(
            "Super Twila, I'd like to talk to Josh", "Hey Super Twila, could I speak with Josh please", "I want to talk to Josh",
            "I was wondering if you could call Josh", "Do you think you could ring Josh for me?", "Can you get Josh on the phone",
            "I need to get hold of Josh", "Would you be able to call Josh", "Well, I think I'd like to call Josh now",
        )) {
            assertEquals(said, CallAsk("josh"), CallAsks.parse(said, wake))
        }
        // Only hints, or not a call: the model asks.
        for (said in listOf(
            "I haven't heard from Josh in a while", "I talked to Josh",
            "I want to talk about the weather", "I'd like to speak to someone",
        )) {
            assertNull(said, CallAsks.parse(said, wake))
        }
    }

    @Test
    fun withMoreAfterTheName() {
        val wake = listOf("Super Twila")
        for ((said, name) in listOf(
            "Super Twila, ring Josh, I fell" to "josh", "call Josh, I need help" to "josh", "ring Josh for me would you" to "josh",
            "Super Twila, call Josh Greene, I can't get up" to "josh greene", "call Josh it's an emergency right now please hurry" to "josh",
            "call my son I need him to come over here" to "my son",
        )) {
            val ask = CallAsks.parse(said, wake)
            assertEquals(said, name, ask?.let { CallAsks.nameOnly(it.who) ?: it.who })
        }
        for (said in listOf(
            "hey ring Josh", "hello, ring Josh", "get me Josh", "I should call Josh", "I need Josh", "ring ring Josh", "I fell, call Josh", "help, ring Josh", "Super Twila, I better call Josh",
        )) {
            assertEquals(said, CallAsk("josh"), CallAsks.parse(said, wake))
        }
        assertNull(CallAsks.nameOnly("josh greene"))
        for (name in listOf("uncle will", "dr quick", "will smith", "mary help", "dr right")) assertNull(name, CallAsks.nameOnly(name))
        assertEquals("josh", CallAsks.nameOnly("josh will you come over"))
        assertEquals("josh", CallAsks.nameOnly("josh help me"))
        for (said in listOf("I need milk", "get me a glass of water", "I need help with my glasses", "Call Josh and tell him I'm running late")) {
            assertNull(said, CallAsks.parse(said, wake))
        }
    }

    @Test
    fun kindsOfNumber() {
        assertEquals(CallAsk("josh", "mobile"), parsed("Call Josh on his cell"))
        assertEquals(CallAsk("josh", "mobile"), parsed("Call Josh's cell phone"))
        assertEquals(CallAsk("josh", "mobile"), parsed("call josh mobile"))
        assertEquals(CallAsk("josh", "home"), parsed("Call Josh at home"))
        assertEquals(CallAsk("josh", "work"), parsed("Call Josh at the office"))
        assertEquals(CallAsk("josh", "home"), parsed("Call Josh's home number"))
        assertEquals(CallAsk("josh", "farm"), parsed("Call Josh's farm number"))
        assertEquals(CallAsk("josh"), parsed("Call Josh's phone"))
        assertEquals(CallAsk("my sister", "home"), parsed("phone my sister at home"))
    }

    @Test
    fun numbersAsDigitsOrWords() {
        assertEquals(CallAsk("5551234"), parsed("Call 555-1234"))
        assertEquals(CallAsk("+12075551234"), parsed("Dial +1 207 555 1234"))
        assertEquals(CallAsk("5551234"), parsed("call five five five one two three four"))
        assertEquals(CallAsk("911", emergency = true), parsed("Call 911!"))
    }

    @Test
    fun whatsAppAndOtherApps() {
        assertEquals(CallAsk("anna", whatsApp = true), parsed("Call Anna on WhatsApp"))
        assertEquals(CallAsk("anna", whatsApp = true), parsed("make a WhatsApp call to Anna"))
        assertNull(parsed("Call Anna on FaceTime"))
        assertNull(parsed("call anna on video"))
    }

    @Test
    fun callingBack() {
        for (said in listOf("Call back", "call them back", "Call him back please", "Return the call", "return my missed call",
            "Call the last caller", "call back the last number", "call whoever just called me")) {
            assertEquals(said, CallAsk("", back = true), parsed(said))
        }
    }

    @Test
    fun emergencies() {
        assertEquals(CallAsk("", emergency = true), parsed("Call an ambulance"))
        assertEquals(CallAsk("", emergency = true), parsed("Hey Meta, call the police!"))
        assertEquals(CallAsk("911", emergency = true), parsed("call nine one one"))
        assertEquals(CallAsk("", emergency = true), parsed("get me an ambulance"))
        // With more after it, or before.
        for (said in listOf("Call an ambulance, I fell", "call the police someone is at the door", "help, call an ambulance", "I fell, call an ambulance please",
            "I need an ambulance", "send an ambulance", "Send me an ambulance please", "we need the police")) {
            assertEquals(said, CallAsk("", emergency = true), parsed(said))
        }
        assertEquals(CallAsk("911", emergency = true), parsed("Call 911, my husband fell"))
        assertEquals(CallAsk("911", emergency = true), parsed("call nine one one I can't get up"))
        for (said in listOf("I need the police station", "I need the police report", "get the fire department calendar", "I need help", "I fell yesterday", "Call the police station", "call my emergency contact", "call the police department")) {
            assertFalse(said, parsed(said)?.emergency == true)
        }
        for (said in listOf("Call the police, report a break-in", "I need the police, report a robbery")) {
            assertEquals(said, CallAsk("", emergency = true), parsed(said))
        }
    }

    @Test
    fun askedForWithHelpMe() {
        for (said in listOf("help me call Josh", "help me ring Josh", "can you help me call Josh?", "Super Twila, help me call Josh")) {
            assertEquals(said, "josh", CallAsks.parse(said, listOf("Super Twila"))?.who?.lowercase())
        }
    }

    @Test
    fun notCalls() {
        for (said in listOf(
            "", "Hey Meta", "call", "Call me Twila", "call me back later", "call it a day", "call it off", "Call a taxi",
            "What's the weather?", "Who called me?", "call my phone", "ring my phone", "call of duty", "call up",
            "Call Josh and tell him I'm running late", "call Josh to say hello", "what do you call a baby goat",
            "send a text to Josh", "phone a friend",
        )) {
            assertNull(said, parsed(said))
        }
    }

    @Test
    fun whichOneAfterSeveralPeople() {
        val ask = CallAsk("josh")
        val several = Dialed(Outcome.SEVERAL_PEOPLE, "josh", listOf("Josh Greene", "Josh Smith"))
        assertEquals(CallAsk("Josh Greene"), CallAsks.followUp("Josh Greene", ask, several))
        assertEquals(CallAsk("Josh Smith"), CallAsks.followUp("Smith", ask, several))
        assertEquals(CallAsk("Josh Smith"), CallAsks.followUp("the second one", ask, several))
        assertEquals(CallAsk("Josh Greene"), CallAsks.followUp("call Josh Greene please", ask, several))
        assertNull(CallAsks.followUp("What's the weather", ask, several))
        assertNull(CallAsks.followUp("Josh", ask, several))
    }

    @Test
    fun whichOneAfterSeveralNumbers() {
        val ask = CallAsk("josh")
        val several = Dialed(Outcome.SEVERAL_NUMBERS, "Josh Greene", listOf("mobile", "home"))
        assertEquals(CallAsk("Josh Greene", "mobile"), CallAsks.followUp("His cell", ask, several))
        assertEquals(CallAsk("Josh Greene", "home"), CallAsks.followUp("the home one", ask, several))
        assertEquals(CallAsk("Josh Greene", "home"), CallAsks.followUp("the last one", ask, several))
        assertNull(CallAsks.followUp("tomorrow", ask, several))
        // Nothing to choose from: no follow-up.
        assertNull(CallAsks.followUp("mobile", ask, Dialed(Outcome.SEVERAL_NUMBERS, "Josh Greene")))
    }

    @Test
    fun givingUp() {
        assertTrue(CallAsks.cancels("Never mind"))
        assertTrue(CallAsks.cancels("no thanks."))
        assertFalse(CallAsks.cancels("no, the second one"))
    }

    @Test
    fun plainWordsForHer() {
        val josh = CallAsk("josh")
        assertEquals("Calling Josh Greene.", callWords(Dialed(Outcome.CALLING, "Josh Greene"), josh))
        assertEquals(
            "Calling Josh Greene. Hold your phone to your ear, because your glasses aren't connected for calls.",
            callWords(Dialed(Outcome.CALLING, "Josh Greene", onPhone = true), josh),
        )
        assertEquals("I can't call 911 from your glasses. Please dial 911 on your phone.", callWords(Dialed(Outcome.EMERGENCY, "911"), CallAsk("", emergency = true)))
        assertEquals(
            "I couldn't find josh in your contacts. Say the name the way it's saved in your phone.",
            callWords(Dialed(Outcome.NOT_FOUND), josh),
        )
        assertEquals(
            "More than one contact matches josh: Josh Greene and Josh Smith. Which one?",
            callWords(Dialed(Outcome.SEVERAL_PEOPLE, choices = listOf("Josh Greene", "Josh Smith")), josh),
        )
        assertEquals(
            "Josh Greene has a mobile and a home number. Which one?",
            callWords(Dialed(Outcome.SEVERAL_NUMBERS, "Josh Greene", listOf("mobile", "home")), josh),
        )
        assertEquals(
            "I don't see a work number for Josh Greene. There's a mobile number. Which one?",
            callWords(Dialed(Outcome.NO_SUCH_NUMBER, "Josh Greene", listOf("mobile")), CallAsk("josh", "work")),
        )
        assertEquals("Super Twila isn't allowed to make calls yet. Josh can turn that on.", callWords(Dialed(Outcome.NO_CALLS), josh))
        // Every outcome has words, none of them about API keys or settings she can't find.
        for (outcome in Outcome.entries) {
            val words = callWords(Dialed(outcome, "Josh Greene", listOf("mobile", "home")), josh)
            assertTrue(outcome.name, words.isNotBlank() && "API" !in words && "Settings" !in words)
        }
    }
}
