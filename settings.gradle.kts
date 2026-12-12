pluginManagement {
    includeBuild("build-logic")
    repositories {
        google {
            content {
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
            }
        }
        mavenCentral()
    }
}

rootProject.name = "visor"

// The VDK (github.com/macedonga/visor-kit), built from source while it sits next to this repo, so a change to its
// contract and Visor's side of it build together. Without it, the release on Maven Central.
if (file("../visor-kit/settings.gradle.kts").exists()) includeBuild("../visor-kit")

apply(from = "gradle/pins.settings.gradle.kts")

include(":app")
// Super Twila's screen helper: lets Josh see and tap her screen, through Super Twila's bridge.
include(":helper")
// Josh's Glasses (Rehearse before): The Landing on his glasses, Claude's tools in Visor, and his sermon reader.
include(":rehearse")
// The test phone's pretend Visor, for Josh's Glasses' checks on the emulator. Never released.
include(":pretendvisor")

include(":core:protocol")
include(":core:transport")
include(":core:session")
include(":core:identity")
include(":core:connection")
include(":core:media")
include(":core:settings")
include(":core:assistant")
include(":core:design")

