package com.hectrvictorious.rehearse

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import com.hectrvictorious.rehearse.boat.BoatBook
import com.hectrvictorious.rehearse.boat.BoatEnds
import com.hectrvictorious.rehearse.boat.FamilyKey
import com.hectrvictorious.rehearse.glasses.BoatScreen
import com.hectrvictorious.rehearse.glasses.ClaudeScreen
import com.hectrvictorious.rehearse.glasses.GlassesTools
import com.hectrvictorious.rehearse.glasses.LandingScreen
import com.hectrvictorious.rehearse.glasses.ListDay
import com.hectrvictorious.rehearse.glasses.PhoneScreen
import com.hectrvictorious.rehearse.glasses.PhoneScreenWindow
import com.hectrvictorious.rehearse.glasses.Picture
import com.hectrvictorious.rehearse.glasses.PictureEnds
import com.hectrvictorious.rehearse.glasses.Pictures
import com.hectrvictorious.rehearse.glasses.Sermon
import com.hectrvictorious.rehearse.glasses.SermonShelf
import com.hectrvictorious.rehearse.glasses.Teleprompter
import com.hectrvictorious.rehearse.glasses.WebPictures
import com.hectrvictorious.rehearse.landing.Ends
import com.hectrvictorious.rehearse.landing.FileShelf
import com.hectrvictorious.rehearse.landing.HttpNet
import com.hectrvictorious.rehearse.landing.Landing
import com.hectrvictorious.rehearse.landing.LandingBook
import com.hectrvictorious.rehearse.landing.LandingKey
import com.macedonga.visor.kit.KitException
import com.macedonga.visor.kit.Visor
import com.macedonga.visor.kit.protocol.ErrorCode
import com.macedonga.visor.kit.protocol.Scope
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

/** How Josh's Glasses stands with Visor, the app that runs the glasses. */
sealed interface Link {
    /** Not connecting: "Connect to my glasses" is off. */
    data object Off : Link

    /** Visor isn't on this phone. */
    data object NoVisor : Link

    data object Connecting : Link

    /** Connected. [cards]: the Today card is on the Display. [tools]: Claude has the tools. */
    data class Open(val scopes: Set<Scope>, val cards: Boolean, val tools: Boolean, val display: Boolean) : Link

    /** Couldn't connect, and why; it tries again by itself. */
    data class Trouble(val why: String) : Link
}

/**
 * The glasses' side of the app, one for the whole app: The Landing as this phone holds it, and the connection to
 * Visor that puts the Today card on the Display, hears its taps, answers Claude's tool calls, and shows a sermon or
 * the day's list in a window of its own on the Display. [GlassesService] runs the connection; the screens watch
 * [book] and [link].
 */
