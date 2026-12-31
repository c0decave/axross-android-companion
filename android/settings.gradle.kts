// A plain Gradle project: the Android Gradle Plugin and nothing else. The
// app has no library dependency; the unit tests use JUnit 4.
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
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "axross-android-companion"
include(":app")
// axross-adb-audio, the phone audio's helper (docs/ADB-AUDIO.md)
include(":audio")
// axross-adb-mirror, the ADB fast mode's helper (docs/ADB-MIRROR.md): its
// own module, built only for its classes.dex
include(":mirror")
// axross-adb-display, the screen-off helper (docs/ADB-DISPLAY.md)
include(":display")
// axross-adb-clipboard, the clipboard helper (docs/ADB-CLIPBOARD.md)
include(":clipboard")
