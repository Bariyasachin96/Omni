// The repositories as Android Studio's current project template states them:
// Google's Maven only for the groups it publishes, so Gradle never asks it for
// anything else. The version catalog, gradle/libs.versions.toml, is picked up
// by Gradle on its own (as `libs`).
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
        // GOOGLE'S MIRROR OF MAVEN CENTRAL, ASKED AFTER IT (2026-12-25). Maven Central rate-limits: run
        // 51791032378 got sixteen consecutive 429s on this runner and then failed to resolve the Kotlin
        // compose plugin with "was not found", which reads as a plugin that does not exist and was really the
        // same rate limiter. tools/ci/ort/build.sh has asked this mirror for exactly this reason since it was
        // written; the build itself did not. Gradle tries repositories in order, so this costs nothing on a
        // run where Maven Central answers.
        maven { url = java.net.URI("https://maven-central.storage-download.googleapis.com/maven2") }
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // THE SMALLER ONNX RUNTIME (owner, 2026-12-10: native optimisation, every
        // function kept). Given -PevOrtRepo=<dir> -- the Maven repository
        // tools/ci/ort/build.sh makes, ONNX Runtime's own build of the same release
        // without the execution providers and operators the app never uses -- the
        // ONNX Runtime package comes from there and ONLY from there, so a build that
        // asked for it cannot quietly ship the official one. Without the property
        // (local builds, the accessibility job) it comes from Maven Central.
        val ortRepo = providers.gradleProperty("evOrtRepo").orNull
        if (ortRepo != null) {
            exclusiveContent {
                forRepository { maven { url = java.io.File(ortRepo).toURI() } }
                filter { includeModule("com.microsoft.onnxruntime", "onnxruntime-android") }
            }
        }
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        // The same mirror for the app's own dependencies, for the same reason (2026-12-25).
        maven { url = java.net.URI("https://maven-central.storage-download.googleapis.com/maven2") }
    }
}
rootProject.name = "EasyVoice"
include(":app")
include(":baselineprofile")
// The owner's own app for sending announcements to every Easy Voice user
// (2026-12-16); see sender/build.gradle.kts.
include(":sender")
// THE TEST-ONLY STUB TTS ENGINE (2026-12-23): an engine the emulator harness can put
// into the states a real one cannot be put into -- init succeeds with no voices, or
// never answers at all. It is not part of Easy Voice: nothing in :app or :sender
// depends on it, it has no release variant, and tools/check/apk-packaging.sh proves
// it is in no APK or bundle. See testttsengine/README.md.
include(":testttsengine")
