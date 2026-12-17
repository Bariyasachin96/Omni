// EASY VOICE SENDER (owner, 2026-12-16: "notification bhejne ke liye ek alag sa app
// banana hai ... notification bhejne wala application mere pass hona chahie"). The
// owner's own app: it sends an announcement -- a title, a message and an optional
// link -- to every phone with Easy Voice, through Firebase Cloud Messaging's HTTP v1
// API to the topic Easy Voice joins (app/.../Announcements.kt). It holds the
// owner's Firebase service account key, imported from a file into its private
// storage, so it is for the owner alone; the APK itself carries no secret.
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}
android {
    namespace = "com.sachinbaria.easyvoice.sender"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = libs.versions.buildTools.get()
    defaultConfig {
        applicationId = "com.sachinbaria.easyvoice.sender"
        // 26: java.util.Base64 (the token's encoding) and adaptive icons.
        minSdk = 26
        targetSdk = 37
        versionCode = (System.getenv("EV_BUILD_NUMBER") ?: "1").toInt()
        versionName = "1.0"
    }
    // Signed with the owner's key, every scheme, exactly as Easy Voice is
    // (tools/check/release-signature.sh checks both).
    signingConfigs {
        create("release") {
            storeFile = rootProject.file("easyvoice-release.keystore")
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "sachin96"
            keyAlias = System.getenv("KEY_ALIAS") ?: "sachin"
            keyPassword = System.getenv("KEY_PASSWORD") ?: "sachin96"
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
            enableV4Signing = true
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("release")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildFeatures { compose = true }
    lint {
        warningsAsErrors = true
        abortOnError = true
    }
}
kotlin {
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}
dependencies {
    implementation(libs.androidx.core)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.activity.compose)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.android)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.runtime)
    implementation(libs.androidx.compose.runtime.saveable)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.text)
    implementation(libs.androidx.compose.ui.unit)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.foundation.layout)
    implementation(libs.androidx.compose.material3)
    constraints {
        // activity 1.13.0 still asks for core-ktx 1.18.0, which is not empty;
        // the app's own constraint, for the same reason.
        implementation(libs.androidx.core.ktx)
    }
}
