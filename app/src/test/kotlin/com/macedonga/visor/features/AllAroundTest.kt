package com.macedonga.visor.features

import org.junit.Assert.assertEquals
import org.junit.Test

/** Whether a pair could run Meta's all-around hearing, from its model and what Meta set on it. */
class AllAroundTest {

    @Test
    fun oneChannelChipsCannotWhateverMetaSays() {
        for (product in listOf(258, 265, 266)) for (said in listOf(null, true, false)) {
            assertEquals(AllAround.CHIP, allAroundFor(product, said))
        }
    }

    @Test
    fun otherwiseMetasOwnSwitchDecides() {
        assertEquals(AllAround.OFFERED, allAroundFor(263, true))
        assertEquals(AllAround.OFF, allAroundFor(263, false))
        assertEquals(AllAround.UNKNOWN, allAroundFor(263, null))
        assertEquals(AllAround.UNKNOWN, allAroundFor(null, true))
    }
}
