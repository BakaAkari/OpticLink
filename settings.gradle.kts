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
rootProject.name = "OpticLink"
include(
    ":core-camera-api",
    ":core-design",
    ":core-media",
    ":driver-fujifilm",
    ":driver-lumix",
    ":app",
)
