package com.hectrvictorious.rehearse.ui

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hectrvictorious.rehearse.Glasses
import com.hectrvictorious.rehearse.Link
import com.hectrvictorious.rehearse.boat.BoatDay
import com.hectrvictorious.rehearse.boat.BoatNow
import com.hectrvictorious.rehearse.boat.FamilyNews
import com.hectrvictorious.rehearse.boat.Port
import com.hectrvictorious.rehearse.boat.Sailing
import com.hectrvictorious.rehearse.boat.Timetable
import java.text.DateFormat
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// --- Boat: the Swan's Island boat app, as the glasses show it ----------------------------------------------------------

@Composable
fun BoatTab(glasses: Glasses, notice: (String) -> Unit) {
    val boat = glasses.boat
    val day by boat.day.collectAsStateWithLifecycle()
    val link by glasses.link.collectAsStateWithLifecycle()
    val display = (link as? Link.Open)?.display == true
    // On the glasses now, from here or from Claude, until it's closed there or here.
    val onDisplay by glasses.boatShowing.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var minute by remember { mutableLongStateOf(System.currentTimeMillis()) }
    // On view: the boat app read again when it's been a while, and the countdown by the minute.
    LifecycleStartEffect(boat) {
        val ticking = scope.launch {
            while (true) {
                launch { runCatching { boat.refresh() } }
                minute = System.currentTimeMillis()
                delay(60_000 - System.currentTimeMillis() % 60_000)
            }
        }
        onStopOrDispose { ticking.cancel() }
    }
    val now = remember(minute) { Instant.ofEpochMilli(minute).atZone(BoatNow.ET) }
    var unlinking by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("Swan's Island Boat", style = MaterialTheme.typography.headlineSmall)
            Text(summary(now, day), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            if (display) {
                // The next boats in their own window on the glasses: swipe on the band for later ones.
                Button(
                    onClick = { scope.launch { if (onDisplay) glasses.closeBoat() else glasses.showBoat()?.let(notice) } },
                    Modifier.padding(top = 8.dp),
                ) { Text(if (onDisplay) "Off glasses" else "On glasses") }
            }
        }
        for (from in listOf(Port.SI, Port.BH)) {
            item(key = from.id) {
                val next = BoatNow.next(from, now, 0, day)
                val then = listOf(1, 2).mapNotNull { BoatNow.next(from, now, it, day) }
                Boat(from, next, then)
            }
        }
        val plan = Timetable.day(now.toLocalDate())
        val notes = day.conditions?.notices.orEmpty().map { "New England 511, ${it.route}: " + (it.texts.firstOrNull() ?: it.status) } + plan.notes
        if (notes.isNotEmpty()) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    notes.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        item {
            Text(freshness(day, minute), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (!day.linked) {
            item { LinkBoat(glasses, notice) }
        } else {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(onClick = { scope.launch { boat.refresh(force = true)?.let(notice) } }) { Text("Check now") }
                    TextButton(onClick = { unlinking = true }) { Text("Unlink") }
                }
            }
        }
    }

    if (unlinking) {
        AlertDialog(
            onDismissRequest = { unlinking = false },
            confirmButton = {
                TextButton(onClick = {
                    glasses.unlinkBoat()
                    unlinking = false
                }) { Text("Unlink") }
            },
            dismissButton = { TextButton(onClick = { unlinking = false }) { Text("Keep") } },
            title = { Text("Unlink the boat app?") },
            text = {
                Text(
                    "This phone forgets the boat app's family key and its copy of your shared trips and the car " +
                        "reservations. The boat app itself keeps everything. You can link it again with its family link.",
                )
            },
        )
    }
}

/** "Saturday · Winter schedule · the Philbrook". */
private fun summary(now: ZonedDateTime, day: BoatDay): String {
    val plan = Timetable.day(now.toLocalDate())
    val boat = day.news?.takeIf { now.toInstant().toEpochMilli() - it.boatAt < 20 * 3_600_000L }?.boat?.let { FamilyNews.BOATS[it] }
    return listOfNotNull(now.format(DateTimeFormatter.ofPattern("EEEE", Locale.US)), plan.label, boat).joinToString(" · ")
}

@Composable
private fun Boat(from: Port, next: Sailing?, then: List<Sailing>) {
    Surface(shape = MaterialTheme.shapes.medium, tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("From ${from.place}", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (next == null) {
                Text("No boats in the next days.", style = MaterialTheme.typography.bodyLarge)
                return@Column
            }
            Text(next.title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            next.weather?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            listOfNotNull(next.cars, next.trips.joinToString(" · ").ifEmpty { null }).joinToString(" · ").takeIf { it.isNotEmpty() }?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium)
            }
            if (then.isNotEmpty()) {
                Text(
                    "Then " + then.joinToString(", ") { Timetable.fmt(it.leg.t) + if (it.day == 1) " tomorrow" else if (it.day > 1) " " + it.date.format(DateTimeFormatter.ofPattern("EEE", Locale.US)) else "" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun freshness(day: BoatDay, now: Long): String {
    val parts = mutableListOf<String>()
    parts += when {
        day.checked == 0L -> "Not checked yet: the phone hasn't reached the boat app."
        now - day.checked < 120_000 -> "Up to date."
        else -> "Checked " + DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(day.checked)) + "."
    }
    day.trouble?.let { parts += it }
    return parts.joinToString(" ")
}

@Composable
private fun LinkBoat(glasses: Glasses, notice: (String) -> Unit) {
    val context = LocalContext.current
    Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Link your boat app", style = MaterialTheme.typography.titleLarge)
        Text(
            "Then the car reservations, the boat on the run and the trips you and Sarah plan show here and on your glasses.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            "1. Open Swan's Island Boat on this phone and tap Info at the bottom.\n" +
                "2. Under Shared between Josh & Sarah, tap Send Sarah the link (or Share the link).\n" +
                "3. Pick Josh's Glasses. Or pick Copy, come back here and tap Paste the link.",
            style = MaterialTheme.typography.bodyLarge,
        )
        Button(onClick = {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
            when {
                text.isNullOrBlank() -> notice("Copy the family link in the boat app first: Info, Shared between Josh & Sarah, Send Sarah the link, Copy.")
                glasses.linkBoat(text) -> {
                    // The link holds the family key: it doesn't stay on the clipboard.
                    runCatching { clipboard?.clearPrimaryClip() }
                }
                else -> notice("That isn't the boat app's family link. In the boat app: Info, Shared between Josh & Sarah, Send Sarah the link.")
            }
        }) { Text("Paste the link") }
        Text(
            "The link holds the family key that seals your shared trips. Josh's Glasses keeps it sealed on this phone, " +
                "clears it from the clipboard, and never shows it or sends it anywhere. The timetable and the weather work without it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
