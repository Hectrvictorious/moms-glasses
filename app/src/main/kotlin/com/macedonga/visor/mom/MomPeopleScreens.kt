package com.macedonga.visor.mom

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.R
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.settings.LocalBack
import com.macedonga.visor.settings.ProgressRing
import com.macedonga.visor.settings.openAppPage
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.allows
import com.macedonga.visor.ui.asHeading

/** Her people, each with a Call and a Text button. Who is here comes from the phone's own starred contacts. */
@Composable
fun MomPeopleScreen(onText: (Person) -> Unit, model: MomModel = hiltViewModel()) {
    val context = LocalContext.current
    val family by model.family.collectAsStateWithLifecycle()
    var allowed by rememberSaveable { mutableStateOf(context.allows(Manifest.permission.READ_CONTACTS)) }
    LifecycleResumeEffect(Unit) {
        allowed = context.allows(Manifest.permission.READ_CONTACTS)
        model.readPeople()
        onPauseOrDispose { }
    }
    DisposableEffect(Unit) { onDispose { model.forgetSaid() } }
    MomPage(stringResource(R.string.mom_people)) {
        CallNote(model)
        val people = family
        when {
            !allowed -> AllowContacts {
                allowed = it
                model.readPeople()
            }
            people == null -> ProgressRing(null, Modifier.size(40.dp))
            people.isEmpty() -> MomCard {
                Text(stringResource(R.string.mom_no_people), style = readStyle, color = Visor.colors.textPrimary)
            }
            else -> {
                for (person in people) MomCard {
                    Text(person.name, style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.asHeading())
                    BigButton(stringResource(R.string.mom_call, person.name), { model.call(person) }, icon = VisorIcons.Phone, main = true)
                    if (person.text != null) BigButton(stringResource(R.string.mom_text, person.name), { onText(person) }, icon = VisorIcons.Chat)
                }
            }
        }
        BigButton(stringResource(R.string.mom_dialer), { openDialer(context) })
        if (allowed) Text(stringResource(R.string.mom_people_note), style = Visor.type.label, color = Visor.colors.textSecondary)
    }
}

/** How the call went, in the words the glasses use. */
@Composable
private fun CallNote(model: MomModel) {
    val said by model.said.collectAsStateWithLifecycle()
    said?.let { words ->
        MomCard(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { Text(words, style = readStyle, color = Visor.colors.textPrimary) }
    }
}

@Composable
private fun AllowContacts(onAnswer: (Boolean) -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { given ->
        if (!given && activity?.shouldShowRequestPermissionRationale(Manifest.permission.READ_CONTACTS) == false) openAppPage(context)
        onAnswer(given)
    }
    MomCard {
        Text(stringResource(R.string.mom_contacts), style = readStyle, color = Visor.colors.textPrimary)
        BigButton(stringResource(R.string.mom_fix_allow), { ask.launch(Manifest.permission.READ_CONTACTS) }, main = true)
    }
}

/** Something isn't working: what it is, and Josh one tap away. */
@Composable
fun MomHelpScreen(onText: (Person, String) -> Unit, model: MomModel = hiltViewModel()) {
    val context = LocalContext.current
    val josh by model.josh.collectAsStateWithLifecycle()
    val family by model.family.collectAsStateWithLifecycle()
    val view by model.view.collectAsStateWithLifecycle()
    LifecycleResumeEffect(Unit) {
        model.readPeople()
        model.tellJosh()
        onPauseOrDispose { }
    }
    DisposableEffect(Unit) { onDispose { model.forgetSaid() } }
    MomPage(stringResource(R.string.mom_help)) {
        CallNote(model)
        val him = josh
        if (him != null) {
            BigButton(stringResource(R.string.mom_call_josh), { model.call(him) }, icon = VisorIcons.Phone, main = true)
            if (him.text != null) {
                val words = stringResource(R.string.mom_help_words)
                BigButton(stringResource(R.string.mom_text_josh), { onText(him, words) }, icon = VisorIcons.Chat)
            }
        } else if (family != null) {
            MomCard { Text(stringResource(R.string.mom_no_josh), style = readStyle, color = Visor.colors.textPrimary) }
            BigButton(stringResource(R.string.mom_dialer), { openDialer(context) }, icon = VisorIcons.Phone, main = true)
        }
        // What to read to him over the phone.
        MomCard {
            Text(stringResource(R.string.mom_tell_him), style = buttonStyle, color = Visor.colors.textPrimary)
            view?.let { Text(stringResource(it.news.title), style = readStyle, color = Visor.colors.textPrimary) }
            Text(stringResource(R.string.mom_version, BuildConfig.VERSION_NAME), style = readStyle, color = Visor.colors.textPrimary)
        }
    }
}

/** A text to one person: pick words or say them, see them, and only then send. */
@Composable
fun MomTextScreen(name: String, number: String, draft: String, model: MomTextModel = hiltViewModel()) {
    val context = LocalContext.current
    val back = LocalBack.current
    val texting by model.texting.collectAsStateWithLifecycle()
    val ears = rememberMomEars(model::write)
    var begun by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!begun) {
            begun = true
            model.startOver()
            model.write(draft)
        }
    }
    MomPage(stringResource(R.string.mom_text, name)) {
        when (val now = texting) {
            Texting.Choosing -> if (ears.listening) Listening(ears) else {
                NotHeard(ears)
                BigButton(stringResource(R.string.mom_say_text), ears::listen, icon = VisorIcons.Mic, main = true)
                Text(stringResource(R.string.mom_or_pick), style = readStyle, color = Visor.colors.textSecondary, modifier = Modifier.padding(top = 4.dp))
                for (words in READY_WORDS) {
                    val text = stringResource(words)
                    BigButton(text, { model.write(text) })
                }
            }
            is Texting.Ready -> {
                Words(now.words)
                BigButton(
                    stringResource(R.string.mom_send),
                    { if (model.maySend) model.send(number) else openMessages(context, number, now.words) },
                    icon = VisorIcons.Send, main = true,
                )
                BigButton(stringResource(R.string.mom_change), model::startOver)
            }
            is Texting.Sending -> {
                Words(now.words)
                ProgressRing(null, Modifier.size(40.dp))
                Text(stringResource(R.string.mom_sending), style = buttonStyle, color = Visor.colors.textPrimary)
            }
            is Texting.Sent -> {
                Words(now.words)
                Text(
                    stringResource(R.string.mom_sent, name), style = Visor.type.title, color = WELL,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                BigButton(stringResource(R.string.mom_done), back, icon = VisorIcons.Check, main = true)
            }
            is Texting.Failed -> {
                Words(now.words)
                Text(
                    stringResource(R.string.mom_not_sent), style = readStyle, color = Visor.colors.signal,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                BigButton(stringResource(R.string.mom_fix_again), { model.send(number) }, main = true)
            }
        }
    }
}

@Composable
private fun Words(words: String) {
    MomCard { Text(words, style = readStyle, color = Visor.colors.textPrimary) }
}

private val READY_WORDS = listOf(R.string.mom_words_call, R.string.mom_words_ok, R.string.mom_words_love)

private fun openDialer(context: Context) {
    runCatching { context.startActivity(Intent(Intent.ACTION_DIAL)) }
}

/** The phone's own Messages app with the text written, for a phone where Super Twila may not send texts. */
private fun openMessages(context: Context, number: String, words: String) {
    runCatching { context.startActivity(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", number, null)).putExtra("sms_body", words)) }
}
