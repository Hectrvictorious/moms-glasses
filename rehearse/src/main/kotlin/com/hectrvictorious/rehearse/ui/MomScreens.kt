package com.hectrvictorious.rehearse.ui

import android.Manifest
import android.content.ClipboardManager
import android.graphics.BitmapFactory
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hectrvictorious.rehearse.Mom
import com.hectrvictorious.rehearse.MomWatch
import com.hectrvictorious.rehearse.mom.APP_NAMES
import com.hectrvictorious.rehearse.mom.Act
import com.hectrvictorious.rehearse.mom.Answer
import com.hectrvictorious.rehearse.mom.Fix
import com.hectrvictorious.rehearse.mom.Look
import com.hectrvictorious.rehearse.mom.MomLink
import com.hectrvictorious.rehearse.mom.MomState
import com.hectrvictorious.rehearse.mom.Tone
import com.hectrvictorious.rehearse.mom.ago
import com.hectrvictorious.rehearse.mom.claudeKey
import com.hectrvictorious.rehearse.mom.rows
import com.hectrvictorious.rehearse.mom.verdict
import java.text.DateFormat
import java.util.Date
import kotlin.math.hypot
import kotlinx.coroutines.delay
import com.hectrvictorious.rehearse.mom.Row as MomRow

// --- Mom: her phone, as Josh's page showed it, with the page's buttons ------------------------------------------------

@Composable
fun MomTab(mom: Mom, notice: (String) -> Unit) {
    val link by mom.link.collectAsStateWithLifecycle()
    val l = link
    if (l == null) PairMom(mom, notice) else MomPhone(mom, l)
}

