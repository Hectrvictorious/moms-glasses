package com.macedonga.visor.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.BuildConfig
import com.macedonga.visor.JOSH
import com.macedonga.visor.R
import com.macedonga.visor.update.NEW_DISCUSSION_URL
import com.macedonga.visor.update.NEW_ISSUE_URL
import com.macedonga.visor.update.REPO_URL
import com.macedonga.visor.update.openLink

/** What this is: Visor's version, the glasses' firmware, and the work it stands on. */
@Composable
fun AboutScreen(model: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val glasses by model.connection.state.collectAsStateWithLifecycle()
    val newer by model.updates.newer.collectAsStateWithLifecycle()
    val looking by model.updates.enabled.collectAsStateWithLifecycle()
    // Josh's Glasses: whether it may install its own updates, checked again on the way back from Android's page.
    var installs by remember { mutableStateOf(model.updates.installsItself()) }
    LifecycleResumeEffect(Unit) {
        installs = model.updates.installsItself()
        onPauseOrDispose { }
    }
    SettingsPage(stringResource(R.string.about_title), light = 0.35f) {
        item(key = "versions") {
            Rows(
                {
                    ValueRow(
                        if (JOSH) stringResource(R.string.app_name) else "Visor", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        onClick = null, sub = if (BuildConfig.DEBUG) stringResource(R.string.about_debug) else null,
                    )
                },
                newer?.let { release ->
                    {
                        RowFrame(stringResource(R.string.update_ready, release.version), onClick = null) {
                            // Josh's Glasses installs it here and now; Super Twila's page downloads it.
                            ActionPill(
                                stringResource(if (JOSH) R.string.update_install else R.string.language_download),
                                { if (JOSH) model.updates.installNow(context) else openLink(context, release.url) },
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                    }
                },
                { ValueRow(stringResource(R.string.glasses_firmware), glasses.info?.build?.let(::firmwareWords) ?: stringResource(R.string.settings_unknown), onClick = null) },
            )
        }
        if (BuildConfig.TAGGED) {
            item(key = "updates") {
                Column(Modifier.padding(top = 14.dp)) {
                    Rows(
                        { ToggleRow(stringResource(R.string.update_look), looking, model.updates::setEnabled) },
                        if (JOSH) {
                            row {
                                ValueRow(
                                    stringResource(R.string.bridge_installs),
                                    stringResource(if (installs) R.string.bridge_installs_yes else R.string.bridge_installs_ask),
                                    onClick = if (installs) null else ({ model.updates.askToInstall(context) }),
                                    sub = stringResource(R.string.bridge_installs_why),
                                )
                            }
                        } else {
                            null
                        },
                    )
                }
            }
        }
        item(key = "github") {
            Column {
                SectionLabel("GitHub")
                Rows(
                    { ValueRow(stringResource(R.string.about_report), null, onClick = { openLink(context, NEW_ISSUE_URL) }) },
                    { ValueRow(stringResource(R.string.about_discuss), null, onClick = { openLink(context, NEW_DISCUSSION_URL) }) },
                    { ValueRow(stringResource(R.string.about_star), null, onClick = { openLink(context, REPO_URL) }) },
                )
            }
        }
        item(key = "credits") {
            Column {
                SectionLabel(stringResource(R.string.about_credits))
                Rows(
                    *CREDITS.map { (name, licence) -> @Composable { ValueRow(name, licence, onClick = null) } }.toTypedArray(),
                )
            }
        }
    }
}

private val CREDITS = listOf(
    "Inter" to "SIL OFL 1.1",
    "Jetpack Compose, AndroidX" to "Apache 2.0",
    "Filament" to "Apache 2.0",
    "Kotlin, kotlinx" to "Apache 2.0",
    "Dagger Hilt" to "Apache 2.0",
    "FlatBuffers" to "Apache 2.0",
    "OkHttp, Okio" to "Apache 2.0",
    "Guava" to "Apache 2.0",
    "zstd-jni" to "BSD 2-Clause",
    "Bouncy Castle" to "MIT",
)
