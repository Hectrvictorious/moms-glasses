package com.macedonga.visor.update

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.macedonga.visor.R
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Installs a release with no tap on her phone. Android 12 and later let an app update itself that way, once "Install
 * unknown apps" is allowed for it (a switch set once, during setup). Where Android still wants a tap, she gets a
 * notification for it instead.
 */
@Singleton
class SelfInstall @Inject constructor(@ApplicationContext private val context: Context, private val log: EventLog) {
    private val busy = AtomicBoolean(false)

    /** "Install unknown apps" allowed for this app. */
    fun allowed(): Boolean = context.packageManager.canRequestPackageInstalls()

    /**
     * Downloads [release], checks it against its published sum, and hands it to Android; whether that went, and what
     * to tell Josh. Blocks: not on the main thread.
     */
    fun install(release: Release): Pair<Boolean, String> {
        if (!allowed()) return false to "Her phone doesn't allow Super Twila to install updates yet (Install unknown apps)."
        // Nothing goes on her phone unchecked.
        val sumUrl = release.sum ?: return false to "Release ${release.version} has no checksum file, so it won't install by itself."
        if (!busy.compareAndSet(false, true)) return false to "An update is already being installed."
        return try {
            val apk = File(context.cacheDir, "update.apk")
            download(release.url, apk)
            val published = text(sumUrl).trim().substringBefore(' ').lowercase()
            check(published == sha256(apk)) { "the download doesn't match its published checksum" }
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(context.packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite("super-twila.apk", 0, apk.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val answer = Intent(context, InstallResult::class.java).setAction(InstallResult.ACTION)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(context, id, answer, flags).intentSender)
            }
            log.add("Bridge: installing Super Twila ${release.version}")
            true to "Installing ${release.version}. Her app restarts and reconnects to the glasses in about a minute."
        } catch (e: Exception) {
            log.add("Bridge: the update did not install, ${e.message}")
            false to "The update didn't install: ${e.message}"
        } finally {
            busy.set(false)
        }
    }

    private fun download(url: String, to: File) {
        val http = URL(url).openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 20_000
            http.readTimeout = 60_000
            http.setRequestProperty("User-Agent", "Super Twila")
            check(http.responseCode == 200) { "the download answered ${http.responseCode}" }
            http.inputStream.use { input -> to.outputStream().use { input.copyTo(it) } }
        } finally {
            http.disconnect()
        }
    }

    private fun text(url: String): String {
        val http = URL(url).openConnection() as HttpURLConnection
        try {
            http.connectTimeout = 20_000
            http.readTimeout = 20_000
            http.setRequestProperty("User-Agent", "Super Twila")
            check(http.responseCode == 200) { "the checksum answered ${http.responseCode}" }
            return http.inputStream.use { it.readBytes().decodeToString() }
        } finally {
            http.disconnect()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Android's answer to an install. On success the app has already restarted; a tap Android still wants goes to her. */
@AndroidEntryPoint
class InstallResult : BroadcastReceiver() {

    @Inject lateinit var log: EventLog

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_SUCCESS -> log.add("Bridge: the update installed")
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                log.add("Bridge: Android wants a tap on her phone to install the update")
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                askForTap(context, confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            else -> log.add("Bridge: the update did not install, ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }

    private fun askForTap(context: Context, confirm: Intent) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.update_channel), NotificationManager.IMPORTANCE_DEFAULT))
        val tap = PendingIntent.getActivity(context, 3, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(context.getString(R.string.bridge_update_tap))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
    }

    companion object {
        const val ACTION = "com.macedonga.visor.update.INSTALLED"
        private const val CHANNEL = "updates"
        private const val NOTIFICATION_ID = 9
    }
}
