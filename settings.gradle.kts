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

if (System.getenv("PQO_SERVER_ONLY") != "1") {
    include(":sdk", ":app")
}
