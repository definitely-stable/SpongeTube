import org.gradle.api.initialization.resolve.RepositoriesMode

pluginManagement {
    // The published Compose marker points to this exact JetBrains module.
    // Avoid the independently failing marker lookup; keep the requested
    // catalog version and existing strict artifact verification unchanged.
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "org.jetbrains.kotlin.plugin.compose") {
                val version = requireNotNull(requested.version) {
                    "Compose compiler plugin requires an explicit catalog version"
                }
                useModule("org.jetbrains.kotlin:compose-compiler-gradle-plugin:$version")
            }
        }
    }
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "SpongeTube"
include(":app")
include(":core:storage")
include(":core:engine")
include(":tools:media-lab")
include(":test-support:fixture-f1")
include(":test-support:playback-f1")

include(":playback:baseline")
include(":playback:bridge")

include(":benchmark")
