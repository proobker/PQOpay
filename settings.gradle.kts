pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "pqopay"

include(":core", ":server")

// Server images are built without an Android SDK, so skip the Android modules there.
if (System.getenv("PQO_SERVER_ONLY") != "1") {
    include(":sdk", ":app")
}
