package com.hectrvictorious.rehearse.mom

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mom's phone played here: her messages sealed as Super Twila seals them, on a pretend ntfy. */
@OptIn(ExperimentalCoroutinesApi::class)
class MomLinkTest {
    private val code = MomCode.parse("ST1:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4v")!!

    private class PretendNtfy : Relay {
        val sent = mutableListOf<Pair<String, String>>()
        var status = 200
        val held = mutableListOf<NtfyEvent>()
        val live = MutableSharedFlow<NtfyEvent>(replay = 64)
        val files = mutableMapOf<String, ByteArray>()
        override suspend fun send(topic: String, body: String): Int = status.also { sent += topic to body }
        override suspend fun read(topic: String, since: String) = held.toList()

        // As ntfy does: what came after [since], then what comes. A stream taken again misses nothing.
        override fun stream(topic: String, since: String): Flow<NtfyEvent> = flow {
            var after = live.replayCache.none { it.id == since }
            live.collect { e -> if (after) emit(e) else after = e.id == since }
        }
        override suspend fun fetch(url: String) = files[url]
    }

    private var n = 0
    private fun her(json: String) = NtfyEvent("e${++n}", T0 / 1000, "message", Sealing.seal(code.key, Sealing.UP, json))
    private fun TestScope.link(ntfy: PretendNtfy): MomLink {
        var id = 0
        return MomLink(code, ntfy, backgroundScope, now = { T0 + testScheduler.currentTime }, newId = { "a${++id}" })
    }

    private fun PretendNtfy.asks() = sent.map { (topic, body) ->
        assertEquals(code.down, topic)
        MomAsk.read(Sealing.open(code.key, Sealing.DOWN, body)!!)!!
    }

    @Test
    fun anAskIsSealedForHerPhoneAndHerAnswerFindsIt() = runTest {
        val ntfy = PretendNtfy()
        val link = link(ntfy)
        assertEquals("a1", link.ask(Act.BOOST_UP))
        assertEquals(listOf(MomAsk("a1", T0, Act.BOOST_UP)), ntfy.asks())
        assertEquals(listOf(Answer("a1", Act.BOOST_UP, T0)), link.state.value.answers)
        runCurrent()
        ntfy.live.emit(her("""{"kind":"done","t":5,"ask":"a1","ok":true,"words":"Voice boost is now +1."}"""))
        // An answer to an ask made elsewhere, such as his page, isn't this app's to show.
        ntfy.live.emit(her("""{"kind":"done","t":6,"ask":"zz","ok":true,"words":"Sent the latest."}"""))
        runCurrent()
        assertEquals(listOf(Answer("a1", Act.BOOST_UP, T0, true, "Voice boost is now +1.")), link.state.value.answers)
    }

    @Test
    fun aNewAiKeyGoesSealedAndOnlyHerAnswerStays() = runTest {
        val ntfy = PretendNtfy()
        val link = link(ntfy)
        val key = "sk-ant-api03-" + "k".repeat(80)
        // Not a Claude key: nothing is sent.
        assertNull(link.newAiKey("hello"))
        assertTrue(ntfy.sent.isEmpty())
        assertEquals("a1", link.newAiKey("  $key\n"))
        assertEquals(listOf(MomAsk("a1", T0, Act.AI_KEY, text = key)), ntfy.asks())
        assertTrue(ntfy.sent.none { key in it.second })
        runCurrent()
        ntfy.live.emit(her("""{"kind":"done","t":5,"ask":"a1","ok":true,"words":"Her phone took the key ending kkkk."}"""))
        runCurrent()
        assertEquals(listOf(Answer("a1", Act.AI_KEY, T0, true, "Her phone took the key ending kkkk.")), link.state.value.answers)
        assertTrue(key !in link.state.value.toString())
    }

    @Test
    fun herTopicIsListenedToOnlyAWhileAfterAnAsk() = runTest {
        val ntfy = PretendNtfy()
        val link = link(ntfy)
        link.ask(Act.CHECK)
        runCurrent()
        assertEquals(1, ntfy.live.subscriptionCount.value)
        advanceTimeBy(MomLink.QUICK_MS + 1_000)
        runCurrent()
        assertEquals(0, ntfy.live.subscriptionCount.value)
    }

    @Test
    fun anAskNtfyRefusesSaysSo() = runTest {
        val ntfy = PretendNtfy().apply { status = 403 }
        val link = link(ntfy)
        link.ask(Act.RECONNECT)
        assertEquals(Answer("a1", Act.RECONNECT, T0, false, "Couldn't send it: ntfy.sh answered 403."), link.state.value.answers.single())
        runCurrent()
        assertEquals(0, ntfy.live.subscriptionCount.value)
    }

    @Test
    fun theNewestReportStandsAndHerLogComesWhole() = runTest {
        val ntfy = PretendNtfy()
        val link = link(ntfy)
        ntfy.held += her("""{"kind":"status","t":10,"link":"off","app":"1.1.0"}""")
        ntfy.held += her("""{"kind":"status","t":5,"link":"connected"}""")
        ntfy.held += her("""{"kind":"log","t":11,"ask":"L","part":2,"parts":2,"lines":["c"]}""")
        assertTrue(link.refresh())
        assertNull(link.state.value.log)
        ntfy.held += her("""{"kind":"log","t":11,"ask":"L","part":1,"parts":2,"lines":["a","b"]}""")
        assertTrue(link.refresh())
        assertEquals("off", link.state.value.report?.link)
        assertEquals(listOf("a", "b", "c"), link.state.value.log)
        // Something not sealed with her key is nothing.
        ntfy.held += NtfyEvent("x", 0, "message", Sealing.seal(ByteArray(32), Sealing.UP, """{"kind":"status","t":99,"link":"none"}"""))
        link.refresh()
        assertEquals("off", link.state.value.report?.link)
    }

