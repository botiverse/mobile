package build.raft.app.core.data.diagnostics

import android.app.ActivityManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import java.io.File

/** One thread's CPU so far, from `/proc/self/task/<tid>/stat` (utime + stime, in clock ticks). */
internal data class ThreadCpuStat(val tid: Int, val name: String, val ticks: Long)

/** CPU used by all threads of one name in a window, in milliseconds. */
internal data class ThreadCpuShare(val name: String, val cpuMs: Long)

/**
 * Pure parsing and ranking for [RaftBackgroundCpuSampler] (unit-tested without a device).
 *
 * A `stat` line is `tid (comm) state ppid ...`: comm may hold spaces and parentheses, so it ends at
 * the last `)`. After it, field 3 (state) is index 0, so utime (field 14) is index 11 and stime
 * (field 15) index 12.
 */
internal object ThreadCpuStats {
    /** Longest thread name kept (the kernel's comm is 15 bytes; this only bounds hostile input). */
    const val MaxNameChars = 24

    fun parse(stat: String): ThreadCpuStat? {
        val open = stat.indexOf('(')
        val close = stat.lastIndexOf(')')
        if (open <= 0 || close < open) return null
        val tid = stat.substring(0, open).trim().toIntOrNull() ?: return null
        val fields = stat.substring(close + 1).trim().split(' ')
        val utime = fields.getOrNull(11)?.toLongOrNull() ?: return null
        val stime = fields.getOrNull(12)?.toLongOrNull() ?: return null
        if (utime < 0L || stime < 0L) return null
        return ThreadCpuStat(tid, sanitizeName(stat.substring(open + 1, close)), utime + stime)
    }

    /**
     * A thread name safe for the log line and the persisted summary: letters, digits and `-_.#@/`
     * stay, everything else (spaces, `:`, `,`, `;`, `|`, `=`) becomes `_`.
     */
    fun sanitizeName(raw: String): String =
        raw.take(MaxNameChars)
            .map { if (it.isLetterOrDigit() || it in "-_.#@/") it else '_' }
            .joinToString("")
            .ifEmpty { "_" }

    /**
     * Ticks each thread of [current] used since [previous]. A thread not in [previous] (started
     * since) counts all its ticks; one whose ticks went down is a reused tid and counts likewise.
     * Threads that used nothing are left out.
     */
    fun deltas(previous: Map<Int, ThreadCpuStat>, current: List<ThreadCpuStat>): List<ThreadCpuStat> =
        current.mapNotNull { now ->
            val before = previous[now.tid]
            val used = if (before == null || before.ticks > now.ticks) now.ticks else now.ticks - before.ticks
            if (used > 0L) now.copy(ticks = used) else null
        }

    /**
     * The [n] thread names that used the most CPU, threads of one name summed (pool workers churn
     * tids, and the kernel truncates their names alike), most first; ties by name.
     */
    fun topByName(deltas: List<ThreadCpuStat>, ticksPerSecond: Long, n: Int): List<ThreadCpuShare> =
        deltas.groupBy { it.name }
            .map { (name, threads) -> ThreadCpuShare(name, ticksToMs(threads.sumOf { it.ticks }, ticksPerSecond)) }
            .filter { it.cpuMs > 0L }
            .sortedWith(compareByDescending<ThreadCpuShare> { it.cpuMs }.thenBy { it.name })
            .take(n)

    /** [a] plus [b], summed per name, most first, [n] kept. */
    fun mergeTop(a: List<ThreadCpuShare>, b: List<ThreadCpuShare>, n: Int): List<ThreadCpuShare> =
        (a + b).groupBy { it.name }
            .map { (name, shares) -> ThreadCpuShare(name, shares.sumOf { it.cpuMs }) }
            .sortedWith(compareByDescending<ThreadCpuShare> { it.cpuMs }.thenBy { it.name })
            .take(n)

    fun ticksToMs(ticks: Long, ticksPerSecond: Long): Long =
        if (ticksPerSecond <= 0L) 0L else ticks * 1000L / ticksPerSecond

    /** `name:ms,name:ms`; "-" when empty. */
    fun format(top: List<ThreadCpuShare>): String =
        if (top.isEmpty()) "-" else top.joinToString(",") { "${it.name}:${it.cpuMs}" }

