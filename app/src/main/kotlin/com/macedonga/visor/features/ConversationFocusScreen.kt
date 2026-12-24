package com.macedonga.visor.features

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.JOSH
import com.macedonga.visor.R
import com.macedonga.visor.core.assistant.FocusStyle
import com.macedonga.visor.core.assistant.Hearing
import com.macedonga.visor.core.assistant.HearingCause
import com.macedonga.visor.core.assistant.HearingRefusal
import com.macedonga.visor.core.assistant.HearingRun
import com.macedonga.visor.core.assistant.HearingState
import com.macedonga.visor.settings.LocalHost
import com.macedonga.visor.settings.PillsRow
import com.macedonga.visor.settings.Rows
import com.macedonga.visor.settings.SectionLabel
import com.macedonga.visor.settings.SettingsPage
import com.macedonga.visor.settings.SliderRow
import com.macedonga.visor.settings.ToggleRow
import com.macedonga.visor.settings.ValueRow
import com.macedonga.visor.settings.row
import com.macedonga.visor.settings.specOf
import com.macedonga.visor.settings.words
import com.macedonga.visor.ui.VisorIcons
import java.util.Date
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Conversation focus: start and stop, sound, Meta's lock and the touchpad shortcut. */
@Composable
fun ConversationFocusScreen(model: FeaturesModel = hiltViewModel()) {
    val state by model.features.state.collectAsStateWithLifecycle()
    val hearing by model.hearing.state.collectAsStateWithLifecycle()
    val tuning by model.features.focus.collectAsStateWithLifecycle()
    val feature = Feature.CONVERSATION_FOCUS
    val standing = state.standings[feature] ?: Standing.UNKNOWN
    val allowed = standing == Standing.ON
    val (style, volume) = tuning

    SettingsPage(stringResource(R.string.feature_cf)) {
        item(key = "now") {
            val host = LocalHost.current
            // The minimum build focus needs is one of Meta's switches: read them once the glasses are there.
            LaunchedEffect(host.ready) {
                if (host.ready && !state.configRead && !state.busy) model.features.check()
            }
            FocusNow(hearing, standing, busy = state.busy, model)
        }
        item(key = "keep") { KeepItOn(model) }
        // Super Twila's side of the bridge; on Josh's own phone the Mom tab is the other end.
        if (!JOSH) item(key = "bridge") { HelpFromJosh(model) }
        if (allowed) item(key = "sound") {
            val host = LocalHost.current
            val locked = !host.ready
            Column {
                SectionLabel(stringResource(R.string.cf_sound))
                Rows(
                    row {
                        PillsRow(
                            stringResource(R.string.cf_style),
                            listOf(FocusStyle.STANDARD to stringResource(R.string.cf_style_standard), FocusStyle.BOOSTED to stringResource(R.string.cf_style_boosted)),
                            selected = hearing.style ?: style,
                            onPick = { model.features.tuneFocus(it, hearing.volume ?: volume) },
                            locked = locked,
                        )
                    },
                    row {
                        SliderRow(
                            stringResource(R.string.cf_volume),
                            value = (hearing.volume ?: volume).toFloat(),
                            range = Hearing.MIN_VOLUME.toFloat()..Hearing.MAX_VOLUME.toFloat(),
                            steps = Hearing.MAX_VOLUME - Hearing.MIN_VOLUME - 1,
                            words = { v -> signed(v.roundToInt()) },
                            onDone = { model.features.tuneFocus(hearing.style ?: style, it.roundToInt()); true },
                            locked = locked,
                        )
                    },
                )
            }
        }
        if (allowed) item(key = "start") {
            val host = LocalHost.current
            val holds = model.features.holdStartsFocus(host.state)
            val before = host.settings.value(HOLD_KEY)?.let { specOf(host.settings, HOLD_KEY).words(it) }
            Column {
                SectionLabel(stringResource(R.string.cf_start))
                Rows(
                    row {
                        ToggleRow(
                            stringResource(R.string.cf_hold), holds,
                            onChange = { model.features.setHoldStartsFocus(it) },
                            sub = if (holds) null else before?.let { stringResource(R.string.sum_controls_hold, it) },
                            locked = !host.ready, busy = HOLD_KEY in host.state.pending,
                        )
                    },
                )
            }
        }
        // Allowed, the switch at the foot is how to take it back; until then the card offers Allow.
        if (allowed) item(key = "allow") {
            val host = LocalHost.current
            Column {
                SectionLabel(stringResource(R.string.cf_allow_section))
                Rows(
                    row {
                        ToggleRow(
                            stringResource(R.string.cf_allow), allowed,
                            onChange = { model.features.set(feature, it) },
                            locked = !host.ready, busy = standing == Standing.SENDING || state.busy,
                        )
                    },
                )
            }
        }
    }
}

