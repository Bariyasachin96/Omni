// THE TEST-ONLY STUB TTS ENGINE. IT IS NOT PART OF EASY VOICE AND IT NEVER SHIPS.
//
// Why it exists (owner, 2026-12-23): the owner's report is that Google's engine
// stops binding after an update, and the two failure shapes the fixes address --
// an engine that answers its init with SUCCESS and then reports no voices (J-22),
// and an engine whose init never answers at all (J-21) -- cannot be produced with
// the engines an emulator image happens to carry. This module is an engine the
// harness can put into exactly those states and read the app's answer to.
//
// WHAT KEEPS IT OUT OF THE PRODUCT, checked rather than promised:
//   * it is its own application with its own applicationId, and nothing in :app or
//     :sender depends on it -- it cannot be inside either APK;
//   * it has NO RELEASE VARIANT (below), so there is no release artifact of it to
//     publish, and the release path never builds it;
//   * tools/check/apk-packaging.sh asserts, on every build, that no published APK
//     and no Play bundle carries a class of this package. If that check cannot read
//     an artifact's dex it FAILS rather than passing unproven.
// See this module's README.md for what each mode is for and which harness uses it.
plugins {
    alias(libs.plugins.android.application)
}
android {
    namespace = "com.sachinbaria.easyvoice.testonly.stubengine"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        applicationId = "com.sachinbaria.easyvoice.testonly.stubengine"
        // 24, the app's own minSdk: the harness installs this beside the app on the
        // same emulator image, and an engine the app cannot bind on that image is no
        // use to it.
        minSdk = 24
        targetSdk = 37
        versionCode = 1
        versionName = "1"
    }
    // DEBUG IS THE ONLY BUILD TYPE. A release variant would be a signed artifact of
    // a test module, which is exactly the thing that should not exist; the
    // components block below disables it rather than leaving it unbuilt by
    // convention.
    buildTypes {
        debug {
            // The harness writes this module's mode file with `run-as`, which needs a
            // debuggable package; the debug build type is debuggable already, and this
            // says so where a reader will look for it.
            isDebuggable = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
androidComponents {
    beforeVariants(selector().all()) { variant ->
        if (variant.buildType == "release") variant.enable = false
    }
}
