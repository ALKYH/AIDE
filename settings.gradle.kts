pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "AIDE"
include(":shared")
if (!providers.gradleProperty("iosOnly").isPresent) include(":app", ":preview")
