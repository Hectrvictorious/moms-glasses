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
        assertEquals(CallAsk("911"), parsed("Call 911!"))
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
