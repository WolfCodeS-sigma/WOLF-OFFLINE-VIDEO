pluginManagement {
    repositories {
        // Google's mirror of Maven Central is asked first. Maven Central answered 429 to the
        // full matrix three runs running (run 84 lost segments 10 and 19 that way, run 83 lost
        // nine), and a lost segment means no film. mavenCentral() stays as the fallback.
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
    }
}
rootProject.name = "WOLF_OFFLINE_VIDEO"
include(":app")
