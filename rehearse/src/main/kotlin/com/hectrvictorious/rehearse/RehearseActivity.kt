package com.hectrvictorious.rehearse

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import com.hectrvictorious.rehearse.ui.BOAT_TAB
import com.hectrvictorious.rehearse.ui.MOM_TAB
import com.hectrvictorious.rehearse.ui.RehearseApp
import com.hectrvictorious.rehearse.ui.RehearseTheme

class RehearseActivity : ComponentActivity() {
    private val model: Rehearsal by viewModels()
    private val glasses get() = JoshParts.glasses(this)
    private val mom get() = JoshParts.mom(this)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) take(intent)
        setContent {
            RehearseTheme {
                RehearseApp(model, glasses, mom)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    override fun onStop() {
        super.onStop()
        // Leaving the app stops the listening: the microphone is never kept open behind his back. A look at Mom's
        // screen ends too: her screen crosses only while he is looking at it. Folding or turning the phone isn't leaving.
        if (!isChangingConfigurations) {
            model.stopListening()
            mom.away()
        }
    }

    /**
     * A manuscript shared to the app, or opened with it; The Landing's link, shared from its page; the boat app's family
     * link, shared from its Info tab; or Mom's phone's code, shared from Josh's page.
     */
    private fun take(intent: Intent?) {
        intent ?: return
        // Opened on one tab from the glasses app's home card.
        intent.getIntExtra(EXTRA_TAB, -1).takeIf { it >= 0 }?.let { model.tab = it }
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val file = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                when {
                    file == null && text != null && text.contains("swans-island-boat") && glasses.linkBoat(text) -> {
                        model.tab = BOAT_TAB
                        model.notice = "Your boat app is linked. The car reservations and your planned trips show here and on your glasses."
                    }
                    file == null && text != null && text.contains("#join=") && glasses.linkLanding(text) -> {
                        model.tab = 0
                        model.notice = "The Landing is linked. Today's list shows here and on your glasses."
                    }
                    file == null && text != null && text.contains("ST1:") && mom.pair(text) -> {
                        model.tab = MOM_TAB
                        model.notice = "Paired with Mom's phone. Her phone's status shows here, and the buttons reach her phone."
                    }
                    file != null -> model.takeFile(contentResolver, file)
                    text != null -> model.take(Import.shared(text))
                }
            }
            Intent.ACTION_VIEW -> intent.data?.let { model.takeFile(contentResolver, it) }
        }
    }

    companion object {
        /** The tab to open on: 0 Today, 1 Sermons, 2 Glasses, 3 Mom, 4 Boat. */
        const val EXTRA_TAB = "com.hectrvictorious.rehearse.TAB"
    }
}
