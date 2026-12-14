pluginManagement {
    repositories {
        // Resolve Kotlin's plugin markers and BOM directly, without a portal redirect.
        mavenCentral()
        gradlePluginPortal()
    }
}

rootProject.name = "apk-shelf"