@Composable
private fun PairMom(mom: Mom, notice: (String) -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Mom's phone", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Her glasses' status, and your page's buttons: Check now, hearing help, voice boost, Reconnect, her log, " +
                "updates and her screen. ntfy.sh, which carries them, stopped taking sends from web pages in December, " +
                "so the buttons work from here now. Your page still shows her status.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            "1. Open your Mom's glasses page in this phone's browser.\n" +
                "2. At the bottom, tap Copy her code for Josh's Glasses.\n" +
                "3. Come back here and tap Paste her code.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(onClick = {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
            when {
                text.isNullOrBlank() -> notice("Copy her code on your page first: at the bottom, Copy her code for Josh's Glasses.")
                // Her code opens everything her phone sends: it doesn't stay on the clipboard.
                mom.pair(text) -> runCatching { clipboard?.clearPrimaryClip() }
                else -> notice("That isn't her phone's code. On your page, tap Copy her code for Josh's Glasses, then come back.")
            }
        }) { Text("Paste her code") }
        Text(
            "Your page has her code once her phone, on Super Twila 1.1.0 or later, has said hello to it and you picked " +
                "Use this phone. Josh's Glasses keeps the code sealed on this phone, clears it from the clipboard, and " +
                "never shows it. It reads her phone's reports and sends the same sealed asks your page sent.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MomPhone(mom: Mom, link: MomLink) {
    val state by link.state.collectAsStateWithLifecycle()
    // On view: her topic read every 15 seconds, as the page did.
    LifecycleStartEffect(mom) {
        val release = mom.want()
        onStopOrDispose { release() }
    }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(15_000)
            now = System.currentTimeMillis()
        }
    }
    val context = LocalContext.current
    var alerts by remember { mutableStateOf(MomWatch.allowed(context)) }
    LifecycleResumeEffect(Unit) {
        alerts = MomWatch.allowed(context)
        onPauseOrDispose { }
    }
    val askAlerts = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        alerts = MomWatch.allowed(context)
        // Android asks only so often: then its own page has the switch.
        if (!alerts) runCatching { context.startActivity(MomWatch.settings(context)) }
    }
    val uris = LocalUriHandler.current
    val list = rememberLazyListState()
    // A look opens just under the buttons.
    val lookKey = state.look?.key
    LaunchedEffect(lookKey) {
        if (lookKey != null) list.animateScrollToItem(LOOK_ITEM)
    }
    var unpairing by remember { mutableStateOf(false) }
    var keying by remember { mutableStateOf(false) }
    var everything by rememberSaveable { mutableStateOf(false) }
    val answers = state.answers.filter { it.act !in Act.QUIET || it.ok == false }

    LazyColumn(
        Modifier.fillMaxSize(),
        state = list,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Mom's glasses", style = MaterialTheme.typography.headlineSmall)
            Text(heard(state, now), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state.trouble.isNotEmpty()) {
                Text(state.trouble, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }
        }
        item {
            val v = verdict(state.report, now)
            MomCard {
                Text(v.words, style = MaterialTheme.typography.headlineMedium, color = toneColor(v.tone))
                if (v.note.isNotEmpty()) Text(v.note, style = MaterialTheme.typography.bodyLarge)
                v.fix?.let { fix ->
                    Button(
                        onClick = {
                            when (fix) {
                                is Fix.Ask -> mom.act { ask(fix.act) }
                                is Fix.Look -> mom.act { startLook(fix.page) }
                                is Fix.NewKey -> keying = true
                                is Fix.Web -> runCatching { uris.openUri(fix.url) }
                            }
                        },
                        enabled = fix !is Fix.Look || state.look == null,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(fix.label) }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { mom.act { startLook() } }, enabled = state.look == null, modifier = Modifier.weight(1f)) {
                    Text("See her screen", textAlign = TextAlign.Center)
                }
                OutlinedButton(onClick = { mom.act { ask(Act.CHECK) } }, modifier = Modifier.weight(1f)) { Text("Check now", textAlign = TextAlign.Center) }
            }
            // What came of the last button, right by it.
            answers.firstOrNull()?.let {
                Spacer(Modifier.height(8.dp))
                AnswerLine(it, now)
            }
        }
        state.look?.let { look -> item(key = "look") { LookCard(mom, look) } }
        if (!alerts) {
            item(key = "alerts") {
                Text("This phone can't alert you when her glasses need help: notifications are off.", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) askAlerts.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else context.startActivity(MomWatch.settings(context))
                }) { Text("Turn on alerts") }
            }
        }
        item {
            TextButton(onClick = { everything = !everything }) { Text(if (everything) "Show less" else "Everything else") }
        }
        if (!everything) return@LazyColumn
        item {
            MomCard {
                ASKS.chunked(2).forEach { pair ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { (act, name) ->
                            OutlinedButton(onClick = { mom.act { ask(act) } }, modifier = Modifier.weight(1f)) {
                                Text(name, textAlign = TextAlign.Center)
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
                OutlinedButton(onClick = { keying = true }, modifier = Modifier.fillMaxWidth()) { Text("New AI key") }
            }
        }
        state.report?.let { r -> item { MomCard { rows(r, now).forEach { StatusLine(it) } } } }
        item { MomHeading("What happened") }
        if (answers.isEmpty()) {
            item { Text("Nothing asked yet.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        items(answers.take(8), key = { it.id }) { AnswerLine(it, now) }
        item { MomHeading("Glasses log") }
        item {
            val lines = state.log ?: state.report?.lines.orEmpty()
            Text(
                lines.joinToString("\n").ifEmpty { "Nothing yet. Get her log brings the whole of it." },
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
            )
        }
        item {
            TextButton(onClick = { unpairing = true }) { Text("Unpair her phone") }
        }
    }

    if (keying) NewKeyDialog(mom) { keying = false }

    if (unpairing) {
        AlertDialog(
            onDismissRequest = { unpairing = false },
            confirmButton = {
                TextButton(onClick = {
                    mom.unpair()
                    unpairing = false
                }) { Text("Unpair") }
            },
            dismissButton = { TextButton(onClick = { unpairing = false }) { Text("Keep") } },
            title = { Text("Unpair Mom's phone?") },
            text = {
                Text(
                    "This phone forgets her code. Her phone works as before, and your page still shows her status. To " +
                        "pair again, copy her code on your page.",
                )
            },
        )
    }
}

/**
 * A new Claude key for her glasses, pasted from the clipboard and sent sealed to her phone, which keeps it only if Claude
 * takes it. The key is shown only by its last four, and leaves the clipboard once pasted.
 */
@Composable
private fun NewKeyDialog(mom: Mom, close: () -> Unit) {
    val context = LocalContext.current
    var key by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("New AI key for Mom") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "Make a key at platform.claude.com (API keys > Create key), copy it, then tap Paste key. Her phone " +
                        "tries it with Claude and keeps it only if it works; her old key stays otherwise. The answer " +
                        "shows under the buttons.",
                )
                val k = key
                if (k != null) Text("Ready to send: sk-ant-…${k.takeLast(4)}", style = MaterialTheme.typography.titleSmall)
                if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
                OutlinedButton(onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                    val found = claudeKey(text)
                    if (found == null) {
                        problem = "The clipboard has no Claude key. Copy the whole key (it starts sk-ant-), then paste."
                    } else {
                        key = found
                        problem = ""
                        // A key doesn't stay on the clipboard.
                        runCatching { clipboard?.clearPrimaryClip() }
                    }
                }) { Text("Paste key") }
            }
        },
        confirmButton = {
            TextButton(
                enabled = key != null,
                onClick = {
                    val k = key ?: return@TextButton
                    mom.act { newAiKey(k) }
                    close()
                },
            ) { Text("Send to her phone") }
        },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } },
    )
}

