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
import android.widget.Toast
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.JOSH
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The screen helper, which [SelfInstall.installHelper] puts on the phone: Super Twila's on hers, kept up to date, and
 * Josh's Glasses' own on his, for his phone's screen on the Display.
 */
const val HELPER_PACKAGE = BuildConfig.SCREEN_HELPER

// Super Twila's installs are told to Josh's page, about her phone; Josh's Glasses' are his own.
private val TAG = if (JOSH) "Update" else "Bridge"
private val PHONE = if (JOSH) "your phone" else "her phone"

/**
 * Installs a release with no tap on the phone. Android 12 and later let an app update itself that way, once "Install
 * unknown apps" is allowed for it (a switch set once). Where Android still wants a tap, a notification asks for it.
 */
@Singleton
class SelfInstall @Inject constructor(@ApplicationContext private val context: Context, private val log: EventLog) {
    private val busy = AtomicBoolean(false)

    /** Why the last install didn't go, in words for Josh's page; null once one goes. Her status reports carry it. */
    @Volatile
    var trouble: String? = null
        private set

    private val _helperAnswer = MutableStateFlow<Int?>(null)
    /** Android's last answer about installing the screen helper, a PackageInstaller status: null while none is due. */
    val helperAnswer: StateFlow<Int?> = _helperAnswer.asStateFlow()

    // The release last handed to Android, and the one that last failed, and when: see [worthTrying].
    @Volatile
    private var handed: String? = null
    @Volatile
    private var failed: Pair<String, Long>? = null

    /** "Install unknown apps" allowed for this app. */
    fun allowed(): Boolean = context.packageManager.canRequestPackageInstalls()

    /**
     * Whether to try [version] by itself now: not for [RETRY_MS] after it failed, so a phone that refuses it (Samsung's
     * Auto Blocker, say) isn't sent the whole download every hour. Josh's Update button always tries.
     */
    fun worthTrying(version: String): Boolean {
        val (v, at) = failed ?: return true
        return v != version || System.currentTimeMillis() - at >= RETRY_MS
    }

    /** Android's answer to the last install, from [InstallResult]: null when it went, otherwise why not. */
    fun answered(why: String?) {
        trouble = why
        failed = if (why == null) null else handed?.let { it to System.currentTimeMillis() }
    }

    /** Android's answer to the screen helper's install, for her home screen's setup card. */
    fun helperAnswered(status: Int?) {
        _helperAnswer.value = status
    }

    private fun didntGo(version: String, why: String) {
        handed = version
        answered(why)
    }

    /**
     * Downloads [release], checks it against its published sum, runs [before] (the last moment the app is sure to be
     * running) and hands it to Android; whether that went, and what to tell Josh. [tapped]: Josh's Glasses' own Install,
     * so a tap Android still wants is asked for at once. Blocks: not on the main thread.
     */
    suspend fun install(release: Release, tapped: Boolean = false, before: suspend () -> Unit = {}): Pair<Boolean, String> {
        if (!allowed()) {
            return false to if (JOSH) "Your phone doesn't let Josh's Glasses install its updates yet (Install unknown apps)."
            else "Her phone doesn't allow Super Twila to install updates yet (Install unknown apps)."
        }
        // Nothing goes on the phone unchecked.
        val sumUrl = release.sum ?: return false to "Release ${release.version} has no checksum file, so it won't install by itself."
        return installApk(release.url, sumUrl, context.packageName, "update.apk", InstallResult.ACTION, before, tapped).fold(
            onSuccess = {
                handed = release.version
                log.add("$TAG: installing ${context.getString(R.string.app_name)} ${release.version}")
                true to if (JOSH) "Installing ${release.version}. The app closes for a moment."
                else "Installing ${release.version}. Her app restarts and reconnects to the glasses in about a minute."
            },
            onFailure = { e ->
                log.add("$TAG: the update did not install, ${e.message}")
                ("The update to ${release.version} didn't install: ${e.message}").let { didntGo(release.version, it); false to it }
            },
        )
    }

    /**
     * Installs or updates the screen helper from [release]. The first install always asks for a tap on her phone (made
     * during setup); later ones go on with no tap, because Super Twila installed it.
     */
    suspend fun installHelper(release: Release): Pair<Boolean, String> {
        if (!allowed()) return false to "${context.getString(R.string.app_name)} isn't allowed to install apps on $PHONE yet (Install unknown apps)."
        val url = release.helper ?: return false to "Release ${release.version} has no screen helper in it."
        val sumUrl = release.helperSum ?: return false to "The screen helper in ${release.version} has no checksum file."
        helperAnswered(null)
        return installApk(url, sumUrl, HELPER_PACKAGE, "helper.apk", InstallResult.ACTION_HELPER).fold(
            onSuccess = {
                handed = release.version
                log.add("Bridge: installing the screen helper ${release.version}")
                true to "Installing the screen helper ${release.version}."
            },
            onFailure = { e ->
                log.add("Bridge: the screen helper did not install, ${e.message}")
                ("The screen helper ${release.version} didn't install: ${e.message}").let { didntGo(release.version, it); false to it }
            },
        )
    }

