package com.macedonga.visor.phone

import android.Manifest
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.macedonga.visor.core.assistant.Dialed
import com.macedonga.visor.core.connection.GlassesConnection
import com.macedonga.visor.core.connection.GlassesLink
import com.macedonga.visor.ui.allows
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/** Where a call's sound goes: her glasses, another Bluetooth headset or hearing aid, or the phone itself. */
enum class CallSound { GLASSES, HEADSET, PHONE }

/**
 * Her calls by voice as Josh's page sees them: what Super Twila still lacks for them, where a call would sound, and the
 * last one that didn't go. Never whom she called or asked for, nor that she asked for an emergency number.
 */
@Singleton
class CallHealth @Inject constructor(@ApplicationContext private val context: Context, private val connection: GlassesConnection) {
    private val prefs = context.getSharedPreferences("call_health", Context.MODE_PRIVATE)

    /** What calls by voice still need: "calls" (Place and answer calls), "contacts", "history" (for calling back). */
    fun missing(): List<String> = buildList {
        if (!context.allows(Manifest.permission.CALL_PHONE)) add("calls")
        if (!context.allows(Manifest.permission.READ_CONTACTS)) add("contacts")
        if (!context.allows(Manifest.permission.READ_CALL_LOG)) add("history")
    }

    /** Where a call placed now would sound: Android routes calls to the headset it has for calls (HFP), else the phone. */
    fun sound(): CallSound {
        val audio = context.getSystemService(AudioManager::class.java) ?: return CallSound.PHONE
        val headsets = runCatching { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
            .filter { it.type in CALL_HEADSETS }
        if (headsets.isEmpty()) return CallSound.PHONE
        val glasses = (connection.state.value.target?.link as? GlassesLink.Bluetooth)?.address ?: return CallSound.HEADSET
        return if (headsets.any { it.address.equals(glasses, ignoreCase = true) }) CallSound.GLASSES else CallSound.HEADSET
    }

    /** A voice call that didn't go, kept with its time until a newer one. Calls that go, and emergency numbers, aren't kept. */
    fun went(outcome: Dialed.Outcome) {
        if (outcome == Dialed.Outcome.CALLING || outcome == Dialed.Outcome.EMERGENCY) return
        prefs.edit().putString(TROUBLE, outcome.name.lowercase(Locale.ROOT)).putLong(TROUBLE_AT, System.currentTimeMillis()).apply()
    }

    /** The last voice call that didn't go, as its outcome in lower case ("not_found"), and when; null if none. */
    fun trouble(): Pair<String, Long>? = prefs.getString(TROUBLE, null)?.let { it to prefs.getLong(TROUBLE_AT, 0) }

    private companion object {
        const val TROUBLE = "trouble"
        const val TROUBLE_AT = "trouble_at"
        val CALL_HEADSETS = setOf(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_HEARING_AID)
    }
}