    fun parseTop(encoded: String): List<ThreadCpuShare>? {
        if (encoded == "-" || encoded.isEmpty()) return emptyList()
        return encoded.split(',').map { part ->
            val name = part.substringBeforeLast(':', "")
            val ms = part.substringAfterLast(':', "").toLongOrNull()
            if (name.isEmpty() || ms == null) return null
            ThreadCpuShare(name, ms)
        }
    }

    /** CPU as a percentage of the window (one decimal), as the system's excessive-CPU check counts it. */
    fun percent(cpuMs: Long, windowMs: Long): String =
        if (windowMs <= 0L) "0.0" else String.format(java.util.Locale.US, "%.1f", cpuMs * 100.0 / windowMs)
}

/**
 * The last background CPU picture of one process, persisted so the next launch can attach it to
 * that process's exit report (Seeker `excessive_resource_usage` kills while cached, #373/#375).
 */
internal data class BackgroundCpuSummary(
    val pid: Int,
    val processStartMillis: Long,
    /** Wall clock when this background episode began (move to background, or a process start without UI). */
    val episodeStartMillis: Long,
    /** "background" or "process_start". */
    val episodeStart: String,
    val lastSampleAtMillis: Long,
    val samples: Int,
    /** Samples taken while the process importance was cached (>= 400). */
    val cachedSamples: Int,
    /** `RunningAppProcessInfo.importance` at the last sample; -1 when unknown. */
    val lastImportance: Int,
    /** Whole-process CPU (/proc/self/stat, exited threads included) since the episode began. */
    val episodeCpuMs: Long,
    /** Uptime (the system's excessive-CPU clock) the episode has covered. */
    val episodeUptimeMs: Long,
    val windowCpuMs: Long,
    val windowUptimeMs: Long,
    val topEpisode: List<ThreadCpuShare>,
    val topWindow: List<ThreadCpuShare>,
    /** "sampling", "foreground", "time_cap" or "cached_cap". */
    val state: String,
) {
    fun encode(): String =
        listOf(
            EncodingVersion,
            pid,
            processStartMillis,
            episodeStartMillis,
            episodeStart,
            lastSampleAtMillis,
            samples,
            cachedSamples,
            lastImportance,
            episodeCpuMs,
            episodeUptimeMs,
            windowCpuMs,
            windowUptimeMs,
            ThreadCpuStats.format(topEpisode),
            ThreadCpuStats.format(topWindow),
            state,
        ).joinToString("|")

    /** `key=value` fields for a local log line about the exited process. */
    fun formatForExit(exitTimestampMillis: Long): String =
        "state=$state start=$episodeStart samples=$samples cachedSamples=$cachedSamples importance=$lastImportance " +
            "episodeCpuMs=$episodeCpuMs episodeUptimeMs=$episodeUptimeMs " +
            "episodePct=${ThreadCpuStats.percent(episodeCpuMs, episodeUptimeMs)} " +
            "windowCpuMs=$windowCpuMs windowUptimeMs=$windowUptimeMs " +
            "windowPct=${ThreadCpuStats.percent(windowCpuMs, windowUptimeMs)} " +
            "sampleAgeMs=${exitTimestampMillis - lastSampleAtMillis} " +
            "top=${ThreadCpuStats.format(topEpisode)} windowTop=${ThreadCpuStats.format(topWindow)}"

    companion object {
        private const val EncodingVersion = 1
        private const val FieldCount = 16

        fun decode(encoded: String?): BackgroundCpuSummary? {
            val parts = encoded?.split('|') ?: return null
            if (parts.size != FieldCount || parts[0].toIntOrNull() != EncodingVersion) return null
            fun long(i: Int): Long? = parts[i].toLongOrNull()
            return BackgroundCpuSummary(
                pid = long(1)?.toInt() ?: return null,
                processStartMillis = long(2) ?: return null,
                episodeStartMillis = long(3) ?: return null,
                episodeStart = parts[4],
                lastSampleAtMillis = long(5) ?: return null,
                samples = long(6)?.toInt() ?: return null,
                cachedSamples = long(7)?.toInt() ?: return null,
                lastImportance = long(8)?.toInt() ?: return null,
                episodeCpuMs = long(9) ?: return null,
                episodeUptimeMs = long(10) ?: return null,
                windowCpuMs = long(11) ?: return null,
                windowUptimeMs = long(12) ?: return null,
                topEpisode = ThreadCpuStats.parseTop(parts[13]) ?: return null,
                topWindow = ThreadCpuStats.parseTop(parts[14]) ?: return null,
                state = parts[15],
            )
        }
    }
}

