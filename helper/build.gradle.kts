// Super Twila's screen helper (twila): lets Josh see and tap her screen from his page, through Super Twila's sealed
// bridge. The josh flavor is the same service for Josh's own phone, which Josh's Glasses shows on his Display.
// A separate app, so that if Android or Google's scanner ever objects to it, her hearing help is not touched. It has no
// internet access of its own: everything goes through Super Twila, signed with the same key.
plugins {
    id("visor.android.application")
}

android {
    namespace = "com.hectrvictorious.screenhelper"

    buildFeatures { buildConfig = true }

    // Mom's helper, and Josh's own for his phone's screen on his glasses: the same service, each with its own words.
    flavorDimensions += "who"
    productFlavors {
        create("twila") {
            dimension = "who"
            isDefault = true
            applicationId = "com.hectrvictorious.momsglasses.helper"
            // A release takes both from its tag, as Super Twila does.
            versionCode = providers.environmentVariable("VISOR_VERSION_CODE").orNull?.toInt() ?: 1
            versionName = providers.environmentVariable("VISOR_VERSION_NAME").orNull ?: "0.1"
            // Her screen says when Josh is looking.
            buildConfigField("boolean", "NOTICE", "true")
        }
        create("josh") {
            dimension = "who"
            applicationId = "com.hectrvictorious.glasses.helper"
            versionCode = providers.environmentVariable("GLASSES_VERSION_CODE").orNull?.toInt() ?: 1
            versionName = providers.environmentVariable("GLASSES_VERSION_NAME").orNull ?: "0.1"
            // His own phone, shown on his own glasses: a notice would only sit in every picture.
            buildConfigField("boolean", "NOTICE", "false")
        }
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
