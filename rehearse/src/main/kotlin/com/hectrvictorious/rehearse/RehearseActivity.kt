package com.hectrvictorious.rehearse

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.core.content.IntentCompat
import com.hectrvictorious.rehearse.ui.RehearseApp
import com.hectrvictorious.rehearse.ui.RehearseTheme

class RehearseActivity : ComponentActivity() {
    private val model: Rehearsal by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) take(intent)
        setContent {
            RehearseTheme {
                RehearseApp(model)
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    override fun onStop() {
        super.onStop()
        // Leaving the app stops the listening: the microphone is never kept open behind his back. Folding or turning
        // the phone isn't leaving.
        if (!isChangingConfigurations) model.stopListening()
    }

    /** A manuscript shared to Rehearse, or opened with it. */
    private fun take(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            Intent.ACTION_SEND -> {
                val file = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                when {
                    file != null -> model.takeFile(contentResolver, file)
                    text != null -> model.take(Import.shared(text))
                }
            }
            Intent.ACTION_VIEW -> intent.data?.let { model.takeFile(contentResolver, it) }
        }
    }
}
