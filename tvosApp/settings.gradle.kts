// The tvOS port substitutes the Compose Gradle plugin at settings time.
// Keep it strictly local to this build (including when using the root wrapper).
pluginManagement { repositories { mavenCentral(); google(); gradlePluginPortal() } }
plugins { id("ch.netplus.tv.compose-tvos") version "2.0.0" }
dependencyResolutionManagement {
    repositories { mavenCentral(); google() }
    versionCatalogs { create("libs") { from(files("../gradle/libs.versions.toml")) } }
}
rootProject.name = "SparrowTheater"
includeBuild("../../sparrow-sdk")
