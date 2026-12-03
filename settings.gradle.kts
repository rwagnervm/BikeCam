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
rootProject.name = "BikeCam"
include(":apps:bikecam", ":apps:overlay")
include(":apps:goprobike", ":apps:goprobike-wear")
include(":core:model", ":core:hud", ":core:hud-android", ":core:ui-android", ":core:track", ":core:gopro", ":core:gopro-android", ":core:gopro-remote", ":core:video")
