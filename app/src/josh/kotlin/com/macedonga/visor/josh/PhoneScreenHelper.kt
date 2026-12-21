package com.macedonga.visor.josh

import android.content.Context
import com.hectrvictorious.rehearse.glasses.PhoneScreen
import com.hectrvictorious.rehearse.glasses.ScreenLook

/** Josh's phone screen for his Display, through this app's own Accessibility service ([PhoneScreenService]). */
class PhoneScreenHelper(private val context: Context) : PhoneScreen {
    private fun service(): PhoneScreenService = PhoneScreenService.running ?: error("the phone screen switch is off")

    override fun missing(): String? = when {
        !PhoneScreenService.enabled(context) || PhoneScreenService.running == null ->
            "The phone screen switch is off. In Josh's Glasses, tap Phone screen to turn it on."
        else -> null
    }

    override fun keep(on: Boolean) {
        PhoneScreenService.open = on
    }

    override suspend fun look(): ScreenLook {
        val s = service()
        val (jpeg, w, h) = s.take(WIDTH, QUALITY)
        val spots = runCatching { s.spots() }.getOrDefault(emptyList())
        return ScreenLook(jpeg, w, h, spots, s.foreground)
    }

    override suspend fun tap(x: Float, y: Float): Boolean = service().tap(x, y)

    override suspend fun press(key: PhoneScreen.Key): Boolean = when (key) {
        PhoneScreen.Key.BACK -> service().global(back = true)
        PhoneScreen.Key.HOME -> service().global(back = false)
        // A finger's swipe across the middle: up to scroll down, down to scroll up.
        PhoneScreen.Key.SCROLL_DOWN -> service().swipe(0.5f, 0.72f, 0.5f, 0.28f, SWIPE_MS)
        PhoneScreen.Key.SCROLL_UP -> service().swipe(0.5f, 0.28f, 0.5f, 0.72f, SWIPE_MS)
    }

    private companion object {
        // Wide enough for the Display's 600 pixels, small enough to take quickly.
        const val WIDTH = 720
        const val QUALITY = 75
        const val SWIPE_MS = 300L
    }
}
