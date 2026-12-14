pluginManagement { repositories { gradlePluginPortal(); google(); mavenCentral() } }
dependencyResolutionManagement {
    repositories {
        google()
        if (providers.environmentVariable("RINLO_CENTRAL_MIRROR").orNull == "google-storage") {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}
rootProject.name = "rinlo-build-logic"
