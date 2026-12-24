package com.hectrvictorious.rehearse

import android.app.Application
import android.content.ContentResolver
import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hectrvictorious.rehearse.follow.Follower
import com.hectrvictorious.rehearse.follow.Manuscript
import com.hectrvictorious.rehearse.follow.Pace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The open manuscript. */
class Opened(val id: String, val title: String, val manuscript: Manuscript)

/** The shelf of manuscripts and the one being rehearsed: where he is in it, how he's listened to, and his pace. */
class Rehearsal(app: Application) : AndroidViewModel(app) {
    private val library = Library(app)
    val folder = SermonFolder(app, library)

    /** The watched folder's name, for the shelf. */
    var folderName by mutableStateOf(folder.name)
        private set
    private val prefs = app.getSharedPreferences("reader", Context.MODE_PRIVATE)
    private val debuggable = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private val hearing = Hearing(app, ::heard)
    private var follower: Follower? = null
    private val pace = Pace()

    var shelf by mutableStateOf(library.all())
        private set

    /** Something to tell him on the shelf: why a file or a share couldn't be opened. */
    var notice by mutableStateOf<String?>(null)

    var opened by mutableStateOf<Opened?>(null)
        private set

    /** The home screen's tab: Today, Sermons or Glasses. Back on Sermons after a manuscript. */
    var tab by mutableIntStateOf(0)

    /** The first word not yet said. */
    var position by mutableIntStateOf(0)
        private set

    /** The last few things heard matched nothing near the place. */
    var lost by mutableStateOf(false)
        private set

    var textSize by mutableFloatStateOf(prefs.getFloat(SIZE, 30f))
        private set

    var wordsPerMinute by mutableStateOf<Int?>(null)
        private set

    /** Time spent listening in this rehearsal. */
    var listenedMs by mutableLongStateOf(0L)
        private set

    val ears: StateFlow<Ears> = hearing.state

    init {
        if (debuggable) {
            // Debug builds: the test phone opens a manuscript and "speaks" over adb (see TestEarsReceiver).
            viewModelScope.launch { TestEars.open.collect { take(Import.shared(it)) } }
            viewModelScope.launch { TestEars.heard.collect { (text, final) -> heard(text, final) } }
        }
    }

    /** New or changed sermons from the watched folder onto the shelf. */
    fun syncFolder(resolver: ContentResolver, quiet: Boolean = true) {
        if (folder.tree == null && !folder.onedrive.connected) return
        viewModelScope.launch {
            val said = withContext(Dispatchers.IO) { runCatching { folder.sync(resolver) }.getOrElse { "The sermons folder couldn't be read (${it.message})." } }
            shelf = library.all()
            if (said != null) say("folder: $said")
            if (said != null || !quiet) notice = said ?: "Nothing new in ${folder.name}."
        }
    }

    fun watchFolder(resolver: ContentResolver, uri: Uri) {
        runCatching { folder.watch(resolver, uri) }.onFailure {
            notice = "That folder can't be watched (${it.message})."
            return
        }
        folderName = folder.name
        syncFolder(resolver, quiet = false)
    }

    /** Signing in to OneDrive: the code he types on Microsoft's page, while it waits. */
    var onedriveCode by mutableStateOf<OneDrive.Code?>(null)
        private set

    /** Signs in to OneDrive with a code on Microsoft's page; then its Sermons folder is the one watched. */
    fun connectOneDrive(resolver: ContentResolver) {
        if (onedriveCode != null) return
        viewModelScope.launch {
            val code = withContext(Dispatchers.IO) { runCatching { folder.onedrive.start() } }.getOrElse {
                notice = "OneDrive sign-in didn't start (${it.message})."
                return@launch
            }
            onedriveCode = code
            val ok = withContext(Dispatchers.IO) { runCatching { folder.onedrive.finish(code) { onedriveCode !== code } }.getOrDefault(false) }
            if (onedriveCode !== code) return@launch
            onedriveCode = null
            if (!ok) {
                notice = "OneDrive sign-in didn't finish. Try again."
                return@launch
            }
            folder.useOneDrive(resolver)
            folderName = folder.name
            syncFolder(resolver, quiet = false)
        }
    }

    fun cancelOneDrive() {
        onedriveCode = null
    }

