package com.macedonga.visor

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.macedonga.visor.bridge.JoshHelpCard
import com.macedonga.visor.outside.KitHost

/** Super Twila: nothing of its own to start. */
@Suppress("UNUSED_PARAMETER")
fun startFlavor(app: Application, kit: KitHost) = Unit

/** Super Twila: until Josh's help is set up on her phone, its next step, right under the glasses. */
@Composable
fun FlavorHomeCard(modifier: Modifier) = JoshHelpCard(modifier)
