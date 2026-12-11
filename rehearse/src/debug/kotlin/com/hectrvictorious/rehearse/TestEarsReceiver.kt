package com.hectrvictorious.rehearse

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64

/**
 * Debug only: the test phone, driven over adb. Text goes base64 (UTF-8), so the shell leaves it alone:
 *
 *     am broadcast -n com.hectrvictorious.rehearse/.TestEarsReceiver -a test.OPEN --es b64 <manuscript>
 *     ... -a test.HEAR --es b64 <words heard> --ez final true
 */
class TestEarsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val text = intent.getStringExtra("b64")?.let { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) } ?: return
        when (intent.action?.substringAfterLast('.')) {
            "OPEN" -> TestEars.open.tryEmit(text)
            "HEAR" -> TestEars.heard.tryEmit(text to intent.getBooleanExtra("final", true))
        }
    }
}
