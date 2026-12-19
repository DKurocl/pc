plugins {
    alias(libs.plugins.android.test) apply false
    alias(libs.plugins.baselineprofile) apply false
    alias(libs.plugins.android) apply false
    alias(libs.plugins.android.library) apply false
    // Resolve AGP's built-in Kotlin and the Compose compiler to the catalog's Kotlin version.
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.compose) apply false
}
