package com.macedonga.visor.assistant

import com.macedonga.visor.core.assistant.ModelRefused
import com.macedonga.visor.core.assistant.Refusal
import com.macedonga.visor.core.assistant.Trouble
import com.macedonga.visor.core.assistant.passing
import com.macedonga.visor.core.assistant.troubleOf
import com.macedonga.visor.core.assistant.troubleWords
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceMomentsTest {
    @Test fun `each failure has its own reason`() {
        assertEquals(Trouble.OFFLINE, troubleOf(UnknownHostException("api.anthropic.com")))
        assertEquals(Trouble.OFFLINE, troubleOf(SocketTimeoutException("failed to connect to api.anthropic.com after 5000ms")))
        assertEquals(Trouble.SLOW, troubleOf(SocketTimeoutException("Read timed out")))
        assertEquals(Trouble.SLOW, troubleOf(SocketTimeoutException("timeout")))
        assertEquals(Trouble.KEY, troubleOf(ModelRefused(401, "invalid x-api-key", Refusal.KEY)))
        assertEquals(Trouble.CREDIT, troubleOf(ModelRefused(400, "credit balance is too low", Refusal.CREDIT)))
        assertEquals(Trouble.BUSY, troubleOf(ModelRefused(529, "Overloaded", null)))
        assertEquals(Trouble.OTHER, troubleOf(IllegalStateException("the model gave an empty answer")))
        assertEquals(Trouble.NO_MODEL, troubleOf(IllegalStateException("no API key is set"), hasModel = false))
    }

    @Test fun `only what may pass is asked again`() {
        assertTrue(passing(IOException("unexpected end of stream")))
        assertTrue(passing(ModelRefused(503, "", null)))
        assertFalse(passing(SocketTimeoutException("Read timed out")))
        assertFalse(passing(ModelRefused(401, "", Refusal.KEY)))
        assertFalse(passing(ModelRefused(429, "", Refusal.LIMIT)))
        assertFalse(passing(IllegalStateException("empty")))
    }

    @Test fun `the one who is helped is told what still works`() {
        for (t in listOf(Trouble.OFFLINE, Trouble.KEY, Trouble.CREDIT)) assertTrue("call Josh" in troubleWords(t, own = false))
        for (t in Trouble.entries) assertFalse("call Josh" in troubleWords(t, own = true))
    }
}
