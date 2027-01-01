package com.macedonga.visor.testphone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.macedonga.visor.JOSH
import com.macedonga.visor.bridge.Bridge
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.CallAsks
import com.macedonga.visor.core.assistant.HandsetTools
import com.macedonga.visor.core.assistant.PhoneTools
import com.macedonga.visor.core.assistant.Provider
import com.macedonga.visor.core.assistant.callWords
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.mom.BluetoothNotice
import com.macedonga.visor.onboarded
import com.macedonga.visor.outside.KitWebApps
import com.macedonga.visor.phone.PhoneActions
import com.macedonga.visor.phone.PhoneLine
import com.macedonga.visor.phone.Podcasts
import com.macedonga.visor.phone.VoiceHealth
import com.macedonga.visor.settings.ownWakePhrases
import com.macedonga.visor.update.Updates
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.json.JSONObject

/**
 * Debug only: the test phone, driven over adb. Only the shell can send it (DUMP). Each action ends its name:
 *
 *     am broadcast -n com.hectrvictorious.momsglasses/com.macedonga.visor.testphone.TestPhoneReceiver -a test.KEY --es key STK1:...
 *     ... -a test.RELEASES --es url http://10.0.2.2:8001/latest.json
 *     ... -a test.UPDATE_TIMING --el tick 3000 --el away 20000
 *     ... -a test.UPDATE_GLASSES --ez away false
 *     ... -a test.START
 *     ... -a test.ONBOARDED
 *     ... -a test.GLASSES --es link off --ez worn false --es focus off --es keep not_worn --ei boost 1 --ei battery 15 --ez charging true
 *     ... -a test.WOKE --es phrases "Hey SuperTwyla,hey muse"
 *     ... -a test.CALL --es said "call Josh"
 *     ... -a test.TOOL --es name messages --es input "{}"
 *     ... -a test.PHONE --es name play_podcast --es input "{}" --es directory http://10.0.2.2:8001/podcasts.json
 *     ... -a test.WEB_LAUNCH --es origin https://hectrvictorious.github.io --es window landing --ez again false
 *     ... -a test.MODEL --es url http://10.0.2.2:8003/v1
 */
@AndroidEntryPoint
class TestPhoneReceiver : BroadcastReceiver() {
    @Inject lateinit var bridge: Bridge

    @Inject lateinit var updates: Updates

    @Inject lateinit var log: EventLog

    @Inject lateinit var line: PhoneLine

    @Inject lateinit var webApps: KitWebApps
    @Inject lateinit var phoneActions: PhoneActions
    @Inject lateinit var voiceHealth: VoiceHealth

    @Inject lateinit var assistant: AssistantConfigStore

