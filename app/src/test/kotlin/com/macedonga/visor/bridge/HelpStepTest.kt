package com.macedonga.visor.bridge

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class HelpStepTest {
    @Test
    fun oneStepAtATimeInHerOrder() {
        assertEquals(HelpStep.ALLOW_INSTALLS, helpStep(installsAllowed = false, helperInstalled = false) { false })
        assertEquals(HelpStep.ALLOW_INSTALLS, helpStep(installsAllowed = false, helperInstalled = true) { true })
        assertEquals(HelpStep.GET_HELPER, helpStep(installsAllowed = true, helperInstalled = false) { false })
        assertEquals(HelpStep.TURN_ON, helpStep(installsAllowed = true, helperInstalled = true) { false })
        assertEquals(HelpStep.DONE, helpStep(installsAllowed = true, helperInstalled = true) { true })
    }

    @Test
    fun aHelperNotInstalledIsNotAsked() {
        helpStep(installsAllowed = true, helperInstalled = false) { fail("asked a helper that isn't there"); true }
    }
}
