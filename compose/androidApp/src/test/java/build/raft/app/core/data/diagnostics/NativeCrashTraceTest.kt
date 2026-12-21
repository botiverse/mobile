package build.raft.app.core.data.diagnostics

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED
import android.app.ApplicationExitInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The ticket of a native crash says where it crashed, and nothing else from the system's tombstone. */
class NativeCrashTraceTest {
    @Test
    fun aTombstoneGivesTheSignalAndTheCrashingThreadsFrames() {
        val report = report(tombstone())

        assertEquals(true, report.extras["crash_trace_attached"])
        assertEquals("SIGSEGV", report.extras["crash_signal_name"])
        assertEquals("SEGV_MAPERR", report.extras["crash_signal_code_name"])
        assertEquals("non_null", report.extras["crash_fault_addr_kind"])
        assertEquals("RenderThread", report.extras["crash_thread_name"])

        // What Hands needs to symbolicate: index, offset, soname and build id of each frame.
        val frames = report.frames()
        assertEquals(listOf("0", "1", "2", "3"), frames.map { it["index"] })
        assertEquals(listOf("0x36af20", "0x588488", "0x0", "0x57c0"), frames.map { it["offset"] })
        assertEquals(listOf("libpeer.so", "libart.so", "unknown", "libinner.so"), frames.map { it["soname"] })
        assertEquals(listOf("f09f11618341908e", "9277d9213d77db80", null, null), frames.map { it["build_id"] })
        assertEquals("JNI_OnLoad", frames[0]["function"])
        assertTrue(report.message, "libpeer.so+0x36af20 JNI_OnLoad" in report.message)

        // The Hands group stays the one these tickets already have.
        val without = report(null)
        for (key in listOf("crash_type", "crash_reason", "crash_exception_class", "crash_top_frame")) {
            assertEquals(key, without.extras[key], report.extras[key])
        }
    }

    @Test
    fun nothingElseInTheTombstoneReachesTheReport() {
        val report = report(tombstone())
        assertEquals(4, report.frames().size)

        val sent = report.message + "\n" + report.extras
        assertEquals("leaked into the report", emptyList<String>(), Secrets.filter { it in sent })
    }

    @Test
    fun aGarbageOrCutOffTraceGivesTheNormalReportWithoutATrace() {
        val whole = tombstone()
        val normal = report(null)
        val broken =
            mapOf(
                "cut inside the crashing thread" to whole.copyOf(whole.size - 40),
                "cut before the threads" to whole.copyOf(60),
                "empty" to ByteArray(0),
                "text" to "----- pid 1 at 2026-12-21 -----\nCmd line: build.raft.app\n".toByteArray(),
                "a length far past the end" to byteArrayOf(0x52, -1, -1, -1, -1, 0x7f, 1, 2),
                "an endless number" to ByteArray(4096) { -1 },
            )
        for ((name, bytes) in broken) {
            val report = report(bytes)
            assertEquals(name, false, report.extras["crash_trace_attached"])
            assertEquals(name, "unreadable", report.extras["crash_trace_state"])
            assertNull(name, report.extras["crash_native_frames"])
            assertEquals(name, normal.message, report.message)
        }
        val failing = readNativeCrashTrace { throw SecurityException("trace gone") }
        assertEquals(NativeTraceRead(NativeTraceState.Unreadable), failing)
    }

    @Test
    fun anExitWithoutATraceSaysSo() {
        val report = report(null)
        assertEquals(false, report.extras["crash_trace_attached"])
        assertEquals("missing", report.extras["crash_trace_state"])
        assertFalse(report.extras.containsKey("crash_native_frames"))
    }

