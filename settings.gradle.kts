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
rootProject.name = "NexaOS"
include(":app", ":island")
// Top Island is private. Without its folder, an empty stand-in is used and the app builds with no island.
project(":island").projectDir = file(if (file("island/libs/island.jar").exists()) "island" else "island-lite")
