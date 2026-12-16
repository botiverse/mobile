import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * :dictation-core — the holt-live voice dictation protocol in common Kotlin, with no Raft and no Ktor
 * dependency: WS v2 frames and error codes, clientPolicy clamping and the fallbackUrl decision, URL and
 * permit token checks, Opus packet checks and framing, the memory-only retained audio for the
 * `POST /v1/dictate` fallback, and PCM16 audio math. Package `build.raft.dictation.core`.
 * Design: the dictation-core refactor (PR1 of 3 moves the pure pieces; :shared-data keeps the old
 * names as typealiases and forwarding functions until PR3).
 *
 * Tests: commonTest runs the shared holt-live dictation vectors (vendored with their source SHA in
 * src/commonTest/resources/holt-vectors/dictation/, re-vendor with scripts/vendor_holt_dictation_vectors.py)
 * on the Android host JVM (:dictation-core:testAndroidHostTest) and on the iOS simulator
 * (:dictation-core:iosSimulatorArm64Test); androidHostTest checks the embedded copy byte for byte.
 */
plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "build.raft.dictation.core"
        compileSdk {
            version = release(37) {
                minorApiLevel = 1
            }
        }
        minSdk = 21
        withHostTest {}
        compilerOptions {
            jvmTarget.set(JvmTarget.JVM_1_8)
        }
    }

    iosArm64()
    iosSimulatorArm64()
    jvm("desktop")

    sourceSets {
        val commonMain by getting {
            dependencies {
                implementation(libs.kotlinx.serialization.json)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.atomicfu)
            }
        }
        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        val androidHostTest by getting {
            dependencies {
                implementation(libs.junit)
            }
        }
        val iosArm64Main by getting
        val iosSimulatorArm64Main by getting
        val iosMain by creating {
            dependsOn(commonMain)
            iosArm64Main.dependsOn(this)
            iosSimulatorArm64Main.dependsOn(this)
        }
        val iosArm64Test by getting
        val iosSimulatorArm64Test by getting
        val iosTest by creating {
            dependsOn(commonTest)
            iosArm64Test.dependsOn(this)
            iosSimulatorArm64Test.dependsOn(this)
        }
    }
}

// commonTest runs on the Android host JVM (like :realtime-socket); the desktop JVM run would only repeat it.
tasks.matching { it.name == "desktopTest" || it.name == "compileTestKotlinDesktop" }.configureEach {
    enabled = false
}
