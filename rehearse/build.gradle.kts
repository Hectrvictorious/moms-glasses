// Josh's own parts of Josh's Glasses: The Landing on his glasses (a Today card on the Display's Briefing, and tools for
// Claude), Rehearse, his sermon manuscript in big type that keeps his place as he reads aloud, for practising (not for
// the pulpit), and Mom's phone: her glasses' status and his page's buttons, through ntfy.sh. A library of the josh
// flavor of :app, the glasses app itself, which it reaches in-process through the Visor Development Kit. Super Twila
// leaves it out.
plugins {
    id("visor.android.library")
    id("visor.android.compose")
}

android {
    namespace = "com.hectrvictorious.rehearse"
}

dependencies {
    implementation(project(":core:design"))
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
