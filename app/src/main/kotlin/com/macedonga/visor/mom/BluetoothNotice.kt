package com.macedonga.visor.mom

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import com.macedonga.visor.R

/**
 * Bluetooth went off on her phone, and hearing help with it: the glasses won't start it without the phone. Android lets
 * no app switch Bluetooth on by itself, so the phone tells her, and one tap brings up Android's own question.
 */
object BluetoothNotice {
    fun show(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        // High, so it drops down over whatever she is doing, with the phone's sound.
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.mom_bluetooth_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val turnOn = PendingIntent.getActivity(
            context, NOTIFICATION_ID, Intent(context, BluetoothOnActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val words = context.getString(R.string.mom_bluetooth_notice_body)
        manager.notify(
            NOTIFICATION_ID,
            Notification.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_visor)
                .setContentTitle(context.getString(R.string.mom_bluetooth_notice))
                .setContentText(words)
                .setStyle(Notification.BigTextStyle().bigText(words))
                .setContentIntent(turnOn)
                .addAction(Notification.Action.Builder(null, context.getString(R.string.mom_fix_bluetooth), turnOn).build())
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .build(),
        )
    }

    fun clear(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)

    private const val CHANNEL = "bluetooth_off"
    private const val NOTIFICATION_ID = 7410
}

/** The notice's tap: Android's own "turn on Bluetooth?" over whatever she was doing, and nothing else of the app. */
class BluetoothOnActivity : ComponentActivity() {
    private val ask = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        // Refused outright, as without the Nearby devices permission: nothing to show.
        runCatching { ask.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }.onFailure { finish() }
    }
}
