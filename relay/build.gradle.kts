plugins {
    alias(libs.plugins.android)
}
// PC Relay: the spare phone at home that wakes the PC for PC away from home (SPEC.md 1.9). It runs on the owner's
// Xiaomi Mi A3 (Android 11), so it is the one app here below the newest Android; it has no kit screens (see
// apps/pc/DECISIONS.md).
android {
    namespace = "ua.olex.pc.relay"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "ua.olex.pc.relay"
        minSdk = 30
        targetSdk = 37
        val code = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toLong() + 0
        require(code in 1..2100000000)
        versionCode = code.toInt()
        versionName = code.toString()
    }
    androidResources { localeFilters += listOf("en") }
    testOptions { unitTests.isIncludeAndroidResources = true }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    lint {
        warningsAsErrors = true
        // The relay must stay awake to be any use, and it is never published to a store.
        disable += "BatteryLife"
        // One English-only screen, like every owner app; its words live next to the code that shows them.
        disable += "SetTextI18n"
    }
}
dependencies {
    implementation(libs.zxing)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
}
