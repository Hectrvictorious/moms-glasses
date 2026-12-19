package com.macedonga.visor.band

import com.macedonga.visor.core.session.LinkState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

// Sharing waits REACH_MS for the band each time these inputs change. A change on every reconnect attempt meant the
// wait never ran out, and the band never went back to the Display.
class ShareInputsTest {

    private val share = MutableStateFlow(true)
    private val band = MutableStateFlow(LinkState.CONNECTING)
    private val glasses = MutableStateFlow(LinkState.READY)

    // Unconfined, each change goes through the whole flow before the next one is made.
    private fun seen(steps: () -> Unit): List<Triple<Boolean, Boolean, Boolean>> = runBlocking {
        val seen = mutableListOf<Triple<Boolean, Boolean, Boolean>>()
        val watching = launch(Dispatchers.Unconfined) { shareInputs(share, band, glasses).toList(seen) }
        steps()
        watching.cancel()
        seen
    }

    @Test
    fun aBandLinkThatKeepsTryingIsOneLongWait() {
        // The band's session tries again and again at an address the band left: CONNECTING, then LOST.
        val seen = seen {
            repeat(4) {
                band.value = LinkState.LOST
                band.value = LinkState.CONNECTING
            }
        }
        assertEquals(listOf(Triple(true, false, true)), seen)
    }

    @Test
    fun aBandThatComesBackIsUpAgain() {
        band.value = LinkState.READY
        // While shared the band closes the phone's link every 2 min 54 s, and it is back within 3 s.
        val seen = seen {
            for (state in listOf(LinkState.LOST, LinkState.CONNECTING, LinkState.TRUST, LinkState.READY)) band.value = state
        }
        assertEquals(listOf(Triple(true, true, true), Triple(true, false, true), Triple(true, true, true)), seen)
    }

    @Test
    fun glassesCountOnlyWhenUp() {
        val seen = seen {
            for (state in listOf(LinkState.LOST, LinkState.CONNECTING, LinkState.LINK_SETUP, LinkState.READY)) glasses.value = state
        }
        assertEquals(listOf(Triple(true, false, true), Triple(true, false, false), Triple(true, false, true)), seen)
    }
}
