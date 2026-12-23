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
 *
 * And a pretend boat app: its site and relay, and its family link.
 *
 *     ... -a test.BOAT_ENDS --es site http://10.0.2.2:8000/boat/ --es relay http://10.0.2.2:8000/boat-relay
 *     ... -a test.BOAT_LINK --es b64 <the boat app's family link>
 *
 * And the pretend sites pictures are looked for on.
 *
 *     ... -a test.PICTURES --es site http://10.0.2.2:8000/sim/pictures/
 */
class TestGlassesReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val glasses = JoshParts.glasses(context)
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
            "BOAT_ENDS" -> glasses.testBoatEnds(intent.getStringExtra("site").orEmpty(), intent.getStringExtra("relay").orEmpty())
            "BOAT_LINK" -> {
                val text = intent.getStringExtra("b64")?.let { String(Base64.decode(it, Base64.DEFAULT), Charsets.UTF_8) }.orEmpty()
                Log.i("Glasses", if (glasses.linkBoat(text)) "test: boat linked" else "test: no boat key in that")
            }
            "PICTURES" -> glasses.testPictures(intent.getStringExtra("site").orEmpty())
            "CONNECT" -> glasses.connect(intent.getBooleanExtra("on", true))
            "SYNC" -> glasses.syncNow()
        }
    }
}
