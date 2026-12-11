// Rehearse: Josh's own app. His sermon manuscript in big type on his phone, kept in place as he reads it aloud, for
// practising (not for the pulpit). Not part of Super Twila: it shares this repository, the build and the release key.
plugins {
    id("visor.android.application")
    id("visor.android.compose")
}

android {
    namespace = "com.hectrvictorious.rehearse"

    defaultConfig {
        applicationId = "com.hectrvictorious.rehearse"
        // A release takes both from its tag, rehearse-vX.Y.Z (.github/workflows/rehearse-release.yml).
        versionCode = providers.environmentVariable("REHEARSE_VERSION_CODE").orNull?.toInt() ?: 1
        versionName = providers.environmentVariable("REHEARSE_VERSION_NAME").orNull ?: "0.1"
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

    testImplementation(libs.junit)
}
