package com.macedonga.visor.mom

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.bridge.JoshHelpCard
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.settings.Need
import com.macedonga.visor.settings.ProgressRing
import com.macedonga.visor.settings.openAppPage
import com.macedonga.visor.ui.VisorIcons
import com.macedonga.visor.ui.asHeading
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Her home screen: how the glasses are, in plain words, and the few things she does. The full app is one row below. */
@Composable
fun MomHomeScreen(onAsk: () -> Unit, onPeople: () -> Unit, onHelp: () -> Unit, onEverything: () -> Unit, model: MomModel = hiltViewModel()) {
    val view by model.view.collectAsStateWithLifecycle()
    KeepLooking(model)
    MomPage(title = null) {
        view?.let { GlassesCard(it, model) }
        // Until Josh's help is set up on her phone, its next step shows here.
        JoshHelpCard(edge = 0.dp)
        BigButton(stringResource(R.string.mom_ask), onAsk, icon = VisorIcons.Mic, main = true)
        BigButton(stringResource(R.string.mom_people), onPeople, icon = VisorIcons.People)
        BigButton(stringResource(R.string.mom_help), onHelp, icon = VisorIcons.Heart)
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).clickable(role = Role.Button, onClick = onEverything)
                .heightIn(min = 56.dp).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(VisorIcons.Settings, null, Modifier.size(24.dp), tint = Visor.colors.textSecondary)
            Text(stringResource(R.string.mom_everything), style = Visor.type.body, color = Visor.colors.textSecondary)
        }
    }
}

/** Looks at the glasses every second while the screen is in front, and asks for their battery every minute. */
@Composable
private fun KeepLooking(model: MomModel) {
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(Unit) {
        model.readPairs()
        val job = scope.launch {
            launch {
                while (true) {
                    model.look()
                    delay(LOOK_MS)
                }
            }
            while (true) {
                model.refreshBattery()
                delay(BATTERY_MS)
            }
        }
        onPauseOrDispose { job.cancel() }
    }
}

/** All well: two ticks and the battery. Otherwise one title, what to do, and one button when a tap helps. */
@Composable
internal fun GlassesCard(view: HomeView, model: MomModel) {
    val colors = Visor.colors
    val news = view.news
    val edge = when (news.tone) {
        Tone.GOOD -> WELL
        Tone.WAITING -> colors.textTertiary
        Tone.TROUBLE -> colors.signal
    }
    MomCard(Modifier.border(3.dp, edge, RoundedCornerShape(28.dp)).semantics { liveRegion = LiveRegionMode.Polite }) {
        if (news == News.GOOD) {
            Line(VisorIcons.Check, WELL, stringResource(R.string.mom_connected))
            Line(VisorIcons.Check, WELL, stringResource(R.string.mom_good))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                when (news.tone) {
                    Tone.TROUBLE -> Icon(VisorIcons.Info, null, Modifier.size(36.dp), tint = colors.signal)
                    else -> if (news == News.LOOKING || news == News.STARTING) ProgressRing(null, Modifier.size(32.dp))
                    else Icon(VisorIcons.Glasses, null, Modifier.size(36.dp), tint = colors.textPrimary)
                }
                Text(stringResource(news.title), style = Visor.type.title, color = colors.textPrimary, modifier = Modifier.weight(1f).asHeading())
            }
            news.body?.let { Text(stringResource(it), style = readStyle, color = colors.textPrimary) }
        }
        view.battery?.let { percent ->
            if (view.low) Line(VisorIcons.Battery, colors.signal, stringResource(R.string.mom_battery_low, percent))
            else Line(VisorIcons.Battery, colors.textSecondary, stringResource(R.string.mom_battery, percent))
        }
        news.fix?.let { FixButton(it, model) }
    }
}

@Composable
private fun Line(icon: ImageVector, tint: Color, words: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, Modifier.size(32.dp), tint = tint)
        Text(words, style = buttonStyle, color = Visor.colors.textPrimary, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun FixButton(fix: Fix, model: MomModel) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        // Refused for good, Android asks no more: Super Twila's own page is the way left.
        if (result.any { (permission, given) -> !given && activity?.shouldShowRequestPermissionRationale(permission) == false }) openAppPage(context)
        model.look()
    }
    val bluetooth = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { model.tryAgain() }
    BigButton(
        stringResource(fix.label),
        onClick = {
            when (fix) {
                Fix.ALLOW -> allow.launch(Need.NEARBY.ask(context))
                Fix.BLUETOOTH -> runCatching { bluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)) }
                Fix.TRY_AGAIN -> model.tryAgain()
                Fix.HEARING_ON -> model.hearingOn()
            }
        },
        main = true,
    )
}

private const val LOOK_MS = 1_000L
private const val BATTERY_MS = 60_000L
