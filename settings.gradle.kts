pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    // Single source of truth. Module-level repositories blocks are rejected.
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // yt-dlp-android is only published to JitPack. Scoped so a JitPack
        // outage can never poison resolution of google()/mavenCentral() deps.
        maven("https://jitpack.io") {
            content { includeGroupByRegex("com\\.github\\.yausername.*") }
        }
    }
}

rootProject.name = "ListEn"
include(":app")
