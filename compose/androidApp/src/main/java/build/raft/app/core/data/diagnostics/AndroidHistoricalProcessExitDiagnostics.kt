package build.raft.app.core.data.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.InputStream

internal data class HistoricalProcessExitSnapshot(
    val timestampMillis: Long,
    val reasonCode: Int,
    val status: Int,
    val importance: Int,
    val pssKb: Long,
    val rssKb: Long,
    val traceAvailable: Boolean,
    val pid: Int = 0
)

internal fun newestEligibleHistoricalProcessExit(
    exits: Iterable<HistoricalProcessExitSnapshot>,
    packageInstalledAtMillis: Long,
    lastReportedAtMillis: Long
): HistoricalProcessExitSnapshot? {
    val cutoff = maxOf(packageInstalledAtMillis, lastReportedAtMillis)
    return exits.filter { it.timestampMillis > cutoff }.maxByOrNull { it.timestampMillis }
}

/**
 * [previousTelemetry] is the memory telemetry the exited process persisted ([RaftMemoryTelemetry],
 * matched by [MemoryTelemetryRing.match]); null appends nothing, a different pid says so.
 */
internal fun formatHistoricalProcessExit(
    snapshot: HistoricalProcessExitSnapshot,
    previousTelemetry: MemoryTelemetrySnapshot? = null
): String =
    "previous_process_exit " +
        "timestampMillis=${snapshot.timestampMillis} " +
        "reason=${historicalProcessExitReasonLabel(snapshot.reasonCode)} " +
        "reasonCode=${snapshot.reasonCode} " +
        "status=${snapshot.status} " +
        "importance=${snapshot.importance} " +
        "pssKb=${snapshot.pssKb} " +
        "rssKb=${snapshot.rssKb} " +
        "traceAvailable=${snapshot.traceAvailable}" +
        formatExitTelemetry(snapshot, previousTelemetry)

private fun formatExitTelemetry(
    snapshot: HistoricalProcessExitSnapshot,
    previousTelemetry: MemoryTelemetrySnapshot?
): String =
    when {
        previousTelemetry == null -> ""
        previousTelemetry.pid != snapshot.pid ->
            " pid=${snapshot.pid} telemetry=pid_mismatch telemetryPid=${previousTelemetry.pid}"
        else -> " pid=${snapshot.pid} telemetry=matched ${previousTelemetry.formatForExit(snapshot.timestampMillis)}"
    }

internal fun historicalProcessExitReasonLabel(reasonCode: Int): String =
    when (reasonCode) {
        ApplicationExitInfo.REASON_EXIT_SELF -> "exit_self"
        ApplicationExitInfo.REASON_SIGNALED -> "signaled"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low_memory"
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "crash_native"
        ApplicationExitInfo.REASON_ANR -> "anr"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "initialization_failure"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission_change"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "excessive_resource_usage"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "user_requested"
        ApplicationExitInfo.REASON_USER_STOPPED -> "user_stopped"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency_died"
        ApplicationExitInfo.REASON_OTHER -> "other"
        ApplicationExitInfo.REASON_FREEZER -> "freezer"
        ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "package_state_change"
        ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "package_updated"
        else -> "unknown"
    }

internal object AndroidHistoricalProcessExitDiagnostics {
    private const val Tag = "SlockAndroidProcessExit"
    private const val ProcessExitTraceMaxBytes = 512 * 1024
    private const val PreferencesName = "raft-process-exit-diagnostics"
    private const val LastReportedTimestampKey = "last-reported-timestamp-millis"
    private const val MaxHistoricalExits = 8
    private const val UnobservedExitTimestampMillis = -1L
    /** Also excluded from backup and device transfer (`backup_rules.xml`, `data_extraction_rules.xml`). */
    internal const val TraceDirName = "process_exit_stacks"
    /** Where versions before 1.44.0 kept the system's trace as it was, tombstones included. */
    private const val RawTraceDirName = "process_exit_traces"

