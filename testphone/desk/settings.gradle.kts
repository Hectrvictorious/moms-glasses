// The desk: Josh's Glasses' own code for The Landing and the Display, run on a computer with no phone, so
// testphone/landing_check.py can play it against The Landing's real page and morning-pass tools.
pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement {
    repositories { mavenCentral() }
    versionCatalogs { create("libs") { from(files("../../gradle/libs.versions.toml")) } }
}
rootProject.name = "desk"