/** Where conversation focus stands now, in a word and a line, with the one button that changes it. */
@Composable
private fun FocusNow(hearing: HearingState, standing: Standing, busy: Boolean, model: FeaturesModel) {
    val feature = Feature.CONVERSATION_FOCUS
    val allowed = standing == Standing.ON
    val run = hearing.runFor(feature)
    val paused = run.paused
    val title = when {
        standing == Standing.UNKNOWN -> R.string.settings_not_read
        standing == Standing.UNAVAILABLE -> R.string.features_unavailable
        !allowed -> R.string.cf_now_locked
        run == HearingRun.ON -> R.string.cf_now_on
        paused -> R.string.cf_now_paused
        else -> R.string.cf_now_off
    }
    val refusal = hearing.refusal?.takeIf { run != HearingRun.ON }
    val (sub, warn) = when {
        standing == Standing.REFUSED -> stringResource(R.string.features_refused) to true
        !allowed -> null to false
        refusal != null -> stringResource(refusalWords(refusal)) to true
        run == HearingRun.ON -> listOfNotNull(
            hearing.style?.let { stringResource(if (it == FocusStyle.BOOSTED) R.string.cf_style_boosted else R.string.cf_style_standard) },
            hearing.volume?.let { stringResource(R.string.cf_now_volume, signed(it)) },
        ).joinToString(" · ").ifEmpty { null } to false
        paused -> stringResource(causeWords(hearing.cause)) to false
        else -> null to false
    }
    val (label, act) = when {
        standing == Standing.UNKNOWN || standing == Standing.UNAVAILABLE -> R.string.try_again to model.features::check
        !allowed -> R.string.cf_allow_now to { model.features.set(feature, true) }
        run == HearingRun.ON -> R.string.cf_stop to model.hearing::stop
        paused -> R.string.cf_resume to model.hearing::resume
        else -> R.string.cf_start_now to model.features::startFocus
    }
    NowCard(
        VisorIcons.Ear, lit = run == HearingRun.ON, title = stringResource(title), sub = sub, warn = warn,
        action = label, quiet = run == HearingRun.ON || standing == Standing.UNKNOWN || standing == Standing.UNAVAILABLE,
        busy = standing == Standing.SENDING || standing == Standing.CHECKING || (busy && !allowed),
        onAction = { act() },
    )
}

/** Keep it on: its switch, what it is doing, and whether Android lets the app run in the background. */
@Composable
private fun KeepItOn(model: FeaturesModel) {
    val keepOn by model.features.keepOn.collectAsStateWithLifecycle()
    val note by model.keeper.note.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var free by remember { mutableStateOf(runsFree(context)) }
    // Checked again on the way back from Android's own page.
    LifecycleResumeEffect(Unit) {
        free = runsFree(context)
        onPauseOrDispose { }
    }
    Column {
        SectionLabel(stringResource(R.string.keep_section))
        Rows(
            row {
                ToggleRow(
                    stringResource(R.string.keep_on), keepOn,
                    onChange = model.features::setKeepOn,
                    sub = stringResource(if (keepOn) keepWords(note) else R.string.keep_switched_off),
                )
            },
            row {
                ValueRow(
                    stringResource(R.string.keep_battery),
                    stringResource(if (free) R.string.keep_battery_ok else R.string.keep_battery_ask),
                    onClick = if (free) null else ({ askToRunFree(context) }),
                    sub = if (free) null else stringResource(R.string.keep_battery_why),
                )
            },
        )
    }
}

