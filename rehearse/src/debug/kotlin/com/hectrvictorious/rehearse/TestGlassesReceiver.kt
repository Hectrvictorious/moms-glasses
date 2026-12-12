package com.hectrvictorious.rehearse

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import android.util.Log

/**
 * Debug only: the test phone sets Josh's Glasses up over adb, with a pretend Landing on the computer running the
 * emulator (10.0.2.2) and a made-up key:
 *
 *     am broadcast -n com.hectrvictorious.glasses/com.hectrvictorious.rehearse.TestGlassesReceiver -a test.ENDS \
 *         --es edition http://10.0.2.2:8000/edition.json --es relay http://10.0.2.2:8000/relay/ --es archive ...
 *     ... -a test.LINK --es b64 <The Landing's link>
 *     ... -a test.CONNECT --ez on true
 *     ... -a test.SYNC
 */
class TestGlassesReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val glasses = (context.applicationContext as GlassesApp).glasses
        when (intent.action?.substringAfterLast('.')) {
            "ENDS" -> glasses.testEnds(
                intent.getStringExtra("edition").orEmpty(),
                intent.getStringExtra("relay").orEmpty(),
                intent.getStringExtra("archive").orEmpty(),
            )
            "LINK" -> {
                val text = intent.getStringExtra("b64")?.let { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }.orEmpty()
                Log.i("Glasses", if (glasses.linkLanding(text)) "test: linked" else "test: no key in that")
            }
            "CONNECT" -> glasses.connect(intent.getBooleanExtra("on", true))
            "SYNC" -> glasses.syncNow()
        }
    }
}
