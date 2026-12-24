@file:OptIn(ExperimentalMaterial3Api::class)

package com.hectrvictorious.rehearse.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hectrvictorious.rehearse.Glasses
import com.hectrvictorious.rehearse.Link
import com.hectrvictorious.rehearse.glasses.TodayCard
import com.hectrvictorious.rehearse.landing.BookStatus
import com.hectrvictorious.rehearse.landing.Item
import com.hectrvictorious.rehearse.landing.LandingBook
import com.hectrvictorious.rehearse.landing.Today
import com.macedonga.visor.kit.RequestScopes
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.Scope
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// --- Today: The Landing's page for today, as the glasses show it ------------------------------------------------------

@Composable
fun TodayTab(glasses: Glasses, notice: (String) -> Unit) {
    val book by glasses.book.collectAsStateWithLifecycle()
    // On view: The Landing kept fresh, and a look for news each minute, as its own page does.
    LifecycleStartEffect(glasses) {
        val release = glasses.want()
        onStopOrDispose { release() }
    }
    val b = book
    if (b == null) LinkLanding(glasses, notice) else Day(glasses, b, notice)
}

@Composable
private fun Day(glasses: Glasses, book: LandingBook, notice: (String) -> Unit) {
    val docs by book.docs.collectAsStateWithLifecycle()
    val status by book.status.collectAsStateWithLifecycle()
    val link by glasses.link.collectAsStateWithLifecycle()
    val display = (link as? Link.Open)?.display == true
    // On the glasses now, from here or from Claude, until it's closed there or here.
    val onDisplay by glasses.landingShowing.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var minute by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000 - System.currentTimeMillis() % 60_000)
            minute = System.currentTimeMillis()
            glasses.syncNow()
        }
    }
    val today = remember(docs, minute) { book.today() }
    var unlinking by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text(
                when {
                    today == null -> "Today"
                    today.isToday -> "Today, ${TodayCard.dayName(today.date)}"
                    else -> TodayCard.dayName(today.date)
                },
                style = MaterialTheme.typography.headlineSmall,
            )
            today?.name?.takeIf { it.isNotBlank() }?.let {
                Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                freshness(today, status, minute),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (display && today != null) {
                // The list in its own window on the glasses: swipe on the band to move, pinch to check off.
                Button(
                    onClick = { scope.launch { if (onDisplay) glasses.closeLanding() else glasses.showLanding()?.let(notice) } },
                    Modifier.padding(top = 8.dp),
                ) { Text(if (onDisplay) "Off glasses" else "On glasses") }
            }
        }
        if (today == null) {
            item {
                Text(
                    "Waiting for The Landing's first edition. It comes with the morning pass, before 9.",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        } else {
            lines(today) { item -> glasses.tick(item.key, !item.done) }
        }
        if (glasses.embedded) item { NudgeSwitch(glasses) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedButton(onClick = { glasses.syncNow() }) { Text("Check for updates") }
                TextButton(onClick = { unlinking = true }) { Text("Unlink") }
            }
        }
    }

    if (unlinking) {
        AlertDialog(
            onDismissRequest = { unlinking = false },
            confirmButton = {
                TextButton(onClick = {
                    glasses.unlinkLanding()
                    unlinking = false
                }) { Text("Unlink") }
            },
            dismissButton = { TextButton(onClick = { unlinking = false }) { Text("Keep") } },
            title = { Text("Unlink The Landing?") },
            text = {
                Text(
                    "This phone forgets The Landing's key and its copy of the page" +
                        (if (status.waiting > 0) ", and ${status.waiting} tap${if (status.waiting == 1) "" else "s"} not sent yet" else "") +
                        ". The Landing itself keeps everything. You can link it again with its link.",
                )
            },
        )
    }
}

/** The day's lines in the card's order: the one thing, the reminders, the day's list, then what's on the calendar. */
private fun LazyListScope.lines(today: Today, toggle: (Item) -> Unit) {
    val one = today.one?.takeIf { it.itemKey != null }?.let { today.find(it.itemKey!!) }
    item {
        Text(
            when {
                today.all.isEmpty() -> "Nothing to check off."
                today.left.isEmpty() -> "All done."
                else -> "${today.left.size} to go. Tap one to check it off."
            },
            style = MaterialTheme.typography.bodyLarge,
        )
    }
    if (one != null) {
        item { Heading("The one thing") }
        item(key = "one") { Line(one, toggle) }
    }
    if (today.reminders.isNotEmpty()) {
        item { Heading("Reminders") }
        items(today.reminders, key = { it.key }) { Line(it, toggle) }
    }
    val list = today.items.filter { it.tickable && it.key != one?.key }
    if (list.isNotEmpty()) {
        item { Heading("The day's list") }
        items(list, key = { it.key }) { Line(it, toggle) }
    }
    val calendar = today.items.filter { !it.tickable }
    if (calendar.isNotEmpty()) {
        item { Heading("On the calendar") }
        items(calendar, key = { it.key }) { Line(it, toggle) }
    }
}