/** The bridge to Josh's page: nothing to switch, only whether it is there and whether updates can install themselves. */
@Composable
private fun HelpFromJosh(model: FeaturesModel) {
    val bridge by model.bridge.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var installs by remember { mutableStateOf(model.installer.allowed()) }
    // The screen helper: null until looked at, then whether it is installed and whether it is on.
    var helper by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
    var helperNote by remember { mutableStateOf<String?>(null) }
    var resumed by remember { mutableStateOf(0) }
    val scope = rememberCoroutineScope()
    // Checked again on the way back from Android's own page.
    LifecycleResumeEffect(Unit) {
        installs = model.installer.allowed()
        resumed++
        onPauseOrDispose { }
    }
    LaunchedEffect(resumed) {
        helper = withContext(Dispatchers.IO) { model.screenHelper.installed() to model.screenHelper.on() }
    }
    Column {
        SectionLabel(stringResource(R.string.bridge_section))
        Rows(
            row {
                ValueRow(
                    stringResource(R.string.bridge_page),
                    stringResource(
                        when {
                            !bridge.hasKey -> R.string.bridge_no_key
                            bridge.heardAt > 0 -> R.string.bridge_connected
                            else -> R.string.bridge_waiting
                        },
                    ),
                    onClick = null,
                    sub = bridge.sentAt.takeIf { it > 0 }?.let {
                        stringResource(R.string.bridge_sent, DateFormat.getTimeFormat(context).format(Date(it)))
                    },
                )
            },
            row {
                ValueRow(
                    stringResource(R.string.bridge_installs),
                    stringResource(if (installs) R.string.bridge_installs_yes else R.string.bridge_installs_ask),
                    onClick = if (installs) null else ({ askToInstall(context) }),
                    sub = if (installs) null else stringResource(R.string.bridge_installs_why),
                )
            },
            row {
                val (installed, on) = helper ?: (true to true)
                val turnOn: () -> Unit = { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                val install: () -> Unit = {
                    helperNote = "…"
                    scope.launch {
                        helperNote = withContext(Dispatchers.IO) { model.installHelper() }
                        resumed++
                    }
                }
                ValueRow(
                    stringResource(R.string.bridge_screen),
                    stringResource(
                        when {
                            installed && on -> R.string.bridge_screen_yes
                            installed -> R.string.bridge_screen_turn_on
                            helperNote == "…" -> R.string.bridge_screen_installing
                            else -> R.string.bridge_screen_install
                        },
                    ),
                    onClick = when {
                        helper == null || (installed && on) -> null
                        installed -> turnOn
                        else -> install
                    },
                    sub = when {
                        helper == null || (installed && on) -> null
                        installed -> stringResource(R.string.bridge_screen_off_why)
                        else -> helperNote?.takeIf { it != "…" } ?: stringResource(R.string.bridge_screen_why)
                    },
                )
            },
        )
    }
}

/** Android's "Install unknown apps" switch for this app. */
private fun askToInstall(context: Context) {
    context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")))
}

private fun keepWords(note: KeepNote): Int = when (note) {
    KeepNote.SWITCHED_OFF -> R.string.keep_switched_off
    KeepNote.NO_LINK -> R.string.keep_no_link
    KeepNote.NOT_WORN -> R.string.keep_not_worn
    KeepNote.ON -> R.string.keep_on_now
    KeepNote.STARTING -> R.string.keep_starting
    KeepNote.HELD_OFF -> R.string.keep_held_off
    KeepNote.OTHER_MODE -> R.string.keep_other_mode
    KeepNote.AFTER_SOUND -> R.string.keep_after_sound
    KeepNote.AFTER_VIDEO -> R.string.keep_after_video
    KeepNote.AFTER_UNUSED -> R.string.keep_after_unused
    KeepNote.AFTER_WARM -> R.string.keep_after_warm
    KeepNote.BOUNCING -> R.string.keep_bouncing
    KeepNote.RETRYING -> R.string.keep_retrying
    KeepNote.REFUSED -> R.string.keep_refused
    KeepNote.GAVE_UP -> R.string.keep_gave_up
}

/** Android leaves the app running in the background: its battery saver does not stop it. */
private fun runsFree(context: Context): Boolean =
    context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

/** Android's own question, "let the app always run in the background?", or its list where the phone has no such question. */
@SuppressLint("BatteryLife")
private fun askToRunFree(context: Context) {
    val ask = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
    runCatching { context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure {
        runCatching { context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

internal fun causeWords(cause: HearingCause): Int = when (cause) {
    HearingCause.PHONE_CALL -> R.string.cf_paused_call
    HearingCause.MUSIC, HearingCause.STREAMING_AUDIO -> R.string.cf_paused_audio
    HearingCause.LIVE_STREAMING -> R.string.cf_paused_live
    HearingCause.CAPTURING_VIDEO -> R.string.cf_paused_video
    HearingCause.THERMAL -> R.string.cf_paused_warm
    HearingCause.TIMEOUT -> R.string.cf_paused_timeout
    else -> R.string.cf_paused
}

private fun refusalWords(refusal: HearingRefusal): Int = when (refusal) {
    HearingRefusal.NUX_REQUIRED -> R.string.cf_refused_setup
    HearingRefusal.NO_ACCESS -> R.string.cf_refused_access
    HearingRefusal.GEOGATED -> R.string.cf_refused_region
    HearingRefusal.INVALID_DEVICE -> R.string.cf_refused_device
    HearingRefusal.BT_REQUIRED -> R.string.cf_refused_bluetooth
    else -> R.string.cf_refused
}
