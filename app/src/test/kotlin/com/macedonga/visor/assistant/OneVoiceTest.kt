package com.macedonga.visor.assistant

import com.macedonga.visor.core.assistant.OneVoice
import com.macedonga.visor.core.assistant.Overtaken
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OneVoiceTest {
    private var newest = "one"
    private var now = 1_000L
    private val log = mutableListOf<String>()
    private val voice = OneVoice({ newest }, { log += it }, { now })

    @Test fun `two answers never overlap`() = runBlocking {
        val heard = mutableListOf<String>()
        val go = CompletableDeferred<Unit>()
        val first = async { voice.stream("one", 100) { heard += "one starts"; go.await(); heard += "one ends" } }
        yield()
        newest = "two"
        val second = async { voice.stream("two", 100) { heard += "two starts" } }
        yield()
        assertEquals(listOf("one starts"), heard)
        go.complete(Unit)
        first.await()
        second.await()
        assertEquals(listOf("one starts", "one ends", "two starts"), heard)
    }

    @Test fun `an answer to an older question is not spoken`() = runBlocking {
        newest = "two"
        var spoken = false
        val error = runCatching { voice.stream("one", 100) { spoken = true } }.exceptionOrNull()
        assertTrue(error is Overtaken)
        assertFalse(spoken)
    }

    @Test fun `the microphone hearing the answer is told from a question after it`() = runBlocking {
        voice.own("one", 100) { }
        assertTrue(voice.speaking)
        assertTrue(voice.spokeAt(now + 5_000))
        now += 10_000
        assertFalse(voice.speaking)
        assertFalse(voice.spokeAt(now))
    }

    @Test fun `the log names the voice and never the words`() = runBlocking {
        voice.own("one", 100) { }
        voice.stream("one", 2_000) { }
        assertTrue(log.any { "glasses' own was given" in it })
        assertTrue(log.any { "may still be speaking" in it })
    }
}
