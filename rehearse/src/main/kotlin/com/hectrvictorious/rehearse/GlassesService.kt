package com.hectrvictorious.rehearse

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Keeps Josh's Glasses connected to Visor while "Connect to my glasses" is on, so the Today card stays current, its
 * taps are heard and Claude can use the tools with the app closed. Android lets an app run like this only with a
 * notification showing.
 */
class GlassesService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running: Job? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Connected to the glasses", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, RehearseActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val note = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle("Josh's Glasses")
            .setContentText("Keeping The Landing on your glasses")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(NOTE, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (running == null) running = scope.launch { glasses().run() }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        glasses().stopped()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun glasses() = JoshParts.glasses(this)

    companion object {
        private const val CHANNEL = "glasses"
        private const val NOTE = 1

        fun start(context: Context) {
            try {
                context.startForegroundService(Intent(context, GlassesService::class.java))
            } catch (x: IllegalStateException) {
                // Android refuses while the app is in the background; the switch, the next start or a restart brings it.
                android.util.Log.i("Glasses", "the service didn't start: ${x.message}")
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, GlassesService::class.java))
        }
    }
}

/** After the phone restarts, or the app is updated, the connection comes back by itself if it was on. */
class GlassesStart : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val glasses = JoshParts.glasses(context)
        if (!glasses.embedded && glasses.connecting.value) GlassesService.start(context)
    }
}
