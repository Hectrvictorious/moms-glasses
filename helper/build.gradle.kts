// Super Twila's screen helper: lets Josh see and tap her screen from his page, through Super Twila's sealed bridge.
// A separate app, so that if Android or Google's scanner ever objects to it, her hearing help is not touched. It has no
// internet access of its own: everything goes through Super Twila, signed with the same key.
plugins {
    id("visor.android.application")
}

android {
    namespace = "com.hectrvictorious.screenhelper"

    defaultConfig {
        applicationId = "com.hectrvictorious.momsglasses.helper"
        // A release takes both from its tag, as Super Twila does.
        versionCode = providers.environmentVariable("VISOR_VERSION_CODE").orNull?.toInt() ?: 1
        versionName = providers.environmentVariable("VISOR_VERSION_NAME").orNull ?: "0.1"
    }

    // Super Twila's release key, from the same environment: the two must be signed alike to talk.
    val keystore = providers.environmentVariable("VISOR_KEYSTORE").orNull?.let(::file)
        ?.also { require(it.exists()) { "VISOR_KEYSTORE points at a missing file: $it" } }
    signingConfigs {
        if (keystore != null) {
            create("release") {
                storeFile = keystore
                storePassword = providers.environmentVariable("VISOR_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("VISOR_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("VISOR_KEYSTORE_PASSWORD").get()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }
}