    @Test
    fun aHugeStackAndEndlessNamesStaySmall() {
        val frame =
            message {
                number(1, 0x1234)
                text(4, "std::__ndk1::vector<int>::".repeat(100))
                text(6, "/data/app/x/lib/arm64/librecursion.so")
                text(8, "f09f11618341908ef09f11618341908e")
            }
        val report =
            report(
                message {
                    number(6, CrashedTid)
                    bytes(10, message { text(2, "SIGSEGV") })
                    // The system records at most 256 frames of a thread.
                    bytes(16, threadEntry(CrashedTid) { repeat(256) { bytes(4, frame) } })
                },
            )
        assertEquals("0x1234", report.frames().first()["offset"])
        assertTrue((report.extras["crash_native_frames"] as String).length <= 5_000)
        assertTrue("message is ${report.message.length} chars", report.message.length < 2_000)
    }

    /** The logs a user sends with feedback carry the file this leaves. */
    @Test
    fun feedbackLogsGetTheFramesOfANativeCrashAndTheWholeTextOfAnAnr() {
        val dir = Files.createTempDirectory("exit-traces").toFile()
        try {
            fun keep(at: Long, reason: Int, status: Int, trace: ByteArray) {
                AndroidHistoricalProcessExitDiagnostics.keepExitTrace(dir, at, reason, status) { trace.inputStream() }
            }
            fun kept() = AndroidHistoricalProcessExitDiagnostics.traceFilesIn(dir).single().readText()

            val anr = "----- pid 1 at 2026-12-21 -----\n\"main\" prio=5 tid=1 Blocked\n"
            keep(1, ApplicationExitInfo.REASON_ANR, 0, anr.toByteArray())
            assertEquals(anr, kept())

            keep(2, ApplicationExitInfo.REASON_CRASH_NATIVE, 11, tombstone())
            assertTrue(kept(), "libpeer.so+0x36af20 JNI_OnLoad" in kept())
            assertEquals("leaked into the feedback logs", emptyList<String>(), Secrets.filter { it in kept() })
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun rawTracesOfEarlierVersionsAreDeletedAndTheUnsentCrashRecordStays() {
        val filesDir = Files.createTempDirectory("files").toFile()
        try {
            fun save(path: String) = File(filesDir, path).apply { parentFile!!.mkdirs(); writeBytes(tombstone()) }
            val feedbackCopy = save("process_exit_traces/exit-1.txt")
            val sdkCopy = save("quiver/native-crashes/1.exit-trace.txt")
            val record = save("quiver/native-crashes/1.qnc")

            AndroidHistoricalProcessExitDiagnostics.deleteRawTraces(filesDir)

            assertFalse(feedbackCopy.exists())
            assertFalse(sdkCopy.exists())
            assertTrue(record.exists())
        } finally {
            filesDir.deleteRecursively()
        }
    }

    // --- The report as it is queued for upload -------------------------------------------------

    private class Report(val message: String, val extras: Map<String, Any?>) {
        fun frames(): List<Map<String, String>> =
            Json.parseToJsonElement(extras["crash_native_frames"] as String).jsonArray.map { frame ->
                frame.jsonObject.mapValues { it.value.jsonPrimitive.content }
            }
    }

    private fun report(trace: ByteArray?): Report {
        val exit =
            SystemKillExit(
                pid = 17432,
                timestampMillis = 1_000_000L,
                reasonCode = ApplicationExitInfo.REASON_CRASH_NATIVE,
                status = 11,
                importance = IMPORTANCE_CACHED,
                pssKb = 0L,
                rssKb = 0L,
                build = null,
                processName = "build.raft.app",
            )
        val read = readNativeCrashTrace { trace?.inputStream() }
        return Report(
            message = listOfNotNull(systemKillMessage(exit, null), read.messageLines()).joinToString("\n"),
            extras = systemKillExtras(exit, null, nativeTrace = read),
        )
    }

    // --- A tombstone, written field by field (AOSP debuggerd/proto/tombstone.proto) ------------

    /**
     * Every field that can hold data of the process carries a secret. Memory, logs and files are
     * written before the threads, so the reader has to pass through them to reach the frames.
     */
    private fun tombstone(): ByteArray =
        message {
            text(2, "google/pixel/fingerprint")
            number(5, 17432)
            number(6, CrashedTid)
            text(8, "u:r:untrusted_app:s0:SECRET-selinux")
            text(9, "build.raft.app --token=SECRET-cmdline")
            bytes(
                10,
                message {
                    number(1, 11)
                    text(2, "SIGSEGV")
                    number(3, 1)
                    text(4, "SEGV_MAPERR")
                    number(8, 1)
                    number(9, 0x5ec4e7add4e55L)
                    bytes(10, memoryDump("SECRET-fault-memory"))
                },
            )
            text(14, "Check failed: SECRET-abort-message")
            bytes(15, message { text(1, "SECRET-cause") })
            bytes(17, message { text(7, "/data/user/0/build.raft.app/files/SECRET-mapping") })
            bytes(18, message { text(1, "main"); bytes(2, message { text(6, "SECRET-log-line") }) })
            bytes(19, message { number(1, 3); text(2, "/data/user/0/build.raft.app/files/SECRET-open-file") })
            bytes(
                16,
                threadEntry(99) {
                    text(2, "SECRET-other-thread")
                    bytes(4, message { number(1, 1); text(4, "SECRET_other_function"); text(6, "/x/libother.so") })
                },
            )
            bytes(
                16,
                threadEntry(CrashedTid) {
                    text(2, "RenderThread")
                    bytes(3, message { text(1, "x0"); number(2, 0x5ec4e7add4e55L); bytes(3, memoryDump("SECRET-register-memory")) })
                    bytes(5, memoryDump("SECRET-stack-memory"))
                    text(7, "SECRET-backtrace-note")
                    text(9, "/data/user/0/SECRET-unreadable-elf")
                    bytes(4, frame(0x36af20, "JNI_OnLoad", "/data/app/~~SECRET-dir==/build.raft.app-1==/lib/arm64/libpeer.so", "f09f11618341908e"))
                    bytes(4, frame(0x588488, "art::JavaVMExt::LoadNativeLibrary(_JNIEnv*)", "/apex/com.android.art/lib64/libart.so", "9277D9213D77DB80"))
                    // A jump through a corrupted pointer: the "pc" is whatever the pointer held.
                    bytes(4, frame(0x5ec4e7add4e55L, null, "/data/user/0/build.raft.app/files/SECRET-notes.pdf", "SECRET-build-id"))
                    bytes(4, frame(0x57c0, null, "/data/app/~~SECRET-dir==/base.apk!libinner.so", null))
                },
            )
        }

    private fun frame(relPc: Long, function: String?, file: String, buildId: String?): ByteArray =
        message {
            number(1, relPc)
            number(2, 0x5ec4e7add4e55L)
            number(3, 0x5ec4e7add4e55L)
            function?.let { text(4, it) }
            text(6, file)
            buildId?.let { text(8, it) }
        }

    private fun memoryDump(content: String): ByteArray =
        message { text(1, "x0"); text(2, "[anon:SECRET-heap]"); number(3, 0x5ec4e7add4e55L); text(4, content) }

    private fun threadEntry(tid: Long, thread: ProtoWriter.() -> Unit): ByteArray =
        message {
            number(1, tid)
            bytes(2, message { number(1, tid); thread() })
        }

    private fun message(write: ProtoWriter.() -> Unit): ByteArray = ProtoWriter().apply(write).out.toByteArray()

    private class ProtoWriter {
        val out = ByteArrayOutputStream()

        fun number(field: Int, value: Long) {
            varint((field shl 3).toLong())
            varint(value)
        }

        fun text(field: Int, value: String) = bytes(field, value.toByteArray())

        fun bytes(field: Int, value: ByteArray) {
            varint((field shl 3 or 2).toLong())
            varint(value.size.toLong())
            out.write(value, 0, value.size)
        }

        private fun varint(value: Long) {
            var left = value
            while (left and 0x7fL.inv() != 0L) {
                out.write((left and 0x7f or 0x80).toInt())
                left = left ushr 7
            }
            out.write(left.toInt())
        }
    }

    private companion object {
        const val CrashedTid = 17450L

        /** "SECRET" marks every private string; the hex is the fault address, a register, a pc and a stack pointer. */
        val Secrets = listOf("SECRET", "5ec4e7add4e55", 0x5ec4e7add4e55L.toString())
    }
}