/** A look at her screen: the newest picture, and hands on it. */
@Composable
private fun LookCard(mom: Mom, look: Look) {
    val note = look.note
    val picture = remember(look.jpeg) { look.jpeg?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }
    var touch by remember { mutableStateOf<Touch?>(null) }
    LaunchedEffect(touch) {
        if (touch != null) {
            delay(900)
            touch = null
        }
    }
    var typing by remember { mutableStateOf("") }
    val shown = note != null && picture != null

    MomCard {
        Text("Her screen", style = MaterialTheme.typography.titleMedium)
        if (note != null) {
            val parts = listOfNotNull(
                "Picture ${note.n} of ${note.max}, ${DateFormat.getTimeInstance(DateFormat.MEDIUM).format(Date(note.t))}",
                note.app?.let { APP_NAMES[it] ?: it },
            )
            Text(parts.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (shown) {
            val tallest = (LocalConfiguration.current.screenHeightDp * 0.7f).dp
            val ring = MaterialTheme.colorScheme.primary
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .heightIn(max = tallest)
                        .aspectRatio(note!!.w.toFloat() / note.h.coerceAtLeast(1))
                        .pointerInput(note.v) {
                            // As on the page: a tap, a hold past 0.6 seconds, or a drag that becomes a swipe.
                            awaitEachGesture {
                                val down = awaitFirstDown()
                                down.consume()
                                var end = down.position
                                var upAt = down.uptimeMillis
                                while (true) {
                                    val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                                    end = change.position
                                    upAt = change.uptimeMillis
                                    change.consume()
                                    if (!change.pressed) break
                                }
                                val w = size.width.coerceAtLeast(1).toFloat()
                                val h = size.height.coerceAtLeast(1).toFloat()
                                val x = (down.position.x / w).coerceIn(0f, 1f).toDouble()
                                val y = (down.position.y / h).coerceIn(0f, 1f).toDouble()
                                val x2 = (end.x / w).coerceIn(0f, 1f).toDouble()
                                val y2 = (end.y / h).coerceIn(0f, 1f).toDouble()
                                if (hypot(x2 - x, (y2 - y) * h / w) > 0.04) {
                                    touch = Touch(x2, y2, hold = false)
                                    mom.act { hand(Act.SCREEN_SWIPE, x, y, x2, y2) }
                                } else {
                                    val hold = upAt - down.uptimeMillis > 600
                                    touch = Touch(x, y, hold)
                                    mom.act { hand(Act.SCREEN_TAP, x, y, hold = hold) }
                                }
                            }
                        },
                ) {
                    Image(picture!!, "Her phone's screen", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
                    touch?.let { t ->
                        Canvas(Modifier.fillMaxSize()) {
                            val at = Offset((t.x * size.width).toFloat(), (t.y * size.height).toFloat())
                            drawCircle(ring, radius = 18.dp.toPx(), center = at, style = Stroke(3.dp.toPx()))
                            if (t.hold) drawCircle(ring, radius = 26.dp.toPx(), center = at, style = Stroke(2.dp.toPx()))
                        }
                    }
                }
            }
        }
        Text(
            look.words.ifEmpty { if (note == null) "Waiting for the first picture…" else "" },
            style = MaterialTheme.typography.bodyLarge,
        )
        KEYS.chunked(3).forEach { three ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                three.forEach { (name, what) ->
                    OutlinedButton(onClick = { mom.act(what) }, enabled = shown, modifier = Modifier.weight(1f)) {
                        Text(name, textAlign = TextAlign.Center)
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = typing,
                onValueChange = { typing = it },
                placeholder = { Text("Words for the box with the cursor") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Button(
                onClick = {
                    val words = typing
                    typing = ""
                    mom.act { hand(Act.SCREEN_TYPE, text = words) }
                },
                enabled = shown && typing.isNotEmpty(),
            ) { Text("Type") }
        }
        Text(
            "Tap the picture to tap her screen. Hold to long-press, drag to swipe. A tap lands only if her screen still " +
                "looks like the picture. While you look, her screen says \"Josh is looking at your screen\" and her " +
                "glasses tell her. Leaving this tab or the app ends the look.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = { mom.act { stopLook() } }, modifier = Modifier.fillMaxWidth()) { Text("Stop looking") }
    }
}

private data class Touch(val x: Double, val y: Double, val hold: Boolean)

@Composable
private fun StatusLine(line: MomRow) {
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(line.name, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(line.value, style = MaterialTheme.typography.titleMedium, color = toneColor(line.tone))
        if (line.note.isNotEmpty()) {
            Text(line.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun AnswerLine(a: Answer, now: Long) {
    val late = a.words == null && now - a.t > 120_000
    Text(
        "${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(a.t))} · ${Act.NAMES[a.act] ?: a.act}: " +
            (a.words ?: if (late) "no answer yet. Her phone may be offline." else "sent, waiting for her phone…"),
        style = MaterialTheme.typography.bodyMedium,
        color = if (a.ok == false || late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun MomCard(content: @Composable () -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun MomHeading(text: String) {
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun toneColor(tone: Tone): Color {
    val dark = isSystemInDarkTheme()
    return when (tone) {
        Tone.PLAIN -> MaterialTheme.colorScheme.onSurface
        Tone.GOOD -> if (dark) Color(0xFF81C784) else Color(0xFF2E7D32)
        Tone.WARN -> if (dark) Color(0xFFFFCC80) else Color(0xFF8A5A00)
        Tone.BAD -> MaterialTheme.colorScheme.error
    }
}

private fun heard(state: MomState, now: Long): String =
    state.report?.let { "Last heard from her phone ${ago(it.t, now)}." } ?: "Not heard from her phone yet."

// The page's buttons, in the page's words.
private val ASKS = listOf(
    Act.FOCUS_ON to "Turn hearing help on",
    Act.BOOST_DOWN to "Voice boost −",
    Act.BOOST_UP to "Voice boost +",
    Act.RECONNECT to "Reconnect the glasses",
    Act.SEND_LOG to "Get her log",
    Act.UPDATE to "Install the latest update",
    Act.GET_READY to "Get her phone ready",
)

// Her phone's buttons, and a scroll as a swipe in the middle of her screen: up shows what is above. They don't depend
// on where, so a picture not shown yet doesn't stop them.
private val KEYS = listOf(
    "Back" to herKey("back"),
    "Home" to herKey("home"),
    "Recent apps" to herKey("recents"),
    "Scroll up" to herScroll(0.3, 0.75),
    "Scroll down" to herScroll(0.75, 0.3),
    "Notifications" to herKey("notifications"),
)

private fun herKey(name: String): suspend MomLink.() -> Unit = { hand(Act.SCREEN_KEY, text = name, anchored = false) }

private fun herScroll(y: Double, y2: Double): suspend MomLink.() -> Unit = { hand(Act.SCREEN_SWIPE, 0.5, y, 0.5, y2, anchored = false) }

/** Where a look sits in the Mom tab's list: after the heading, the verdict and the two buttons. */
private const val LOOK_ITEM = 3
