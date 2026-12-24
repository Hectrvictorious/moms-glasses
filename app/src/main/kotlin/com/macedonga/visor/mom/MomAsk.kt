package com.macedonga.visor.mom

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.settings.ProgressRing
import com.macedonga.visor.ui.VisorIcons

/** A question from the phone, for when the wake word doesn't catch: it listens as it opens, and the answer is written large. */
@Composable
fun MomAskScreen(onHelp: () -> Unit, model: MomAskModel = hiltViewModel()) {
    val asked by model.asked.collectAsStateWithLifecycle()
    val ears = rememberMomEars(model::ask)
    val aloud = rememberReadAloud()
    var typing by rememberSaveable { mutableStateOf(false) }
    var typed by rememberSaveable { mutableStateOf("") }
    var opened by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!opened) {
            opened = true
            ears.listen()
        }
    }
    DisposableEffect(Unit) { onDispose { model.leave() } }
    fun again() {
        aloud.stop()
        typing = false
        model.startOver()
        ears.listen()
    }

    MomPage(stringResource(R.string.mom_ask)) {
        when (val now = asked) {
            Asked.Nothing -> when {
                ears.listening -> Listening(ears)
                typing -> {
                    WordsField(typed, { typed = it }, stringResource(R.string.mom_type_hint))
                    BigButton(stringResource(R.string.mom_type_ask), {
                        val words = typed
                        typed = ""
                        if (words.isNotBlank()) model.ask(words)
                    }, icon = VisorIcons.Send, main = true)
                    BigButton(stringResource(R.string.mom_talk), { again() }, icon = VisorIcons.Mic)
                }
                else -> {
                    NotHeard(ears)
                    BigButton(stringResource(R.string.mom_talk), ears::listen, icon = VisorIcons.Mic, main = true)
                    Text(stringResource(R.string.mom_ask_examples), style = readStyle, color = Visor.colors.textSecondary)
                    BigButton(stringResource(R.string.mom_type), { typing = true })
                }
            }
            is Asked.Thinking -> {
                Question(now.question)
                MomCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    ProgressRing(null, Modifier.size(40.dp))
                    Text(stringResource(R.string.mom_thinking), style = buttonStyle, color = Visor.colors.textPrimary)
                }
            }
            is Asked.Answered -> {
                Question(now.question)
                MomCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(now.answer, style = readStyle, color = Visor.colors.textPrimary)
                }
                BigButton(stringResource(R.string.mom_ask_again), { again() }, icon = VisorIcons.Mic, main = true)
                if (aloud.reading) BigButton(stringResource(R.string.mom_read_stop), aloud::stop, icon = VisorIcons.SpeakerOff)
                else BigButton(stringResource(R.string.mom_read), { aloud.read(now.answer) }, icon = VisorIcons.Speaker)
            }
            is Asked.Failed -> {
                Question(now.question)
                MomCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
                    Text(stringResource(now.why), style = readStyle, color = Visor.colors.textPrimary)
                }
                BigButton(stringResource(R.string.mom_ask_retry), { model.ask(now.question) }, main = true)
                BigButton(stringResource(R.string.mom_help), onHelp, icon = VisorIcons.Heart)
            }
        }
    }
}

@Composable
private fun Question(words: String) {
    Text(stringResource(R.string.mom_you_asked, words), style = Visor.type.body, color = Visor.colors.textSecondary)
}

/** The phone is listening: her words as they are heard, and a button for when she is done. */
@Composable
internal fun Listening(ears: MomEars) {
    MomCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(stringResource(R.string.mom_listening), style = buttonStyle, color = WELL)
        Text(ears.heard.ifEmpty { stringResource(R.string.mom_listening_body) }, style = readStyle, color = Visor.colors.textPrimary)
    }
    BigButton(stringResource(R.string.mom_done_talking), ears::done, icon = VisorIcons.Check, main = true)
}

/** Why the last try to listen gave no words, when it didn't. */
@Composable
internal fun NotHeard(ears: MomEars) {
    val why = when {
        ears.refused -> R.string.mom_mic
        ears.missed -> R.string.mom_not_heard
        else -> return
    }
    MomCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Text(stringResource(why), style = readStyle, color = Visor.colors.textPrimary)
    }
}

/** A large field to type in. */
@Composable
internal fun WordsField(value: String, onValue: (String) -> Unit, hint: String) {
    BasicTextField(
        value = value,
        onValueChange = onValue,
        textStyle = readStyle.copy(color = Visor.colors.textPrimary),
        cursorBrush = SolidColor(Visor.colors.textPrimary),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = hint },
        decorationBox = { inner ->
            MomCard(Modifier.heightIn(min = 120.dp).clip(RoundedCornerShape(28.dp)).background(Visor.colors.raised)) {
                if (value.isEmpty()) Text(hint, style = readStyle, color = Visor.colors.textSecondary)
                inner()
            }
        },
    )
}