/** The persisted summaries of the last few processes (one per process), like [MemoryTelemetryRing]. */
internal object BackgroundCpuSummaryRing {
    const val Capacity = 4

    fun decode(encoded: String?): List<BackgroundCpuSummary> =
        encoded.orEmpty().split(';').mapNotNull(BackgroundCpuSummary::decode)

    fun encode(summaries: List<BackgroundCpuSummary>): String = summaries.joinToString(";") { it.encode() }

    fun merge(others: List<BackgroundCpuSummary>, current: BackgroundCpuSummary): List<BackgroundCpuSummary> =
        (others.filterNot { it.pid == current.pid && it.processStartMillis == current.processStartMillis } + current)
            .sortedBy { it.processStartMillis }
            .takeLast(Capacity)

    /** The summary of the process that exited: same pid, started and sampled no later than the exit, latest start. */
    fun match(summaries: List<BackgroundCpuSummary>, pid: Int, exitTimestampMillis: Long): BackgroundCpuSummary? =
        summaries
            .filter { it.pid == pid && it.processStartMillis <= exitTimestampMillis && it.lastSampleAtMillis <= exitTimestampMillis }
            .maxByOrNull { it.processStartMillis }
}

/** Ticket metadata for an exit's matched background CPU summary (`crash_bg_cpu_*`); only `crash_bg_cpu_sample=none` when none. */
internal fun backgroundCpuExtras(summary: BackgroundCpuSummary?, exitTimestampMillis: Long): Map<String, Any?> {
    if (summary == null) return mapOf("crash_bg_cpu_sample" to "none")
    return mapOf(
        "crash_bg_cpu_sample" to "matched",
        "crash_bg_cpu_state" to summary.state,
        "crash_bg_cpu_start" to summary.episodeStart,
        "crash_bg_cpu_samples" to summary.samples,
        "crash_bg_cpu_cached_samples" to summary.cachedSamples,
        "crash_bg_cpu_importance" to summary.lastImportance,
        "crash_bg_cpu_episode_ms" to summary.episodeCpuMs,
        "crash_bg_cpu_episode_uptime_ms" to summary.episodeUptimeMs,
        "crash_bg_cpu_window_ms" to summary.windowCpuMs,
        "crash_bg_cpu_window_uptime_ms" to summary.windowUptimeMs,
        "crash_bg_cpu_sample_age_ms" to exitTimestampMillis - summary.lastSampleAtMillis,
        "crash_bg_cpu_top" to ThreadCpuStats.format(summary.topEpisode),
        "crash_bg_cpu_window_top" to ThreadCpuStats.format(summary.topWindow),
    )
}

/** One message line for an exit's background CPU summary; null when none. */
internal fun backgroundCpuMessageLine(summary: BackgroundCpuSummary?): String? =
    summary?.let {
        "background CPU ${it.episodeCpuMs}ms in ${it.episodeUptimeMs / 1000}s " +
            "(${ThreadCpuStats.percent(it.episodeCpuMs, it.episodeUptimeMs)}%, last window " +
            "${ThreadCpuStats.percent(it.windowCpuMs, it.windowUptimeMs)}%, ${it.samples} samples, " +
            "${it.cachedSamples} cached), top ${ThreadCpuStats.format(it.topEpisode.take(3))}"
    }

/**
 * Per-thread CPU sampling while the app is in the background (#375).
 *
 * Seeker kills (`excessive_resource_usage`, `limit=2`) came 20-50 min after the app left the
 * foreground and ~18 min after it turned cached, with no clue which thread burned the CPU. While no
 * activity is started (and from a process start without UI), every [IntervalMillis] this reads
 * utime + stime of each `/proc/self/task/<tid>/stat` and of `/proc/self/stat`, and records the
 * threads that used the most CPU since the last sample: a log line in the local diagnostics log
 * (the one feedback bundles upload) and a persisted summary the next launch attaches to this
 * process's exit report ([backgroundCpuExtras]).
 *
 * Cheap on purpose: it runs on the memory telemetry thread with `Handler.postDelayed` (uptime: it
 * never wakes the device, takes no wakelock, and does not run while the process is frozen), reads
 * at most [MaxThreads] small proc files per sample, stops as soon as an activity starts, after
 * [MaxEpisodeMillis] in the background or after [MaxCachedSamples] samples taken while cached.
 * A line is logged for the first [VerboseCachedSamples] samples while cached, every [QuietLogEvery]th
 * sample otherwise, and whenever the window used at least [LoudWindowPercent] percent CPU (the
 * system's cached limit).
 */
