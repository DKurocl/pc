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


if (providers.gradleProperty("measureApp").isPresent) include(":benchmark", ":performance-gallery")
