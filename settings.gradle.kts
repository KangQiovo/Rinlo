pluginManagement {
    repositories {
        google()
        if (providers.environmentVariable("RINLO_CENTRAL_MIRROR").orNull == "google-storage") {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        if (providers.environmentVariable("RINLO_CENTRAL_MIRROR").orNull == "google-storage") {
            maven("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
    }
}

rootProject.name = "Rinlo"
include(":apps:android", ":shared", ":shared-ui")
