package com.macedonga.visor.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.JOSH
import com.macedonga.visor.MainActivity
import com.macedonga.visor.R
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
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * A release on GitHub, where its APK downloads from, and its published SHA-256 when there is one. [helper] and
 * [helperSum] are the screen helper's APK and sum in the same release, when it carries one.
 */
data class Release(val version: String, val url: String, val sum: String? = null, val helper: String? = null, val helperSum: String? = null)

/**
 * Asks GitHub for the latest release twice a day while Visor runs, and tells once about each newer one. Josh's Glasses
 * asks every hour and tells him with a notice that pops up: nothing installs his updates for him.
 */
@Singleton
class Updates @Inject constructor(@ApplicationContext private val context: Context, private val installer: SelfInstall) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var loop: Job? = null

    private val _enabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _newer = MutableStateFlow(if (BuildConfig.TAGGED && _enabled.value) saved()?.takeIf { newerThan(it.version, BuildConfig.VERSION_NAME) } else null)
    /** The latest release, when it is newer than this build. */
    val newer: StateFlow<Release?> = _newer.asStateFlow()

    fun start() {
        if (loop != null || !BuildConfig.TAGGED) return
        val every = if (JOSH) JOSH_EVERY_MS else EVERY_MS
        val tick = if (JOSH) JOSH_TICK_MS else TICK_MS
        loop = scope.launch {
            while (true) {
                if (_enabled.value && System.currentTimeMillis() - prefs.getLong(KEY_CHECKED, 0) > every) check()
                delay(tick)
            }
        }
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
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(context.getString(R.string.update_ready, release.version))
            .setContentText(context.getString(R.string.update_ready_text))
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
        const val JOSH_TICK_MS = 10 * 60 * 1000L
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
internal val HELPER_APK = Regex("super-twila-screen-helper-[0-9][0-9A-Za-z.+-]*\\.apk")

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
