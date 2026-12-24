@file:OptIn(ExperimentalMaterial3Api::class)

package com.hectrvictorious.rehearse.ui

import android.Manifest
import android.content.ClipboardManager
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hectrvictorious.rehearse.Ears
import com.hectrvictorious.rehearse.Glasses
import com.hectrvictorious.rehearse.Import
import com.hectrvictorious.rehearse.Link
import com.hectrvictorious.rehearse.Mom
import com.hectrvictorious.rehearse.Opened
import com.hectrvictorious.rehearse.Rehearsal
import com.hectrvictorious.rehearse.Shelved
import com.hectrvictorious.rehearse.Where
import com.hectrvictorious.rehearse.follow.Manuscript
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun RehearseApp(model: Rehearsal, glasses: Glasses, mom: Mom) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        val opened = model.opened
        if (opened == null) Home(model, glasses, mom) else Reader(model, opened, glasses)
    }
    model.notice?.let { why ->
        AlertDialog(
            onDismissRequest = { model.notice = null },
            confirmButton = { TextButton(onClick = { model.notice = null }) { Text("OK") } },
            text = { Text(why, style = MaterialTheme.typography.bodyLarge) },
        )
    }
}

// --- home: today, the sermons, the glasses, Mom's phone ----------------------------------------------------------------

@Composable
private fun Home(model: Rehearsal, glasses: Glasses, mom: Mom) {
    // A look at Mom's screen lasts only while her tab is on view.
    LaunchedEffect(model.tab) {
        if (model.tab != MOM_TAB) mom.act { stopLook() }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        // Inside the glasses app there is no connection of its own to look after.
        val tabs = TABS.indices.filter { it != GLASSES_TAB || !glasses.embedded }
        val tab = model.tab.takeIf { it in tabs } ?: 0
        PrimaryTabRow(selectedTabIndex = tabs.indexOf(tab)) {
            // Up to five names across a narrow phone: no padding beside them, and never on two lines.
            tabs.forEach { i ->
                Tab(selected = tab == i, onClick = { model.tab = i }) {
                    Text(TABS[i], Modifier.padding(vertical = 14.dp), style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false)
                }
            }
        }
        Box(Modifier.weight(1f)) {
            when (tab) {
                0 -> TodayTab(glasses) { model.notice = it }
                1 -> Shelf(model)
                GLASSES_TAB -> GlassesTab(glasses) { model.notice = it }
                MOM_TAB -> MomTab(mom) { model.notice = it }
                else -> BoatTab(glasses) { model.notice = it }
            }
        }
    }
}

private val TABS = listOf("Today", "Sermons", "Glasses", "Mom", "Boat")

private const val GLASSES_TAB = 2

/** The Mom tab's place in [TABS]. */
const val MOM_TAB = 3

/** The boat's tab. */
const val BOAT_TAB = 4

// --- the shelf ---------------------------------------------------------------------------------------------------------

