package com.macedonga.visor.mom

import android.Manifest
import android.content.Context
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.macedonga.visor.R
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.metaai.PhoneEars
import com.macedonga.visor.settings.LocalBack
import com.macedonga.visor.settings.openAppPage
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.allows
import com.macedonga.visor.ui.asHeading
import com.macedonga.visor.ui.rememberHaptics
import java.util.Locale

/** All is well: said in words and with a tick too, never by the colour alone. */
internal val WELL = Color(0xFF86E0A3)

/** Words to act on, and words to read: larger than the rest of the app before the phone's own text size is applied. */
internal val buttonStyle: TextStyle
    @Composable get() = Visor.type.heading.copy(fontSize = 24.sp, lineHeight = 29.sp)
internal val readStyle: TextStyle
    @Composable get() = Visor.type.heading.copy(fontSize = 22.sp, lineHeight = 30.sp)

/** One of her pages: a way back in words, a title, and everything in one column that scrolls. */
@Composable
internal fun MomPage(title: String?, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().background(Visor.colors.canvas).statusBarsPadding().navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        if (title != null) {
            val back = LocalBack.current
            Row(
                Modifier.clip(RoundedCornerShape(50)).background(Visor.colors.control).clickable(role = Role.Button, onClick = back)
                    .heightIn(min = 56.dp).padding(start = 12.dp, end = 24.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(VisorIcons.ChevronLeft, null, Modifier.size(32.dp), tint = Visor.colors.textPrimary)
                Text(stringResource(R.string.mom_back), style = buttonStyle, color = Visor.colors.textPrimary)
            }
            Text(title, style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.asHeading().padding(top = 4.dp))
        }
        content()
    }
}

/** A button as wide as the screen, with its picture and its words. [main]: the one the page is for, in white. */
@Composable
internal fun BigButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, main: Boolean = false) {
    val haptics = rememberHaptics()
    val ink = if (main) Color.Black else Visor.colors.textPrimary
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(if (main) Color.White else Visor.colors.control)
            .clickable(role = Role.Button) {
                haptics.toggle()
                onClick()
            }
            .heightIn(min = 88.dp).padding(horizontal = 20.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (icon != null) Icon(icon, null, Modifier.size(40.dp), tint = ink)
        Text(text, style = buttonStyle, color = ink, modifier = Modifier.weight(1f))
    }
}

/** Words on a card, to read rather than tap. */
@Composable
internal fun MomCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp)).background(Visor.colors.raised).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
        content = content,
    )
}

/** The phone listening after one tap, until she stops talking. */
@Stable
internal class MomEars {
    var listening by mutableStateOf(false)
        internal set
    var heard by mutableStateOf("")
        internal set
    /** The last try caught nothing. */
    var missed by mutableStateOf(false)
        internal set
    /** Android was asked for the microphone and said no. */
    var refused by mutableStateOf(false)
        internal set
    internal var start: () -> Unit = {}
    internal var stop: () -> Unit = {}

    fun listen() = start()

    /** She is done: what was heard so far counts. */
    fun done() = stop()
}

/** [MomEars] for this screen, its microphone asked for when first needed, and quiet whenever the screen isn't in front. */
@Composable
internal fun rememberMomEars(onWords: (String) -> Unit): MomEars {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val words by rememberUpdatedState(onWords)
    val haptics = rememberHaptics()
    val ears = remember { MomEars() }
    val phone = remember {
        PhoneEars(context, object : PhoneEars.Listener {
            override fun ready() = haptics.tick(0.5f)
            override fun heard(text: String) {
                ears.heard = text
            }
            override fun level(value: Float) = Unit
            override fun done(text: String?) {
                ears.listening = false
                ears.heard = ""
                if (text.isNullOrBlank()) ears.missed = true else words(text.trim())
            }
        })
    }
    fun begin() {
        ears.missed = false
        ears.refused = false
        ears.heard = ""
        ears.listening = true
        phone.start(context.resources.configuration.locales[0], held = false)
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { given ->
        if (given) begin()
        // Refused for good, Android asks no more: Super Twila's own page is the way left.
        else if (activity?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == false && ears.refused) openAppPage(context)
        else ears.refused = true
    }
    ears.start = { if (context.allows(Manifest.permission.RECORD_AUDIO)) begin() else ask.launch(Manifest.permission.RECORD_AUDIO) }
    ears.stop = phone::stop
    LifecycleResumeEffect(Unit) {
        onPauseOrDispose {
            phone.cancel()
            ears.listening = false
            ears.heard = ""
        }
    }
    return ears
}

/** Reads words aloud when she asks, never by itself: sound from the phone makes the glasses pause her hearing help. */
@Stable
internal class ReadAloud(private val context: Context) {
    var reading by mutableStateOf(false)
        private set
    private var engine: TextToSpeech? = null

    fun read(text: String) {
        reading = true
        val ready = engine
        if (ready != null) return speak(ready, text)
        engine = TextToSpeech(context) { status ->
            val made = engine
            if (status != TextToSpeech.SUCCESS || made == null) {
                reading = false
                return@TextToSpeech
            }
            made.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    reading = false
                }

                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    reading = false
                }
            })
            if (reading) speak(made, text)
        }
    }

    private fun speak(engine: TextToSpeech, text: String) {
        val locale = Locale.getDefault()
        if (engine.isLanguageAvailable(locale) >= TextToSpeech.LANG_AVAILABLE) engine.language = locale
        engine.setSpeechRate(CALM)
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "answer") != TextToSpeech.SUCCESS) reading = false
    }

    fun stop() {
        reading = false
        engine?.stop()
    }

    fun close() {
        reading = false
        engine?.shutdown()
        engine = null
    }

    private companion object {
        const val CALM = 0.9f
    }
}

@Composable
internal fun rememberReadAloud(): ReadAloud {
    val context = LocalContext.current.applicationContext
    val aloud = remember { ReadAloud(context) }
    LifecycleResumeEffect(aloud) { onPauseOrDispose { aloud.close() } }
    return aloud
}
