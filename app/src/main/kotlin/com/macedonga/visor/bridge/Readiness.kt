package com.macedonga.visor.bridge

import android.content.Context
import com.macedonga.visor.core.assistant.AssistantConfig
import com.macedonga.visor.core.assistant.TtsPath
import com.macedonga.visor.settings.Need
import com.macedonga.visor.settings.missingNeeds
import java.util.Locale

/** What Super Twila still lacks on her phone, for Josh to see at once and mostly put right with one button. */
object Readiness {
    /** The settings that work best for her and are set otherwise: "assistant", "voice", "search", "keep". */
    fun settings(c: AssistantConfig, keepOn: Boolean): List<String> = buildList {
        if (!c.enabled) add("assistant")
        // The glasses' own voice made her wait 18 seconds for an answer, the phone's about five.
        if (c.tts == TtsPath.GLASSES) add("voice")
        // Store hours, news, anything newer than the model.
        if (!c.webSearch) add("search")
        if (!keepOn) add("keep")
    }

    fun ready(c: AssistantConfig): AssistantConfig =
        c.copy(enabled = true, webSearch = true, tts = if (c.tts == TtsPath.GLASSES) TtsPath.PHONE else c.tts)

    /** What Android doesn't allow yet, which only a tap on her phone can. Photos over Wi-Fi are no part of her day. */
    fun needs(context: Context): List<String> = missingNeeds(context).filter { it != Need.WIFI }.map { it.name.lowercase(Locale.ROOT) }
}
