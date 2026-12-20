plugins {
    alias(libs.plugins.baselineprofile)
    alias(libs.plugins.android)
    alias(libs.plugins.compose)
}
android {
    namespace = "ua.olex.pc"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "ua.olex.pc"
        minSdk = 35
        targetSdk = 37
        val code = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toLong() + 0
        require(code in 1..2100000000)
        versionCode = code.toInt()
        versionName = code.toString()
    }
    androidResources { localeFilters += listOf("en", "uk") }
    buildFeatures { compose = true }
    sourceSets.getByName("test").kotlin.srcDir("../../relay/src/test/java/tls")
    testOptions { unitTests.isIncludeAndroidResources = true }
    // Compress DEX for distribution. Android extracts it at install time.
    packaging {
        dex.useLegacyPackaging = true
        jniLibs.useLegacyPackaging = true
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    lint { warningsAsErrors = true }
}
dependencies {
    implementation(project(":family"))
    implementation(libs.profileinstaller)
    implementation(libs.zxing)
    if (providers.gradleProperty("measureApp").orNull == project.name) {
        implementation(project(":performance-gallery"))
        baselineProfile(project(":benchmark"))
    }
    implementation(platform(libs.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    debugImplementation(libs.compose.ui.test.manifest)
}

baselineProfile {
    automaticGenerationDuringBuild = false
    saveInSrc = true
}
composeCompiler {
    reportsDestination.set(layout.buildDirectory.dir("reports/compose"))
    metricsDestination.set(layout.buildDirectory.dir("reports/compose"))
}
