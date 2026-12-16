import org.jetbrains.kotlin.gradle.dsl.JvmTarget

/*
 * :message-sync-core — pure-common Unified Message Sync Engine rules in Kotlin, with ZERO
 * Android, iOS, Compose, SQLDelight, MMKV, Ktor, :core, :shared-data, or UI dependencies
 * (RFC v9; compiled to Android, iOS, Desktop JVM, and pure ESM Kotlin/JS with native bigint seqs).
 *
 * Package `build.raft.messagesync.core` (plus `@JsExport` facade in `build.raft.messagesync.core.js`).
 * Contains:
 * - Version-First Merge Lattice & Incoming Message Lattice (`mergeMessageLattice`: tombstone >
 *   bodyRevision / cardRevision > terminal Action Card guard > updatedAt text-diff guard >
 *   completeness; sticky/view-private field preservation; non-body `threadId` evolution)
 * - Segment/Gap coverage & knownReplyCount soft-hint calibration (server-returned history cutoff only)
 * - Whole-window top replacement diff classifier
 * - Unified Single Loading State Arbiter (0 loaders when covered / <= 1 on cold miss)
 * - Per-partition scope eviction diff & stale threadId preview cleanup
 * - Storage & transport port interfaces injected by :shared-data + pure Inbox preview extraction
 *
 * Tests: commonTest replays the language-agnostic JSON vector suites on Android host JVM
 * (:message-sync-core:testAndroidHostTest), iOS simulator (:message-sync-core:iosSimulatorArm64Test),
 * and Node.js V8 (:message-sync-core:jsNodeTest); jsTest covers the `@JsExport` facade and
 * `bigint > 2^53` round-tripping; androidHostTest checks the embedded JSON copy byte for byte.
 */
plugins {
    kotlin("multiplatform")
    id("com.android.kotlin.multiplatform.library")
}

kotlin {
    android {
        namespace = "build.raft.messagesync.core"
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

    js {
        outputModuleName.set("raft-message-sync-core")
        browser()
        nodejs()
        useEsModules()
        binaries.library()
        generateTypeScriptDefinitions()
        compilerOptions {
            target.set("es2015")
            freeCompilerArgs.add("-Xes-long-as-bigint")
        }
    }

    sourceSets {
        val commonMain by getting
        val commonTest by getting {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotlinx.serialization.json)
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
        val jsMain by getting
        val jsTest by getting
    }
}

// commonTest runs on the Android host JVM (like :dictation-core and :realtime-socket); desktopTest would duplicate it.
tasks.matching { it.name == "desktopTest" || it.name == "compileTestKotlinDesktop" }.configureEach {
    enabled = false
}
