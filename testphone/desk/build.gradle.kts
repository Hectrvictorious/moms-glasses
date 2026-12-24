plugins {
    alias(libs.plugins.kotlin.jvm)
    application
}

kotlin { jvmToolchain(21) }

// The app's own sources, as they are, not copies.
val app = "../../rehearse/src/main/kotlin/com/hectrvictorious/rehearse"
sourceSets.main {
    kotlin.srcDir("$app/landing")
    kotlin.srcDir("$app/glasses")
    kotlin.srcDir("$app/boat")
    kotlin.srcDir("$app/mom")
}

dependencies {
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.glasses.kit.protocol)
    // Only for the Display simulator's own files (renderer.js, display.css), to draw the card as the Display does.
    runtimeOnly(libs.glasses.kit.fake)
}

application {
    mainClass.set("DeskKt")
    applicationName = "desk"
}
