package com.macedonga.visor.testphone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.macedonga.visor.bridge.Bridge
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.onboarded
import com.macedonga.visor.update.Updates
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * Debug only: the test phone, driven over adb. Only the shell can send it (DUMP). Each action ends its name:
 *
 *     am broadcast -n com.hectrvictorious.momsglasses/com.macedonga.visor.testphone.TestPhoneReceiver -a test.KEY --es key STK1:...
 *     ... -a test.RELEASES --es url http://10.0.2.2:8001/latest.json
 *     ... -a test.START
 *     ... -a test.ONBOARDED
 *     ... -a test.GLASSES --es link off --ez worn false --es focus off --es keep not_worn --ei boost 1 --ei battery 15 --ez charging true
 */
@AndroidEntryPoint
class TestPhoneReceiver : BroadcastReceiver() {
    @Inject lateinit var bridge: Bridge

    @Inject lateinit var updates: Updates

    @Inject lateinit var log: EventLog

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action?.substringAfterLast('.')) {
            "KEY" -> intent.getStringExtra("key")?.let {
                bridge.useTestKey(it)
                log.add("Test phone: page key set")
            }
            "RELEASES" -> intent.getStringExtra("url")?.let {
                updates.useTestReleases(it)
                log.add("Test phone: releases from $it")
            }
            "START" -> context.startForegroundService(Intent(context, TestPhoneService::class.java))
            // As on her phone, set up long ago: the app opens on its home screen.
            "ONBOARDED" -> {
                onboarded(context)
                log.add("Test phone: set up")
            }
            "GLASSES" -> {
                val glasses = TestPhone.glasses(log)
                var s = glasses.state
                intent.getStringExtra("link")?.let { s = s.copy(link = it) }
                if (intent.hasExtra("worn")) s = s.copy(worn = intent.getBooleanExtra("worn", true))
                intent.getStringExtra("focus")?.let { s = s.copy(focus = it) }
                intent.getStringExtra("keep")?.let { s = s.copy(keep = it) }
                if (intent.hasExtra("boost")) s = s.copy(boost = intent.getIntExtra("boost", 0))
                if (intent.hasExtra("battery")) s = s.copy(battery = intent.getIntExtra("battery", 80))
                if (intent.hasExtra("charging")) s = s.copy(charging = intent.getBooleanExtra("charging", false))
                glasses.state = s
                log.add("Test phone: pretend glasses now $s")
            }
        }
    }
}
