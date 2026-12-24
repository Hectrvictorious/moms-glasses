package com.macedonga.visor

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.hectrvictorious.rehearse.Glasses
import com.hectrvictorious.rehearse.JoshParts
import com.hectrvictorious.rehearse.RehearseActivity
import com.macedonga.visor.connection.WebAppBluetooth
import com.macedonga.visor.connection.WebApps
import com.macedonga.visor.core.assistant.Assistant
import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.AssistantConfigStore
import com.macedonga.visor.core.assistant.AssistantPhase
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.core.session.LinkState
import com.macedonga.visor.core.design.Visor
import com.macedonga.visor.josh.ClaudeStatus
import com.macedonga.visor.josh.FinishSetup
import com.macedonga.visor.josh.Launchers
import com.macedonga.visor.josh.PhoneClaude
import com.macedonga.visor.josh.PhoneScreenHelper
import com.macedonga.visor.josh.PhoneScreenService
import com.macedonga.visor.josh.SPARK
import com.macedonga.visor.josh.SendLog
import com.macedonga.visor.josh.SparkMark
import com.macedonga.visor.kit.Visor as Kit
import com.macedonga.visor.log.EventLog
import com.macedonga.visor.outside.KitHost
import com.macedonga.visor.outside.KitWebApps
import com.macedonga.visor.pairs.pairPrefs
import com.macedonga.visor.settings.ActionPill
import com.macedonga.visor.settings.CARD_RADIUS
import com.macedonga.visor.settings.WakeWordModel
import com.macedonga.visor.settings.WidePill
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** What Josh's own parts need from the app. */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface JoshEntry {
    fun assistant(): Assistant

    fun connection(): GlassesConnection

    fun assistantConfig(): AssistantConfigStore

    fun webApps(): WebApps

    fun webAppBluetooth(): WebAppBluetooth

    fun kitWebApps(): KitWebApps

    fun log(): EventLog
}

private const val JOSH_INSTRUCTIONS = "You are Claude, talking with Josh through his Meta Ray-Ban Display glasses. He hears you through " +
    "small speakers, so answer in one or two short, clear sentences in plain words. Say numbers, dates and times the way " +
    "a person would say them aloud."

/** What works by voice, as the home card shows it. */
private val SAYINGS = listOf(
    "What's next on my list?",
    "Show my Landing list.",
    "Put my sermon on the display.",
    "Read my notifications.",
    "When is the next boat?",
    "Show my phone on the glasses.",
    "How do you say my love in Portuguese? Put it on the screen.",
    "Open Duet.",
)

/** One for the whole app, made at its start. */
private var claudeStatus: ClaudeStatus? = null

/**
 * Josh's Glasses: his parts (The Landing, the sermons, the Mom tab) reach the glasses in this process, and Claude on the
 * glasses can open Claude on the phone.
 */
fun startFlavor(app: Application, kit: KitHost) {
    val entry = EntryPointAccessors.fromApplication(app, JoshEntry::class.java)
    // The shared default speaks to Mom; his own words replace it, unless he has written his own.
    val store = entry.assistantConfig()
    if (store.config.value.instructions == AssistantConfig().instructions) store.update { it.copy(instructions = JOSH_INSTRUCTIONS) }
    // Weather, scores and news need the web: on once for him, and his to turn off.
    val firsts = app.getSharedPreferences("josh", Context.MODE_PRIVATE)
    if (!firsts.getBoolean("web_on_once", false)) {
        store.update { it.copy(webSearch = true) }
        firsts.edit().putBoolean("web_on_once", true).apply()
    }
    val glasses = JoshParts.glasses(app)
    glasses.log = entry.log()::add
    CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
        entry.connection().state.map { it.link == LinkState.READY }.distinctUntilChanged().collect { if (it) glasses.glassesBack() }
    }
    glasses.phoneClaude = { PhoneClaude.open(app) }
    glasses.phoneDuet = { PhoneClaude.openDuet(app) }
    // Before the first connection, which offers Claude the tools: his phone's screen on the Display.
    glasses.phoneScreen = PhoneScreenHelper(app)
    // The test phone runs a pretend Visor beside a debug build; otherwise the glasses are this app's own.
    if (!(BuildConfig.DEBUG && Kit.isInstalled(app))) {
        glasses.embed(
            object : Glasses.Source {
                override fun installed() = true

                override suspend fun connect() = kit.connectOwn()
            },
        )
    }
    claudeStatus = ClaudeStatus(entry::assistant, entry.connection()).also {
        it.start(CoroutineScope(SupervisorJob() + Dispatchers.Default))
    }
    // The Landing and the boat in the glasses' app list, each opening its window.
    Launchers(app, glasses, entry.connection(), entry.webApps(), entry.webAppBluetooth(), entry.kitWebApps(), entry.log())
        .start(CoroutineScope(SupervisorJob() + Dispatchers.Default))
}

