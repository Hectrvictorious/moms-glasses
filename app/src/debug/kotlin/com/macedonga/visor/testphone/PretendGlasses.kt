package com.macedonga.visor.testphone

import com.macedonga.visor.bridge.GlassesNow
import com.macedonga.visor.bridge.GlassesPort
import com.macedonga.visor.log.EventLog

/**
 * Debug only: glasses for a test phone, so the bridge, the page and everything behind them can be tried on an emulator.
 * They do what they're asked at once and say what they did in the event log, which a debug build copies to logcat.
 * Only the glasses' own radio talk is missing: that still needs real glasses.
 */
class PretendGlasses(private val log: EventLog) : GlassesPort {
    @Volatile
    var state = GlassesNow(link = GlassesNow.LINKED, worn = true, focus = "on", keep = "on", boost = 0, battery = 80, charging = false,
        model = "Ray-Ban Meta (Gen 2)", style = "standard", allAround = "chip")

    override fun now(): GlassesNow = state

    override fun startFocus() {
        state = state.copy(focus = "on", keep = "on", keepOn = true)
        log.add("Pretend glasses: hearing help on")
    }

    override fun setBoost(boost: Int) {
        state = state.copy(boost = boost)
        log.add("Pretend glasses: voice boost $boost")
    }

    override fun hearingReady() {
        state = state.copy(keep = if (state.linked) "on" else state.keep, keepOn = true, boost = 2, style = "boosted")
        log.add("Pretend glasses: hearing help kept on, all the way up")
    }

    override fun reconnect() {
        state = state.copy(link = GlassesNow.LINKED)
        log.add("Pretend glasses: connected again")
    }

    override suspend fun say(text: String): Boolean {
        if (!state.linked) return false
        log.add("Pretend glasses said: $text")
        return true
    }
}
