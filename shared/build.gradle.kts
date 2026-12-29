import org.gradle.api.tasks.testing.logging.TestExceptionFormat
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

// The logic that names no platform: the API models and the rules for playback,
// music, books and podcasts. Both Android builds include this module by its path;
// the plugins are on their classpath already, so it names no versions.
plugins {
    id("org.jetbrains.kotlin.multiplatform")
    id("com.android.kotlin.multiplatform.library")
    id("org.jetbrains.kotlin.plugin.serialization")
}

// Two builds use this folder. Each keeps its output in its own build folder.
layout.buildDirectory = rootProject.layout.buildDirectory.dir("shared")

kotlin {
    android {
        namespace = "io.github.pete_builds.vcrx.shared"
        compileSdk = 37
        minSdk = 26
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
        withHostTest {}
    }

    // Compiled and tested on a Mac only (.github/workflows/shared-ios.yml). Neither
    // Android build runs a task for them.
    iosArm64()
    iosSimulatorArm64()
    tvosArm64()
    tvosSimulatorArm64()

    sourceSets {
        commonMain.dependencies {
            implementation(libs.kotlinx.serialization.json)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
        }
        getByName("androidHostTest").dependencies {
            implementation(kotlin("test-junit"))
        }
    }
}

tasks.withType<AbstractTestTask>().configureEach {
    testLogging {
        events("passed", "skipped", "failed")
        exceptionFormat = TestExceptionFormat.FULL
    }
}
