package com.macedonga.visor.band

import com.macedonga.visor.core.session.LinkState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Sharing's wait for the band, as BandLink runs it: shared, with the glasses up, a band down for REACH_MS ends sharing.
@OptIn(ExperimentalCoroutinesApi::class)
class ShareInputsTest {

    private val share = MutableStateFlow(true)
    private val band = MutableStateFlow(LinkState.CONNECTING)
    private val glasses = MutableStateFlow(LinkState.READY)

    private fun TestScope.waitForTheBand(inputs: Flow<Triple<Boolean, Boolean, Boolean>>): () -> Boolean {
        var gaveUp = false
        backgroundScope.launch {
            inputs.collectLatest { (shared, bandUp, glassesUp) ->
                if (shared && glassesUp && !bandUp) {
                    delay(REACH_MS)
                    gaveUp = true
                }
            }
        }
        return { gaveUp }
    }

    @Test
    fun aBandLinkThatKeepsTryingStillEndsTheWait() = runTest {
        val gaveUp = waitForTheBand(shareInputs(share, band, glasses))
        // The band's session tries again and again at an address the band left: CONNECTING, then LOST, every 20 s.
        repeat(4) {
            advanceTimeBy(10_000)
            band.value = LinkState.LOST
            advanceTimeBy(10_000)
            band.value = LinkState.CONNECTING
        }
        runCurrent()
        assertTrue("sharing never gave the band back", gaveUp())
    }

    @Test
    fun aBandBackWithinTheWaitStaysShared() = runTest {
        band.value = LinkState.READY
        val gaveUp = waitForTheBand(shareInputs(share, band, glasses))
        // While shared the band closes the phone's link every 2 min 54 s, and it is back within 3 s.
        repeat(3) {
            advanceTimeBy(174_000)
            band.value = LinkState.LOST
            advanceTimeBy(2_000)
            band.value = LinkState.CONNECTING
            advanceTimeBy(1_000)
            band.value = LinkState.READY
        }
        advanceTimeBy(REACH_MS * 2)
        runCurrent()
        assertFalse(gaveUp())
    }

    @Test
    fun noWaitWhileTheGlassesAreAway() = runTest {
        glasses.value = LinkState.LOST
        val gaveUp = waitForTheBand(shareInputs(share, band, glasses))
        advanceTimeBy(REACH_MS * 3)
        runCurrent()
        assertFalse(gaveUp())
    }

    private companion object {
        const val REACH_MS = 60_000L
    }
}
