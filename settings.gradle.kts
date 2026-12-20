pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        google()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        google()
    }
}
rootProject.name = "pixel-apps"
// The shared look of every owner app (assets/family-kit), copied in by new_app.py.
if (file("family/build.gradle.kts").isFile) include(":family")
file("apps").listFiles()?.filter { it.resolve("build.gradle.kts").isFile }?.sortedBy { it.name }?.forEach {
    include(":apps:" + it.name)
}
// PC Relay, the spare phone at home that wakes the PC (SPEC.md 1.9): not a kit app, so it lives outside apps/.
if (file("relay/build.gradle.kts").isFile) include(":relay")


if (providers.gradleProperty("measureApp").isPresent) include(":benchmark", ":performance-gallery")