    @Test
    fun aLookShowsHerNewestPictureAndTapsCarryIt() = runTest {
        val ntfy = PretendNtfy()
        val link = link(ntfy)
        link.startLook()
        assertEquals("a1", link.state.value.look?.key)
        assertEquals(Act.SCREEN_START, ntfy.asks().single().act)
        runCurrent()
        ntfy.live.emit(her("""{"kind":"done","t":1,"ask":"a1","ok":true,"words":"Looking at her screen."}"""))
        runCurrent()
        assertEquals("Looking at her screen.", link.state.value.look?.words)

        fun picture(v: String, n: Int, url: String): NtfyEvent {
            val note = FrameNote(v, n, 40, T0, 320, 640, "com.android.settings")
            ntfy.files[url] = Sealing.sealBytes(code.key, Sealing.FRAME, Picture.plain(note, byteArrayOf(n.toByte())))
            return NtfyEvent("p$url", T0 / 1000, "message", null, "f$n.bin", url)
        }
        ntfy.live.emit(picture("a1", 2, "u2"))
        runCurrent()
        assertEquals(2, link.state.value.look?.note?.n)
        assertEquals("", link.state.value.look?.words)
        // An older picture, and one from another look, don't replace it.
        ntfy.live.emit(picture("a1", 1, "u1"))
        runCurrent()
        ntfy.live.emit(picture("other", 9, "u9"))
        runCurrent()
        assertEquals(2, link.state.value.look?.note?.n)

        // A tap carries the picture it was made on; a key doesn't.
        link.hand(Act.SCREEN_TAP, x = 0.25, y = 0.5, hold = false)
        link.hand(Act.SCREEN_KEY, text = "back", anchored = false)
        val (tap, key) = ntfy.asks().takeLast(2)
        assertEquals(MomAsk("a2", T0, Act.SCREEN_TAP, 0.25, 0.5, hold = false, visit = "a1", frame = 2), tap)
        assertEquals(MomAsk("a3", T0, Act.SCREEN_KEY, text = "back"), key)
        // Hands are answered only when they didn't go: by the picture, and in what happened.
        assertEquals(listOf("a1"), link.state.value.answers.map { it.id })
        ntfy.live.emit(her("""{"kind":"done","t":2,"ask":"a2","ok":false,"words":"Her screen changed before that arrived."}"""))
        runCurrent()
        assertEquals("Her screen changed before that arrived.", link.state.value.look?.words)
        assertEquals(Answer("a2", Act.SCREEN_TAP, T0, false, "Her screen changed before that arrived."), link.state.value.answers.first { it.id == "a2" })

        // Once a minute, "still looking".
        link.stillLooking()
        advanceTimeBy(MomLink.STILL_MS)
        link.stillLooking()
        assertEquals(listOf(Act.SCREEN_STILL), ntfy.asks().drop(3).map { it.act })

        // Her phone ends it, and says why.
        ntfy.live.emit(her("""{"kind":"screen_end","t":3,"ask":"a1","words":"The look ended after 40 pictures."}"""))
        runCurrent()
        assertNull(link.state.value.look)
        assertEquals("The look ended after 40 pictures.", link.state.value.answers.first { it.id == "a1-end" }.words)
    }

    @Test
    fun aLookForAPageOpensItOnceHerScreenShows() = runTest {
        val ntfy = PretendNtfy()
        val link = link(ntfy)
        link.startLook("access")
        runCurrent()
        assertEquals(listOf(Act.SCREEN_START), ntfy.asks().map { it.act })
        repeat(2) { n ->
            val note = FrameNote("a1", n + 1, 40, T0, 320, 640, "home")
            ntfy.files["u$n"] = Sealing.sealBytes(code.key, Sealing.FRAME, Picture.plain(note, byteArrayOf(1)))
            ntfy.live.emit(NtfyEvent("p$n", T0 / 1000, "message", null, "f${n + 1}.bin", "u$n"))
            runCurrent()
        }
        assertEquals(MomAsk("a2", T0, Act.SCREEN_OPEN, text = "access"), ntfy.asks().last())
        assertEquals(2, ntfy.sent.size)
    }

    @Test
    fun aLookHerPhoneCantStartEnds() = runTest {
        val ntfy = PretendNtfy()
        val link = link(ntfy)
        link.startLook()
        runCurrent()
        ntfy.live.emit(her("""{"kind":"done","t":1,"ask":"a1","ok":false,"words":"The screen helper is turned off in her phone's Accessibility settings."}"""))
        runCurrent()
        assertNull(link.state.value.look)
        assertEquals(false, link.state.value.answers.single().ok)
        // Stopping it then sends nothing.
        link.stopLook()
        assertEquals(1, ntfy.sent.size)
    }

    private companion object {
        const val T0 = 1_797_400_000_000L
    }
}
