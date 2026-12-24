package com.hectrvictorious.rehearse

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.provider.Settings
import com.hectrvictorious.rehearse.mom.Alarm
import com.hectrvictorious.rehearse.mom.MomReport
import com.hectrvictorious.rehearse.mom.alarm
import com.hectrvictorious.rehearse.ui.MOM_TAB
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Reads Mom's phone's reports now and then with the app closed, and tells Josh of serious trouble only: her key refused,
 * hearing help that won't start, Bluetooth off, or nothing from her glasses or phone for a day. Each at most once a day.
 */
class MomWatch : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val link = JoshParts.mom(this).link.value ?: return false
        job = CoroutineScope(Dispatchers.IO).launch {
            val read = runCatching { link.refresh() }.getOrDefault(false)
            // Without ntfy, silence says nothing of her phone.
            if (read) look(link.state.value.report)
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return false
    }

    private fun look(report: MomReport?) {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // ntfy keeps her reports for half a day; when she was last heard from is remembered here.
        val heard = maxOf(prefs.getLong(HEARD, 0), report?.t ?: 0)
        prefs.edit().putLong(HEARD, heard).apply()
        val alarm = alarm(report, heard, System.currentTimeMillis()) ?: return
        val today = LocalDate.now().toString()
        // Not allowed to speak, it isn't said: the Mom tab has the button that allows it.
        if (prefs.getString(alarm.key, null) == today || !allowed(this)) return
        prefs.edit().putString(alarm.key, today).apply()
        say(alarm)
    }

    private fun say(alarm: Alarm) {
        val manager = getSystemService(NotificationManager::class.java)
        channel(manager)
        val open = PendingIntent.getActivity(
            this, NOTE, Intent(this, RehearseActivity::class.java).putExtra(RehearseActivity.EXTRA_TAB, MOM_TAB),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        // One notice for each kind of trouble, so a second never takes the first one's place.
        manager.notify(
            alarm.key, NOTE,
            Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(alarm.title)
                .setContentText(alarm.text)
                .setStyle(Notification.BigTextStyle().bigText(alarm.text))
                .setContentIntent(open)
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        private const val JOB = 7301
        private const val NOTE = 7301
        private const val EVERY_MS = 30 * 60_000L
        private const val PREFS = "mom_watch"
        private const val HEARD = "heard"
        private const val CHANNEL = "mom_trouble"

        private fun channel(manager: NotificationManager) =
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "Mom's glasses need help", NotificationManager.IMPORTANCE_DEFAULT))

        /** Whether an alert would show: this app's notifications are on, and this kind of them. */
        fun allowed(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            channel(manager)
            return manager.areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }

        /** This app's notification settings, for when Android no longer asks. */
        fun settings(context: Context): Intent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

        fun start(context: Context) {
            val jobs = context.getSystemService(JobScheduler::class.java)
            if (jobs.getPendingJob(JOB) != null) return
            runCatching {
                jobs.schedule(
                    JobInfo.Builder(JOB, ComponentName(context, MomWatch::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPeriodic(EVERY_MS)
                        .setPersisted(true)
                        .build(),
                )
            }.onFailure { android.util.Log.w("Mom", "the watch on her phone didn't start: ${it.message}") }
        }

        fun stop(context: Context) {
            context.getSystemService(JobScheduler::class.java).cancel(JOB)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        }
    }
}
