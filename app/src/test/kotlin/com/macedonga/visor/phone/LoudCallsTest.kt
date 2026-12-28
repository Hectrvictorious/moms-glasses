package com.macedonga.visor.phone

import org.junit.Assert.assertEquals
import org.junit.Test

class LoudCallsTest {
    @Test
    fun eachPlaceACallSoundsIsTurnedUpOnce() {
        val calls = LoudCalls()
        val heard = listOf(null, CallRoute.BLUETOOTH, CallRoute.BLUETOOTH, CallRoute.SPEAKER, CallRoute.BLUETOOTH, CallRoute.EARPIECE, null, CallRoute.SPEAKER)
        assertEquals(listOf(false, true, false, true, false, false, false, true), heard.map { calls.due(it) })
    }
}
