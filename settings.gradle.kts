pluginManagement {
    repositories {
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        exclusiveContent {
            forRepository { google() }
            filter { includeGroupByRegex("androidx\\..*") }
        }
    }
}

rootProject.name = "jsonapi"

include(":jsonapi-paging")
