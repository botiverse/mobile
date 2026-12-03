import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * :message-sync-core — pure-common Unified Message Sync Engine rules in Kotlin, with ZERO
 * Android, iOS, Compose, SQLDelight, MMKV, Ktor, :core, :shared-data, or UI dependencies
 * (RFC v9; prepared for future wasmJs compilation without enabling wasmJs yet).
 *
 * Package `build.raft.messagesync.core`.
 * Contains:
 * - Version-First Merge Lattice (tombstone > bodyRevision > updatedAt text-diff guard > completeness;
 *   threadId evolution as non-body update)
 * - Segment/Gap coverage & knownReplyCount soft-hint calibration (server-returned history cutoff only)
 * - Unified Single Loading State Arbiter (0 loaders when covered / <= 1 on cold miss)
 * - Per-partition scope eviction diff & stale threadId preview cleanup
 * - Storage & transport port interfaces injected by :shared-data
 *
 * Tests: commonTest replays the language-agnostic JSON vector suite
 * (`src/commonTest/resources/message-sync-vectors/message-sync-phase1b.vectors.json`) on both
 * Android host JVM (:message-sync-core:testAndroidHostTest) and iOS simulator
 * (:message-sync-core:iosSimulatorArm64Test); androidHostTest checks the embedded copy byte for byte.
 */
plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "build.raft.messagesync.core"
        compileSdk = 37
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

// commonTest runs on the Android host JVM (like :dictation-core and :realtime-socket); desktopTest would duplicate it.
tasks.matching { it.name == "desktopTest" || it.name == "compileTestKotlinDesktop" }.configureEach {
    enabled = false
}