@Composable
private fun Shelf(model: Rehearsal) {
    val context = LocalContext.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) model.takeFile(context.contentResolver, uri)
    }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) model.watchFolder(context.contentResolver, uri)
    }
    // Each time the shelf comes on view, what's new in his folder comes with it.
    LaunchedEffect(Unit) { model.syncFolder(context.contentResolver) }
    var removing by remember { mutableStateOf<Shelved?>(null) }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Text("Sermons", style = MaterialTheme.typography.headlineSmall)
            Text(
                "Your sermon in big type. Read it aloud and the page keeps your place. With your glasses connected, " +
                    "it goes on the Display too: say \"put my sermon on the display\".",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(onClick = {
                    val clip = context.getSystemService(ClipboardManager::class.java)?.primaryClip
                    val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
                    if (text.isNullOrBlank()) {
                        model.notice = "Copy your sermon's text first, then press Paste."
                    } else {
                        model.take(Import.shared(text))
                    }
                }) { Text("Paste") }
                OutlinedButton(onClick = { pick.launch(arrayOf("text/plain", "text/markdown", Import.DOCX, "text/*")) }) {
                    Text("Open a file")
                }
            }
        }
        item {
            val watched = model.folderName
            val code = model.onedriveCode
            if (code != null) {
                Text("Sign in to OneDrive", style = MaterialTheme.typography.titleSmall)
                Text(
                    "On Microsoft's page, type this code, then sign in with the account your OneDrive uses:",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(code.user, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = {
                        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(android.content.ClipData.newPlainText("code", code.user))
                        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(code.page))) }
                    }) { Text("Copy code and open the page") }
                    TextButton(onClick = { model.cancelOneDrive() }) { Text("Cancel") }
                }
            } else if (watched == null) {
                if (model.folder.onedrive.offered) {
                    Button(onClick = { model.connectOneDrive(context.contentResolver) }) { Text("Connect OneDrive") }
                    Text(
                        "Sign in once: new and changed sermons in your OneDrive Sermons folder come here by themselves.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                OutlinedButton(onClick = { pickFolder.launch(null) }) { Text("Watch a folder on this phone") }
            } else {
                Text("Watching: $watched", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedButton(onClick = { model.syncFolder(context.contentResolver, quiet = false) }) { Text("Check now") }
                    TextButton(onClick = { model.stopFolder(context.contentResolver) }) { Text("Stop watching") }
                }
                if (model.folder.onedrive.offered && !model.folder.onedrive.connected) {
                    TextButton(onClick = { model.connectOneDrive(context.contentResolver) }) { Text("Read straight from OneDrive instead") }
                }
            }
        }
        if (model.shelf.isEmpty()) {
            item {
                Text(
                    "Nothing here yet. Copy your sermon and press Paste, open it from your files, or share it to " +
                        "Josh's Glasses from Word (or from Google Docs: Share and export, Send a copy, Word).",
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
        items(model.shelf, key = { it.id }) { m ->
            Surface(
                onClick = { model.open(m.id) },
                shape = MaterialTheme.shapes.medium,
                tonalElevation = 2.dp,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(
                            "%,d words, about %s aloud".format(m.words, minutes(m.words / WORDS_A_MINUTE)),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TextButton(onClick = { removing = m }) { Text("Remove") }
                }
            }
        }
    }

    removing?.let { m ->
        AlertDialog(
            onDismissRequest = { removing = null },
            confirmButton = {
                TextButton(onClick = {
                    model.delete(m.id)
                    removing = null
                }) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { removing = null }) { Text("Keep") } },
            title = { Text("Remove this manuscript?") },
            text = { Text(m.title) },
        )
    }
}

// --- the reader --------------------------------------------------------------------------------------------------------

@Composable
private fun Reader(model: Rehearsal, opened: Opened, glasses: Glasses) {
    val m = opened.manuscript
    val ears by model.ears.collectAsStateWithLifecycle()
    val link by glasses.link.collectAsStateWithLifecycle()
    val display = (link as? Link.Open)?.display == true
    // On the glasses now, from here or from Claude, until it's closed there or here.
    val onDisplay by glasses.sermonShowing.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val deaf by glasses.sermonTrouble.collectAsStateWithLifecycle()
    val on = ears is Ears.Listening || (ears as? Ears.Trouble)?.stopped == false
    val context = LocalContext.current
    val microphone = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.listen() else model.noMicrophone()
    }
    // He stopped the phone's listening himself: it doesn't start on its own again for this sermon.
    var hushed by remember(opened.id) { mutableStateOf(false) }
    var forGlasses by remember(opened.id) { mutableStateOf(false) }
    val toggle = {
        when {
            on -> {
                hushed = true
                forGlasses = false
                model.stopListening()
            }
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> model.listen()
            else -> microphone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    BackHandler { model.close() }
    KeepScreenOn()
    // While the phone listens here, it moves the sermon on the glasses too.
    DisposableEffect(model) {
        model.alsoHeard = glasses::sermonHeard
        onDispose { model.alsoHeard = null }
    }
    // The glasses can't hear him: this phone listens for them by itself, until the sermon leaves the glasses. Only with
    // this page in front, as Android gives the microphone to an app he can see.
    LaunchedEffect(deaf != null, onDisplay) {
        val allowed = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (deaf != null && onDisplay && !on && !hushed && allowed) {
            forGlasses = true
            model.listen()
        } else if (!onDisplay && forGlasses) {
            forGlasses = false
            model.stopListening()
        }
    }
    LaunchedEffect(on) {
        while (true) {
            delay(1_000)
            model.tick(SystemClock.elapsedRealtime(), on)
        }
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { model.close() }) { Text("‹ Shelf") }
            Text(
                opened.title,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (display) {
                TextButton(onClick = {
                    scope.launch {
                        if (onDisplay) {
                            glasses.closeSermon()
                        } else {
                            glasses.showSermon(opened.id)?.let { model.notice = it }
                        }
                    }
                }) { Text(if (onDisplay) "Off glasses" else "On glasses") }
            }
            TextButton(onClick = { model.smaller() }) { Text("A−", fontSize = 16.sp) }
            TextButton(onClick = { model.bigger() }) { Text("A+", fontSize = 20.sp) }
        }

        Page(m, model.position, model.textSize, onTap = { model.jumpTo(it) }, modifier = Modifier.weight(1f).fillMaxWidth())

        Surface(tonalElevation = 3.dp, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(
                    status(ears, model.lost),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (ears is Ears.Trouble) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
                deaf?.let {
                    Text(
                        "The glasses can't hear you ($it). " +
                            if (on) "This phone moves the words for them." else "Press Listen and this phone moves the words for them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Button(onClick = toggle, modifier = Modifier.height(56.dp).widthIn(min = 128.dp)) {
                        Text(if (on) "Stop" else "Listen", fontSize = 18.sp)
                    }
                    Spacer(Modifier.width(16.dp))
                    Column(Modifier.weight(1f)) {
                        Text(progress(m, model.position), style = MaterialTheme.typography.bodyMedium)
                        pace(m, model.position, model.wordsPerMinute, model.listenedMs)?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    TextButton(onClick = { model.restart() }) { Text("From the top") }
                }
            }
        }
    }
}

/** The manuscript, the words said dimmed and the next few marked, scrolled so the place sits a third of the way down. */
@Composable
private fun Page(m: Manuscript, position: Int, size: Float, onTap: (Int) -> Unit, modifier: Modifier) {
    val scroll = rememberScrollState()
    val tops = remember(m) { HashMap<Int, Int>() }
    val layouts = remember(m) { HashMap<Int, TextLayoutResult>() }
    var laidOut by remember(m) { mutableStateOf(false) }
    val tap by rememberUpdatedState(onTap)

    BoxWithConstraints(modifier) {
        val viewport = constraints.maxHeight
        LaunchedEffect(m, position, size, laidOut) {
            if (!laidOut) return@LaunchedEffect
            // After the layout this place or size brings.
            withFrameNanos { }
            val top = lineTop(m, position, tops, layouts) ?: return@LaunchedEffect
            val to = (top - viewport * PLACE_AT).roundToInt().coerceIn(0, scroll.maxValue)
            val far = abs(to - scroll.value)
            if (far > viewport) scroll.scrollTo(to) else if (far > 2) scroll.animateScrollTo(to)
        }
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
            Spacer(Modifier.height(12.dp))
            m.paragraphs.forEachIndexed { i, p ->
                val text = remember(m, i) { m.text.substring(p.start, p.end) }
                val (said, next) = marks(m, i, position)
                ParagraphText(
                    text = text,
                    said = said,
                    next = next,
                    size = size,
                    onLayout = { layouts[i] = it },
                    onTap = { offset -> tap(wordAt(m, p.start + offset)) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 10.dp)
                        .onGloballyPositioned {
                            tops[i] = it.positionInParent().y.roundToInt()
                            if (i == m.paragraphs.lastIndex) laidOut = true
                        },
                )
            }
            // Room for the last lines to come up to the place.
            Spacer(Modifier.height(with(LocalDensity.current) { (viewport * (1 - PLACE_AT)).toDp() }))
        }
    }
}

@Composable
private fun ParagraphText(
    text: String,
    said: Int,
    next: Int,
    size: Float,
    onLayout: (TextLayoutResult) -> Unit,
    onTap: (Int) -> Unit,
    modifier: Modifier,
) {
    val saidColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
    val nextColor = MaterialTheme.colorScheme.onPrimaryContainer
    val nextMark = MaterialTheme.colorScheme.primaryContainer
    val styled = remember(text, said, next, saidColor, nextColor, nextMark) {
        buildAnnotatedString {
            append(text)
            if (said > 0) addStyle(SpanStyle(color = saidColor), 0, said)
            if (next > said) addStyle(SpanStyle(color = nextColor, background = nextMark), said, next)
        }
    }
    val layout = remember { arrayOfNulls<TextLayoutResult>(1) }
    val tapped by rememberUpdatedState(onTap)
    Text(
        text = styled,
        modifier = modifier.pointerInput(text) {
            detectTapGestures { at -> layout[0]?.let { tapped(it.getOffsetForPosition(at)) } }
        },
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.bodyLarge.copy(fontSize = size.sp, lineHeight = (size * 1.4f).sp),
        onTextLayout = {
            layout[0] = it
            onLayout(it)
        },
    )
}

@Composable
private fun KeepScreenOn() {
    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
}

/** Where paragraph [i]'s said part ends, and where its next few words end, as offsets in its own text. */
private fun marks(m: Manuscript, i: Int, position: Int): Pair<Int, Int> {
    val p = m.paragraphs[i]
    val length = p.end - p.start
    return when {
        position >= p.endWord -> length to length
        position < p.firstWord -> 0 to 0
        else -> {
            val last = minOf(position + NEXT_WORDS, p.endWord) - 1
            (m.words[position].start - p.start) to (m.words[last].end - p.start)
        }
    }
}

/** The top of the line holding word [position], from the top of the page. */
private fun lineTop(m: Manuscript, position: Int, tops: Map<Int, Int>, layouts: Map<Int, TextLayoutResult>): Float? {
    if (m.words.isEmpty()) return null
    val word = m.words[position.coerceIn(0, m.words.size - 1)]
    val top = tops[word.paragraph] ?: return null
    val layout = layouts[word.paragraph] ?: return top.toFloat()
    val offset = (word.start - m.paragraphs[word.paragraph].start).coerceIn(0, layout.layoutInput.text.length)
    return top + layout.getLineTop(layout.getLineForOffset(offset))
}

/** The word at character [at] of the text, or the next one after it. */
private fun wordAt(m: Manuscript, at: Int): Int {
    val i = m.words.indexOfFirst { it.end > at }
    return if (i < 0) m.words.size else i
}

private fun status(ears: Ears, lost: Boolean): String = when (ears) {
    is Ears.Off -> "Press Listen and read aloud. Tap any word to start from there."
    is Ears.Listening -> {
        val where = if (ears.where == Where.PHONE) "Listening, on this phone." else "Listening, through Google's speech service."
        if (lost) "$where Off the page? It finds your place again when you're back on it." else where
    }
    is Ears.Trouble -> ears.words
}

private fun progress(m: Manuscript, position: Int): String {
    val total = m.words.size
    if (total == 0) return "No words"
    if (position >= total) return "At the end"
    return "Word %,d of %,d, %d%% through".format(position + 1, total, position * 100 / total)
}

private fun pace(m: Manuscript, position: Int, wpm: Int?, listenedMs: Long): String? {
    val parts = mutableListOf<String>()
    if (wpm != null && wpm > 0) {
        parts += "$wpm words a minute"
        parts += "about ${minutes((m.words.size - position).toDouble() / wpm)} left"
    }
    if (listenedMs >= 1_000) parts += "${clock(listenedMs)} so far"
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private fun minutes(m: Double): String = when {
    m < 1 -> "under a minute"
    m < 1.5 -> "1 minute"
    else -> "${m.roundToInt()} minutes"
}

private fun clock(ms: Long): String {
    val s = ms / 1_000
    return "%d:%02d".format(s / 60, s % 60)
}

private const val NEXT_WORDS = 4
private const val PLACE_AT = 0.3f
private const val WORDS_A_MINUTE = 130.0
