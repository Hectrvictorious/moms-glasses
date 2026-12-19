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
 * The Landing and the boat in the glasses' own app list. Each entry is a page of Josh's (glasses/ on his GitHub Pages
 * site, with each app's own icon) that asks this app through the Display's Bluetooth scans to open its window, as Claude's
 * landing_show and boat_show do. The entries go on the glasses once for each pair, once the pages are online; the pages'
 * origin gets to scan, which is their only way to the phone. Entries he removes stay removed.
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
    private class Entry(val window: String, val name: String, val url: String, val icon: String, val tool: String, val opened: String)

    private val entries = listOf(
        Entry("landing", "Landing", "$SITE/glasses/landing.html", "$ORIGIN/the-landing/icon-192.png", GlassesTools.LANDING_SHOW, "Your Landing list is open."),
        Entry("boat", "Boat", "$SITE/glasses/boat.html", "$ORIGIN/swans-island-boat/icon-192.png", GlassesTools.BOAT_SHOW, "The boat is open."),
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
        val entry = entries.firstOrNull { it.window == window } ?: return false to "Josh's Glasses has no window called $window."
        if (again && System.currentTimeMillis() - (closedAt[window] ?: 0) < AGAIN_MS) return false to CLOSED
        val reply = glasses.tools.answer(entry.tool, JsonObject(emptyMap()))
        log.add("Launchers: ${entry.name} from the glasses' app list: ${if (reply.error) "not opened, ${reply.text}" else "opened"}")
        return !reply.error to if (reply.error) reply.text else entry.opened
    }

    /** The entries go on the glasses, and the pages' origin may scan: once a pair, once the pages answer. */
    private suspend fun place() {
        val prefs = pairPrefs(context, PREFS, connection.pair.value)
        if (prefs.getBoolean(PLACED, false)) return
        if (!entries.all { online(it.url) }) return log.add("Launchers: the app list pages aren't online yet")
        // The glasses' settings come in after the link; adding needs them.
        var added = false
        for (attempt in 1..ATTEMPTS) {
            val results = entries.map { webApps.add(it.name, it.url, icon = it.icon) }
            if (results.all { it == AddResult.ADDED || it == AddResult.EXISTS }) {
                added = true
                break
            }
            if (results.any { it == AddResult.FULL || it == AddResult.NOT_HTTPS }) return log.add("Launchers: the glasses' app list took no more ($results)")
            delay(RETRY_MS)
        }
        if (!added) return log.add("Launchers: the glasses' settings weren't ready; next time they connect")
        // Reading the glasses' configuration can take a minute the first time.
        val why = bluetooth.allow(entries.first().url, true)
        if (why != null) return log.add("Launchers: the pages can't reach the phone yet: $why")
        prefs.edit().putBoolean(PLACED, true).apply()
        log.add("Launchers: Landing and Boat are in the glasses' app list")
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
        private const val PLACED = "placed"
        private const val AGAIN_MS = 6_000L
        private const val ATTEMPTS = 12
        private const val RETRY_MS = 10_000L
    }
}