    /**
     * Newest same-package process exit wall-clock timestamp (ms) observed by [recordLatest] on
     * API 30+, `0L` if queried and none existed, or `-1L` if not yet observed (or API < 30).
     * Populated off-main during `Application.onCreate` so first-frame warm-up can compute
     * recent-exit backoff without doing Binder IPC on the main thread.
     */
    @Volatile
    private var latestObservedExitTimestampMillis: Long = UnobservedExitTimestampMillis

    internal fun latestObservedExitTimestampMillis(): Long = latestObservedExitTimestampMillis

    /**
     * Populates [latestObservedExitTimestampMillis] via a single lightweight
     * `getHistoricalProcessExitReasons(..., maxNum = 1)` query on API 30+ if not yet observed.
     * Intended to run on a background thread during `Application.onCreate` ahead of SharedPreferences
     * I/O so first-frame WebView warm-up has the recent-exit timestamp ready without main-thread IPC.
     */
    internal fun observeLatestExitTimestamp(context: Context): Long {
        val cached = latestObservedExitTimestampMillis
        if (cached >= 0L) return cached
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return UnobservedExitTimestampMillis
        val appContext = context.applicationContext ?: context
        val queried =
            runCatching {
                val activityManager =
                    appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                        ?: return@runCatching 0L
                activityManager.getHistoricalProcessExitReasons(appContext.packageName, 0, 1)
                    .maxOfOrNull { it.timestamp }
                    ?: 0L
            }.getOrDefault(0L)
        if (latestObservedExitTimestampMillis < 0L) {
            latestObservedExitTimestampMillis = queried
        }
        return latestObservedExitTimestampMillis
    }

    internal fun resetObservedExitTimestampForTest() {
        latestObservedExitTimestampMillis = UnobservedExitTimestampMillis
    }

