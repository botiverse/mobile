package build.raft.app.core.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RaftMainThreadStallWatchdogTest {
    @Test
    fun responsiveMainThreadProducesZeroStallsAndZeroStackSamples() {
        val detector = RaftMainThreadStallDetector()
        var samples = 0
        var now = 1_000L
        repeat(10) {
            detector.onPingPosted(now)
            val report =
                detector.onTick(
                    nowMs = now + 250L,
                    pingAcked = true,
                    ackedAtMs = now + 8L,
                    pageName = "AppShell",
                    debuggerAttached = false,
                ) {
                    samples += 1
                    RaftMainThreadStackSample("RUNNABLE", "raft.Foo.bar:10")
                }
            assertNull(report)
            now += 250L
        }
        assertEquals(0, samples)
        assertNull(detector.onPaused(nowMs = now, pageName = "AppShell", pingAcked = true, ackedAtMs = now))
    }

    @Test
    fun stallOverThresholdCapturesStackOnceAndReportsOnResolution() {
        val detector = RaftMainThreadStallDetector()
        var samples = 0
        val sample = RaftMainThreadStackSample("BLOCKED", "raft.Home.render:42;a.os.BinderProxy.transact(Native)")
        detector.onPingPosted(1_000L)

        // 250 ms: below 500 ms threshold, no sample or report yet.
        assertNull(
            detector.onTick(1_250L, pingAcked = false, ackedAtMs = 0L, pageName = "AppShell", debuggerAttached = false) {
                samples += 1
                sample
            }
        )
        assertEquals(0, samples)

        // 500 ms: captures stack once, still waiting for recovery or ongoing threshold.
        assertNull(
            detector.onTick(1_500L, pingAcked = false, ackedAtMs = 0L, pageName = "AppShell", debuggerAttached = false) {
                samples += 1
                sample
            }
        )
        assertEquals(1, samples)

        // 750 ms: still stalled -> does not re-sample stack.
        assertNull(
            detector.onTick(1_750L, pingAcked = false, ackedAtMs = 0L, pageName = "AppShell", debuggerAttached = false) {
                samples += 1
                sample
            }
        )
        assertEquals(1, samples)

        // Recovered at 1,820 ms (820 ms stall) -> emits resolved report with captured stack.
        val report =
            detector.onTick(2_000L, pingAcked = true, ackedAtMs = 1_820L, pageName = "AppShell", debuggerAttached = false) {
                samples += 1
                sample
            }
        assertNotNull(report)
        assertEquals("resolved", report!!.state)
        assertEquals(820L, report.durationMs)
        assertEquals(500L, report.sampledAtMs)
        assertEquals("BLOCKED", report.threadState)
        assertEquals(sample.stackSummary, report.stackSummary)
        val line = report.toLogLine()
        assertTrue(line.contains("main_thread_stall page=AppShell state=resolved durationMs=820 sampledAtMs=500"))
        assertTrue(line.contains("threadState=BLOCKED"))
        assertTrue(line.contains("stack=raft.Home.render:42;a.os.BinderProxy.transact(Native)"))
    }

    @Test
    fun prolongedFreezeEmitsOngoingAt2000MsAndFinalResolvedOnRecovery() {
        val detector = RaftMainThreadStallDetector()
        val sample = RaftMainThreadStackSample("RUNNABLE", "raft.Search.filter:88")
        detector.onPingPosted(10_000L)

        // Sample captured at 500 ms.
        assertNull(
            detector.onTick(10_500L, pingAcked = false, ackedAtMs = 0L, pageName = "Search", debuggerAttached = false) { sample }
        )

        // Ongoing report emitted at 2,000 ms.
        val ongoing =
            detector.onTick(12_000L, pingAcked = false, ackedAtMs = 0L, pageName = "Search", debuggerAttached = false) { sample }
        assertNotNull(ongoing)
        assertEquals("ongoing", ongoing!!.state)
        assertEquals(2_000L, ongoing.durationMs)

        // Subsequent tick at 2,250 ms does not duplicate ongoing.
        assertNull(
            detector.onTick(12_250L, pingAcked = false, ackedAtMs = 0L, pageName = "Search", debuggerAttached = false) { sample }
        )

        // Recovery at 12,650 ms still reports final total duration even inside cooldown.
        val resolved =
            detector.onTick(12_750L, pingAcked = true, ackedAtMs = 12_650L, pageName = "Search", debuggerAttached = false) { sample }
        assertNotNull(resolved)
        assertEquals("resolved", resolved!!.state)
        assertEquals(2_650L, resolved.durationMs)
    }

    @Test
    fun cooldownSuppressesRapidStallsAndFlushesSummaryOnPause() {
        val detector = RaftMainThreadStallDetector()
        val sample = RaftMainThreadStackSample("RUNNABLE", "raft.Settings.load:12")

        // First stall at t=1_000..1_600 emits immediately.
        detector.onPingPosted(1_000L)
        val first =
            detector.onTick(1_750L, pingAcked = true, ackedAtMs = 1_600L, pageName = "Settings", debuggerAttached = false) { sample }
        assertNotNull(first)
        assertEquals(0, first!!.suppressedCount)

        // Second stall 1 s later is inside 5 s cooldown -> suppressed.
        detector.onPingPosted(2_000L)
        val second =
            detector.onTick(2_800L, pingAcked = true, ackedAtMs = 2_720L, pageName = "Settings", debuggerAttached = false) { sample }
        assertNull(second)

        // Pausing flushes suppressed count + max duration.
        val flush = detector.onPaused(nowMs = 3_000L, pageName = "Settings", pingAcked = true, ackedAtMs = 3_000L)
        assertNotNull(flush)
        assertEquals("suppressed_flush", flush!!.state)
        assertEquals(1, flush.suppressedCount)
        assertEquals(720L, flush.suppressedMaxMs)
        assertTrue(flush.toLogLine().contains("suppressedCount=1 suppressedMaxMs=720"))
    }

    @Test
    fun pauseDoesNotFalsePositiveWhenPingAlreadyAckedEvenIfWatchdogWokeLate() {
        val detector = RaftMainThreadStallDetector()
        detector.onPingPosted(5_000L)
        // Ping acked in 5 ms, but pause happens 900 ms later before next watchdog tick.
        val report =
            detector.onPaused(
                nowMs = 5_900L,
                pageName = "AppShell",
                pingAcked = true,
                ackedAtMs = 5_005L,
            )
        assertNull(report)
        assertFalse(detector.hasPendingPing())
    }

    @Test
    fun debuggerAttachedSuppressesSamplingAndReporting() {
        val detector = RaftMainThreadStallDetector()
        var samples = 0
        detector.onPingPosted(1_000L)
        val report =
            detector.onTick(4_000L, pingAcked = false, ackedAtMs = 0L, pageName = "AppShell", debuggerAttached = true) {
                samples += 1
                RaftMainThreadStackSample("RUNNABLE", "raft.Debug:1")
            }
        assertNull(report)
        assertEquals(0, samples)
        assertFalse(detector.hasPendingPing())
    }

    @Test
    fun formatMainThreadStackShortensPackagesAndBoundsFrames() {
        val frames =
            arrayOf(
                StackTraceElement("build.raft.app.shared.RaftCmpActivity", "onResume", "RaftCmpActivity.kt", 2085),
                StackTraceElement("androidx.compose.runtime.Recomposer", "recompose", "Recomposer.kt", 410),
                StackTraceElement("android.os.BinderProxy", "transactNative", null, -2),
                StackTraceElement("kotlinx.coroutines.DispatchedTask", "run", "DispatchedTask.kt", 104),
                StackTraceElement("java.lang.Thread", "run", "Thread.java", 920),
            )
        val formatted = formatMainThreadStack(frames, maxFrames = 3)
        assertEquals(
            "raft.shared.RaftCmpActivity.onResume:2085;" +
                "compose.runtime.Recomposer.recompose:410;" +
                "a.os.BinderProxy.transactNative(Native)",
            formatted,
        )
        assertEquals("empty", formatMainThreadStack(emptyArray()))
    }

    @Test
    fun ongoingStallDuringCooldownDoesNotInflateSuppressedCountOnEveryTick() {
        val detector = RaftMainThreadStallDetector()
        val sample = RaftMainThreadStackSample("RUNNABLE", "raft.Chat.bind:77")

        // Emit an initial stall at t=1_750 ms (starts 5_000 ms cooldown until 6_750 ms).
        detector.onPingPosted(1_000L)
        assertNotNull(
            detector.onTick(1_750L, pingAcked = true, ackedAtMs = 1_600L, pageName = "Chat", debuggerAttached = false) { sample }
        )

        // Start a second long stall at t=2_000 ms while inside cooldown; stays stuck past 2_000 ms
        // for four consecutive 250 ms ticks (4_000, 4_250, 4_500, 4_750) before recovering at 4_900.
        detector.onPingPosted(2_000L)
        assertTrue(detector.needsStackSample(2_500L, pingAcked = false, debuggerAttached = false))
        detector.attachStackSample(sample, 2_500L)
        assertFalse(detector.needsStackSample(2_750L, pingAcked = false, debuggerAttached = false))

        for (tickMs in listOf(4_000L, 4_250L, 4_500L, 4_750L)) {
            assertNull(
                detector.onTick(tickMs, pingAcked = false, ackedAtMs = 0L, pageName = "Chat", debuggerAttached = false) { sample }
            )
        }
        // Recovers at 4_900 ms (still inside cooldown) -> counted exactly ONCE (not 5x).
        assertNull(
            detector.onTick(5_000L, pingAcked = true, ackedAtMs = 4_900L, pageName = "Chat", debuggerAttached = false) { sample }
        )
        val flush = detector.onPaused(nowMs = 5_100L, pageName = "Chat", pingAcked = true, ackedAtMs = 5_100L)
        assertNotNull(flush)
        assertEquals("suppressed_flush", flush!!.state)
        assertEquals(1, flush.suppressedCount)
        assertEquals(2_900L, flush.suppressedMaxMs)
    }
}
