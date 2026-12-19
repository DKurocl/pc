plugins {
    alias(libs.plugins.android.test)
    alias(libs.plugins.baselineprofile)
}

android {
    namespace = "owner.performance.benchmark"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    val slug = providers.gradleProperty("measureApp").get()
    targetProjectPath = ":apps:$slug"
    defaultConfig {
        minSdk = 35
        targetSdk = 37
        testInstrumentationRunnerArguments["targetPackage"] = providers.gradleProperty("targetPackage").get()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        testInstrumentationRunnerArguments["androidx.benchmark.suppressErrors"] = "EMULATOR,LOW-BATTERY"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

baselineProfile { useConnectedDevices = true }

dependencies {
    implementation(libs.androidx.junit)
    implementation(libs.test.runner)
    implementation(libs.test.uiautomator)
    implementation(libs.benchmark.macro)
}
