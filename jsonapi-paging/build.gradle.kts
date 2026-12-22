import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.dokka)
    alias(libs.plugins.maven.publish)
    alias(libs.plugins.kover)
}

kotlin {
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation()
    explicitApi()
    compilerOptions { allWarningsAsErrors = true }
    jvm { compilerOptions { jvmTarget = JvmTarget.JVM_11 } }
    iosArm64()
    iosSimulatorArm64()
    macosArm64()
    linuxX64()
    linuxArm64()
    mingwX64()
    js { nodejs() }
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs { nodejs() }

    sourceSets {
        commonMain.dependencies {
            api(project(":"))
            api(libs.paging.common)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.ktor.mock)
            implementation(libs.coroutines.test)
            implementation(libs.paging.testing)
        }
    }
}

mavenPublishing {
    coordinates(artifactId = "jsonapi-paging")
    pom {
        name = "Kotlin JSON:API client: Paging"
        description = "Loads JSON:API cursor pages with AndroidX Paging on every Kotlin platform."
    }
}