class Glasses(context: Context) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val debuggable = app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
    private val prefs = app.getSharedPreferences("glasses", Context.MODE_PRIVATE)
    private val keys = KeyKeeper(File(app.filesDir, "landing/key.sealed"))
    private val shelf = FileShelf(File(app.filesDir, "landing/book"))
    private val nudge = Channel<Unit>(Channel.CONFLATED)

    private val _book = MutableStateFlow<LandingBook?>(null)

    /** The Landing, or null until it is linked. */
    val book: StateFlow<LandingBook?> = _book.asStateFlow()

    private val _link = MutableStateFlow<Link>(Link.Off)
    val link: StateFlow<Link> = _link.asStateFlow()

    @Volatile private var visor: Visor? = null

    private val _connecting = MutableStateFlow(prefs.getBoolean(CONNECT, false))

    /** Whether "Connect to my glasses" is on: the service runs, and starts again after a restart. */
    val connecting: StateFlow<Boolean> = _connecting.asStateFlow()

    /** Turns "Connect to my glasses" on or off, the service with it (inside the glasses app, its own job). */
    fun connect(on: Boolean) {
        prefs.edit().putBoolean(CONNECT, on).apply()
        _connecting.value = on
        val inside = source
        when {
            inside == null -> if (on) GlassesService.start(app) else GlassesService.stop(app)
            on -> synchronized(this) { if (insideJob?.isActive != true) insideJob = scope.launch { run() } }
            else -> synchronized(this) {
                insideJob?.cancel()
                insideJob = null
                stopped()
            }
        }
    }

    /** Where the glasses are reached when this is part of the glasses app itself, instead of Visor beside it. */
    interface Source {
        fun installed(): Boolean

        suspend fun connect(): Visor
    }

    @Volatile private var source: Source? = null
    private var insideJob: Job? = null

    /** Inside the glasses app: connects through [inside] from now on, always, with no service or switch of its own. */
    fun embed(inside: Source) {
        source = inside
        connect(true)
    }

    /** Part of the glasses app: no service or start at boot of its own. */
    val embedded: Boolean get() = source != null

    // Our own window on the Display, following his voice; Meta's teleprompter where the Display can't draw it.
    private val teleprompter = OwnPrompter({ visor }, scope, ::say)

    /** Whether a sermon is on the Display now, as far as the phone knows. */
    val sermonShowing: StateFlow<Boolean> get() = teleprompter.showing

    /** Why the Display can't hear him read, or null while it can. */
    val sermonTrouble: StateFlow<String?> get() = teleprompter.trouble

    /** The glasses connected afresh. */
    fun glassesBack() = teleprompter.askAgain()

    /** What the phone heard him say moves the sermon on the Display too. */
    fun sermonHeard(text: String, final: Boolean) = teleprompter.hear(text, final)

    // The Landing as the list's window takes it: today's page and the taps still to send, again at each change.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val listDays: Flow<ListDay?> = _book.flatMapLatest { b ->
        if (b == null) flowOf(null) else combine(b.docs, b.status) { _, status -> ListDay(b.today(), status.waiting) }
    }

    // The Landing's list in its own window on the Display, checked off with the band.
    private val landingWindow = LandingWindow({ visor }, listDays, ::tick, scope, ::say)

    /** Whether the list is on the Display now, as far as the phone knows. */
    val landingShowing: StateFlow<Boolean> get() = landingWindow.showing

    // The boat app: its site's weather and notices for anyone, the family's news with its family link.
    private val boatKeys = KeyKeeper(File(app.filesDir, "boat/key.sealed"), alias = "swans-island-boat")

    /** The Swan's Island boat as this phone holds it. */
    val boat = BoatBook(FileShelf(File(app.filesDir, "boat/book")), HttpNet("JoshsGlasses"), ::boatEnds)

    // The boat in its own window on the Display, the next boat each way.
    private val boatWindow = BoatOnDisplay({ visor }, boat.day, { force -> boat.refresh(force) }, scope, ::say)

    /** Whether the boat is on the Display now, as far as the phone knows. */
    val boatShowing: StateFlow<Boolean> get() = boatWindow.showing

    /** Inside the glasses app: Josh's own phone screen, through the app's own Accessibility service; null where this app can't see it. */
    @Volatile var phoneScreen: PhoneScreen? = null

    // His phone's screen in its own window on the Display, a picture at a time, picked through with the band.
    private val phoneWindow = PhoneOnDisplay({ visor }, { phoneScreen }, scope, ::say)

    /** Whether the phone's screen is on the Display now, as far as the phone knows. */
    val phoneShowing: StateFlow<Boolean> get() = phoneWindow.showing

    // Pictures from the web for Claude to show; the test phone's pretend sites are on the computer beside it.
    private val pictures = Pictures(WebPictures { at -> testPictures() != null || WebPictures.onTheInternet(at) }, scope) {
        testPictures()?.let { PictureEnds(it + "wikipedia.json", it + "commons.json", it + "openverse.json") } ?: PictureEnds.LIVE
    }

    private fun testPictures(): String? = if (debuggable) prefs.getString("test.pictures", null) else null

    /** Debug builds only: where pictures are looked for on the test phone. */
    fun testPictures(site: String) {
        if (debuggable) prefs.edit().putString("test.pictures", site).apply()
    }

    // Words Claude writes for him and pictures it finds, in their own window on the Display.
    private val claudeWindow = ClaudeOnDisplay(
        { visor },
        { picture -> withContext(Dispatchers.Default) { pictures.bytes(picture)?.let(PictureFit::uri) } },
        scope,
        ::say,
    )

    // One window of ours on the Display at a time: the sermon, the list, the boat, the phone and what Claude shows each make
    // way for the others.
    private val sermonScreen = object : Teleprompter {
        override suspend fun show(title: String, text: String) {
            landingWindow.close()
            boatWindow.close()
            phoneWindow.close()
            claudeWindow.close()
            teleprompter.show(title, text)
        }

        override suspend fun close() = teleprompter.close()
    }
    private val listScreen = object : LandingScreen {
        override suspend fun show() {
            teleprompter.leave()
            boatWindow.close()
            phoneWindow.close()
            claudeWindow.close()
            landingWindow.show()
        }

        override suspend fun close() = landingWindow.close()
    }
    private val boatScreen = object : BoatScreen {
        override suspend fun show() {
            // What the phone has shows at once; news on its way follows by itself.
            scope.launch { runCatching { boat.refresh() } }
            teleprompter.leave()
            landingWindow.close()
            phoneWindow.close()
            claudeWindow.close()
            boatWindow.show()
        }

        override suspend fun close() = boatWindow.close()
    }
    private val phoneScreenWindow = object : PhoneScreenWindow {
        override suspend fun show() {
            teleprompter.leave()
            landingWindow.close()
            boatWindow.close()
            claudeWindow.close()
            phoneWindow.show()
        }

        override suspend fun close() = phoneWindow.close()
    }

    private val claudeScreen = object : ClaudeScreen {
        override suspend fun words(title: String, text: String): Int {
            makeWay()
            return claudeWindow.words(title, text)
        }

        override suspend fun pictures(found: List<Picture>): List<Picture> {
            makeWay()
            return claudeWindow.pictures(found)
        }

        override suspend fun close() = claudeWindow.close()

        private suspend fun makeWay() {
            teleprompter.leave()
            landingWindow.close()
            boatWindow.close()
            phoneWindow.close()
        }
    }

    private val display: Boolean get() = (_link.value as? Link.Open)?.display == true

    val tools = GlassesTools(
        book = { _book.value },
        shelf = object : SermonShelf {
            override fun list(): List<Sermon> {
                // Asked from the glasses, the folder may hold a sermon the phone's shelf hasn't been opened to take yet.
                val library = Library(app)
                runCatching { SermonFolder(app, library).sync(app.contentResolver) }.onFailure { say("sermons folder: ${it.message}") }
                return library.all().map { Sermon(it.id, it.title, it.words) }
            }

            override fun text(id: String) = Library(app).text(id)
        },
        prompter = { if (display) sermonScreen else null },
        scope = scope,
        phone = { phoneClaude },
        duet = { phoneDuet },
        window = { if (display) listScreen else null },
        boat = { boat },
        boatWindow = { if (display) boatScreen else null },
        phoneWindow = { if (display && phoneScreen != null) phoneScreenWindow else null },
        phoneOffered = { phoneScreen != null },
        screen = { if (display) claudeScreen else null },
        pictures = pictures,
    )

    /** Inside the glasses app: opens the Claude app on the phone, for Claude's phone_claude tool. */
    @Volatile var phoneClaude: (() -> String)? = null

    /** The same for the Claude Duet app, for the phone_duet tool. */
    @Volatile var phoneDuet: (() -> String)? = null

    private val _nudging = MutableStateFlow(prefs.getBoolean(NUDGE, false))

    /** Whether timed lines and planned boats come up on the Display by themselves. Off until turned on. */
    val nudging: StateFlow<Boolean> = _nudging.asStateFlow()

    fun nudge(on: Boolean) {
        prefs.edit().putBoolean(NUDGE, on).apply()
        _nudging.value = on
    }

    private val nudger = Nudger(
        on = { _nudging.value },
        quiet = { teleprompter.showing.value },
        today = { _book.value?.today() },
        boat = { boat.day.value },
        shown = { prefs.getStringSet(NUDGED, null).orEmpty().toSet() },
        keep = { prefs.edit().putStringSet(NUDGED, it).apply() },
        post = { id, title, text -> visor?.notify?.post(id, title, text) ?: throw IllegalStateException("the glasses aren't connected") },
        say = ::say,
    )

    private val served = GlassesLink(_book, tools, ::tick, ::say, debuggable)

    init {
        keys.read()?.let(LandingKey::from)?.let(::open)
        boatKeys.read()?.let(FamilyKey::from)?.let(boat::use)
    }

    // --- The Landing ---------------------------------------------------------------------------------------------------

    /** Links The Landing from the link its phone app copies (or the key alone). False when [text] holds no key. */
    fun linkLanding(text: String): Boolean {
        val key = LandingKey.from(text) ?: return false
        if (_book.value?.key?.raw == key.raw) return true
        LandingBook.wipe(shelf)
        keys.write(key.raw)
        open(key)
        say("linked The Landing (${key.fp})")
        return true
    }

    fun unlinkLanding() {
        keys.delete()
        LandingBook.wipe(shelf)
        _book.value = null
        say("unlinked The Landing")
    }

    /** Checks for news now instead of at the next turn. */
    fun syncNow() {
        nudge.trySend(Unit)
    }

    /** Ticks or unticks [key] on today's page, as a tap on the card or the phone's list. */
    fun tick(key: String, done: Boolean) {
        val book = _book.value ?: return
        val today = book.today() ?: return
        val writes = Landing.tick(book.docs.value, today, key, done, System.currentTimeMillis())
        if (writes.isEmpty()) return
        scope.launch {
            book.write(writes)
            say("${if (done) "ticked" else "unticked"} $key")
            runCatching { book.flush() }
            nudge.trySend(Unit)
        }
    }

    private fun open(key: LandingKey) {
        _book.value = LandingBook(key, shelf, HttpNet("JoshsGlasses"), ends())
        nudge.trySend(Unit)
    }

    /** Where The Landing lives. A debug build on the test phone may point it at a pretend relay instead. */
    private fun ends(): Ends {
        if (!debuggable) return Ends.LIVE
        val relay = prefs.getString("test.relay", null) ?: return Ends.LIVE
        return Ends(prefs.getString("test.edition", "")!!, relay, prefs.getString("test.archive", "")!!)
    }

    /** Debug builds only: The Landing's ends on the test phone, then links [text]. */
    fun testEnds(edition: String, relay: String, archive: String) {
        if (!debuggable) return
        prefs.edit().putString("test.edition", edition).putString("test.relay", relay).putString("test.archive", archive).apply()
        _book.value?.key?.let(::open)
    }

    // --- The boat app ----------------------------------------------------------------------------------------------------

    /** Links the boat app from its family link (Info, Shared between Josh & Sarah). False when [text] holds none. */
    fun linkBoat(text: String): Boolean {
        val key = FamilyKey.from(text) ?: return false
        boatKeys.write(key.raw)
        boat.use(key)
        scope.launch { runCatching { boat.refresh(force = true) } }
        say("linked the boat app (${key.fp})")
        return true
    }

    fun unlinkBoat() {
        boatKeys.delete()
        boat.use(null)
        say("unlinked the boat app")
    }

    /** Puts the boat on the Display in its own window; the reason when it can't. */
    suspend fun showBoat(): String? {
        if (!display) return away()
        return runCatching { boatScreen.show() }.exceptionOrNull()?.let { it.message ?: "The Display didn't take it." }
    }

    suspend fun closeBoat() {
        runCatching { boatWindow.close() }
    }

    /** Puts the phone's own screen on the Display in its own window; the reason when it can't. */
    suspend fun showPhoneScreen(): String? {
        if (!display) return away()
        return runCatching { phoneScreenWindow.show() }.exceptionOrNull()?.let { it.message ?: "The Display didn't take it." }
    }

    suspend fun closePhoneScreen() {
        runCatching { phoneWindow.close() }
    }

    /** Where the boat app lives. A debug build on the test phone may point it at a pretend site instead. */
    private fun boatEnds(): BoatEnds {
        if (!debuggable) return BoatEnds.LIVE
        val site = prefs.getString("test.boat.site", null) ?: return BoatEnds.LIVE
        return BoatEnds(site, prefs.getString("test.boat.relay", "")!!)
    }

    /** Debug builds only: the boat app's site and relay on the test phone. */
    fun testBoatEnds(site: String, relay: String) {
        if (!debuggable) return
        prefs.edit().putString("test.boat.site", site).putString("test.boat.relay", relay).apply()
    }

    // --- Visor ---------------------------------------------------------------------------------------------------------

    /** Connects to Visor and serves the glasses until cancelled, connecting again whenever the connection ends. */
    suspend fun run() {
        val release = want()
        try {
            serveVisor()
        } finally {
            release()
        }
    }

    private suspend fun serveVisor() {
        var wait = 2_000L
        while (true) {
            val inside = source
            if (inside == null && !Visor.isInstalled(app) || inside?.installed() == false) {
                _link.value = Link.NoVisor
                delay(15_000)
                continue
            }
            _link.value = Link.Connecting
            val v = try {
                withTimeout(45_000) { inside?.connect() ?: Visor.connect(app) }
            } catch (x: TimeoutCancellationException) {
                trouble("Visor didn't answer. Is it set up?")
                null
            } catch (x: KitException) {
                trouble(
                    when (x.code) {
                        ErrorCode.VISOR_MISSING -> "Visor isn't installed."
                        ErrorCode.VISOR_TOO_OLD -> "This Visor is too old for Josh's Glasses. Update Visor."
                        else -> x.message ?: "Visor turned the connection down."
                    },
                )
                null
            }
            if (v != null) {
                wait = 2_000L
                visor = v
                val nudges = scope.launch { nudger.run() }
                try {
                    served.serve(v) { _link.value = it }
                } catch (x: CancellationException) {
                    throw x
                } catch (x: Exception) {
                    trouble(x.message ?: x.javaClass.simpleName)
                } finally {
                    nudges.cancel()
                    visor = null
                    v.close()
                }
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(60_000)
        }
    }

    /** The connection ended: the service stopped. */
    fun stopped() {
        visor?.close()
        visor = null
        _link.value = Link.Off
    }

    /** Ends this connection so the next one sees what changed, such as new scopes. */
    fun reconnect() {
        visor?.close()
    }

    private var wanted = 0
    private var keeping: Job? = null

    /**
     * Keeps The Landing fresh while something wants it, the connection to the glasses or a screen on view, and checks
     * at once. Call what it returns when done.
     */
    fun want(): () -> Unit {
        synchronized(this) {
            if (wanted++ == 0) keeping = scope.launch { keepSynced() }
        }
        nudge.trySend(Unit)
        var released = false
        return {
            synchronized(this) {
                if (!released) {
                    released = true
                    if (--wanted == 0) {
                        keeping?.cancel()
                        keeping = null
                    }
                }
            }
        }
    }

    /** Fetches The Landing's news every few minutes, and sends waiting taps as soon as the relay takes them. */
    private suspend fun keepSynced() {
        while (true) {
            val book = _book.value
            if (book != null) {
                try {
                    book.sync()
                } catch (x: CancellationException) {
                    throw x
                } catch (x: Exception) {
                    say("sync failed: ${x.message}")
                }
            }
            // A planned boat's nudge needs the family's news; it looks only when the last look is old.
            if (_nudging.value && boat.day.value.linked) runCatching { boat.refresh() }.onFailure { if (it is CancellationException) throw it }
            val now = System.currentTimeMillis()
            val wait = book?.retryAt()?.let { (it - now).coerceIn(5_000, SYNC_MS) } ?: SYNC_MS
            withTimeoutOrNull(wait) { nudge.receive() }
        }
    }

    // --- The reader ------------------------------------------------------------------------------------------------------

    /** Puts manuscript [id] on the Display's teleprompter; the reason when it can't. */
    suspend fun showSermon(id: String): String? {
        if ((_link.value as? Link.Open)?.display != true) return away()
        val library = Library(app)
        val text = library.text(id) ?: return "That manuscript is gone."
        return runCatching { sermonScreen.show(library.titleOf(id, text), text) }.exceptionOrNull()?.let { it.message ?: "The Display didn't take it." }
    }

    suspend fun closeSermon() {
        runCatching { teleprompter.close() }
    }

    /** Puts today's list on the Display in its own window; the reason when it can't. */
    suspend fun showLanding(): String? {
        if (!display) return away()
        if (_book.value == null) return "Link The Landing first."
        return runCatching { listScreen.show() }.exceptionOrNull()?.let { it.message ?: "The Display didn't take it." }
    }

    suspend fun closeLanding() {
        runCatching { landingWindow.close() }
    }

    private fun trouble(why: String) {
        _link.value = Link.Trouble(why)
        say("trouble: $why")
    }

    /** Why nothing can go on the Display now, and what to do about it. */
    private fun away(): String = when {
        !embedded -> "Turn on Connect to my glasses, and let Josh's Glasses use the Display, first."
        _link.value is Link.Open -> "The glasses' screen isn't ready yet. Try again in a moment."
        else -> "The glasses aren't connected. The app is looking for them: put them on, near your phone."
    }

    /** Where the notes go beside logcat: the glasses app's own log, the one Josh can send. */
    @Volatile var log: ((String) -> Unit)? = null

    private fun say(what: String) {
        Log.i(TAG, what)
        log?.invoke(what)
    }

    companion object {
        private const val TAG = "Glasses"
        private const val CONNECT = "connect"
        private const val NUDGE = "nudge"
        private const val NUDGED = "nudged"
        private const val SYNC_MS = 5 * 60_000L
        private const val TOOL_MS = 13_000L
    }
}
