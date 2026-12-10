package build.raft.app.core.data.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals(
            "background CPU 21000ms in 898s (2.3%, last window 3.0%, 15 samples, 3 cached), top DefaultDispatch:12000,main:4000",
            backgroundCpuMessageLine(summary),
        )
    }
}
