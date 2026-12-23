package com.macedonga.visor.bridge

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.CARD_RADIUS
import com.macedonga.visor.settings.WidePill
import com.macedonga.visor.ui.asHeading
import com.macedonga.visor.update.HELPER_PACKAGE
import com.macedonga.visor.update.SelfInstall
import com.macedonga.visor.update.Updates
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What is left of setting up Josh's help on her phone, in the order she does it. */
enum class HelpStep { ALLOW_INSTALLS, GET_HELPER, TURN_ON, DONE }

/** The step left, from what her phone says now. Whether the helper is on is only asked once it is installed. */
fun helpStep(installsAllowed: Boolean, helperInstalled: Boolean, helperOn: () -> Boolean): HelpStep = when {
    !installsAllowed -> HelpStep.ALLOW_INSTALLS
    !helperInstalled -> HelpStep.GET_HELPER
    !helperOn() -> HelpStep.TURN_ON
    else -> HelpStep.DONE
}

/** Her phone's side of the setup card: what is left to do, and getting the screen helper. */
@HiltViewModel
class JoshHelpModel @Inject constructor(
    private val installer: SelfInstall,
    private val helper: ScreenHelperClient,
    private val updates: Updates,
) : ViewModel() {
    private val _step = MutableStateFlow<HelpStep?>(null)
    /** Null until her phone has been looked at. */
    val step: StateFlow<HelpStep?> = _step.asStateFlow()

    private val _getting = MutableStateFlow(false)
    /** Downloading the helper and handing it to Android. */
    val getting: StateFlow<Boolean> = _getting.asStateFlow()

    private val _trouble = MutableStateFlow<Trouble?>(null)
    /** Why the helper couldn't be handed to Android, when it couldn't. */
    val trouble: StateFlow<Trouble?> = _trouble.asStateFlow()

    /** Android's answers about the helper's install. */
    val answer: StateFlow<Int?> = installer.helperAnswer

    private var looking: Job? = null

    /** Looks again. [patient]: a helper just switched on takes a moment to start, so it keeps looking a little while. */
    fun look(patient: Boolean = false) {
        looking?.cancel()
        looking = viewModelScope.launch {
            repeat(if (patient) LOOKS else 1) { i ->
                if (i > 0) delay(LOOK_EVERY_MS)
                val now = withContext(Dispatchers.IO) { helpStep(installer.allowed(), helper.installed(), helper::on) }
                _step.value = now
                if (now != HelpStep.TURN_ON) return@launch
            }
        }
    }

    /** The helper from the latest release, checked against its published sum and handed to Android to install. */
    fun getHelper() {
        if (_getting.value) return
        _getting.value = true
        _trouble.value = null
        viewModelScope.launch {
            try {
                val latest = withContext(Dispatchers.IO) { updates.latestNow() }
                if (latest == null) {
                    _trouble.value = Trouble(offline = true)
                } else {
                    val (handed, words) = withContext(Dispatchers.IO) { installer.installHelper(latest) }
                    if (!handed) _trouble.value = Trouble(offline = false, words = words)
                }
            } finally {
                _getting.value = false
            }
        }
    }

    /** [offline]: GitHub was out of reach. [words]: what went wrong, for Josh. */
    data class Trouble(val offline: Boolean, val words: String? = null)

    private companion object {
        const val LOOKS = 8
        const val LOOK_EVERY_MS = 1_500L
    }
}

/**
 * Front and center on her home screen until Josh's help is set up: one step at a time, each with one big button.
 * When the last step is done it says so until she taps OK, and then it is gone.
 */
