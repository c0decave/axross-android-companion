// axross-adb-display (docs/ADB-DISPLAY.md): a helper the computer starts
// over ADB with app_process, as the shell, to turn the phone's display off
// while its screen is mirrored - and on again, also when the computer or
// the cable goes. Built as an application only for its classes.dex
// (scripts/ci/build_display.sh makes the release jar of it): no resources,
// no activities, no permissions, no library; the release APK stays unsigned
// and is never installed.
plugins {
    id("com.android.application")
}

// One version for the companion and the helper: gradle.properties'
// companion.version (Main.VERSION must say the same; a unit test checks it).
val appVersion: String = providers.gradleProperty("companion.version").get()

android {
    namespace = "io.github.c0decave.axross.display"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.c0decave.axross.display"
        // 26: Android 8.0, as the companion
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = appVersion
    }

    buildTypes {
        release {
            // (nothing to shrink, and reflection on platform classes only)
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // (reported, not fatal: the hidden platform APIs are reached by
        // reflection on purpose)
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

tasks.withType<Test>().configureEach {
    systemProperty("companion.version", appVersion)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
