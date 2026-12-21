package com.macedonga.visor.update

import android.app.Activity
import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.JOSH
import com.macedonga.visor.MainActivity
import com.macedonga.visor.R
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * A release on GitHub, where its APK downloads from, and its published SHA-256 when there is one. [helper] and
 * [helperSum] are the screen helper's APK and sum in the same release, when it carries one.
 */
data class Release(val version: String, val url: String, val sum: String? = null, val helper: String? = null, val helperSum: String? = null)

/**
 * Asks GitHub for the latest release twice a day while Visor runs, and tells once about each newer one. Josh's Glasses
 * asks every hour and installs a newer one itself: once his glasses have been off for a few minutes, so it never cuts
 * into a sermon or a walk, or at once when he taps Install. Android asks him once to let the app install its updates.
 */
@Singleton
class Updates @Inject constructor(
    @ApplicationContext private val context: Context,
    private val installer: SelfInstall,
    private val connection: GlassesConnection,
    private val log: EventLog,
) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _newer = MutableStateFlow(if (BuildConfig.TAGGED && _enabled.value) saved()?.takeIf { newerThan(it.version, BuildConfig.VERSION_NAME) } else null)
    /** The latest release, when it is newer than this build. */
    val newer: StateFlow<Release?> = _newer.asStateFlow()

    // Josh's Glasses: since when his glasses have been off or not worn; null while he wears them.
    @Volatile
    private var awaySince: Long? = null

    // Debug builds: the test phone's word on the glasses, in place of the connection's.
    @Volatile
    private var testAway: Boolean? = null

    fun start() {
        if (loop != null || !BuildConfig.TAGGED) return
        if (JOSH) {
            sayIfUpdated()
            scope.launch {
                connection.state.map { it.link != LinkState.READY || it.device?.worn == false }.distinctUntilChanged()
                    .collect { away -> if (testAway == null) awaySince = if (away) System.currentTimeMillis() else null }
            }
        }
        tick()
    }

    private fun tick() {
        val every = if (JOSH) JOSH_EVERY_MS else EVERY_MS
        loop = scope.launch {
            while (true) {
                if (_enabled.value && System.currentTimeMillis() - prefs.getLong(KEY_CHECKED, 0) > every) check()
                if (JOSH) runCatching { installWhileAway() }
                delay(testMs(KEY_TEST_TICK) ?: if (JOSH) JOSH_TICK_MS else TICK_MS)
            }
        }
    }

    /**
     * Josh's Glasses puts a newer release on by itself once his glasses have been off or not worn for [AWAY_MS], and
     * the app isn't on his screen: it closes, and says once it is back that it updated.
     */
    private suspend fun installWhileAway() {
        val newer = _newer.value ?: return
        val since = awaySince ?: return
        if (System.currentTimeMillis() - since < (testMs(KEY_TEST_AWAY) ?: AWAY_MS) || onScreen()) return
        if (!installer.allowed() || !installer.worthTrying(newer.version)) return
        log.add("Update: the glasses have been away ${(System.currentTimeMillis() - since) / 1000} s, so ${newer.version} goes on now")
        installer.install(newer)
    }

    // One of the app's screens in front: he is using it, so it doesn't close under him.
    private fun onScreen(): Boolean {
        val me = ActivityManager.RunningAppProcessInfo().also { ActivityManager.getMyMemoryState(it) }
        return me.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    /** Whether the app may install its own updates (Android's "Install unknown apps", for this app). */
    fun installsItself(): Boolean = installer.allowed()

    /** Android's page for letting the app install its updates; back from it, [backFromAsking] goes on. */
    fun askToInstall(context: Context) {
        prefs.edit().putLong(KEY_ASKED, System.currentTimeMillis()).apply()
        val page = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + this.context.packageName))
        if (context !is Activity) page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(page) }
    }

    /**
     * Josh's Glasses, from his tap on the notice or on About: the newer release goes on now, and the app opens again
     * after. The first time, Android's page for letting the app install its updates opens instead.
     */
    fun installNow(context: Context) {
        val newer = _newer.value ?: return
        if (!installer.allowed()) {
            askToInstall(context)
            Toast.makeText(context, R.string.update_allow_toast, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(context, context.getString(R.string.update_installing, newer.version), Toast.LENGTH_LONG).show()
        prefs.edit().putBoolean(KEY_REOPEN, true).apply()
        scope.launch {
            val (handed, words) = installer.install(newer, tapped = true)
            if (handed) return@launch
            prefs.edit().remove(KEY_REOPEN).apply()
            withContext(Dispatchers.Main) { Toast.makeText(this@Updates.context, words, Toast.LENGTH_LONG).show() }
        }
    }

    /**
     * Back in the app: if he was just on Android's page and allowed it there, the update he asked for goes on. (The
     * app can come back new: Android may close it when that switch changes.)
     */
    fun backFromAsking(context: Context) {
        val asked = prefs.getLong(KEY_ASKED, 0)
        if (asked == 0L) return
        val allowed = installer.allowed()
        if (allowed || System.currentTimeMillis() - asked > ASKED_MS) prefs.edit().remove(KEY_ASKED).apply()
        if (allowed && System.currentTimeMillis() - asked <= ASKED_MS) installNow(context)
    }

    /** After Josh's Glasses updated itself: a quiet word that it did, and back on screen if he tapped Install. */
    private fun sayIfUpdated() {
        val ran = prefs.getString(KEY_RAN, null)
        val reopen = prefs.getBoolean(KEY_REOPEN, false)
        prefs.edit().putString(KEY_RAN, BuildConfig.VERSION_NAME).remove(KEY_REOPEN).apply()
        if (ran == null || !newerThan(BuildConfig.VERSION_NAME, ran)) return
        log.add("Update: Josh's Glasses ${BuildConfig.VERSION_NAME} is on, after $ran")
        val manager = context.getSystemService(NotificationManager::class.java)
        // The notice of this release goes; one of a newer release stays.
        if (_newer.value == null) manager.cancel(NOTIFICATION_ID)
        manager.createNotificationChannel(NotificationChannel(DONE_CHANNEL, context.getString(R.string.update_done_channel), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(
            context, 4, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, DONE_CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(context.getString(R.string.update_done, BuildConfig.VERSION_NAME))
            .setContentText(context.getString(R.string.update_done_text, ran))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(DONE_NOTIFICATION_ID, notification)
        // Its companion device association lets the app open its screen from here; without one, the notice is there.
        if (reopen) runCatching { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun setEnabled(on: Boolean) {
        _enabled.value = on
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        if (on) scope.launch { check() } else _newer.value = null
    }

    /** Asks GitHub now, for the bridge: the newer release, or null when this build is the latest or GitHub is out of reach. */
    fun checkNow(): Release? {
        check()
        return _newer.value
    }

    /** The latest release as GitHub has it now, newer or not: where the screen helper comes from. */
    fun latestNow(): Release? = runCatching { latest() }.getOrNull()

    private fun check() {
        if (!BuildConfig.TAGGED) return
        // Offline or rate limited: the next tick tries again.
        val latest = runCatching { latest() }.getOrNull() ?: return
        prefs.edit().putLong(KEY_CHECKED, System.currentTimeMillis())
            .putString(KEY_VERSION, latest.version).putString(KEY_URL, latest.url).putString(KEY_SUM, latest.sum).apply()
        val newer = latest.takeIf { newerThan(it.version, BuildConfig.VERSION_NAME) }
        _newer.value = newer
        // A phone that installs its own updates gets no notice: the bridge installs it while the glasses are off. Josh's
        // Glasses has no bridge of its own, so he always hears.
        if (newer != null && (JOSH || !installer.allowed()) && prefs.getString(KEY_TOLD, null) != newer.version) {
            notifyRelease(newer)
            prefs.edit().putString(KEY_TOLD, newer.version).apply()
        }
    }

    private fun saved(): Release? {
        val version = prefs.getString(KEY_VERSION, null) ?: return null
        return Release(version, prefs.getString(KEY_URL, null) ?: return null, prefs.getString(KEY_SUM, null))
    }

    /** Debug builds: where a test phone finds its releases, in place of GitHub's. */
    internal fun useTestReleases(url: String) {
        check(BuildConfig.DEBUG)
        prefs.edit().putString(KEY_TEST_LATEST, url).remove(KEY_CHECKED).commit()
    }

    /** Debug builds: the test phone's ticks and how long its glasses count as away, in milliseconds; kept across updates. */
    internal fun useTestTiming(tickMs: Long, awayMs: Long) {
        check(BuildConfig.DEBUG)
        prefs.edit().putLong(KEY_TEST_TICK, tickMs).putLong(KEY_TEST_AWAY, awayMs).commit()
        if (loop == null) return
        loop?.cancel()
        tick()
    }

    /** Debug builds: the test phone's glasses, away (off or not worn) or worn, in place of the connection's word. */
    internal fun useTestGlasses(away: Boolean) {
        check(BuildConfig.DEBUG)
        testAway = away
        awaySince = if (away) System.currentTimeMillis() else null
    }

    private fun testMs(key: String): Long? = if (BuildConfig.DEBUG) prefs.getLong(key, 0).takeIf { it > 0 } else null

    private fun latest(): Release? {
        val own = if (JOSH) RELEASES else LATEST
        val where = if (BuildConfig.DEBUG) prefs.getString(KEY_TEST_LATEST, null) ?: own else own
        val http = URL(where).openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 10_000
            http.readTimeout = 10_000
            http.setRequestProperty("Accept", "application/vnd.github+json")
            http.setRequestProperty("User-Agent", "Visor")
            if (http.responseCode != 200) return null
            val body = http.inputStream.use { it.readBytes().decodeToString() }.trim()
            // Josh's Glasses' releases are never the latest (that is Super Twila's): the newest one tagged glasses-v.
            val json = if (body.startsWith("[")) {
                val list = JSONArray(body)
                (0 until list.length()).map(list::getJSONObject)
                    .firstOrNull { !it.optBoolean("draft") && it.optString("tag_name").startsWith(BuildConfig.RELEASE_TAG) } ?: return null
            } else {
                JSONObject(body)
            }
            val assets = json.optJSONArray("assets")
            val all = assets?.let { a -> (0 until a.length()).map(a::getJSONObject) }.orEmpty()
            // A release can carry more than one app; this one is super-twila-<version>.apk (or joshs-glasses-), with its sum beside it.
            val apk = all.firstOrNull { OWN_APK.matches(it.optString("name")) }
            val sum = apk?.let { a -> all.firstOrNull { it.optString("name") == a.optString("name") + ".sha256" } }
            val helper = all.firstOrNull { HELPER_APK.matches(it.optString("name")) }
            val helperSum = helper?.let { h -> all.firstOrNull { it.optString("name") == h.optString("name") + ".sha256" } }
            return Release(
                json.getString("tag_name").removePrefix(BuildConfig.RELEASE_TAG),
                apk?.optString("browser_download_url") ?: json.getString("html_url"),
                sum?.optString("browser_download_url"),
                helper?.optString("browser_download_url"),
                helperSum?.optString("browser_download_url"),
            )
        } finally {
            http.disconnect()
        }
    }

    private fun notifyRelease(release: Release) {
        val manager = context.getSystemService(NotificationManager::class.java)
        // Her phone's notice waits quietly in the shade; his pops up. A channel keeps the importance it was made with.
        val channel = if (JOSH) JOSH_CHANNEL else CHANNEL
        if (JOSH) manager.deleteNotificationChannel(CHANNEL)
        val importance = if (JOSH) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_LOW
        manager.createNotificationChannel(NotificationChannel(channel, context.getString(R.string.update_channel), importance))
        val open = Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_UPDATE)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val download = PendingIntent.getActivity(context, 2, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val text = when {
            !JOSH -> R.string.update_ready_text
            installer.allowed() -> R.string.update_ready_josh
            else -> R.string.update_ready_josh_ask
        }
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(context.getString(R.string.update_ready, release.version))
            .setContentText(context.getString(text))
            .setStyle(Notification.BigTextStyle().bigText(context.getString(text)))
            .setContentIntent(download)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    private companion object {
        // Super Twila's own releases, built from Josh's copy of Visor.
        const val LATEST = "https://api.github.com/repos/Hectrvictorious/moms-glasses/releases/latest"
        // Josh's Glasses' releases, among the rest.
        const val RELEASES = "https://api.github.com/repos/Hectrvictorious/moms-glasses/releases?per_page=30"
        const val CHANNEL = "updates"
        const val JOSH_CHANNEL = "updates_popup"
        const val NOTIFICATION_ID = 8
        const val EVERY_MS = 12 * 60 * 60 * 1000L
        const val TICK_MS = 60 * 60 * 1000L
        const val JOSH_EVERY_MS = 60 * 60 * 1000L
        const val JOSH_TICK_MS = 60 * 1000L
        // His glasses off or not worn for this long before an update goes on by itself.
        const val AWAY_MS = 5 * 60 * 1000L
        // Back from Android's page within this long: the update he asked for goes on.
        const val ASKED_MS = 10 * 60 * 1000L
        const val DONE_CHANNEL = "updates_done"
        const val DONE_NOTIFICATION_ID = 11
        const val KEY_RAN = "ran"
        const val KEY_ASKED = "asked_at"
        const val KEY_REOPEN = "reopen"
        const val KEY_TEST_TICK = "test_tick"
        const val KEY_TEST_AWAY = "test_away"
        const val KEY_ENABLED = "enabled"
        const val KEY_CHECKED = "checked"
        const val KEY_VERSION = "version"
        const val KEY_URL = "url"
        const val KEY_SUM = "sum"
        const val KEY_TOLD = "told"
        const val KEY_TEST_LATEST = "test_latest"
    }
}

/** This app's own APK in a release: super-twila-<version>.apk, or joshs-glasses-<version>.apk. */
internal val OWN_APK = Regex(BuildConfig.RELEASE_APK + "-[0-9][0-9A-Za-z.+-]*\\.apk")

/** Super Twila's own APK in a release. */
internal val SUPER_TWILA_APK = Regex("super-twila-[0-9][0-9A-Za-z.+-]*\\.apk")

/**
 * The screen helper's APK in a release. Named to come after Super Twila's own when GitHub lists a release's files by
 * name, because Super Twila 1.0.1 opens the first APK it finds.
 */
internal val HELPER_APK = Regex(BuildConfig.RELEASE_APK + "-screen-helper-[0-9][0-9A-Za-z.+-]*\\.apk")

/** 1.2.10 against 1.2.9 by number; a release is newer than its own pre-releases (1.2.0-beta.1). */
internal fun newerThan(a: String, b: String): Boolean {
    fun parts(v: String) = v.substringBefore('-').split('.').map { it.toIntOrNull() ?: 0 }
    val x = parts(a)
    val y = parts(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
        if (d != 0) return d > 0
    }
    return '-' !in a && '-' in b
}