    private suspend fun installApk(
        url: String,
        sumUrl: String,
        packageName: String,
        file: String,
        action: String,
        before: suspend () -> Unit = {},
        tapped: Boolean = false,
    ): Result<Unit> {
        if (!busy.compareAndSet(false, true)) return Result.failure(IllegalStateException("an install is already running"))
        return try {
            val apk = File(context.cacheDir, file)
            download(url, apk)
            val published = text(sumUrl).trim().substringBefore(' ').lowercase()
            check(published == sha256(apk)) { "the download doesn't match its published checksum" }
            before()
            val installer = context.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                setAppPackageName(packageName)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
            val id = installer.createSession(params)
            installer.openSession(id).use { session ->
                apk.inputStream().use { input ->
                    session.openWrite(file, 0, apk.length()).use { out ->
                        input.copyTo(out)
                        session.fsync(out)
                    }
                }
                val answer = Intent(context, InstallResult::class.java).setAction(action).putExtra(InstallResult.EXTRA_TAPPED, tapped)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(context, id, answer, flags).intentSender)
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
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

    companion object {
        const val RETRY_MS = 12 * 60 * 60_000L
    }
}

/** Android's answer to an install. On success the app has already restarted; a tap Android still wants is asked for. */
@AndroidEntryPoint
class InstallResult : BroadcastReceiver() {

    @Inject lateinit var log: EventLog
    @Inject lateinit var installer: SelfInstall

    override fun onReceive(context: Context, intent: Intent) {
        val helper = intent.action == ACTION_HELPER
        if (intent.action != ACTION && !helper) return
        val tapped = intent.getBooleanExtra(EXTRA_TAPPED, false)
        val what = if (helper) "the screen helper" else "the update"
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (helper) installer.helperAnswered(status)
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> {
                log.add("$TAG: $what installed")
                installer.answered(null)
                // A tap it asked for earlier is no longer needed.
                context.getSystemService(NotificationManager::class.java).cancel(if (helper) HELPER_NOTIFICATION_ID else NOTIFICATION_ID)
            }
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                log.add("$TAG: Android wants a tap on $PHONE to install $what")
                installer.answered("Android wants a tap on $PHONE to finish installing $what.")
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                // The screen helper's first install is made from Super Twila's own screen, during setup, and Josh's
                // Install from his: ask at once.
                if (helper || tapped) runCatching { context.startActivity(confirm) }
                askForTap(context, confirm, helper)
            }
            else -> {
                val said = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)?.take(160)
                val words = "${what.replaceFirstChar { it.uppercase() }} didn't install: ${why(status)}" +
                    said?.let { " Android said: $it" }.orEmpty()
                log.add("$TAG: $words")
                installer.answered(words)
                if (tapped) Toast.makeText(context, words, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Android's reason, in plain words. */
    private fun why(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE_BLOCKED ->
            "$PHONE blocked it. If Samsung's Auto Blocker is on (Settings, Security and privacy, Auto Blocker), that is likely why."
        PackageInstaller.STATUS_FAILURE_ABORTED -> "it was cancelled."
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "it doesn't match the copy on $PHONE, usually because it was signed with another key."
        PackageInstaller.STATUS_FAILURE_INVALID -> "Android wouldn't take the file: damaged, or older than the one ${if (JOSH) "you have" else "she has"}."
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "$PHONE can't run this version."
        PackageInstaller.STATUS_FAILURE_STORAGE -> "$PHONE is short of space."
        else -> "Android refused it."
    }

    private fun askForTap(context: Context, confirm: Intent, helper: Boolean) {
        val manager = context.getSystemService(NotificationManager::class.java)
        // Josh's Glasses' update notices pop up, on a channel of their own.
        val channel = if (JOSH) JOSH_CHANNEL else CHANNEL
        val importance = if (JOSH) NotificationManager.IMPORTANCE_HIGH else NotificationManager.IMPORTANCE_DEFAULT
        manager.createNotificationChannel(NotificationChannel(channel, context.getString(R.string.update_channel), importance))
        val tap = PendingIntent.getActivity(context, 3, confirm, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val notification = Notification.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(context.getString(if (helper) R.string.bridge_helper_tap else R.string.bridge_update_tap))
            .setContentIntent(tap)
            .setAutoCancel(true)
            .build()
        manager.notify(if (helper) HELPER_NOTIFICATION_ID else NOTIFICATION_ID, notification)
    }

    companion object {
        const val ACTION = "com.macedonga.visor.update.INSTALLED"
        const val EXTRA_TAPPED = "tapped"
        private const val CHANNEL = "updates"
        private const val JOSH_CHANNEL = "updates_popup"
        private const val NOTIFICATION_ID = 9
        const val ACTION_HELPER = "com.macedonga.visor.update.HELPER_INSTALLED"
        private const val HELPER_NOTIFICATION_ID = 10
    }
}
