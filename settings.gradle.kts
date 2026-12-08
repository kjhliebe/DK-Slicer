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
        // Clipper2-java is published through JitPack only
        maven("https://jitpack.io") { content { includeGroup("com.github.micycle1") } }
    }
}
rootProject.name = "DK-Slicer"
include(":core", ":app")
