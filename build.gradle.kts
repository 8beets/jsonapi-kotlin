import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinMultiplatform
import com.vanniktech.maven.publish.SourcesJar
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.dokka)
    alias(libs.plugins.maven.publish)
    alias(libs.plugins.poko)
    alias(libs.plugins.kover)
    alias(libs.plugins.spotless)
}

// The release workflow passes -PreleaseVersion from the tag. Everything else builds a snapshot.
val releaseVersion = providers.gradleProperty("releaseVersion").orElse("0.1.0-SNAPSHOT")

group = "com.8beets"
version = releaseVersion.get()

kotlin {
    @OptIn(ExperimentalAbiValidation::class)
    abiValidation()
    explicitApi()
    compilerOptions { allWarningsAsErrors = true }
    // Target Java 11 bytecode from any JDK 17 or newer, so builds that include this one need no extra JDK.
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
            api(libs.ktor.core)
            api(libs.coroutines.core)
            api(libs.serialization.json)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation(libs.ktor.mock)
            implementation(libs.coroutines.test)
        }
        jvmTest.dependencies { implementation(libs.ktor.okhttp) }
    }
}

tasks.withType<JavaCompile>().configureEach { options.release = 11 }

kover {
    reports.verify.rule {
        minBound(providers.gradleProperty("coverage.minimumLines").get().toInt())
        minBound(providers.gradleProperty("coverage.minimumBranches").get().toInt(), CoverageUnit.BRANCH)
    }
}

spotless {
    kotlin {
        target("src/commonMain/**/*.kt")
        ktlint(libs.versions.ktlint.get())
    }
    format("kotlinTests", com.diffplug.gradle.spotless.KotlinExtension::class.java) {
        target("src/*Test/**/*.kt")
        // Tests may use wildcard imports for assertions and Ktor's mock engine.
        ktlint(libs.versions.ktlint.get())
            .editorConfigOverride(mapOf("ktlint_standard_no-wildcard-imports" to "disabled"))
    }
    kotlinGradle {
        target("*.gradle.kts")
        ktlint(libs.versions.ktlint.get())
    }
}

dokka {
    moduleName = "jsonapi"
    dokkaSourceSets.configureEach {
        reportUndocumented = true
        sourceLink {
            localDirectory = layout.projectDirectory.dir("src")
            remoteUrl("https://github.com/8beets/jsonapi-kotlin/tree/main/src")
        }
    }
    dokkaPublications.configureEach { failOnWarning = true }
}

mavenPublishing {
    configure(
        KotlinMultiplatform(
            javadocJar = JavadocJar.Dokka("dokkaGeneratePublicationHtml"),
            sourcesJar = SourcesJar.Sources(),
        ),
    )
    coordinates("com.8beets", "jsonapi", releaseVersion.get())
    // Uploads stay in the Central Portal until someone presses Publish there.
    publishToMavenCentral(automaticRelease = false)
    // Local builds and publishToMavenLocal need no key. The release workflow supplies one.
    if (providers.gradleProperty("signingInMemoryKey").isPresent) signAllPublications()

    pom {
        name = "Kotlin JSON:API client"
        description = "A multiplatform JSON:API 1.1 client built on Ktor and kotlinx.serialization."
        inceptionYear = "2026"
        url = "https://github.com/8beets/jsonapi-kotlin"
        licenses {
            license {
                name = "Apache-2.0"
                url = "https://www.apache.org/licenses/LICENSE-2.0.txt"
                distribution = "repo"
            }
        }
        organization {
            name = "8beets"
            url = "https://8beets.com"
        }
        developers {
            developer {
                id = "akira28"
                name = "Andrea De Pirro"
                url = "https://github.com/akira28"
                organization = "8beets"
                organizationUrl = "https://8beets.com"
            }
        }
        scm {
            url = "https://github.com/8beets/jsonapi-kotlin"
            connection = "scm:git:https://github.com/8beets/jsonapi-kotlin.git"
            developerConnection = "scm:git:ssh://git@github.com/8beets/jsonapi-kotlin.git"
        }
        issueManagement {
            system = "GitHub"
            url = "https://github.com/8beets/jsonapi-kotlin/issues"
        }
    }
}
