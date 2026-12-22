// Google's mirror of Maven Central comes first, because Central rate limits shared CI runners.
// Central itself still serves anything the mirror does not have yet.
pluginManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositories {
        maven("https://maven-central.storage-download.googleapis.com/maven2/")
        mavenCentral()
        exclusiveContent {
            forRepository { google() }
            filter { includeGroupByRegex("androidx\\..*") }
        }
    }
}

rootProject.name = "jsonapi"

include(":jsonapi-paging")
