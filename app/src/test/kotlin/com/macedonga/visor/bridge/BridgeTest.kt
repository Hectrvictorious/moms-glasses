package com.macedonga.visor.bridge

import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.TtsPath
import com.macedonga.visor.phone.VoiceDay
import com.macedonga.visor.settings.Need
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The bridge's sealing, hello, rules and timing; the vectors are the page's own (bridge/test/vectors.json). */
class BridgeTest {

    private val dec = Base64.getUrlDecoder()
    private val key = dec.decode("AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8")
    private val nonce = dec.decode("oKGio6Slpqeoqaqr")

    @Test
    fun sealsAsThePageDoes() {
        val ask = "{\"id\":\"a1\",\"t\":1765400000000,\"act\":\"check\"}"
        val sealed = "AaChoqOkpaanqKmqq506FUln8SDeU0er8XNY-u9HmmwkoodyXKw-FrZTiRRiplR93cxKNl40vnkbwrWXaQj9cM5pyfBlnPzY"
        assertEquals(sealed, Seal.seal(key, Seal.DOWN, ask, nonce))
        assertEquals(ask, Seal.open(key, Seal.DOWN, sealed))
    }

    @Test
    fun opensNothingElse() {
        val sealed = Seal.seal(key, Seal.UP, "hello")
        assertEquals("hello", Seal.open(key, Seal.UP, sealed))
        // A report played back as an ask, another key, a changed byte, rubbish.
        assertNull(Seal.open(key, Seal.DOWN, sealed))
        assertNull(Seal.open(ByteArray(32), Seal.UP, sealed))
        val bytes = dec.decode(sealed).also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertNull(Seal.open(key, Seal.UP, Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)))
        assertNull(Seal.open(key, Seal.UP, "not sealed"))
        assertNotEquals(Seal.seal(key, Seal.UP, "same"), Seal.seal(key, Seal.UP, "same"))
    }

    @Test
    fun sealsAPictureAsThePageOpensIt() {
        val note = FrameNote("a1", 1, 80, 1765400000000, 2, 4, "com.android.settings")
        val plain = framePlain(note, dec.decode("_9j_4AAQSkZJRv_Z"))
        val enc = Base64.getUrlEncoder().withoutPadding()
        assertEquals(
            "AAAAVHsidiI6ImExIiwibiI6MSwibWF4Ijo4MCwidCI6MTc2NTQwMDAwMDAwMCwidyI6MiwiaCI6NCwiYXBwIjoiY29tLmFuZHJvaWQuc2V0dGluZ3Miff_Y_-AAEEpGSUb_2Q",
            enc.encodeToString(plain),
        )
        val sealed = Seal.sealBytes(key, Seal.FRAME, plain, nonce)
        assertEquals(
            "AaChoqOkpaanqKmqq-YYfHk-6XSdWEfm4iVW4rBSlmg8sNojFL40HrZTiQEj6EdwyZoWYw1vrDT4OUqv2zA5fHpO8nJce2onfMUA9ZKOnuYAXYuFjpCQkHHr4L_fuX_CyqKyuwcRrcF6sYoH0sbC1HI4Y76_RILxhOUY3E_xifZ6",
            enc.encodeToString(sealed),
        )
        assertTrue(Seal.openBytes(key, Seal.FRAME, sealed)!!.contentEquals(plain))
        assertNull(Seal.openBytes(key, Seal.UP, sealed))
        assertNull(Seal.openBytes(ByteArray(32), Seal.FRAME, sealed))
    }

    @Test
    fun saysHelloAsThePageExpects() {
        val ec = KeyFactory.getInstance("EC")
        val page = ec.generatePrivate(PKCS8EncodedKeySpec(dec.decode("MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQgxg9ZbSnXBsvplApWpvBAPYxnPQwRAtE2t-GOKJB1IHyhRANCAARo9xICDhyEYZSmr7OOTGEnCJEEtdCbA8ghuNfDX8FW6p8aLpbA1CoYUn3A5L0zrRiEGsWUGqt56NQo3RcJo73s")))
        val pageSpki = dec.decode("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEaPcSAg4chGGUpq-zjkxhJwiRBLXQmwPIIbjXw1_BVuqfGi6WwNQqGFJ9wOS9M60YhBrFlBqreejUKN0XCaO97A")
        val phone = ec.generatePrivate(PKCS8EncodedKeySpec(dec.decode("MIGHAgEAMBMGByqGSM49AgEGCCqGSM49AwEHBG0wawIBAQQghVsyOtOCu03BOxxXdiBQ-vqRLOL7oGGoJqkDYEj-2-KhRANCAATLDrQ0ZBaYB2BOHJd9wyzCefyuM6QtfpZUC-nAH37j5bE_NTc6ySk_3F7DotoF1PFB0QMiWCwJdM3vgH_cz4Fz")))
        val phoneSpki = dec.decode("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEyw60NGQWmAdgThyXfcMswnn8rjOkLX6WVAvpwB9-4-WxPzU3OskpP9xew6LaBdTxQdEDIlgsCXTN74B_3M-Bcw")
        val note = "{\"code\":\"ST1:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4v\",\"phone\":\"SM-F741U\",\"app\":\"1.1.0\",\"t\":1765400000000}"
        val hello = "H1.MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEyw60NGQWmAdgThyXfcMswnn8rjOkLX6WVAvpwB9-4-WxPzU3OskpP9xew6LaBdTxQdEDIlgsCXTN74B_3M-Bcw.AaChoqOkpaanqKmqqx32Ia7tjadyCFD8VSrxHXn6Lq5mOmOulJexsPmLfn5Zve1EB_SFsXHRBXz-A6WA8PonVKg-odjfde1aF9B0qovA5SQBNTcqCpLF460VhNcYkIriLfiHLvPFWmB-aaq7lenTMkYzIb9pHbxOUArzeb0roQ14fPN0GqoaFWYO3Ioxq33DNqgiETUvLAMBY0s2DjB6"
        assertEquals(hello, Hello.makeWith(pageSpki, note, phone, phoneSpki, nonce))
        assertEquals(note, Hello.open(page, hello))
        // A fresh throwaway key each time, and the page still opens it.
        assertEquals(note, Hello.open(page, Hello.make(pageSpki, note)))
        assertTrue(Hello.topic(pageSpki).matches(Regex("st[0-9a-f]{32}h")))
    }

    @Test
    fun readsThePageKeyOrNothing() {
        val spki = dec.decode("MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEaPcSAg4chGGUpq-zjkxhJwiRBLXQmwPIIbjXw1_BVuqfGi6WwNQqGFJ9wOS9M60YhBrFlBqreejUKN0XCaO97A")
        val text = "STK1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(spki)
        assertTrue(Hello.joshKey(text)!!.contentEquals(spki))
        assertNull(Hello.joshKey(""))
        assertNull(Hello.joshKey(null))
        assertNull(Hello.joshKey("STK1:AAAA"))
        val rsa = KeyPairGenerator.getInstance("RSA").apply { initialize(1024) }.generateKeyPair().public.encoded
        assertNull(Hello.joshKey("STK1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(rsa)))
        val other = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        assertNull(Hello.open(other.private, Hello.make(spki, "for the page only")))
    }

    @Test
    fun readsAKeyForEachOfJoshsPages() {
        fun text(spki: ByteArray) = "STK1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(spki)
        val gen = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val phone = gen.generateKeyPair().public.encoded
        val pc = gen.generateKeyPair().public.encoded
        // As the build hands them over (commas), and as the file holds them (lines), with a repeat and a bad one.
        val keys = Hello.joshKeys("${text(phone)},${text(pc)}\n${text(phone)}\nSTK1:AAAA")
        assertEquals(2, keys.size)
        assertTrue(keys[0].contentEquals(phone) && keys[1].contentEquals(pc))
        assertTrue(Hello.topic(keys[0]) != Hello.topic(keys[1]))
        assertTrue(Hello.joshKeys("").isEmpty() && Hello.joshKeys(null).isEmpty())
    }

    @Test
    fun codeRoundTrips() {
        val code = BridgeCode.fresh()
        val back = BridgeCode.parse(code.text())!!
        assertTrue(back.key.contentEquals(code.key))
        assertEquals(code.up, back.up)
        assertEquals(code.down, back.down)
        assertTrue(code.up.matches(Regex("st[0-9a-f]{32}u")))
        val fixed = BridgeCode.parse("ST1:AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8gISIjJCUmJygpKissLS4v")!!
        assertEquals("st000102030405060708090a0b0c0d0e0fu", fixed.up)
        assertNull(BridgeCode.parse("ST1:AAEC"))
        assertNull(BridgeCode.parse("nope"))
        assertNull(BridgeCode.parse(null))
    }

    @Test
    fun judgesAsks() {
        val now = 10_000_000L
        fun ask(act: String = Acts.CHECK, t: Long = now, id: String = "x") = Ask(id, t, act)
        assertEquals(BridgeRules.Verdict.RUN, BridgeRules.judge(ask(), now, emptySet()))
        assertEquals(BridgeRules.Verdict.UNKNOWN, BridgeRules.judge(ask(act = "wipe"), now, emptySet()))
        assertEquals(BridgeRules.Verdict.SEEN, BridgeRules.judge(ask(), now, setOf("x")))
        assertEquals(BridgeRules.Verdict.STALE, BridgeRules.judge(ask(t = now - BridgeRules.MAX_AGE_MS - 1), now, emptySet()))
        assertEquals(BridgeRules.Verdict.RUN, BridgeRules.judge(ask(t = now - BridgeRules.MAX_AGE_MS + 1_000), now, emptySet()))
        assertEquals(BridgeRules.Verdict.AHEAD, BridgeRules.judge(ask(t = now + BridgeRules.MAX_AHEAD_MS + 1), now, emptySet()))
        // A tap on her screen goes stale sooner than other asks.
        val late = now - BridgeRules.MAX_HANDS_AGE_MS - 1
        assertEquals(BridgeRules.Verdict.STALE, BridgeRules.judge(ask(act = Acts.SCREEN_TAP, t = late), now, emptySet()))
        assertEquals(BridgeRules.Verdict.RUN, BridgeRules.judge(ask(act = Acts.SCREEN_START, t = late), now, emptySet()))
        assertEquals(BridgeRules.Verdict.RUN, BridgeRules.judge(ask(act = Acts.SCREEN_STILL), now, emptySet()))
        assertEquals(BridgeRules.Verdict.RUN, BridgeRules.judge(ask(act = Acts.AI_KEY), now, emptySet()))
    }

    @Test
    fun takesOnlyAClaudeKey() {
        val key = "sk-ant-api03-" + "a".repeat(80)
        assertEquals(key, BridgeRules.claudeKey("  $key\n"))
        assertEquals(null, BridgeRules.claudeKey(null))
        assertEquals(null, BridgeRules.claudeKey(""))
        assertEquals(null, BridgeRules.claudeKey("sk-proj-" + "a".repeat(80)))
        assertEquals(null, BridgeRules.claudeKey("sk-ant-short"))
        assertEquals(null, BridgeRules.claudeKey("sk-ant-api03-" + "a".repeat(40) + " " + "b".repeat(40)))
    }

    @Test
    fun sharesTheGlassesNotHer() {
        val lines = listOf(
            "10:00:00.000  Keep it on: starting conversation focus",
            "10:00:01.000  Assistant: question \"what is the weather\"",
            "10:00:02.000  Phone: calling Josh at 207-555-0100",
            "10:00:03.000  Link: connected [READY]",
            "10:00:04.000  Charging: true (40%)",
            "10:00:05.000  Message from service 15, type 2, 40 bytes",
            "10:00:06.000  Hearing: focus on",
            "10:00:07.000  Media: imported 3 photos",
            "10:00:08.000  Bridge: Josh asked to check on the glasses",
        )
        assertEquals(
            listOf(lines[0], lines[3], lines[4], lines[6], lines[8]),
            BridgeRules.shared(lines),
        )
    }

    @Test
    fun splitsTheLogSmallEnoughForNtfy() {
        val lines = (1..300).map { "10:00:00.000  Keep it on: line $it, " + "x".repeat(60) }
        val parts = BridgeRules.parts(lines)
        assertEquals(lines, parts.flatten())
        val report = Report(kind = Report.LOG, t = 1, ask = "a", lines = parts.maxBy { it.sumOf(String::length) }, part = 1, parts = parts.size)
        val sealed = Seal.seal(key, Seal.UP, bridgeJson.encodeToString(Report.serializer(), report))
        assertTrue("sealed part is ${sealed.length} bytes", sealed.length < 4_096)
        assertEquals(listOf(listOf("x".repeat(2_400))), BridgeRules.parts(listOf("x".repeat(5_000))))
    }

    @Test
    fun theFullestReportFitsNtfy() {
        val report = Report(
            kind = Report.STATUS, t = 1_797_400_000_000, app = "1.10.10", link = "connecting", linkedAt = 1_797_400_000_000, bluetooth = false, worn = false, focus = "paused", keep = "switched_off",
            boost = -2, battery = 100, charging = false, phone = 100, newer = "1.10.11", installs = false, install = "x".repeat(200),
            calls = "calls,contacts,history", sound = "headset", callTrouble = "several_numbers", callTroubleAt = 1_797_400_000_000, ai = "ready",
            background = "restricted", model = "x".repeat(40), style = "standard", allAround = "offered", voice = VoiceDay(200, 100, 100, 100, 45, "offline", 1_797_400_000_000), wake = "x".repeat(60),
            settings = "assistant,voice,search,keep", needs = Need.entries.joinToString(",") { it.name.lowercase() },
            lines = List(8) { "10:00:00.000  " + "x".repeat(186) },
        )
        val sealed = Seal.seal(key, Seal.UP, bridgeJson.encodeToString(Report.serializer(), report))
        assertTrue("sealed report is ${sealed.length} bytes", sealed.length < 4_096)
    }

    @Test
    fun setsHerSettingsRight() {
        val old = AssistantConfig(enabled = false, webSearch = false, tts = TtsPath.GLASSES, apiKey = "k")
        assertEquals(listOf("assistant", "voice", "search", "keep"), Readiness.settings(old, keepOn = false))
        val ready = Readiness.ready(old)
        assertEquals(emptyList<String>(), Readiness.settings(ready, keepOn = true))
        assertEquals("k", ready.apiKey)
        // A cloud voice chosen by hand stays, and a new install starts out right.
        assertEquals(TtsPath.CLOUD, Readiness.ready(old.copy(tts = TtsPath.CLOUD)).tts)
        assertEquals(emptyList<String>(), Readiness.settings(AssistantConfig(), keepOn = true))
    }

    @Test
    fun aTapIsJudgedByTheScreenAroundIt() {
        val before = ByteArray(16 * 32) { 200.toByte() }
        // A notification across the top: the screen as a whole changed, but not where he tapped in the middle.
        val banner = before.copyOf().also { for (i in 0 until 16 * 4) it[i] = 40 }
        assertTrue(ScreenVisit.differs(before, banner))
        assertTrue(!ScreenVisit.differsNear(before, banner, 0.5, 0.5))
        assertTrue(ScreenVisit.differsNear(before, banner, 0.5, 0.05))
        // A dialog over the spot: changed.
        val dialog = before.copyOf().also { for (row in 14..18) for (col in 4..11) it[row * 16 + col] = 90 }
        assertTrue(ScreenVisit.differsNear(before, dialog, 0.5, 0.5))
        assertTrue(!ScreenVisit.differsNear(before, before.copyOf(), 0.5, 0.5))
    }

    @Test
    fun reportsChangesOnceSettledTroubleAtOnceAndAHeartbeat() {
        val r = Reporter()
        var t = 1_000_000L
        fun status(focus: String = "on", keep: String = "on", battery: Int = 80) =
            Report(kind = Report.STATUS, t = t, link = "connected", worn = true, focus = focus, keep = keep, battery = battery)
        fun due(report: Report) = r.due(report, t).also { if (it) r.sent(report, t) }

        assertTrue("the first goes at once", due(status()))
        t += 5_000
        assertTrue("nothing new", !due(status()))
        // A pause that clears within the settle time is never sent.
        t += Reporter.GAP_MS + 1_000
        assertTrue(!due(status(focus = "paused", keep = "after_unused")))
        t += 10_000
        assertTrue(!due(status()))
        // A change that holds goes once settled.
        t += 1_000
        assertTrue(!due(status(focus = "off", keep = "no_link")))
        t += Reporter.SETTLE_MS
        assertTrue(due(status(focus = "off", keep = "no_link")))
        // Trouble goes at once, but no more than one a minute.
        t += 1_000
        assertTrue(!due(status(focus = "off", keep = "refused")))
        t += Reporter.TROUBLE_GAP_MS
        assertTrue(due(status(focus = "off", keep = "refused")))
        t += 1_000
        assertTrue(!due(status(focus = "off", keep = "retrying")))
        // Battery: within a band nothing, across one a report.
        t += Reporter.GAP_MS
        assertTrue(!due(status(focus = "off", keep = "refused", battery = 79)))
        t += Reporter.SETTLE_MS
        assertTrue(!due(status(focus = "off", keep = "refused", battery = 50)))
        assertTrue(!due(status(focus = "off", keep = "refused", battery = 19)))
        t += Reporter.SETTLE_MS
        assertTrue(due(status(focus = "off", keep = "refused", battery = 19)))
        // Quiet for an hour: a heartbeat.
        t += Reporter.HEARTBEAT_MS
        assertTrue(due(status(focus = "off", keep = "refused", battery = 19)))
        // An install that didn't go is a change too.
        t += Reporter.GAP_MS
        val failed = status(focus = "off", keep = "refused", battery = 19).copy(install = "The update didn't install: her phone is short of space.")
        assertTrue(!due(failed))
        t += Reporter.SETTLE_MS
        assertTrue(due(failed))
    }
}