@Composable
fun JoshHelpCard(modifier: Modifier = Modifier, edge: Dp = 16.dp, model: JoshHelpModel = hiltViewModel()) {
    val step by model.step.collectAsStateWithLifecycle()
    val getting by model.getting.collectAsStateWithLifecycle()
    val answer by model.answer.collectAsStateWithLifecycle()
    val trouble by model.trouble.collectAsStateWithLifecycle()
    val context = LocalContext.current
    // Shown with something left to do: then "all set" shows once it is done, until she taps OK.
    var wasNeeded by rememberSaveable { mutableStateOf(false) }
    var closed by rememberSaveable { mutableStateOf(false) }
    var grey by rememberSaveable { mutableStateOf(false) }
    // Looked at again on the way back from Android's own pages, and when Android has installed the helper.
    LifecycleResumeEffect(Unit) {
        model.look(patient = true)
        onPauseOrDispose { }
    }
    LaunchedEffect(answer) { if (answer == PackageInstaller.STATUS_SUCCESS) model.look(patient = true) }
    val now = step ?: return
    LaunchedEffect(now) { if (now != HelpStep.DONE) wasNeeded = true }
    if (now == HelpStep.DONE && (!wasNeeded || closed)) return

    val shape = RoundedCornerShape(CARD_RADIUS)
    Column(
        modifier
            .padding(horizontal = edge)
            .fillMaxWidth()
            .clip(shape)
            .background(Visor.colors.raised)
            .border(1.5.dp, Visor.colors.signal, shape)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val number = when (now) {
            HelpStep.ALLOW_INSTALLS -> 1
            HelpStep.GET_HELPER -> 2
            HelpStep.TURN_ON -> 3
            HelpStep.DONE -> null
        }
        Text(
            number?.let { stringResource(R.string.help_card_step, it) } ?: stringResource(R.string.help_card),
            style = Visor.type.label,
            color = Visor.colors.signal,
        )
        when (now) {
            HelpStep.ALLOW_INSTALLS -> Step(
                stringResource(R.string.help_allow_title), stringResource(R.string.help_allow_body),
                stringResource(R.string.help_allow_button), onClick = { allowInstalls(context) },
            )
            HelpStep.GET_HELPER -> {
                val note = when {
                    getting -> null
                    trouble?.offline == true -> R.string.help_get_offline
                    trouble != null -> R.string.help_get_failed
                    answer == PackageInstaller.STATUS_PENDING_USER_ACTION -> R.string.help_get_asking
                    answer == PackageInstaller.STATUS_FAILURE_ABORTED -> R.string.help_get_stopped
                    answer == PackageInstaller.STATUS_FAILURE_BLOCKED -> R.string.help_get_blocked
                    answer != null && answer != PackageInstaller.STATUS_SUCCESS -> R.string.help_get_failed
                    else -> null
                }
                Step(
                    stringResource(R.string.help_get_title), stringResource(R.string.help_get_body),
                    stringResource(R.string.help_get_button), onClick = model::getHelper, busy = getting,
                    note = note?.let { stringResource(it) }, forJosh = trouble?.words,
                )
            }
            HelpStep.TURN_ON -> Step(
                stringResource(R.string.help_on_title), stringResource(R.string.help_on_body),
                stringResource(R.string.help_on_button), onClick = { openAccessibility(context) },
                note = if (grey) stringResource(R.string.help_on_grey_then) else null,
                second = stringResource(R.string.help_on_grey) to {
                    grey = true
                    openHelperInfo(context)
                },
            )
            HelpStep.DONE -> Step(
                stringResource(R.string.help_done_title), stringResource(R.string.help_done_body),
                stringResource(R.string.help_done_button), onClick = { closed = true },
            )
        }
    }
}

/** One step's words, its big button, and what else it may need. Laid out by the card's column. */
@Composable
private fun Step(
    title: String,
    body: String,
    button: String,
    onClick: () -> Unit,
    busy: Boolean = false,
    note: String? = null,
    second: Pair<String, () -> Unit>? = null,
    forJosh: String? = null,
) {
    Text(title, style = Visor.type.title, color = Visor.colors.textPrimary, modifier = Modifier.asHeading())
    Text(body, style = Visor.type.heading, color = Visor.colors.textPrimary)
    if (note != null) Text(note, style = Visor.type.heading, color = Visor.colors.signal)
    WidePill(button, onClick, Modifier.fillMaxWidth().padding(top = 6.dp), busy = busy)
    if (second != null) ActionPill(second.first, second.second, quiet = true)
    if (forJosh != null) Text(stringResource(R.string.help_for_josh, forJosh), style = Visor.type.label, color = Visor.colors.textSecondary)
}

/** Android's "Install unknown apps" switch for Super Twila. */
private fun allowInstalls(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))) }
}

/** Android's Accessibility settings, with the helper picked out on phones whose Settings do that. */
private fun openAccessibility(context: Context) {
    val service = ComponentName(HELPER_PACKAGE, HELPER_SERVICE).flattenToString()
    val open = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        .putExtra(FRAGMENT_KEY, service)
        .putExtra(FRAGMENT_ARGS, Bundle().apply { putString(FRAGMENT_KEY, service) })
    runCatching { context.startActivity(open) }
}

/** The helper's App info, where Android keeps "Allow restricted settings" when it wants that first. */
private fun openHelperInfo(context: Context) {
    runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$HELPER_PACKAGE"))) }
}

private const val HELPER_SERVICE = "com.hectrvictorious.screenhelper.ScreenHelper"
private const val FRAGMENT_KEY = ":settings:fragment_args_key"
private const val FRAGMENT_ARGS = ":settings:show_fragment_args"
