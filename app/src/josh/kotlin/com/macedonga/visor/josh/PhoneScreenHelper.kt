package com.macedonga.visor.josh

import android.os.Bundle
import com.hectrvictorious.rehearse.glasses.PhoneScreen
import com.hectrvictorious.rehearse.glasses.ScreenLook
import com.hectrvictorious.rehearse.glasses.Spot
import com.macedonga.visor.bridge.ScreenHelperClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Josh's phone screen for his Display, through his own screen helper (helper/, josh flavor): it takes the pictures,
 * finds what can be tapped and makes the taps. It has no internet; the pictures go only to his glasses.
 */
class PhoneScreenHelper(private val helper: ScreenHelperClient) : PhoneScreen {
    override fun missing(): String? = when {
        !helper.installed() -> "The screen helper isn't on the phone yet. In Josh's Glasses, tap Phone screen to set it up."
        !helper.on() -> "The screen helper is off. Turn it on in the phone's Accessibility settings (Josh's Glasses, Phone screen)."
        else -> null
    }

    override fun keep(on: Boolean) {
        helper.call("notice", if (on) "on" else "off")
    }

    override suspend fun look(): ScreenLook = withContext(Dispatchers.IO) {
        val shot = answer("take", extras = Bundle().apply { putInt("width", WIDTH); putInt("quality", QUALITY) })
        val found = runCatching { answer("spots") }.getOrNull()
        val words = found?.getStringArray("words").orEmpty()
        val edges = found?.getFloatArray("edges") ?: FloatArray(0)
        val spots = words.indices.filter { it * 4 + 3 < edges.size }.map { i ->
            Spot(words[i], edges[i * 4], edges[i * 4 + 1], edges[i * 4 + 2], edges[i * 4 + 3])
        }
        ScreenLook(shot.getByteArray("jpeg") ?: error("no picture"), shot.getInt("w"), shot.getInt("h"), spots, shot.getString("app"))
    }

    override suspend fun tap(x: Float, y: Float): Boolean = withContext(Dispatchers.IO) {
        helper.call("tap", extras = Bundle().apply { putFloat("x", x); putFloat("y", y) })?.getBoolean("ok") == true
    }

    override suspend fun press(key: PhoneScreen.Key): Boolean = withContext(Dispatchers.IO) {
        val out = when (key) {
            PhoneScreen.Key.BACK -> helper.call("global", "back")
            PhoneScreen.Key.HOME -> helper.call("global", "home")
            // A finger's swipe across the middle: up to scroll down, down to scroll up.
            PhoneScreen.Key.SCROLL_DOWN -> helper.call("swipe", extras = swipe(0.72f, 0.28f))
            PhoneScreen.Key.SCROLL_UP -> helper.call("swipe", extras = swipe(0.28f, 0.72f))
        }
        out?.getBoolean("ok") == true
    }

    private fun swipe(from: Float, to: Float) = Bundle().apply {
        putFloat("x", 0.5f)
        putFloat("y", from)
        putFloat("x2", 0.5f)
        putFloat("y2", to)
        putLong("ms", SWIPE_MS)
    }

    /** One call that must work: throws with the helper's own reason when it doesn't. */
    private fun answer(method: String, extras: Bundle? = null): Bundle {
        val out = helper.call(method, extras = extras) ?: error("the screen helper didn't answer")
        out.getString("error")?.let { error(if (it == "off") "the screen helper is off" else it) }
        return out
    }

    private companion object {
        // Wide enough for the Display's 600 pixels, small enough to take quickly.
        const val WIDTH = 720
        const val QUALITY = 75
        const val SWIPE_MS = 300L
    }
}