    @Inject lateinit var voice: dagger.Lazy<Assistant>

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action?.substringAfterLast('.')) {
            "KEY" -> intent.getStringExtra("key")?.let {
                bridge.useTestKey(it)
                log.add("Test phone: page key set")
            }
            "RELEASES" -> intent.getStringExtra("url")?.let {
                updates.useTestReleases(it)
                log.add("Test phone: releases from $it")
            }
            // Josh's Glasses: its update ticks, and how long his glasses must be away before one installs, in milliseconds.
            "UPDATE_TIMING" -> {
                val tick = intent.getLongExtra("tick", 0)
                updates.useTestTiming(tick, intent.getLongExtra("away", 0))
                log.add("Test phone: update ticks every $tick ms")
            }
            // Josh's Glasses: his pretend glasses, away (off or not worn) or worn, as its updates see them.
            "UPDATE_GLASSES" -> {
                val away = intent.getBooleanExtra("away", true)
                updates.useTestGlasses(away)
                log.add("Test phone: the glasses are ${if (away) "away" else "worn"}, for updates")
            }
            // A pretend model, so her questions get an answer with no key.
            "MODEL" -> intent.getStringExtra("url")?.let { url ->
                assistant.update { it.copy(provider = Provider.OPENAI_COMPATIBLE, baseUrl = url, model = "pretend") }
                log.add("Test phone: questions go to $url")
            }
            // The glasses woke, and gave the wake phrases they listen for.
            "WOKE" -> voiceHealth.woke(intent.getStringExtra("phrases").orEmpty().split(','))
            "START" -> context.startForegroundService(Intent(context, TestPhoneService::class.java))
            // As on her phone, set up long ago: the app opens on its home screen.
            "ONBOARDED" -> {
                onboarded(context)
                log.add("Test phone: set up")
            }
            "GLASSES" -> {
                val glasses = TestPhone.glasses(log)
                var s = glasses.state
                intent.getStringExtra("link")?.let { s = s.copy(link = it) }
                if (intent.hasExtra("worn")) s = s.copy(worn = intent.getBooleanExtra("worn", true))
                intent.getStringExtra("focus")?.let { s = s.copy(focus = it) }
                intent.getStringExtra("keep")?.let { s = s.copy(keep = it, keepOn = it != "switched_off") }
                if (intent.hasExtra("keep_on")) s = s.copy(keepOn = intent.getBooleanExtra("keep_on", true))
                if (intent.hasExtra("boost")) s = s.copy(boost = intent.getIntExtra("boost", 0))
                intent.getStringExtra("style")?.let { s = s.copy(style = it) }
                if (intent.hasExtra("bluetooth")) {
                    s = s.copy(bluetooth = intent.getBooleanExtra("bluetooth", true))
                    if (s.bluetooth) BluetoothNotice.clear(context) else BluetoothNotice.show(context)
                }
                if (intent.hasExtra("battery")) s = s.copy(battery = intent.getIntExtra("battery", 80))
                if (intent.hasExtra("charging")) s = s.copy(charging = intent.getBooleanExtra("charging", false))
                glasses.state = s
                log.add("Test phone: pretend glasses now $s")
            }
            // A page in the glasses' app list asking for a window, as the Display's Bluetooth scans bring it, and the answer.
            "WEB_LAUNCH" -> {
                val origin = intent.getStringExtra("origin").orEmpty()
                val window = intent.getStringExtra("window").orEmpty()
                val again = intent.getBooleanExtra("again", false)
                val opener = webApps.opener ?: return log.add("Test phone: web launch $window: no windows here")
                val done = goAsync()
                CoroutineScope(Dispatchers.Default).launch {
                    try {
                        val (ok, words) = opener(origin, window, again)
                        log.add("Test phone: web launch $window: ok=$ok, $words")
                    } catch (e: Exception) {
                        log.add("Test phone: web launch $window failed: $e")
                    } finally {
                        done.finish()
                    }
                }
            }
            // One of the phone's tools, run as the model runs it, and what the model would be told.
            "TOOL" -> {
                val name = intent.getStringExtra("name").orEmpty()
                val done = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val result = HandsetTools(line, JOSH) { voice.get().messaging }.run(name, JSONObject(intent.getStringExtra("input") ?: "{}"))?.first
                        log.add("Test phone: tool $name ${if (result?.isError != false) "failed" else "ok"}: ${result?.text.orEmpty().replace("\n", " | ")}")
                    } catch (e: Exception) {
                        log.add("Test phone: tool $name failed: $e")
                    } finally {
                        done.finish()
                    }
                }
            }
            // The tools that play on the phone, the podcast from a pretend directory when one is given.
            "PHONE" -> {
                val name = intent.getStringExtra("name").orEmpty()
                phoneActions.podcasts.directory = intent.getStringExtra("directory") ?: Podcasts.DIRECTORY
                val done = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val result = PhoneTools(phoneActions, JOSH).run(name, JSONObject(intent.getStringExtra("input") ?: "{}"))?.first
                        log.add("Test phone: tool $name ${if (result?.isError != false) "failed" else "ok"}: ${result?.text.orEmpty()}")
                    } catch (e: Exception) {
                        log.add("Test phone: tool $name failed: $e")
                    } finally {
                        done.finish()
                    }
                }
            }
            // Words as the glasses would hear them: a call placed with no model, as "Super Twila, call Josh" is, and how it went.
            "CALL" -> {
                val said = intent.getStringExtra("said").orEmpty()
                val ask = CallAsks.parse(said, ownWakePhrases(context, null)) ?: return log.add("Test phone: \"$said\" is not a call")
                val done = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val dialed = line.dial(ask)
                        log.add("Test phone: call ${dialed.outcome.name.lowercase()}: ${callWords(dialed, ask, JOSH)}")
                    } catch (e: Exception) {
                        log.add("Test phone: the call failed: $e")
                    } finally {
                        done.finish()
                    }
                }
            }
        }
    }
}
