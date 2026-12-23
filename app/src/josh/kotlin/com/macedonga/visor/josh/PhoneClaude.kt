package com.macedonga.visor.josh

import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.macedonga.visor.phone.mayOpenApps

/**
 * The Claude app on Josh's phone, on his own Claude plan rather than the API key his glasses' assistant uses. When
 * Claude is the phone's digital assistant (Settings, Apps, Default apps, Digital assistant app), the phone's voice
 * command opens it listening; otherwise the app opens as usual. Its sound goes through the glasses whenever they are
 * the phone's Bluetooth headset for calls.
 */
object PhoneClaude {
    const val PACKAGE = "com.anthropic.claude"

    /** Claude Duet on Google Play. It has no documented way to open straight into a voice chat. */
    private const val DUET = "com.anthropic.aibo"

    fun installed(context: Context): Boolean = context.packageManager.getLaunchIntentForPackage(PACKAGE) != null

    /** Whether the phone's voice command goes to Claude: Claude is the phone's assistant. */
    fun isAssistant(context: Context): Boolean =
        context.packageManager.resolveActivity(Intent(Intent.ACTION_VOICE_COMMAND), 0)?.activityInfo?.packageName == PACKAGE

    /** Opens Claude, listening when it is the phone's assistant. Says how it went, for Claude on the glasses. */
    fun open(context: Context): String {
        if (!installed(context)) {
            openStore(context)
            return "The Claude app isn't on Josh's phone yet. Its Play Store page is open on the phone."
        }
        val voice = isAssistant(context)
        val intent = if (voice) {
            Intent(Intent.ACTION_VOICE_COMMAND).setPackage(PACKAGE)
        } else {
            context.packageManager.getLaunchIntentForPackage(PACKAGE)!!
        }
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            if (voice) "Claude is open on Josh's phone, listening." else "The Claude app is open on Josh's phone. He can tap its voice button to talk."
        } catch (x: ActivityNotFoundException) {
            "The phone wouldn't open Claude: ${x.message}"
        } catch (x: SecurityException) {
            "The phone wouldn't open Claude from the background. Josh can open it himself."
        }
    }

    /** Opens Duet, where he taps the sound wave to talk. Says how it went, for Claude on the glasses. */
    fun openDuet(context: Context): String {
        // Android drops a start from the background without a word, so ask before saying it opened.
        if (!mayOpenApps(context)) return "The phone won't let this app open Duet from the background. Josh can open Duet himself."
        val intent = context.packageManager.getLaunchIntentForPackage(DUET)
        if (intent == null) {
            openStore(context, DUET)
            return "Duet isn't on Josh's phone yet. Its Play Store page is open on the phone."
        }
        return try {
            context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            if (context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) {
                "Duet is opening on Josh's phone, which is locked. He unlocks it, then taps the sound wave button to talk."
            } else {
                "Duet is open on Josh's phone. He taps the sound wave button to talk."
            }
        } catch (x: ActivityNotFoundException) {
            "The phone wouldn't open Duet: ${x.message}"
        } catch (x: SecurityException) {
            "The phone wouldn't open Duet from the background. Josh can open it himself."
        }
    }

    private fun openStore(context: Context, pkg: String = PACKAGE) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(market)
        } catch (x: ActivityNotFoundException) {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
