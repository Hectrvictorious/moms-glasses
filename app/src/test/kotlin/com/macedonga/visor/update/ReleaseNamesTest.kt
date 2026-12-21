package com.macedonga.visor.update

import com.macedonga.visor.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class ReleaseNamesTest {
    // What the Release workflow puts in a release.
    private fun files(v: String) = listOf(
        "super-twila-$v.apk", "super-twila-$v.apk.sha256",
        "super-twila-screen-helper-$v.apk", "super-twila-screen-helper-$v.apk.sha256",
    )

    @Test
    fun eachAppFindsItsOwnFile() {
        for (v in listOf("1.1.0", "10.2.3", "1.2.0-beta.1")) {
            assertEquals(listOf("super-twila-$v.apk"), files(v).filter(SUPER_TWILA_APK::matches))
            // Each app's helper is the one its own releases carry: Super Twila's, or Josh's Glasses' own.
            val own = BuildConfig.RELEASE_APK
            val release = listOf("$own-$v.apk", "$own-$v.apk.sha256", "$own-screen-helper-$v.apk", "$own-screen-helper-$v.apk.sha256")
            assertEquals(listOf("$own-screen-helper-$v.apk"), release.filter(HELPER_APK::matches))
            assertEquals(listOf("$own-$v.apk"), release.filter(OWN_APK::matches))
        }
    }

    /** Super Twila 1.0.1 opens the first APK a release lists, and GitHub lists a release's files by name. */
    @Test
    fun superTwila101OpensSuperTwilaNotTheHelper() {
        for (v in listOf("1.1.0", "10.2.3", "1.2.0-beta.1")) {
            assertEquals("super-twila-$v.apk", files(v).shuffled().sorted().first { it.endsWith(".apk") })
        }
    }
}