    fun stopFolder(resolver: ContentResolver) {
        folder.stop(resolver)
        folderName = null
    }

    fun take(result: Import.Result) {
        when (result) {
            is Import.Result.Text -> {
                notice = null
                open(library.add(result.text))
            }
            is Import.Result.Refused -> {
                say("refused: ${result.why}")
                notice = result.why
            }
        }
    }

    /** A file he opened or shared, read off the main thread. */
    fun takeFile(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { read(resolver, uri) }.getOrElse { Import.Result.Refused("That file couldn't be opened (${it.message}).") }
            }
            take(result)
        }
    }

    private fun read(resolver: ContentResolver, uri: Uri): Import.Result {
        val name = resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }.orEmpty()
        val type = resolver.getType(uri).orEmpty()
        val bytes = resolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                out.write(buffer, 0, n)
                if (out.size() > Import.MAX_BYTES) return Import.Result.Refused("That file is too big to be a manuscript.")
            }
            out.toByteArray()
        } ?: return Import.Result.Refused("That file couldn't be opened.")
        return Import.file(bytes, name, type)
    }

    fun open(id: String) {
        val text = library.text(id)
        if (text == null) {
            shelf = library.all()
            return
        }
        hearing.stop()
        library.touch(id)
        val manuscript = Manuscript.parse(text)
        val f = Follower(manuscript)
        f.jumpTo(library.place(id).coerceIn(0, manuscript.words.size))
        follower = f
        position = f.position
        lost = false
        pace.clear()
        wordsPerMinute = null
        listenedMs = 0
        opened = Opened(id, library.titleOf(id, text), manuscript)
        tab = 1
        shelf = library.all()
        say("opened ${opened?.title} (${manuscript.words.size} words), at word $position")
    }

    fun close() {
        stopListening()
        opened = null
        follower = null
        shelf = library.all()
    }

    fun delete(id: String) {
        library.delete(id)
        shelf = library.all()
    }

    /** He tapped a word: reading goes on from there. */
    fun jumpTo(word: Int) {
        val f = follower ?: return
        f.jumpTo(word)
        pace.clear()
        lost = false
        moved(f.position)
    }

    /** From the start again. */
    fun restart() = jumpTo(0)

    fun listen() {
        hearing.start()
        say("ears ${hearing.state.value}")
    }

    fun stopListening() {
        hearing.stop()
        opened?.let { library.keepPlace(it.id, position) }
    }

    /** The microphone was refused. */
    fun noMicrophone() {
        hearing.stop()
        notice = null
        say("no microphone")
    }

    fun bigger() = resize(textSize + 2f)

    fun smaller() = resize(textSize - 2f)

    private fun resize(size: Float) {
        textSize = size.coerceIn(MIN_SIZE, MAX_SIZE)
        prefs.edit().putFloat(SIZE, textSize).apply()
    }

    /** Once a second while listening: the pace, and the time spent. */
    fun tick(now: Long, listening: Boolean) {
        if (listening) listenedMs += 1_000
        wordsPerMinute = pace.wordsPerMinute(now)
    }

    /** Who else follows what the phone hears: the sermon on the Display. */
    var alsoHeard: ((String, Boolean) -> Unit)? = null

    private fun heard(text: String, final: Boolean) {
        alsoHeard?.invoke(text, final)
        val f = follower ?: return
        val before = f.position
        f.hear(text, final)
        lost = f.lost
        if (f.position != before) moved(f.position)
    }

    private fun moved(to: Int) {
        position = to
        pace.mark(android.os.SystemClock.elapsedRealtime(), to)
        opened?.let { library.keepPlace(it.id, to) }
        say("at word $to of ${follower?.manuscript?.words?.size}")
    }

    /** Debug builds: what happened, for the test phone to read in logcat. */
    private fun say(what: String) {
        if (debuggable) Log.i("Rehearse", what)
    }

    override fun onCleared() {
        hearing.stop()
    }

    private companion object {
        const val SIZE = "size"
        const val MIN_SIZE = 18f
        const val MAX_SIZE = 60f
    }
}

/** Debug builds only: the test phone opens a manuscript and feeds in words as if heard, over adb. */
object TestEars {
    val open = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val heard = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 64)
}
