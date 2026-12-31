import java.io.File

plugins {
    id("com.android.application")
}

// The repository's root (protocol/, the LICENSE): the Gradle project is android/.
val repoDir: File = rootProject.projectDir.parentFile

// One version: gradle.properties' companion.version. 0.1.0 -> versionCode 100.
val appVersion: String = providers.gradleProperty("companion.version").get()
val appVersionCode: Int = appVersion.substringBefore('-').split('.')
    .map { it.toInt() }
    .let { (major, minor, patch) -> major * 10000 + minor * 100 + patch }
    .also { computed ->
        val declared = providers.gradleProperty("companion.versionCode").get().toInt()
        check(declared == computed) {
            "android/gradle.properties says companion.versionCode=$declared, but " +
                "companion.version $appVersion is $computed: change both together"
        }
    }

// The release key, from the environment only (the release workflow sets it
// from the repository's secrets; see docs/RELEASING.md, "Signing"). Without it a release
// build is left unsigned rather than signed with some other key.
val keystorePath: String? = System.getenv("COMPANION_KEYSTORE_FILE")?.takeIf { it.isNotEmpty() }

android {
    namespace = "io.github.c0decave.axross.companion"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.c0decave.axross.companion"
        // 26: Android 8.0 - startForegroundService, adaptive icons,
        // notification channels.
        minSdk = 26
        targetSdk = 36
        versionCode = appVersionCode
        versionName = appVersion
    }

    signingConfigs {
        keystorePath?.let { path ->
            create("release") {
                storeFile = File(path)
                storePassword = System.getenv("COMPANION_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("COMPANION_KEY_ALIAS")
                keyPassword = System.getenv("COMPANION_KEY_PASSWORD")
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            // (a few small classes and no library: nothing worth shrinking,
            // and no rules to keep anything by. It must stay off while the
            // ADB helpers are in the dex: nothing in the app calls them, so
            // R8 would drop them - docs/HELPERS-IN-APK.md)
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    sourceSets {
        // The licence text and the notice, as assets (licenses/LICENSE and
        // licenses/NOTICE in the APK).
        getByName("main").assets.srcDir(layout.buildDirectory.dir("licenses").get().asFile)
        // The ADB helpers' code - axross-adb-audio, axross-adb-mirror,
        // axross-adb-display, axross-adb-clipboard - compiled into the app's dex too
        // (docs/HELPERS-IN-APK.md): the computer runs it from the installed
        // APK with app_process as the shell. The app itself never calls it
        // (scripts/ci/check_helpers_in_apk.py), and it adds no component,
        // permission or resource: the helpers' own manifests are not
        // merged. No minify (above): every class stays as it is.
        getByName("main").java.srcDirs(
            File(rootProject.projectDir, "audio/src/main/java"),
            File(rootProject.projectDir, "mirror/src/main/java"),
            File(rootProject.projectDir, "display/src/main/java"),
            File(rootProject.projectDir, "clipboard/src/main/java"),
        )
    }

    lint {
        // (reported, not fatal: the first builds happen in CI only; the
        // report is an artifact of the build job)
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

// The unit tests read the shared protocol definition (protocol/fixtures) and
// check the code against it.
tasks.withType<Test>().configureEach {
    systemProperty("protocol.dir", File(repoDir, "protocol").absolutePath)
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}

val licenseAssets = tasks.register<Copy>("licenseAssets") {
    from(File(repoDir, "LICENSE"), File(repoDir, "NOTICE"))
    into(layout.buildDirectory.dir("licenses/licenses"))
}

tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(licenseAssets) }