    fun recordLatest(context: Context, previousTelemetry: List<MemoryTelemetrySnapshot> = emptyList()) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        val appContext = context.applicationContext
        runCatching {
            val activityManager =
                appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return
            // Read exit history first (before disk cleanup / SharedPreferences) so
            // latestObservedExitTimestampMillis is available before Frame 1 warm-up runs.
            val historicalExits =
                activityManager.getHistoricalProcessExitReasons(
                    appContext.packageName,
                    0,
                    MaxHistoricalExits
                )
            val snapshots =
                historicalExits.map { exit ->
                    HistoricalProcessExitSnapshot(
                        timestampMillis = exit.timestamp,
                        reasonCode = exit.reason,
                        status = exit.status,
                        importance = exit.importance,
                        pssKb = exit.pss,
                        rssKb = exit.rss,
                        traceAvailable = false,
                        pid = exit.pid
                    )
                }
            latestObservedExitTimestampMillis =
                snapshots.maxByOrNull { it.timestampMillis }?.timestampMillis ?: 0L
            runCatching { deleteRawTraces(appContext.filesDir) }
            val packageInstalledAtMillis =
                appContext.packageManager.getPackageInfo(appContext.packageName, 0).lastUpdateTime
            val preferences = appContext.getSharedPreferences(PreferencesName, Context.MODE_PRIVATE)
            val lastReportedAtMillis = preferences.getLong(LastReportedTimestampKey, 0L)
            val latestMetadata =
                newestEligibleHistoricalProcessExit(
                    exits = snapshots,
                    packageInstalledAtMillis = packageInstalledAtMillis,
                    lastReportedAtMillis = lastReportedAtMillis
                )
            if (latestMetadata == null) {
                val newest = snapshots.maxByOrNull { it.timestampMillis }
                RaftAndroidLocalDiagnostics.recordLog(
                    level = "info",
                    tag = Tag,
                    message =
                        "previous_process_exit_not_reported " +
                            "records=${snapshots.size} " +
                            "newestTimestampMillis=${newest?.timestampMillis ?: -1L} " +
                            "newestReason=${newest?.let { historicalProcessExitReasonLabel(it.reasonCode) } ?: "none"} " +
                            "cutoff=${maxOf(packageInstalledAtMillis, lastReportedAtMillis)}"
                )
                return
            }
            val latestExit =
                historicalExits.first { exit ->
                    exit.timestamp == latestMetadata.timestampMillis &&
                        exit.reason == latestMetadata.reasonCode &&
                        exit.status == latestMetadata.status
                }
            val latest =
                latestMetadata.copy(
                    traceAvailable =
                        runCatching {
                            latestExit.traceInputStream?.use { true } ?: false
                        }.getOrDefault(false)
                )
            runCatching {
                persistLatestTrace(appContext, latestExit)
            }
            preferences.edit().putLong(LastReportedTimestampKey, latest.timestampMillis).apply()
            RaftAndroidLocalDiagnostics.recordLog(
                level = "warn",
                tag = Tag,
                message =
                    formatHistoricalProcessExit(
                        latest,
                        MemoryTelemetryRing.match(previousTelemetry, latest.pid, latest.timestampMillis)
                            ?: previousTelemetry.maxByOrNull { it.processStartMillis }
                    )
            )
        }.onFailure { error ->
            RaftAndroidLocalDiagnostics.recordLog(
                level = "warn",
                tag = Tag,
                message = "previous_process_exit_read_failed class=${error.javaClass.name}"
            )
        }
    }

    /**
     * Deletes the raw system traces earlier versions saved: this class's own, and the Hands SDK's next to
     * its unsent native crash records. The SDK (0.16.3) deletes its own only when it uploads, which
     * privacy mode can put off for good ([RaftHandsLaunchUploads]).
     */
    internal fun deleteRawTraces(filesDir: File) {
        File(filesDir, RawTraceDirName).deleteRecursively()
        handsNativeCrashDir(filesDir).listFiles { file -> file.name.endsWith(".exit-trace.txt") }?.forEach { it.delete() }
    }

    private fun persistLatestTrace(appContext: Context, latestExit: ApplicationExitInfo) {
        keepExitTrace(
            dir = File(appContext.filesDir, TraceDirName),
            exitTimestampMillis = latestExit.timestamp,
            reasonCode = latestExit.reason,
            status = latestExit.status,
        ) { latestExit.traceInputStream }
    }

    /**
     * Keeps what the system's trace of the newest exit says in [dir], for the logs a user sends with
     * feedback, in place of any earlier one. An ANR's trace is text (thread stacks) and is kept as it
     * is, up to a size. A native crash's is a tombstone, which also holds process memory: only its
     * parsed frames are kept ([readNativeCrashTrace]). No other exit has a trace.
     */
    internal fun keepExitTrace(
        dir: File,
        exitTimestampMillis: Long,
        reasonCode: Int,
        status: Int,
        open: () -> InputStream?,
    ) {
        val file = File(dir, "exit-$exitTimestampMillis.txt")
        when {
            isNativeCrashExit(reasonCode, status) -> {
                val text = readNativeCrashTrace(open).messageLines(maxFrames = Int.MAX_VALUE) ?: return
                clearTraces(dir)
                file.writeText(text)
            }
            reasonCode == ApplicationExitInfo.REASON_ANR -> {
                val input = open() ?: return
                clearTraces(dir)
                input.use { stream -> copyUpTo(ProcessExitTraceMaxBytes, stream, file) }
                if (file.length() == 0L) file.delete()
            }
        }
    }

    private fun clearTraces(dir: File) {
        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun copyUpTo(maxBytes: Int, input: InputStream, file: File) {
        val buffer = ByteArray(8192)
        var total = 0
        file.outputStream().buffered().use { out ->
            while (total < maxBytes) {
                val read = input.read(buffer, 0, minOf(buffer.size, maxBytes - total))
                if (read <= 0) break
                out.write(buffer, 0, read)
                total += read
            }
        }
    }

    internal fun traceFiles(context: Context): List<File> {
        val dir = File(context.applicationContext.filesDir, TraceDirName)
        return traceFilesIn(dir)
    }

    internal fun traceFilesIn(dir: File): List<File> {
        if (!dir.isDirectory) return emptyList()
        return dir.listFiles()?.filter { it.isFile && it.length() > 0L }?.sortedBy { it.name }
            ?: emptyList()
    }
}