internal object RaftBackgroundCpuSampler {
    private const val Tag = "RaftBackgroundCpu"
    private const val PreferencesName = "raft-background-cpu"
    private const val RingKey = "summary-ring"
    internal const val IntervalMillis = 60_000L
    internal const val MaxEpisodeMillis = 120 * 60_000L
    internal const val MaxCachedSamples = 90
    internal const val VerboseCachedSamples = 25
    internal const val MaxThreads = 512
    internal const val TopThreads = 5
    internal const val QuietLogEvery = 5
    internal const val LoudWindowPercent = 2

    private const val CachedImportance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED

    // Handler-thread state.
    private var handler: Handler? = null
    private var preferences: SharedPreferences? = null
    private var others: List<BackgroundCpuSummary> = emptyList()
    private var processStartMillis = -1L
    private var ticksPerSecond = 100L
    private var episode: Episode? = null

    private class Episode(
        val startedAtMillis: Long,
        val startedAtUptime: Long,
        val start: String,
        val baselineProcessTicks: Long,
        var lastProcessTicks: Long,
        var lastUptime: Long,
        var threads: Map<Int, ThreadCpuStat>,
        var samples: Int = 0,
        var cachedSamples: Int = 0,
        var top: List<ThreadCpuShare> = emptyList(),
        var summary: BackgroundCpuSummary? = null,
    )

    private val tick = Runnable { sample() }

    /**
     * Runs on the telemetry [handler] once, after [RaftMemoryTelemetry] loaded its ring. Starts an
     * episode at once: a process started without UI (push, sticky service) is in the background
     * from its first moment; the first activity start ends it.
     */
    fun install(context: Context, handler: Handler, processStartMillis: Long) {
        if (this.handler != null) return
        runCatching {
            this.handler = handler
            this.processStartMillis = processStartMillis
            ticksPerSecond = Os.sysconf(OsConstants._SC_CLK_TCK).takeIf { it > 0L } ?: 100L
            val prefs = context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
            preferences = prefs
            others = BackgroundCpuSummaryRing.decode(prefs.getString(RingKey, null))
                .filterNot { it.pid == Process.myPid() && it.processStartMillis == processStartMillis }
            startEpisode("process_start")
        }.onFailure { error -> log("warn", "bg_cpu_install_failed class=${error.javaClass.name}") }
    }

