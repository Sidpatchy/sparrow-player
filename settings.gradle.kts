pluginManagement { repositories { gradlePluginPortal(); mavenCentral(); google() } }
dependencyResolutionManagement { repositories { mavenCentral(); google() } }
rootProject.name = "sparrow-player"
includeBuild("../sparrow-sdk")
include(":composeApp", ":androidApp")
