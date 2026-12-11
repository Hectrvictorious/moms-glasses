package com.macedonga.visor.testphone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import com.macedonga.visor.R
import com.macedonga.visor.bridge.Bridge
import com.macedonga.visor.log.EventLog
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Debug only: runs the bridge with [PretendGlasses], as the glasses service runs it with hers. */
@AndroidEntryPoint
class TestPhoneService : Service() {
    @Inject lateinit var bridge: Bridge

    @Inject lateinit var log: EventLog

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Test phone", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle("Test phone: pretend glasses")
            .setOngoing(true)
            .build()
        startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        bridge.useGlasses(TestPhone.glasses(log))
        bridge.keep(scope)
        log.add("Test phone: the bridge runs with pretend glasses")
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "test_phone"
        const val NOTIFICATION_ID = 77
    }
}

/** The one pair of pretend glasses, shared by the service and the receiver. */
object TestPhone {
    @Volatile
    private var pair: PretendGlasses? = null

    @Synchronized
    fun glasses(log: EventLog): PretendGlasses = pair ?: PretendGlasses(log).also { pair = it }
}