/** His card on the home screen: what Claude is doing, his wake phrase, Claude on the phone, and his own parts. */
@Composable
fun FlavorHomeCard(modifier: Modifier) {
    val context = LocalContext.current
    val status = claudeStatus ?: return
    val phase by status.phase.collectAsStateWithLifecycle()
    val entry = remember { EntryPointAccessors.fromApplication(context.applicationContext, JoshEntry::class.java) }
    val connection = remember { entry.connection() }
    val pair by connection.pair.collectAsStateWithLifecycle()
    val state by connection.state.collectAsStateWithLifecycle()
    val phrase = wakePhrase(context, pair)
    val working = phase == AssistantPhase.THINKING || phase == AssistantPhase.SPEAKING
    val scope = rememberCoroutineScope()
    var setup by rememberSaveable { mutableStateOf(false) }
    var saying by rememberSaveable { mutableStateOf(false) }
    var screenNote by remember { mutableStateOf<String?>(null) }
    val shape = RoundedCornerShape(CARD_RADIUS)
    Column(
        modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(Visor.colors.raised)
            .border(1.5.dp, SPARK.copy(alpha = 0.6f), shape)
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SparkMark(Modifier.size(28.dp), pulsing = working)
            Text(
                when (phase) {
                    AssistantPhase.LISTENING -> "Claude is ready: say ${phrase ?: "Hey Meta"}"
                    AssistantPhase.THINKING -> "Claude is thinking"
                    AssistantPhase.SPEAKING -> "Claude is answering"
                    else -> "Josh's Glasses"
                },
                style = Visor.type.title,
                color = Visor.colors.textPrimary,
            )
        }
        FinishSetup((state.target?.link as? GlassesLink.Bluetooth)?.address)
        // Until the glasses know his phrase: the glasses learn it from three takes of his own voice, once.
        if (phrase == null) {
            WidePill("Wake Claude with “${WakeWordModel.JOSH_PHRASE}”", { openWakeWord(context) }, Modifier.fillMaxWidth())
            Text(
                "Your glasses learn it once: say it three times with them on, somewhere quiet.",
                style = Visor.type.label,
                color = Visor.colors.textSecondary,
            )
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPill("Today", { openParts(context, 0) })
            ActionPill("Sermons", { openParts(context, 1) })
            ActionPill("Boat", { openParts(context, 4) })
            ActionPill("Mom", { openParts(context, 3) })
            ActionPill("Phone screen", {
                val glasses = JoshParts.glasses(context)
                scope.launch {
                    setup = glasses.phoneScreen?.missing() != null
                    screenNote = if (setup) null else glasses.showPhoneScreen() ?: "On your Display: swipe on the band to move, pinch to tap."
                }
            })
        }
        screenNote?.let { Text(it, style = Visor.type.label, color = Visor.colors.textSecondary) }
        // Once, when he first asks for the phone's screen: Android's own switch for it.
        if (setup) {
            Text(
                "Turn on the phone screen switch once: Open settings, then Installed apps, Phone screen on glasses, on, Allow. " +
                    "Then come back and tap Phone screen again.",
                style = Visor.type.label,
                color = Visor.colors.textSecondary,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ActionPill("Open settings", { openAccessibility(context) })
                ActionPill("Switch grey?", { openAppInfo(context) })
            }
            Text(
                "If the switch is grey: in App info, tap the three dots at the top right, then Allow restricted settings.",
                style = Visor.type.label,
                color = Visor.colors.textSecondary,
            )
        }
        // Below what is used every day: Claude on the phone, what to say, and the log when something went wrong.
        WidePill("Talk to Duet", { PhoneClaude.openDuet(context) }, Modifier.fillMaxWidth())
        Text(
            "Opens Duet on your phone. Tap its sound wave button, then talk.",
            style = Visor.type.label,
            color = Visor.colors.textSecondary,
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionPill("What can I say?", { saying = !saying })
            ActionPill("Talk to Claude on the phone", { PhoneClaude.open(context) })
            ActionPill("Send log to Claude", { SendLog.open(context, entry.log()) })
        }
        if (saying) {
            Text("Say ${phrase ?: "Hey Meta"}, then:", style = Visor.type.label, color = Visor.colors.textPrimary)
            SAYINGS.forEach { Text("“$it”", style = Visor.type.label, color = Visor.colors.textSecondary) }
        }
    }
}

// Android's Accessibility settings, with the phone screen switch picked out where Settings does that.
private fun openAccessibility(context: Context) {
    val service = ComponentName(context, PhoneScreenService::class.java).flattenToString()
    val open = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
        .putExtra(":settings:fragment_args_key", service)
        .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", service) })
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(open) }
}

// This app's App info, where Android keeps Allow restricted settings.
private fun openAppInfo(context: Context) {
    val info = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
    runCatching { context.startActivity(info.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

/** The wake phrase the glasses last learned from here, kept up to date while the card shows. */
@Composable
private fun wakePhrase(context: Context, pair: String?): String? {
    val prefs = remember(pair) { pairPrefs(context, WakeWordModel.PREFS, pair) }
    var phrase by remember(prefs) { mutableStateOf(prefs.getString(WakeWordModel.ENROLLED, null)) }
    DisposableEffect(prefs) {
        val heard = SharedPreferences.OnSharedPreferenceChangeListener { p, key -> if (key == WakeWordModel.ENROLLED) phrase = p.getString(key, null) }
        prefs.registerOnSharedPreferenceChangeListener(heard)
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(heard) }
    }
    return phrase?.ifBlank { null }
}

// The custom wake word page, in this activity.
private fun openWakeWord(context: Context) {
    context.startActivity(
        Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_OPEN, MainActivity.OPEN_WAKE_WORD).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
    )
}

private fun openParts(context: Context, tab: Int) {
    context.startActivity(
        Intent(context, RehearseActivity::class.java).putExtra(RehearseActivity.EXTRA_TAB, tab).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
    )
}