    /** The persisted summaries (any thread; the exit reporter reads them once per launch). */
    fun readSummaries(context: Context): List<BackgroundCpuSummary> =
        runCatching {
            BackgroundCpuSummaryRing.decode(
                context.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE).getString(RingKey, null),
            )
        }.getOrDefault(emptyList())

    /** Runs on the telemetry handler on every foreground change [RaftMemoryTelemetry] decides. */
    fun onForegroundChanged(foreground: Boolean) {
        if (handler == null) return
        if (foreground) stopEpisode("foreground") else startEpisode("background")
    }

    private fun startEpisode(start: String) {
        val handler = handler ?: return
        if (episode != null) return
        runCatching {
            val processTicks = readProcessTicks() ?: return
            episode =
                Episode(
                    startedAtMillis = System.currentTimeMillis(),
                    startedAtUptime = SystemClock.uptimeMillis(),
                    start = start,
                    baselineProcessTicks = processTicks,
                    lastProcessTicks = processTicks,
                    lastUptime = SystemClock.uptimeMillis(),
                    threads = readThreads().associateBy { it.tid },
                )
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, IntervalMillis)
        }
    }

    private fun stopEpisode(reason: String) {
        handler?.removeCallbacks(tick)
        val current = episode ?: return
        episode = null
        // An episode that never sampled has nothing to say (a short trip away from the app).
        val summary = current.summary ?: return
        persist(summary.copy(state = reason))
        log(
            "info",
            "bg_cpu_stop reason=$reason start=${current.start} samples=${current.samples} cachedSamples=${current.cachedSamples} " +
                "episodeCpuMs=${summary.episodeCpuMs} episodeUptimeMs=${summary.episodeUptimeMs} " +
                "episodePct=${ThreadCpuStats.percent(summary.episodeCpuMs, summary.episodeUptimeMs)} " +
                "top=${ThreadCpuStats.format(summary.topEpisode)}",
        )
    }

    private fun sample() {
        val current = episode ?: return
        runCatching {
            val nowUptime = SystemClock.uptimeMillis()
            val nowMillis = System.currentTimeMillis()
            val processTicks = readProcessTicks() ?: current.lastProcessTicks
            val threads = readThreads()
            val importance = readImportance()
            val cached = importance >= CachedImportance
            val windowTop = ThreadCpuStats.topByName(ThreadCpuStats.deltas(current.threads, threads), ticksPerSecond, TopThreads)
            val windowCpuMs = ThreadCpuStats.ticksToMs((processTicks - current.lastProcessTicks).coerceAtLeast(0L), ticksPerSecond)
            val windowUptimeMs = nowUptime - current.lastUptime
            current.samples += 1
            if (cached) current.cachedSamples += 1
            // Kept per name across the episode, a little wider than shown so a steady second thread is not lost.
            current.top = ThreadCpuStats.mergeTop(current.top, windowTop, TopThreads * 2)
            current.threads = threads.associateBy { it.tid }
            current.lastProcessTicks = processTicks
            current.lastUptime = nowUptime
            val summary =
                BackgroundCpuSummary(
                    pid = Process.myPid(),
                    processStartMillis = processStartMillis,
                    episodeStartMillis = current.startedAtMillis,
                    episodeStart = current.start,
                    lastSampleAtMillis = nowMillis,
                    samples = current.samples,
                    cachedSamples = current.cachedSamples,
                    lastImportance = importance,
                    episodeCpuMs =
                        ThreadCpuStats.ticksToMs((processTicks - current.baselineProcessTicks).coerceAtLeast(0L), ticksPerSecond),
                    episodeUptimeMs = nowUptime - current.startedAtUptime,
                    windowCpuMs = windowCpuMs,
                    windowUptimeMs = windowUptimeMs,
                    topEpisode = current.top.take(TopThreads),
                    topWindow = windowTop,
                    state = "sampling",
                )
            current.summary = summary
            persist(summary)
            val loud = windowUptimeMs > 0L && windowCpuMs * 100L >= windowUptimeMs * LoudWindowPercent
            if (loud || current.samples % QuietLogEvery == 1 || (cached && current.cachedSamples <= VerboseCachedSamples)) {
                log(
                    "info",
                    "bg_cpu_sample n=${current.samples} importance=$importance threads=${threads.size} " +
                        "sinceStartMs=${summary.episodeUptimeMs} windowMs=$windowUptimeMs windowCpuMs=$windowCpuMs " +
                        "windowPct=${ThreadCpuStats.percent(windowCpuMs, windowUptimeMs)} " +
                        "top=${ThreadCpuStats.format(windowTop)}",
                )
            }
        }.onFailure { error -> log("warn", "bg_cpu_sample_failed class=${error.javaClass.name}") }
        when {
            episode !== current -> Unit
            SystemClock.uptimeMillis() - current.startedAtUptime >= MaxEpisodeMillis -> stopEpisode("time_cap")
            current.cachedSamples >= MaxCachedSamples -> stopEpisode("cached_cap")
            else -> handler?.postDelayed(tick, IntervalMillis)
        }
    }

    private fun persist(summary: BackgroundCpuSummary) {
        val prefs = preferences ?: return
        runCatching {
            // apply: written off this thread within milliseconds; a kill between two samples
            // loses at most the newest one.
            prefs.edit().putString(RingKey, BackgroundCpuSummaryRing.encode(BackgroundCpuSummaryRing.merge(others, summary))).apply()
        }
    }

    private fun readProcessTicks(): Long? =
        runCatching { ThreadCpuStats.parse(File("/proc/self/stat").readText())?.ticks }.getOrNull()

    private fun readThreads(): List<ThreadCpuStat> {
        val tids = File("/proc/self/task").list() ?: return emptyList()
        return tids.asSequence()
            .take(MaxThreads)
            .mapNotNull { tid -> runCatching { ThreadCpuStats.parse(File("/proc/self/task/$tid/stat").readText()) }.getOrNull() }
            .toList()
    }

    private fun readImportance(): Int =
        runCatching {
            ActivityManager.RunningAppProcessInfo().also(ActivityManager::getMyMemoryState).importance
        }.getOrDefault(-1)

    private fun log(level: String, message: String) {
        RaftAndroidLocalDiagnostics.recordLog(level = level, tag = Tag, message = message)
    }
}
