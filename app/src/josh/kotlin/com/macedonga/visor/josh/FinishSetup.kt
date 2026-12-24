package com.macedonga.visor.josh

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.phone.associateCompanion
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.Need
import com.macedonga.visor.settings.WidePill
import com.macedonga.visor.settings.openAppPage
import com.macedonga.visor.settings.openListenerPage

/** What Android lets only a person allow, in the order it is asked for; each goes straight to its own dialog or switch. */
private enum class Step(val words: String) {
    PERMISSIONS("Android asks a few questions. Tap Allow on each."),
    COMPANION("Lets your glasses wake this app when they come back in reach."),
    BATTERY("Keeps Android from putting this app to sleep."),
    LISTENER("Lets Claude read your notifications. Turn on the one switch on the page that opens."),
    UPDATES("Lets updates install by themselves. Turn on the one switch on the page that opens."),
}

// Asked for in one go. Location all the time is left out: Android wants it asked for on its own, and little needs it.
private val ASKED = Need.entries - setOf(Need.LISTENER, Need.COMPANION, Need.LOCATION_ALWAYS)

private fun Step.done(context: Context, address: String?): Boolean = when (this) {
    Step.PERMISSIONS -> ASKED.all { it.granted(context) }
    // Nothing to associate until the glasses are paired.
    Step.COMPANION -> address == null || Need.COMPANION.granted(context)
    Step.BATTERY -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    Step.LISTENER -> Need.LISTENER.granted(context)
    Step.UPDATES -> context.packageManager.canRequestPackageInstalls()
}

/**
 * One button for what is still to allow, a step a tap; gone once nothing is left, or once hidden. [address]: the paired
 * glasses'. A step left undone goes to the back, so one refused never blocks the others.
 */
@SuppressLint("BatteryLife")
@Composable
fun FinishSetup(address: String?) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("josh", Context.MODE_PRIVATE) }
    var hidden by remember { mutableStateOf(prefs.getBoolean(HIDDEN, false)) }
    var tick by remember { mutableIntStateOf(0) }
    val tries = remember { mutableStateMapOf<Step, Int>() }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val companion = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { tick++ }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    val left = remember(tick, address) { Step.entries.filter { !it.done(context, address) } }
    val step = left.minByOrNull { tries[it] ?: 0 }?.takeIf { !hidden } ?: return
    // Tried and still off: Android asks no more, or holds it back from an app installed from a file, until its own page allows it.
    val again = (tries[step] ?: 0) % 2 == 1
    val held = again && (step == Step.LISTENER && Need.LISTENER.restricted(context) || step == Step.PERMISSIONS)
    WidePill("Finish setting up (${left.size} left)", {
        fun page(action: String) = runCatching {
            context.startActivity(Intent(action, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        tries[step] = (tries[step] ?: 0) + 1
        when {
            held -> openAppPage(context)
            step == Step.PERMISSIONS ->
                permissions.launch(ASKED.filter { !it.granted(context) }.flatMap { it.ask(context).asList() }.distinct().toTypedArray())
            step == Step.COMPANION -> associateCompanion(context, address, { companion.launch(IntentSenderRequest.Builder(it).build()) }, { tick++ })
            step == Step.BATTERY -> page(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)
            step == Step.LISTENER -> openListenerPage(context)
            step == Step.UPDATES -> page(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
        }
    }, Modifier.fillMaxWidth())
    Text(
        when {
            !held -> step.words
            step == Step.LISTENER -> "On the page that opens, tap the three dots at the top right, then Allow restricted settings."
            else -> "On the page that opens, tap Permissions and allow what is off. If something is grey, tap the three dots at " +
                "the top right first, then Allow restricted settings."
        },
        style = Visor.type.label,
        color = Visor.colors.textSecondary,
    )
    // Each was asked for at least once: what is still off may be off on purpose.
    if (left.all { (tries[it] ?: 0) > 0 }) {
        ActionPill("Leave the rest off", {
            prefs.edit().putBoolean(HIDDEN, true).apply()
            hidden = true
        })
    }
}

private const val HIDDEN = "setup_hidden"
