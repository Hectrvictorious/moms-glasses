package com.macedonga.visor.josh

import android.content.Context
import com.hectrvictorious.rehearse.Glasses
import com.hectrvictorious.rehearse.glasses.GlassesTools
import com.macedonga.visor.connection.AddResult
import com.macedonga.visor.connection.WebAppBluetooth
import com.macedonga.visor.connection.WebApps
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.outside.KitWebApps
import com.macedonga.visor.pairs.pairPrefs
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/**
 * The Landing and the boat in the glasses' own app list. Each entry is a page of Josh's (its own folder under glasses/ on
 * his GitHub Pages site, with the icon file the Display reads beside it) that asks this app through the Display's
 * Bluetooth scans to open its window, as Claude's landing_show and boat_show do. The entries go on the glasses once for
 * each pair, once the pages are online; the pages' origin gets to scan, which is their only way to the phone. Entries he
 * removes stay removed. Trap Stack and Emberdeep are there too: games that are all page and need nothing of the phone.
 */
class Launchers(
    private val context: Context,
    private val glasses: Glasses,
    private val connection: GlassesConnection,
    private val webApps: WebApps,
    private val bluetooth: WebAppBluetooth,
    private val kit: KitWebApps,
    private val log: EventLog,
) {
    /**
     * [url] is the page in its own folder; [older] the page 0.2.7 placed, used until the folder is online. [tool] opens
     * the window the page asks for; without one, the page is the app.
     */
    private class Entry(
        val window: String, val name: String, val url: String, val icon: String,
        val older: String? = null, val tool: String? = null, val opened: String = "",
    )

    private val entries = listOf(
        Entry("landing", "Landing", "$SITE/glasses/landing/", "$SITE/glasses/landing/icon.png", "$SITE/glasses/landing.html", GlassesTools.LANDING_SHOW, "Your Landing list is open."),
        Entry("boat", "Boat", "$SITE/glasses/boat/", "$SITE/glasses/boat/icon.png", "$SITE/glasses/boat.html", GlassesTools.BOAT_SHOW, "The boat is open."),
        Entry("traps", "Trap Stack", "$SITE/glasses/traps/", "$SITE/glasses/traps/icon.png"),
        Entry("emberdeep", "Emberdeep", "$SITE/glasses/emberdeep/", "$SITE/glasses/emberdeep/icon.png"),
    )

    // When each window last went off the Display, as far as the phone knows.
    private val closedAt = ConcurrentHashMap<String, Long>()

    fun start(scope: CoroutineScope) {
        kit.opener = ::open
        watch(scope, "landing", glasses.landingShowing)
        watch(scope, "boat", glasses.boatShowing)
        scope.launch {
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged().collectLatest { ready -> if (ready) place() }
        }
    }

    private fun watch(scope: CoroutineScope, window: String, showing: StateFlow<Boolean>) {
        scope.launch {
            var was = false
            showing.collect { now ->
                if (was && !now) closedAt[window] = System.currentTimeMillis()
                was = now
            }
        }
    }

    /** A page asks for its window. [again]: the page came back to the front, which a window just closed must not undo. */
    private suspend fun open(origin: String, window: String, again: Boolean): Pair<Boolean, String> {
        if (origin != ORIGIN) return false to "Only Josh's own pages open his windows."
        val none = false to "Josh's Glasses has no window called $window."
        val entry = entries.firstOrNull { it.window == window } ?: return none
        val tool = entry.tool ?: return none
        if (again && System.currentTimeMillis() - (closedAt[window] ?: 0) < AGAIN_MS) return false to CLOSED
        val reply = glasses.tools.answer(tool, JsonObject(emptyMap()))
        log.add("Launchers: ${entry.name} from the glasses' app list: ${if (reply.error) "not opened, ${reply.text}" else "opened"}")
        return !reply.error to if (reply.error) reply.text else entry.opened
    }

    /**
     * Each entry goes on the glasses once a pair, at its folder's page once that answers (until then at the older page),
     * and the pages' origin may scan. Entries 0.2.7 wrote with icons the Display could not read are mended first.
     */
    private suspend fun place() {
        val prefs = pairPrefs(context, PREFS, connection.pair.value)
        // The glasses' settings come in after the link; changing the list needs them.
        var waited = 0L
        while (!webApps.ready()) {
            if (waited >= READY_MS) return log.add("Launchers: the glasses' settings weren't ready; next time they connect")
            delay(RETRY_MS)
            waited += RETRY_MS
        }
        webApps.mendIcons()
        for (e in entries) {
            val want = listOfNotNull(e.url, e.older).firstOrNull { online(it) }
            if (want == null) {
                log.add("Launchers: ${e.name}'s page isn't online yet")
                continue
            }
            // 0.2.7 placed both at the older pages, and kept one flag for both once Bluetooth was allowed too.
            val had = prefs.getString(PLACED_URL + e.window, null)
                ?: e.older?.takeIf { prefs.getBoolean(PLACED_027, false) || webApps.apps.value.any { it.url == e.older } }
            if (had == want) continue
            val done = when {
                had == null -> when (val r = webApps.add(e.name, want, icon = e.icon)) {
                    AddResult.ADDED, AddResult.EXISTS -> true
                    AddResult.FULL, AddResult.NOT_HTTPS -> return log.add("Launchers: the glasses' app list took no more ($r)")
                    else -> false
                }
                // Gone from the list: he removed it, and it stays removed.
                webApps.apps.value.none { it.url == had } -> true
                else -> webApps.move(had, want, e.name, e.icon)
            }
            if (!done) return log.add("Launchers: ${e.name} didn't go on the glasses; next time they connect")
            prefs.edit().putString(PLACED_URL + e.window, want).apply()
            log.add("Launchers: ${e.name} is in the glasses' app list, at ${want.removePrefix(SITE)}")
        }
        // Reading the glasses' configuration can take a minute the first time.
        bluetooth.allow(SITE, true)?.let { log.add("Launchers: the pages can't reach the phone yet: $it") }
    }

    private suspend fun online(url: String): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL(url).openConnection() as HttpURLConnection
            c.requestMethod = "HEAD"
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            try {
                c.responseCode == HttpURLConnection.HTTP_OK
            } finally {
                c.disconnect()
            }
        }.getOrDefault(false)
    }

    companion object {
        const val ORIGIN = "https://hectrvictorious.github.io"
        const val SITE = "$ORIGIN/moms-glasses"
        const val CLOSED = "closed"
        private const val PREFS = "launchers"
        private const val PLACED_URL = "url_"
        private const val PLACED_027 = "placed"
        // Back on the glasses leaves the toolkit app, and the page comes to the front and asks through a Bluetooth scan:
        // seconds, more with the phone a way off. 6 s was too short; a window he closed came straight back (Dec 21).
        private const val AGAIN_MS = 30_000L
        private const val READY_MS = 120_000L
        private const val RETRY_MS = 10_000L
    }
}
