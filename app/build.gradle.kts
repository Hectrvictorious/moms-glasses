plugins {
    id("visor.android.application")
    id("visor.android.compose")
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
}

android {
    namespace = "com.macedonga.visor"

    // One codebase, two apps, so both get every fix: Super Twila on Mom's phone, Josh's Glasses on Josh's.
    flavorDimensions += "who"
    productFlavors {
        create("twila") {
            dimension = "who"
            // Super Twila's own id, so it installs beside Visor; the code keeps Visor's namespace.
            applicationId = "com.hectrvictorious.momsglasses"
            // A release build takes both from its tag (.github/workflows/release.yml).
            versionCode = providers.environmentVariable("VISOR_VERSION_CODE").orNull?.toInt() ?: 1
            versionName = providers.environmentVariable("VISOR_VERSION_NAME").orNull ?: "0.1"
            buildConfigField("boolean", "TAGGED", providers.environmentVariable("VISOR_VERSION_NAME").isPresent.toString())
            // The public keys of Josh's bridge page, one per browser he uses it in, from bridge/josh-key.txt (one a line).
            // Without one the bridge stays quiet.
            val joshKeys = providers.fileContents(rootProject.layout.projectDirectory.file("bridge/josh-key.txt")).asText
                .orElse("").get().lines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
            require(joshKeys.all { it.matches(Regex("STK1:[A-Za-z0-9_-]+")) }) { "bridge/josh-key.txt holds something other than page keys" }
            buildConfigField("String", "BRIDGE_JOSH_KEY", "\"${joshKeys.joinToString(",")}\"")
            // Her releases are the repository's latest; the APK is super-twila-<version>.apk.
            buildConfigField("String", "RELEASE_TAG", "\"v\"")
            buildConfigField("String", "RELEASE_APK", "\"super-twila\"")
            // Her screen helper (helper/, twila flavor): Josh sees her screen through it.
            buildConfigField("String", "SCREEN_HELPER", "\"com.hectrvictorious.momsglasses.helper\"")
        }
        create("josh") {
            dimension = "who"
            // Josh's Glasses' id since December 2026: this app replaces the companion app of that name.
            applicationId = "com.hectrvictorious.glasses"
            // A release takes both from its tag, glasses-vX.Y.Z (.github/workflows/glasses-release.yml).
            versionCode = providers.environmentVariable("GLASSES_VERSION_CODE").orNull?.toInt() ?: 1
            versionName = providers.environmentVariable("GLASSES_VERSION_NAME").orNull ?: "0.1"
            buildConfigField("boolean", "TAGGED", providers.environmentVariable("GLASSES_VERSION_NAME").isPresent.toString())
            // Josh's own phone reports to nobody: his Mom tab is the other end of her bridge.
            buildConfigField("String", "BRIDGE_JOSH_KEY", "\"\"")
            // His releases are never the latest (her updater reads /releases/latest): glasses-vX.Y.Z, joshs-glasses-<version>.apk.
            buildConfigField("String", "RELEASE_TAG", "\"glasses-v\"")
            buildConfigField("String", "RELEASE_APK", "\"joshs-glasses\"")
            // His own screen helper (helper/, josh flavor): his phone's screen on his Display.
            buildConfigField("String", "SCREEN_HELPER", "\"com.hectrvictorious.glasses.helper\"")
        }
    }

    // The release key comes from the environment: the CI's secrets, or a shell that exports the same names.
    // It is PKCS12, so the key has the keystore's password.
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
            // Phones only; the emulator runs debug builds.
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }

    buildFeatures { buildConfig = true }

    // The glasses' model, stored uncompressed so the stage reads it without inflating.
    androidResources {
        noCompress += "glb"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(project(":core:design"))
    implementation(project(":core:protocol"))
    implementation(project(":core:transport"))
    implementation(project(":core:session"))
    implementation(project(":core:identity"))
    implementation(project(":core:connection"))
    implementation(project(":core:media"))
    implementation(project(":core:settings"))
    implementation(project(":core:assistant"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.browser)
    implementation(libs.visor.kit)
    implementation(libs.ktor.server.cio)
    implementation(libs.ktor.server.websockets)
    implementation(libs.androidx.media)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)

    implementation(libs.filament.android)
    implementation(libs.gltfio.android)

    // The Android build is the .aar; the module's main artifact is the desktop jar.
    implementation(libs.zstd.jni) {
        artifact {
            type = "aar"
            extension = "aar"
        }
    }

    // Josh's Glasses only: The Landing, the sermons and the Mom tab.
    "joshImplementation"(project(":rehearse"))

    implementation(libs.hilt.android)
    implementation(libs.androidx.hilt.lifecycle.viewmodel.compose)
    ksp(libs.hilt.compiler)

    // Keep it on's rules, played out against made-up glasses.
    testImplementation(libs.junit)
}
