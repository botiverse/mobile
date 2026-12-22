package build.raft.app.core.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RaftBackgroundCpuSamplerTest {
    private fun stat(tid: Int, comm: String, utime: Long, stime: Long): String =
        "$tid ($comm) S 1000 1000 0 0 -1 4194624 12345 0 0 0 $utime $stime 0 0 10 -10 30 0 5000 0"

    @Test
    fun parsesUtimePlusStimeAndTheName() {
        assertEquals(ThreadCpuStat(1234, "RenderThread", 325L), ThreadCpuStats.parse(stat(1234, "RenderThread", 250L, 75L)))
    }

    @Test
    fun aNameWithSpacesAndParenthesesEndsAtTheLastParenthesis() {
        val parsed = ThreadCpuStats.parse(stat(77, "OkHttp (ws) x", 10L, 5L))
        assertEquals(77, parsed?.tid)
        assertEquals("OkHttp__ws__x", parsed?.name)
        assertEquals(15L, parsed?.ticks)
    }

    @Test
    fun malformedLinesAreDropped() {
        assertNull(ThreadCpuStats.parse(""))
        assertNull(ThreadCpuStats.parse("12 RenderThread S 1 2 3"))
        assertNull(ThreadCpuStats.parse("x (RenderThread) S 1000 1000 0 0 -1 0 0 0 0 0 1 2"))
        assertNull(ThreadCpuStats.parse("12 (RenderThread) S 1000 1000 0 0"))
        assertNull(ThreadCpuStats.parse("12 (RenderThread) S 1000 1000 0 0 -1 0 0 0 0 0 a 2"))
        assertNull(ThreadCpuStats.parse("12 (RenderThread) S 1000 1000 0 0 -1 0 0 0 0 0 -1 2"))
    }

    @Test
    fun namesAreSanitizedForTheLogAndTheRing() {
        assertEquals("binder_1234_2", ThreadCpuStats.sanitizeName("binder:1234_2"))
        assertEquals("a_b_c_d_e", ThreadCpuStats.sanitizeName("a,b;c|d=e"))
        assertEquals("pool-3-thread-1", ThreadCpuStats.sanitizeName("pool-3-thread-1"))
        assertEquals("_", ThreadCpuStats.sanitizeName(""))
        assertEquals(ThreadCpuStats.MaxNameChars, ThreadCpuStats.sanitizeName("x".repeat(100)).length)
    }

    @Test
    fun deltasCountNewAndReusedThreadsWholeAndDropIdleOnes() {
        val previous =
            listOf(
                ThreadCpuStat(1, "main", 100L),
                ThreadCpuStat(2, "idle", 50L),
                ThreadCpuStat(3, "reused", 900L),
                ThreadCpuStat(9, "gone", 10L),
            ).associateBy { it.tid }
        val current =
            listOf(
                ThreadCpuStat(1, "main", 130L),
                ThreadCpuStat(2, "idle", 50L),
                ThreadCpuStat(3, "reused", 4L),
                ThreadCpuStat(4, "new", 7L),
            )
        assertEquals(
            listOf(ThreadCpuStat(1, "main", 30L), ThreadCpuStat(3, "reused", 4L), ThreadCpuStat(4, "new", 7L)),
            ThreadCpuStats.deltas(previous, current),
        )
    }

    @Test
    fun topSumsThreadsOfOneNameAndRanksMostFirst() {
        val deltas =
            listOf(
                ThreadCpuStat(10, "DefaultDispatch", 30L),
                ThreadCpuStat(11, "DefaultDispatch", 25L),
                ThreadCpuStat(12, "RenderThread", 40L),
                ThreadCpuStat(13, "OkHttp_TaskRunn", 40L),
                ThreadCpuStat(14, "main", 1L),
                ThreadCpuStat(15, "tiny", 0L),
            )
        // 100 ticks per second: 1 tick = 10 ms.
        assertEquals(
            listOf(
                ThreadCpuShare("DefaultDispatch", 550L),
                ThreadCpuShare("OkHttp_TaskRunn", 400L),
                ThreadCpuShare("RenderThread", 400L),
            ),
            ThreadCpuStats.topByName(deltas, ticksPerSecond = 100L, n = 3),
        )
    }

    @Test
    fun mergeTopSumsPerNameAndKeepsN() {
        val merged =
            ThreadCpuStats.mergeTop(
                listOf(ThreadCpuShare("a", 100L), ThreadCpuShare("b", 50L)),
                listOf(ThreadCpuShare("b", 80L), ThreadCpuShare("c", 10L)),
                n = 2,
            )
        assertEquals(listOf(ThreadCpuShare("b", 130L), ThreadCpuShare("a", 100L)), merged)
    }

    @Test
    fun ticksPercentAndTopFormat() {
        assertEquals(70L, ThreadCpuStats.ticksToMs(7L, 100L))
        assertEquals(0L, ThreadCpuStats.ticksToMs(7L, 0L))
        assertEquals("2.3", ThreadCpuStats.percent(7_000L, 300_051L))
        assertEquals("0.0", ThreadCpuStats.percent(5L, 0L))
        val top = listOf(ThreadCpuShare("main", 12L), ThreadCpuShare("binder_1_2", 3L))
        assertEquals("main:12,binder_1_2:3", ThreadCpuStats.format(top))
        assertEquals(top, ThreadCpuStats.parseTop("main:12,binder_1_2:3"))
        assertEquals("-", ThreadCpuStats.format(emptyList()))
        assertEquals(emptyList<ThreadCpuShare>(), ThreadCpuStats.parseTop("-"))
        assertNull(ThreadCpuStats.parseTop("main:x"))
    }

    private val summary =
        BackgroundCpuSummary(
            pid = 17926,
            processStartMillis = 1_000L,
            episodeStartMillis = 2_000L,
            episodeStart = "background",
            lastSampleAtMillis = 900_000L,
            samples = 15,
            cachedSamples = 3,
            lastImportance = 400,
            episodeCpuMs = 21_000L,
            episodeUptimeMs = 898_000L,
            windowCpuMs = 1_800L,
            windowUptimeMs = 60_000L,
            topEpisode = listOf(ThreadCpuShare("DefaultDispatch", 12_000L), ThreadCpuShare("main", 4_000L)),
            topWindow = listOf(ThreadCpuShare("DefaultDispatch", 1_200L)),
            state = "sampling",
        )

    @Test
    fun summaryRoundTripsAndRejectsOtherEncodings() {
        assertEquals(summary, BackgroundCpuSummary.decode(summary.encode()))
        val empty = summary.copy(topEpisode = emptyList(), topWindow = emptyList())
        assertEquals(empty, BackgroundCpuSummary.decode(empty.encode()))
        assertNull(BackgroundCpuSummary.decode(null))
        assertNull(BackgroundCpuSummary.decode("2" + summary.encode().drop(1)))
        assertNull(BackgroundCpuSummary.decode(summary.encode().substringBeforeLast('|')))
    }

    @Test
    fun ringKeepsOneSummaryPerProcessAndMatchesTheExitedOne() {
        val older = summary.copy(pid = 1, processStartMillis = 10L, lastSampleAtMillis = 20L)
        val updated = summary.copy(samples = 16, lastSampleAtMillis = 960_000L)
        val ring = BackgroundCpuSummaryRing.merge(listOf(older, summary), updated)
        assertEquals(listOf(older, updated), ring)
        assertEquals(ring, BackgroundCpuSummaryRing.decode(BackgroundCpuSummaryRing.encode(ring)))

        val many = (1..6).fold(emptyList<BackgroundCpuSummary>()) { acc, i ->
            BackgroundCpuSummaryRing.merge(acc, summary.copy(pid = i, processStartMillis = i.toLong()))
        }
        assertEquals((3..6).toList(), many.map { it.pid })

        // A reused pid: the newer process started after the exit, so the older one matches.
        val reused = summary.copy(processStartMillis = 2_000_000L, lastSampleAtMillis = 2_100_000L)
        assertEquals(summary, BackgroundCpuSummaryRing.match(listOf(summary, reused), 17926, 1_000_000L))
        assertNull(BackgroundCpuSummaryRing.match(listOf(summary), 17926, 800_000L))
        assertNull(BackgroundCpuSummaryRing.match(listOf(summary), 4, 1_000_000L))
    }

    @Test
    fun exitExtrasAndMessageLine() {
        assertEquals(mapOf("crash_bg_cpu_sample" to "none"), backgroundCpuExtras(null, 1L))
        assertNull(backgroundCpuMessageLine(null))
        val extras = backgroundCpuExtras(summary, exitTimestampMillis = 930_000L)
        assertEquals("matched", extras["crash_bg_cpu_sample"])
        assertEquals(30_000L, extras["crash_bg_cpu_sample_age_ms"])
        assertEquals(3, extras["crash_bg_cpu_cached_samples"])
        assertEquals("DefaultDispatch:12000,main:4000", extras["crash_bg_cpu_top"])
        assertEquals("DefaultDispatch:1200", extras["crash_bg_cpu_window_top"])
        assertEquals(-1L, extras["crash_bg_cpu_max_late_ms"])
        assertEquals(-1L, extras["crash_bg_cpu_cap_uptime_ms"])
        val capped = backgroundCpuExtras(summary.copy(maxTickLatenessMs = 6_673_423L, capUptimeMs = 7_200_000L), 930_000L)
        assertEquals(6_673_423L, capped["crash_bg_cpu_max_late_ms"])
        assertEquals(7_200_000L, capped["crash_bg_cpu_cap_uptime_ms"])
        assertEquals(
            "background CPU 21000ms in 898s (2.3%, last window 3.0%, 15 samples, 3 cached), top DefaultDispatch:12000,main:4000",
            backgroundCpuMessageLine(summary),
        )
    }

    @Test
    fun timingFieldsRoundTripInTheRingAndA139ReaderStillDecodesIt() {
        val timed = summary.copy(state = "watch", maxTickLatenessMs = 6_673_423L, capUptimeMs = 7_200_000L)
        val other = summary.copy(pid = 5, processStartMillis = 50L, maxTickLatenessMs = 12L)
        val ring = BackgroundCpuSummaryRing.encode(listOf(other, timed))
        assertEquals(listOf(other, timed), BackgroundCpuSummaryRing.decode(ring))
        // The 1.39 reader: exactly 16 fields, version 1; anything else dropped.
        val oldReader = ring.split(';').filter { item -> item.split('|').let { it.size == 16 && it[0] == "1" } }
        assertEquals(listOf(other.encode(), timed.encode()), oldReader)
        assertEquals(listOf("5", "17926"), oldReader.map { it.split('|')[1] })
        // A ring a 1.39 build wrote (no timing items) decodes with the timing unknown.
        val written139 = listOf(other, timed).joinToString(";") { it.encode() }
        assertEquals(
            listOf(other.copy(maxTickLatenessMs = -1L, capUptimeMs = -1L), timed.copy(maxTickLatenessMs = -1L, capUptimeMs = -1L)),
            BackgroundCpuSummaryRing.decode(written139),
        )
    }

    /** A fake device: uptime and wall clock move together; one pending tick, run by [runUntil]. */
    private class FakeHost : BackgroundCpuHost {
        var uptime = 1_000_000L
        var wall = 1_700_000_000_000L
        var cpuTicks = 0L
        var importanceNow = 125
        var due: Long? = null
        val persisted = mutableListOf<BackgroundCpuSummary>()
        val logs = mutableListOf<String>()
        val tickTimes = mutableListOf<Long>()

        override fun uptimeMillis(): Long = uptime

        override fun currentTimeMillis(): Long = wall

        override fun processTicks(): Long = cpuTicks

        override fun threads(): List<ThreadCpuStat> = listOf(ThreadCpuStat(1, "main", cpuTicks))

        override fun importance(): Int = importanceNow

        override fun scheduleTick(delayMillis: Long) {
            due = uptime + delayMillis
        }

        override fun cancelTick() {
            due = null
        }

        override fun persist(summary: BackgroundCpuSummary) {
            persisted += summary
        }

        override fun log(level: String, message: String) {
            logs += message
        }

        fun advanceTo(at: Long) {
            wall += at - uptime
            uptime = at
        }

        /** Runs every tick due up to [end], each at its due time (or at [lateTo] for the first one when given). */
        fun runUntil(episodes: BackgroundCpuEpisodes, end: Long, lateTo: Long? = null) {
            var late = lateTo
            while (true) {
                val at = due ?: break
                val runAt = late ?: at
                if (runAt > end) break
                late = null
                due = null
                advanceTo(runAt)
                tickTimes += runAt
                episodes.tick()
            }
            if (uptime < end) advanceTo(end)
        }
    }

    private fun startedEpisodes(host: FakeHost): BackgroundCpuEpisodes =
        BackgroundCpuEpisodes(host, pid = 4242, processStartMillis = 10L, ticksPerSecond = 100L).also { it.start("background") }

    private val minute = 60_000L

    @Test
    fun afterTheTimeCapItKeepsOneSampleEvery20Minutes() {
        val host = FakeHost()
        val start = host.uptime
        val episodes = startedEpisodes(host)
        host.runUntil(episodes, start + 120 * minute)
        assertEquals(120, host.tickTimes.size)
        val capped = host.persisted.last()
        assertEquals("time_cap", capped.state)
        assertEquals(120 * minute, capped.capUptimeMs)
        assertEquals(0L, capped.maxTickLatenessMs)
        assertEquals(start + 140 * minute, host.due)
        val logsAtCap = host.logs.size
        assertTrue(host.logs.last().startsWith("bg_cpu_stop reason=time_cap"))

        host.runUntil(episodes, start + 7 * 60 * minute)
        val watchTicks = host.tickTimes.drop(120)
        assertEquals((1..15).map { start + 120 * minute + it * 20 * minute }, watchTicks)
        val last = host.persisted.last()
        assertEquals("watch", last.state)
        assertEquals(135, last.samples)
        assertEquals(20 * minute, last.windowUptimeMs)
        assertEquals(120 * minute, last.capUptimeMs)
        // Idle windows log nothing in the watch.
        assertEquals(logsAtCap, host.logs.size)

        // A window at 2.5% CPU (30 s of 20 min) logs one line.
        host.cpuTicks += 3_000L
        host.runUntil(episodes, start + 7 * 60 * minute + 20 * minute)
        assertEquals(logsAtCap + 1, host.logs.size)
        assertTrue(host.logs.last().startsWith("bg_cpu_sample n=136"))
        assertEquals(30_000L, host.persisted.last().windowCpuMs)
    }

    @Test
    fun theWatchStopsWhenTheAppComesToTheForeground() {
        val host = FakeHost()
        val start = host.uptime
        val episodes = startedEpisodes(host)
        host.runUntil(episodes, start + 3 * 60 * minute)
        assertEquals("watch", host.persisted.last().state)
        val logs = host.logs.size

        episodes.stop("foreground")
        assertNull(host.due)
        val stopped = host.persisted.last()
        assertEquals("foreground", stopped.state)
        assertEquals(120 * minute, stopped.capUptimeMs)
        assertEquals(logs, host.logs.size)

        val persisted = host.persisted.size
        episodes.tick()
        host.runUntil(episodes, start + 10 * 60 * minute)
        assertEquals(persisted, host.persisted.size)
        assertNull(host.due)
    }

    @Test
    fun afterTheCachedCapItKeepsTheWatchUntilTheForeground() {
        val host = FakeHost()
        host.importanceNow = RaftBackgroundCpuSampler.CachedImportance
        val start = host.uptime
        val episodes = startedEpisodes(host)
        host.runUntil(episodes, start + 90 * minute)
        assertEquals(RaftBackgroundCpuSampler.MaxCachedSamples, host.tickTimes.size)
        val capped = host.persisted.last()
        assertEquals("cached_cap", capped.state)
        assertEquals(90 * minute, capped.capUptimeMs)
        assertTrue(host.logs.last().startsWith("bg_cpu_stop reason=cached_cap"))
        assertEquals(start + 90 * minute + RaftBackgroundCpuSampler.WatchIntervalMillis, host.due)
        val logsAtCap = host.logs.size

        host.runUntil(episodes, start + 110 * minute)
        assertEquals(start + 110 * minute, host.tickTimes.last())
        val watch = host.persisted.last()
        assertEquals("watch", watch.state)
        assertEquals(91, watch.samples)
        assertEquals(20 * minute, watch.windowUptimeMs)
        assertEquals(90 * minute, watch.capUptimeMs)
        assertEquals(start + 130 * minute, host.due)

        episodes.stop("foreground")
        assertNull(host.due)
        assertEquals("foreground", host.persisted.last().state)
        assertEquals(logsAtCap, host.logs.size)
    }

    @Test
    fun aLateTickIsRecordedAndTheMaxKept() {
        val host = FakeHost()
        val start = host.uptime
        val episodes = startedEpisodes(host)
        // Due 60 s after going to the background; runs 6733.423 s after (a frozen process).
        host.runUntil(episodes, start + 6_733_423L, lateTo = start + 6_733_423L)
        val first = host.persisted.last()
        assertEquals(1, first.samples)
        assertEquals(6_673_423L, first.maxTickLatenessMs)
        assertEquals(-1L, first.capUptimeMs)
        assertEquals("sampling", first.state)

        // On time from here: the max stays; the cap comes 120 min in, at the first tick past it.
        host.runUntil(episodes, start + 121 * minute)
        val capped = host.persisted.last()
        assertEquals("time_cap", capped.state)
        assertEquals(6_673_423L, capped.maxTickLatenessMs)
        assertEquals(6_733_423L + 8 * minute, capped.capUptimeMs)
    }
}
