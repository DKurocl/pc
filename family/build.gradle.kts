plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose)
}
android {
    namespace = "ua.olex.family"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig { minSdk = providers.gradleProperty("minSdk").orNull?.toInt() ?: 35 }
    buildFeatures { compose = true }
    testOptions { unitTests.isIncludeAndroidResources = true }
    lint { warningsAsErrors = true; disable += listOf("UseKtx") }
}
dependencies {
    api(platform(libs.compose.bom))
    api(libs.material3)
    api(libs.activity.compose)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

composeCompiler {
    reportsDestination.set(layout.buildDirectory.dir("reports/compose"))
    metricsDestination.set(layout.buildDirectory.dir("reports/compose"))
}
