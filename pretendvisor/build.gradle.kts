// The test phone's pretend Visor: answers Josh's Glasses over binder exactly as Visor's own kit service does, from the
// glasses kit's FakeVisor, and shows its Briefing as the Display simulator draws it. Debug builds for the emulator only;
// never released, never on a real phone with real glasses.
plugins {
    id("visor.android.application")
}

android {
    namespace = "com.hectrvictorious.pretendvisor"

    defaultConfig {
        // The name Josh's Glasses looks for. On the test phone only: Visor itself is not on it.
        applicationId = "com.macedonga.visor"
        versionCode = 1
        versionName = "pretend"
    }
}

dependencies {
    implementation(libs.glasses.kit)
    implementation(libs.glasses.kit.fake)
    implementation(libs.glasses.kit.testing)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
}
