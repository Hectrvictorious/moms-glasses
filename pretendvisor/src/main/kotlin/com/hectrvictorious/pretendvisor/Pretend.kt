@file:OptIn(KitInternal::class)

package com.hectrvictorious.pretendvisor

import android.app.Activity
import android.app.Application
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import android.util.Base64
import android.util.Log
import com.macedonga.visor.kit.protocol.BriefingCard
import com.macedonga.visor.kit.protocol.InputAction
import com.macedonga.visor.kit.protocol.InputSource
import com.macedonga.visor.kit.protocol.KitInternal
import com.macedonga.visor.kit.protocol.KitJson
import com.macedonga.visor.kit.protocol.KitProtocol
import com.macedonga.visor.kit.protocol.LayoutNode
import com.macedonga.visor.kit.protocol.LayoutType
import com.macedonga.visor.kit.protocol.Scope
import com.macedonga.visor.kit.server.KitServer
import com.macedonga.visor.kit.testing.FakeVisor
import com.macedonga.visor.kit.testing.briefingPreview
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** One pretend Visor for the process, granting nothing until asked, as a fresh Visor does. */
class Pretend : Application() {
    override fun onCreate() {
        super.onCreate()
        fake.granted = emptySet()
        files = filesDir
    }

    companion object {
        val fake = FakeVisor()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        lateinit var files: File

        fun say(line: String) {
            Log.i("PretendVisor", line)
        }

        /** What the glasses' side holds now, for the test to read with run-as. */
        fun save() {
            val state = JsonObject(
                mapOf(
                    "granted" to JsonArray(fake.granted.map { JsonPrimitive(it.id) }),
                    "tools" to JsonArray(fake.assistant.tools.map { JsonPrimitive(it.name) }),
                    "prompter" to (fake.display.prompter.value?.let(::JsonPrimitive) ?: JsonNull),
                    "followVoice" to JsonPrimitive(fake.display.prompterStyle?.followVoice),
                    "cards" to KitJson.encodeToJsonElement(ListSerializer(BriefingCard.serializer()), fake.display.cards.value),
                    // The app's own window, as its texts and their colours, top to bottom; null while none shows.
                    "layout" to (fake.display.layout.value?.let { shown -> JsonArray(texts(shown.root)) } ?: JsonNull),
                    "listening" to JsonPrimitive(fake.voice.listening.value),
                ),
            )
            File(files, "state.json.tmp").apply { writeText(state.toString()) }.renameTo(File(files, "state.json"))
        }

        private fun texts(node: LayoutNode): List<JsonObject> =
            (if (node.type == LayoutType.TEXT) listOf(JsonObject(mapOf("text" to JsonPrimitive(node.text), "color" to JsonPrimitive(node.color?.id)))) else emptyList()) +
                node.children.flatMap(::texts)
    }
}

/** Visor's kit service: the same server, over binder, that Visor runs. */
class KitService : Service() {
    override fun onBind(intent: Intent?): IBinder {
        Pretend.say("bound")
        return KitServer(Pretend.fake.dispatcher)
    }
}

/** The consent screen: yes to every scope asked for. */
class ScopesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val asked = intent.getStringArrayExtra(KitProtocol.EXTRA_SCOPES).orEmpty().map(::Scope).toSet()
        Pretend.fake.granted = Pretend.fake.granted + asked
        Pretend.say("granted ${Pretend.fake.granted.joinToString(",") { it.id }}")
        setResult(RESULT_OK, Intent().putExtra(KitProtocol.EXTRA_SCOPES, Pretend.fake.granted.map { it.id }.toTypedArray()))
        finish()
    }
}

/** The Briefing with the app's cards, drawn by the Display simulator's renderer. A tap on a card opens it. */
class BriefingActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(Pretend.fake.display.briefingPreview(this))
    }
}

/**
 * The glasses' side, driven over adb (base64 for text the shell would mangle):
 *
 *     am broadcast -n com.macedonga.visor/com.hectrvictorious.pretendvisor.Drive -a test.STATE
 *     ... -a test.CLICK --es card landing-today --es id d-1234
 *     ... -a test.CALL --es tool landing_today --es b64 <arguments as JSON>
 *     ... -a test.SAY --es b64 <what the glasses hear> --ez partial true
 *     ... -a test.INPUT --es source band --es action nav_down
 *     ... -a test.BACK   (back on the glasses: the app's window goes)
 *
 * Each writes files/state.json when done, and a tool call files/answer.json.
 */
class Drive : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val fake = Pretend.fake
        when (intent.action?.substringAfterLast('.')) {
            "STATE" -> Pretend.save()
            "CLICK" -> {
                val card = intent.getStringExtra("card").orEmpty()
                val id = intent.getStringExtra("id").orEmpty()
                val done = runCatching { fake.display.clickCard(card, id) }
                Pretend.say("click $card $id: ${done.exceptionOrNull()?.message ?: "sent"}")
            }
            "SAY" -> {
                val text = intent.getStringExtra("b64")?.let { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }.orEmpty()
                fake.voice.say(text, partial = intent.getBooleanExtra("partial", false), confidence = null)
                Pretend.say("heard ${if (intent.getBooleanExtra("partial", false)) "partly" else "all of"} \"$text\"")
            }
            "INPUT" -> {
                val source = intent.getStringExtra("source").orEmpty()
                val action = intent.getStringExtra("action").orEmpty()
                fake.glasses.input(InputSource(source), InputAction(action))
                Pretend.say("input $source $action")
            }
            "BACK" -> Pretend.say("back: ${runCatching { fake.display.back() }.exceptionOrNull()?.message ?: "the window went"}")
            "CALL" -> {
                val tool = intent.getStringExtra("tool").orEmpty()
                val args = intent.getStringExtra("b64")?.let { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }
                    ?.let { KitJson.parseToJsonElement(it).jsonObject } ?: JsonObject(emptyMap())
                val pending = goAsync()
                Pretend.scope.launch {
                    try {
                        val answer = fake.assistant.call(tool, args)
                        val out = JsonObject(
                            mapOf(
                                "tool" to JsonPrimitive(tool),
                                "answered" to JsonPrimitive(answer != null),
                                "error" to JsonPrimitive(answer?.error),
                                "text" to JsonPrimitive(answer?.text),
                            ),
                        )
                        File(Pretend.files, "answer.json.tmp").apply { writeText(out.toString()) }.renameTo(File(Pretend.files, "answer.json"))
                        Pretend.say("answer $tool: ${if (answer == null) "none" else if (answer.error) "error" else "ok"}")
                        Pretend.save()
                    } finally {
                        pending.finish()
                    }
                }
            }
        }
        if (intent.action?.endsWith("CALL") != true) Pretend.save()
    }
}
