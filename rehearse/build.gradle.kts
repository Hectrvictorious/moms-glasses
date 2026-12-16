// Josh's Glasses: Josh's own app. The Landing on his glasses (a Today card on the Display's Briefing, and tools for Claude
// in Visor), Rehearse, his sermon manuscript in big type that keeps his place as he reads aloud, for practising (not
// for the pulpit), and Mom's phone: her glasses' status and his page's buttons, through ntfy.sh. Not part of Super
// Twila: it shares this repository, the build and the release key. It works with Visor (github.com/macedonga/visor) on
// his phone, through the Visor Development Kit.
plugins {
    id("visor.android.application")
    id("visor.android.compose")
}

android {
    namespace = "com.hectrvictorious.rehearse"

    defaultConfig {
        // Its own id, not Rehearse's: Rehearse was never released, and a new name says what the app is now.
        applicationId = "com.hectrvictorious.glasses"
        // A release takes both from its tag, glasses-vX.Y.Z (.github/workflows/glasses-release.yml).
        versionCode = providers.environmentVariable("GLASSES_VERSION_CODE").orNull?.toInt() ?: 1
        versionName = providers.environmentVariable("GLASSES_VERSION_NAME").orNull ?: "0.1"
    }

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

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    // Visor's kit: the Today card, the taps on it, Claude's tools and the teleprompter.
    implementation(libs.glasses.kit)

    testImplementation(libs.junit)
    // Visor in the test's own process, answering as Visor does.
    testImplementation(libs.glasses.kit.fake)
    // Mom's link on a pretend ntfy, on the test's own clock.
    testImplementation(libs.kotlinx.coroutines.test)
}
