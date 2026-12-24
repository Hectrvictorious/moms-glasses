package com.hectrvictorious.rehearse.ui

import androidx.compose.runtime.Composable
import com.macedonga.visor.core.design.VisorTheme

/** The glasses app's own look, so his parts and the rest of the app are one. */
@Composable
fun RehearseTheme(content: @Composable () -> Unit) = VisorTheme(content = content)
