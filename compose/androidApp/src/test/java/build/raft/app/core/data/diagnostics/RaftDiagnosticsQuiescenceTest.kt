package build.raft.app.core.data.diagnostics

import android.app.Application
import build.raft.app.RaftCoreInternalApi
import build.raft.app.RaftLogLevel
import build.raft.app.RaftPlatformLogHint
import build.raft.app.RaftPlatformLogQueue
import build.raft.app.RaftVerboseDiagnostics
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression tests for Slice 3 background logging quiescence:
 * - [RaftGeneralLogRing] reuses a buffered writer across lines, flushes on [RaftGeneralLogRing.onAppHidden],
 *   periodic threshold, and [RaftGeneralLogRing.flush], rotates safely, and recovers after [RaftGeneralLogRing.clearFiles].
 * - [RaftAndroidLocalDiagnostics] drops non-persisted, non-recent shared lines in release mode before
 *   entering `SlockDiagnosticsDispatch` (while keeping `inFlightRequests.observe` intact), skips the
 *   redundant second [DiagnosticsSanitizer.sanitize] pass on `volumeAdmitted` shared lines without
 *   weakening credential redaction, and preserves `SlockPerf` / `SlockKuiklyVerify` persistence.
 */
@OptIn(RaftCoreInternalApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class RaftDiagnosticsQuiescenceTest {
    private var previousVerbose = false

    @Before
    fun setUp() {
        previousVerbose = RaftVerboseDiagnostics.enabled
        RaftVerboseDiagnostics.setEnabled(false)
        RaftAndroidLocalDiagnostics.resetTestHooksForTests()
        RaftGeneralLogRing.resetForTests()
        RaftAuthCriticalJournal.resetForTests()
    }

    @After
    fun tearDown() {
        RaftAndroidLocalDiagnostics.flush()
        RaftAndroidLocalDiagnostics.resetTestHooksForTests()
        RaftGeneralLogRing.resetForTests()
        RaftAuthCriticalJournal.resetForTests()
        RaftVerboseDiagnostics.setEnabled(previousVerbose)
    }

    private fun entry(seq: Long, tag: String = "QuiescenceTest", message: String = "event_$seq"): SanitizedDiagnosticLog =
        SanitizedDiagnosticLog(
            level = "info",
            tag = tag,
            message = message,
            timestampMillis = 1_700_000_000_000L + seq,
            threadName = "test",
            sequence = seq,
            droppedBeforeDispatch = 0L,
        )

    @Test
    fun generalLogRingBuffersWritesReusesSingleFdAndFlushesOnAppHidden() {
        val app = RuntimeEnvironment.getApplication()
        RaftGeneralLogRing.init(app)
        assertTrue(RaftGeneralLogRing.flush())

        RaftGeneralLogRing.record(entry(1, message = "buffered_line_one"))
        RaftGeneralLogRing.record(entry(2, message = "buffered_line_two"))
        RaftGeneralLogRing.record(entry(3, message = "buffered_line_three"))
        // Flush on app hidden drains the buffered lines to disk without opening a new FD per line.
        RaftGeneralLogRing.onAppHidden()
        assertTrue(RaftGeneralLogRing.flush())

        assertEquals(1, RaftGeneralLogRing.writerOpenCountForTests)
        assertEquals(1, RaftGeneralLogRing.writerFlushCountForTests)
        assertTrue(RaftGeneralLogRing.hasFiles(app))

        val activeFile = File(RaftGeneralLogRing.currentLaunchDir(app), "raft-diagnostics.jsonl")
        assertTrue(activeFile.isFile)
        val content = activeFile.readText(StandardCharsets.UTF_8)
        assertTrue(content.contains("buffered_line_one"))
        assertTrue(content.contains("buffered_line_two"))
        assertTrue(content.contains("buffered_line_three"))
    }

    @Test
    fun uncaughtExceptionFlushesBufferedLinesDirectlyToDiskAheadOfPreviousHandler() {
        val app = RuntimeEnvironment.getApplication()
        RaftGeneralLogRing.init(app)
        assertTrue(RaftGeneralLogRing.flush())

        // Write fewer than 16 lines so they stay buffered in RaftGeneralLogRing's BufferedOutputStream.
        for (i in 1L..5L) {
            RaftGeneralLogRing.record(entry(i, message = "pre_crash_line_$i"))
        }
        RaftGeneralLogRing.awaitWriterQueueForTests()

        val activeFile = File(RaftGeneralLogRing.currentLaunchDir(app), "raft-diagnostics.jsonl")
        assertTrue(activeFile.isFile)
        assertEquals(0, RaftGeneralLogRing.writerFlushCountForTests)
        assertEquals(
            "fewer than 16 lines should still be buffered in memory before crash flush",
            0L,
            activeFile.length(),
        )

        // Block the writer executor to prove the crash handler flushes synchronously via fileLock
        // directly, never waiting on executor.submit().get().
        val executorEntered = CountDownLatch(1)
        val releaseExecutor = CountDownLatch(1)
        RaftGeneralLogRing.runOnWriterExecutorForTests {
            executorEntered.countDown()
            releaseExecutor.await(5L, TimeUnit.SECONDS)
        }
        assertTrue(executorEntered.await(2L, TimeUnit.SECONDS))

        try {
            val previousDiskSnapshot = AtomicReference<String?>(null)
            val previousThrowable = AtomicReference<Throwable?>(null)
            val previousHandler =
                Thread.UncaughtExceptionHandler { _, throwable ->
                    previousDiskSnapshot.set(activeFile.readText(StandardCharsets.UTF_8))
                    previousThrowable.set(throwable)
                }
            var installed: Thread.UncaughtExceptionHandler? = previousHandler
            RaftAndroidLocalDiagnostics.installUncaughtExceptionFlushHandler(
                getDefault = { installed },
                setDefault = { installed = it },
            )
            // Idempotent re-install must keep the same single wrapper.
            val firstWrapper = installed
            RaftAndroidLocalDiagnostics.installUncaughtExceptionFlushHandler(
                getDefault = { installed },
                setDefault = { installed = it },
            )
            assertEquals(firstWrapper, installed)

            val crash = IllegalStateException("synthetic_pre_crash_flush_test")
            installed!!.uncaughtException(Thread.currentThread(), crash)

            assertEquals("previous handler must receive the exact crash throwable", crash, previousThrowable.get())
            assertEquals(1, RaftGeneralLogRing.writerFlushCountForTests)
            val onDiskWhenPreviousRan = previousDiskSnapshot.get().orEmpty()
            for (i in 1L..5L) {
                assertTrue(
                    "buffered line $i must be flushed to disk BEFORE previous handler runs",
                    onDiskWhenPreviousRan.contains("pre_crash_line_$i"),
                )
            }
        } finally {
            releaseExecutor.countDown()
        }
    }

    @Test
    fun generalLogRingPeriodicFlushRotationAndClearFilesWorkSafely() {
        val app = RuntimeEnvironment.getApplication()
        RaftGeneralLogRing.init(app)
        RaftGeneralLogRing.maxFileBytesForTests = 600L
        assertTrue(RaftGeneralLogRing.flush())

        // Write enough lines to exceed FlushEveryLines and trigger rotation at least once.
        for (i in 1L..20L) {
            RaftGeneralLogRing.record(entry(i, message = "rotate_payload_${i}_" + "x".repeat(48)))
        }
        assertTrue(RaftGeneralLogRing.flush())

        val launchDir = RaftGeneralLogRing.currentLaunchDir(app)
        val activeFile = File(launchDir, "raft-diagnostics.jsonl")
        val rotatedFile = File(launchDir, "raft-diagnostics.jsonl.1")
        assertTrue("active file must exist after rotation", activeFile.isFile && activeFile.length() > 0L)
        assertTrue("rotated .1 file must exist after crossing maxFileBytes", rotatedFile.isFile && rotatedFile.length() > 0L)
        assertTrue("periodic flush must have run", RaftGeneralLogRing.writerFlushCountForTests >= 1)

        // Clearing files closes the open writer cleanly and subsequent writes reopen & persist.
        RaftGeneralLogRing.clearFiles(app)
        assertFalse(activeFile.exists())
        assertFalse(rotatedFile.exists())

        RaftGeneralLogRing.record(entry(99, message = "after_clear_recovery_line"))
        assertTrue(RaftGeneralLogRing.flush())
        assertTrue(activeFile.isFile)
        assertTrue(activeFile.readText(StandardCharsets.UTF_8).contains("after_clear_recovery_line"))
    }

    @Test
    fun releaseModeDropsGatedSharedLinesSkipsDoubleSanitizationAndPreservesPerfVerifyAndInFlightTracking() = runBlocking {
        val app = RuntimeEnvironment.getApplication()
        RaftGeneralLogRing.init(app)
        RaftAuthCriticalJournal.init(app)
        assertTrue(RaftAndroidLocalDiagnostics.flush())

        val sanitizerCalls = AtomicInteger(0)
        val dispatchedLines = mutableListOf<Pair<String, String>>()
        RaftAndroidLocalDiagnostics.isDebugBuildForTests = { false }
        RaftAndroidLocalDiagnostics.onSanitizerInvokedForTests = { sanitizerCalls.incrementAndGet() }
        RaftAndroidLocalDiagnostics.onPendingLogDispatchedForTests = { tag, msg ->
            synchronized(dispatchedLines) { dispatchedLines += tag to msg }
        }

        val queueScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val queue =
                RaftPlatformLogQueue(
                    scope = queueScope,
                    recordSink = { record ->
                        RaftAndroidLocalDiagnostics.recordSharedLog(
                            level = record.level,
                            tag = record.tag,
                            message = record.message,
                            persist = record.persist,
                            recent = record.recent,
                        )
                    },
                    verboseDiagnostics = { false },
                )

            // 1. Verbose-gated shared lines (!persist && !recent) must NOT enter SlockDiagnosticsDispatch.
            RaftAndroidLocalDiagnostics.recordSharedLog(
                level = "info",
                tag = "SlockKuikly",
                message = "direct_gated_line",
                persist = false,
                recent = false,
            )
            assertTrue(RaftAndroidLocalDiagnostics.flush())
            synchronized(dispatchedLines) {
                assertTrue("direct gated shared line must not enter dispatch queue: $dispatchedLines", dispatchedLines.isEmpty())
            }

            queue.enqueue(RaftLogLevel.Info, "SlockKuikly", "thread_avatar_row source=none", RaftPlatformLogHint.None)
            queue.enqueue(
                RaftLogLevel.Info,
                "SlockSharedNetwork",
                "shared_network slock_http_execute_start clientRequestId=req-bg-1 path=/api/channels configTotalTimeoutMillis=15000",
                RaftPlatformLogHint.None,
            )
            queue.flush()
            assertTrue(RaftAndroidLocalDiagnostics.flush())

            assertEquals("dropped shared lines must not trigger DiagnosticsSanitizer", 0, sanitizerCalls.get())
            synchronized(dispatchedLines) {
                assertTrue(
                    "dropped shared lines must not enter SlockDiagnosticsDispatch: $dispatchedLines",
                    dispatchedLines.none { (_, msg) ->
                        msg.contains("thread_avatar_row") || msg.contains("slock_http_execute_start")
                    },
                )
                assertTrue(
                    "volume-policy summary line must still be emitted on flush: $dispatchedLines",
                    dispatchedLines.any { (tag, msg) ->
                        tag == "RaftDiagnostics" && msg.startsWith("diagnostics_verbose_off ")
                    },
                )
            }
            // In-flight HTTP tracking still observed the gated slock_http_execute_start line!
            val openBeforeFinish = RaftAndroidLocalDiagnostics.unfinishedInFlightRequestsForTests().open
            assertTrue(
                "inFlightRequests must still observe gated slock_http_execute_start: $openBeforeFinish",
                openBeforeFinish.any { it.contains("clientRequestId=req-bg-1") },
            )
            // Matching finish clears it without entering SlockDiagnosticsDispatch.
            queue.enqueue(
                RaftLogLevel.Info,
                "SlockSharedNetwork",
                "shared_network slock_http_execute_finish clientRequestId=req-bg-1 path=/api/channels code=200 durationMs=40",
                RaftPlatformLogHint.None,
            )
            queue.flush()
            assertTrue(RaftAndroidLocalDiagnostics.flush())
            val openAfterFinish = RaftAndroidLocalDiagnostics.unfinishedInFlightRequestsForTests().open
            assertFalse(
                "inFlightRequests must clear req-bg-1 on gated finish: $openAfterFinish",
                openAfterFinish.any { it.contains("clientRequestId=req-bg-1") },
            )

            // 2. Persisted shared lines (SlockPerf, SlockKuiklyVerify, and sensitive payloads) skip the
            // redundant DiagnosticsSanitizer pass while still keeping credentials redacted & persisting.
            queue.enqueue(
                RaftLogLevel.Info,
                "SlockPerf",
                "first_char_latency route=kuikly_thread duration_ms=11",
                RaftPlatformLogHint.None,
            )
            queue.enqueue(
                RaftLogLevel.Info,
                "SlockKuiklyVerify",
                "store_verify_enabled ok=true",
                RaftPlatformLogHint.None,
            )
            queue.enqueue(
                RaftLogLevel.Warn,
                "SlockShared",
                "shared_warn password=hunter2 refresh_token=rt-secret user=artin@slock.ai Bearer tok_xyz",
                RaftPlatformLogHint.None,
            )
            queue.flush()
            assertTrue(RaftAndroidLocalDiagnostics.flush())

            assertEquals(
                "volumeAdmitted shared lines must skip redundant DiagnosticsSanitizer pass",
                0,
                sanitizerCalls.get(),
            )

            // 3. Native Android recordLog (volumeAdmitted = false) STILL runs DiagnosticsSanitizer.
            RaftAndroidLocalDiagnostics.recordLog(
                "warn",
                "NativeTest",
                "native_warn password=native_hunter2 user=bob@example.com",
            )
            assertTrue(RaftAndroidLocalDiagnostics.flush())
            assertEquals("native non-pre-redacted log must invoke DiagnosticsSanitizer", 1, sanitizerCalls.get())

            val activeFile = File(RaftGeneralLogRing.currentLaunchDir(app), "raft-diagnostics.jsonl")
            val persisted = activeFile.readText(StandardCharsets.UTF_8)
            assertFalse("gated line must not be persisted", persisted.contains("thread_avatar_row"))
            assertTrue("SlockPerf must persist", persisted.contains("first_char_latency"))
            assertTrue("SlockKuiklyVerify must persist", persisted.contains("store_verify_enabled"))
            assertTrue("shared_warn must persist", persisted.contains("shared_warn"))
            assertFalse("shared password must be redacted", persisted.contains("hunter2"))
            assertFalse("shared refresh_token must be redacted", persisted.contains("rt-secret"))
            assertFalse("shared email must be redacted", persisted.contains("artin@slock.ai"))
            assertFalse("shared bearer token must be redacted", persisted.contains("tok_xyz"))
            assertFalse("native password must be redacted", persisted.contains("native_hunter2"))
            assertFalse("native email must be redacted", persisted.contains("bob@example.com"))
        } finally {
            queueScope.cancel()
        }
    }
}
