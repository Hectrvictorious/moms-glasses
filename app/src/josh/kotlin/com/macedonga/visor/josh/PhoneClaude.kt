package com.macedonga.visor.josh

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * The Claude app on Josh's phone, on his own Claude plan rather than the API key his glasses' assistant uses. When
 * Claude is the phone's digital assistant (Settings, Apps, Default apps, Digital assistant app), the phone's voice
 * command opens it listening; otherwise the app opens as usual. Its sound goes through the glasses whenever they are
 * the phone's Bluetooth headset for calls.
 */
object PhoneClaude {
    const val PACKAGE = "com.anthropic.claude"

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

    private fun openStore(context: Context) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$PACKAGE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(market)
        } catch (x: ActivityNotFoundException) {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$PACKAGE")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }
}