@Composable
private fun Heading(text: String) {
    Text(text, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Line(item: Item, toggle: (Item) -> Unit) {
    Surface(
        onClick = { toggle(item) },
        enabled = item.tickable,
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            if (item.tickable) {
                Checkbox(checked = item.done, onCheckedChange = { toggle(item) })
            } else {
                Spacer(Modifier.width(48.dp))
            }
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    textDecoration = if (item.done) TextDecoration.LineThrough else null,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                val meta = listOf(item.time, item.note).filter { it.isNotBlank() }.joinToString(" · ")
                if (meta.isNotEmpty()) {
                    Text(meta, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private fun freshness(today: Today?, status: BookStatus, now: Long): String {
    val parts = mutableListOf<String>()
    if (today != null && !today.isToday) parts += "Yesterday's list. Today's comes with the morning edition."
    parts += when {
        status.lastOk == 0L -> "Not updated yet: the phone hasn't reached The Landing."
        now - status.lastOk < 120_000 -> "Up to date."
        else -> "Updated " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(status.lastOk)) + "."
    }
    if (status.waiting > 0) parts += "${status.waiting} tap${if (status.waiting == 1) "" else "s"} waiting to send. They go by themselves."
    if (status.error.isNotBlank()) parts += status.error
    return parts.joinToString(" ")
}

@Composable
private fun LinkLanding(glasses: Glasses, notice: (String) -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text("Link The Landing", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Then today's list shows here and on your glasses, and a tap on either checks a line off in The Landing.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            "1. Open The Landing on this phone and go to Horizon.\n" +
                "2. Under This device, tap Copy the link.\n" +
                "3. Come back here and tap Paste the link.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(onClick = {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
            when {
                text.isNullOrBlank() -> notice("Copy the link in The Landing first (Horizon, This device, Copy the link).")
                glasses.linkLanding(text) -> {
                    // The link holds The Landing's key: it doesn't stay on the clipboard.
                    runCatching { clipboard?.clearPrimaryClip() }
                }
                else -> notice("That isn't The Landing's link. In The Landing: Horizon, This device, Copy the link.")
            }
        }) { Text("Paste the link") }
        Text(
            "The link holds The Landing's key. Josh's Glasses keeps it sealed on this phone, clears it from the " +
                "clipboard, and never shows it or sends it anywhere. Your taps go out sealed with it, as The Landing's " +
                "own app sends them.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NudgeSwitch(glasses: Glasses) {
    val on by glasses.nudging.collectAsStateWithLifecycle()
    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.toggleable(value = on, role = Role.Switch, onValueChange = { glasses.nudge(it) }).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Nudge me on the glasses", style = MaterialTheme.typography.titleMedium)
                Text(
                    "A Landing line comes up at its time, a calendar event 10 minutes before, and a boat you planned 45 minutes " +
                        "before. Nothing comes while a sermon is on the glasses.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = on, onCheckedChange = null)
        }
    }
}

// --- Glasses: the connection to Visor ----------------------------------------------------------------------------------

@Composable
fun GlassesTab(glasses: Glasses, notice: (String) -> Unit) {
    val context = LocalContext.current
    val link by glasses.link.collectAsStateWithLifecycle()
    val connecting by glasses.connecting.collectAsStateWithLifecycle()
    var installed by remember { mutableStateOf(Visor.isInstalled(context)) }
    LifecycleResumeEffect(Unit) {
        installed = Visor.isInstalled(context)
        onPauseOrDispose { }
    }

    val turnOn = { glasses.connect(true) }
    // Android shows the service's notification only with this allowed; the connection runs either way.
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { turnOn() }
    val ask = rememberLauncherForActivityResult(RequestScopes()) { held ->
        glasses.reconnect()
        if (Scope.DISPLAY !in held || Scope.ASSISTANT !in held) {
            notice("Visor didn't allow all of it. Josh's Glasses needs \"What the Display shows\" for the card and \"Tools for the assistant's model\" for Claude.")
        }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item {
            Text("Your glasses", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Josh's Glasses works through Visor, the app that runs the glasses on this phone. Connected, it puts " +
                    "today's list from The Landing on the Display in a window of its own (swipe on the band to move, " +
                    "pinch to check a line off), keeps its Today card on the Display's Briefing, and gives Claude in " +
                    "Visor tools to read today's list, check a line off, add to The Landing, open or close the list on " +
                    "the glasses, and put a sermon on the teleprompter or take it off.",
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        if (!installed) {
            item {
                Panel {
                    Text("Visor isn't on this phone yet.", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Install Visor from its releases page, set up your glasses in it, and add your Anthropic key " +
                            "in its assistant settings. Then come back here.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(onClick = { open(context, Intent(Intent.ACTION_VIEW, Uri.parse(VISOR_RELEASES))) }) { Text("Get Visor") }
                }
            }
        }
        item {
            Panel {
                // The whole row is the switch: a tap anywhere on it turns the connection on or off.
                Row(
                    Modifier.fillMaxWidth().toggleable(value = connecting, role = Role.Switch) { on ->
                        if (!on) {
                            glasses.connect(false)
                        } else if (Build.VERSION.SDK_INT >= 33 &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                        ) {
                            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        } else {
                            turnOn()
                        }
                    },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Connect to my glasses", style = MaterialTheme.typography.titleMedium)
                        Text(linkText(link, connecting), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = connecting, onCheckedChange = null)
                }
            }
        }
        item { NudgeSwitch(glasses) }
        val open = link as? Link.Open
        if (open != null && (Scope.DISPLAY !in open.scopes || Scope.ASSISTANT !in open.scopes)) {
            item {
                Panel {
                    Text("Visor needs your yes", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Let Josh's Glasses use the Display, for your list, the Today card and the teleprompter, and " +
                            "Claude's tools. It also asks to hear you and your swipes, so the teleprompter follows your " +
                            "voice and the band moves through your list. " +
                            "Visor asks on its own screen.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Button(onClick = {
                        try {
                            ask.launch(setOf(Scope.DISPLAY, Scope.ASSISTANT, Scope.MICROPHONE, Scope.INPUTS))
                        } catch (x: ActivityNotFoundException) {
                            notice("Visor didn't open its screen. Update Visor and try again.")
                        }
                    }) { Text("Allow the Display and Claude") }
                }
            }
        }
        item {
            Panel {
                Text("What works now", style = MaterialTheme.typography.titleMedium)
                Works("Your list on the Display", open?.display == true)
                Works("The Today card on the Display", open?.cards == true)
                Works("Claude's tools for The Landing", open?.tools == true)
                Works("Sermons on the teleprompter", open?.display == true)
            }
        }
        item {
            Panel {
                Text("Try saying", style = MaterialTheme.typography.titleMedium)
                listOf(
                    "Hey Claude, what's next on my list?",
                    "Hey Claude, show my Landing list.",
                    "Hey Claude, check off walking the dog.",
                    "Hey Claude, add call Sam about the retreat to The Landing.",
                    "Hey Claude, put my sermon on the display.",
                    "Hey Claude, take the sermon off.",
                ).forEach { Text("“$it”", style = MaterialTheme.typography.bodyLarge) }
                Text(
                    "Claude answers through Visor with your own Anthropic key. Visor picks when to use the tools from " +
                        "what you ask.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        item {
            Panel {
                Text("Keep it running", style = MaterialTheme.typography.titleMedium)
                Text(
                    "So the phone doesn't put Josh's Glasses to sleep: in its settings, Battery, choose Unrestricted.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                OutlinedButton(onClick = {
                    open(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }) { Text("Open its settings") }
            }
        }
    }
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@Composable
private fun Works(what: String, on: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(if (on) "✓" else "–", Modifier.width(28.dp), style = MaterialTheme.typography.titleMedium,
            color = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(what, style = MaterialTheme.typography.bodyLarge)
    }
}

private fun linkText(link: Link, connecting: Boolean): String = when (link) {
    Link.Off -> if (connecting) "Starting…" else "Off. Turn it on to bring The Landing and the tools to your glasses."
    Link.NoVisor -> "Visor isn't on this phone."
    Link.Connecting -> "Connecting to Visor…"
    is Link.Open -> "Connected to Visor."
    is Link.Trouble -> "Not connected: ${link.why} It tries again by itself."
}

private fun open(context: android.content.Context, intent: Intent) {
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (x: ActivityNotFoundException) {
        // Nothing on the phone opens it.
    }
}

private const val VISOR_RELEASES = "https://github.com/macedonga/visor/releases"
