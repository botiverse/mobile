package build.raft.app.core.data.diagnostics

import android.app.ActivityManager
import android.app.Service
import android.os.Build
import android.os.Process
import android.os.SystemClock
import build.raft.app.RaftStrictMode
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * How far a process got through startup, kept on disk so the next launch can say it for an exit
 * the system recorded for that process (#wg-mobile-feedback:#250: foreground SIGKILLs with no trace,
 * where "killed while starting" and "killed while in use" could not be told apart), and so subsequent
 * launches can distinguish system restarts (sticky service / background wake) from user launches and
 * compute outage duration until UI recovery (#proj-mobile:#220).
 *
 * Phases, in order: [Phase.AttachBaseContext] → [Phase.ApplicationCreated] (end of
 * `Application.onCreate`) → [Phase.ActivityCreated] (first Activity `onCreate`) → [Phase.FirstFrame]
 * (the first window drew its page). Each phase is written synchronously on the calling thread: a
 * kill a few seconds after start must still leave it. The write is `write()` + `rename()` of one
 * line per process: it reaches the kernel before the call returns, so a SIGKILL of the process
 * cannot lose it (only a power loss could, which is not what this is for). No `fsync`, so a phase
 * costs one small file write, not a flash flush.
 *
 * One file per process (`<dir>/<pid>`), written only by that process, so processes of the app
 * never race on a shared file. [prune] keeps the newest [MaxRecords] by process start.
 */
internal object RaftStartupPhaseMarker {
    const val MaxRecords = 8
    const val DirName = "raft-startup-phases"

    enum class Phase(val label: String) {
        AttachBaseContext("attach_base_context"),
        ApplicationCreated("application_created"),
        ActivityCreated("activity_created"),
        FirstFrame("first_frame"),
        ;

        companion object {
            fun fromLabel(label: String): Phase? = entries.firstOrNull { it.label == label }
        }
    }

    @Volatile private var dir: File? = null
    @Volatile private var record: StartupPhaseRecord? = null

    /**
     * Foreground services noted before this process's record exists (a start before [start], or a
     * record that was never started): applied when the record is created, so none is lost. Guarded by
     * this object's lock.
     */
    private var pendingForegroundServices: List<String> = emptyList()

    private val asyncWriter: ExecutorService by lazy {
        Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "RaftStartupPhaseWriter").apply { isDaemon = true }
        }
    }

    /** The current process's in-memory record, or null before [start] (or below API 30). */
    fun current(): StartupPhaseRecord? = record

    /** From `Application.attachBaseContext`; [filesDir] is the base context's. Never throws. */
    fun start(filesDir: File?, processName: String) {
        // Exit records (ApplicationExitInfo) and their reporter exist from API 30 only.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        runCatching {
            val target = File(filesDir ?: return, DirName)
            val nowWall = System.currentTimeMillis()
            val startWall =
                nowWall - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
            startInternal(
                targetDir = target,
                pid = Process.myPid(),
                processStartMillis = startWall,
                processName = processName,
                nowMillis = nowWall,
                startImportance = readOwnImportance(),
            )
        }
    }

    /**
     * This process's importance now ([ActivityManager.getMyMemoryState]), as Sentry's
     * `ContextUtils.isForegroundImportance` and Firebase Performance's `AppStartCause` read it at
     * startup: `IMPORTANCE_FOREGROUND` (100) when the system started the process to show an Activity.
     * -1 when it cannot be read.
     */
    private fun readOwnImportance(): Int =
        runCatching {
            val info = ActivityManager.RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(info)
            info.importance
        }.getOrDefault(-1)

    @Synchronized
    internal fun startForTest(
        filesDir: File,
        pid: Int,
        processStartMillis: Long,
        processName: String,
        nowMillis: Long,
        startImportance: Int = -1,
    ) {
        startInternal(
            targetDir = File(filesDir, DirName),
            pid = pid,
            processStartMillis = processStartMillis,
            processName = processName,
            nowMillis = nowMillis,
            startImportance = startImportance,
        )
    }

    @Synchronized
    internal fun resetForTest() {
        dir = null
        record = null
        pendingForegroundServices = emptyList()
    }

    internal fun flushPendingWritesForTest() {
        runCatching { asyncWriter.submit {}.get(5, TimeUnit.SECONDS) }
    }

    @Synchronized
    private fun startInternal(
        targetDir: File,
        pid: Int,
        processStartMillis: Long,
        processName: String,
        nowMillis: Long,
        startImportance: Int,
    ) {
        dir = targetDir
        record =
            StartupPhaseRecord(
                pid = pid,
                processStartMillis = processStartMillis,
                processName = processName,
                phase = Phase.AttachBaseContext,
                phaseAtMillis = nowMillis,
                startImportance = startImportance,
                foregroundServices = pendingForegroundServices,
            )
        pendingForegroundServices = emptyList()
        writeLocked()
    }

    /** Records [phase] when it is further than the one already written. Never throws. */
    fun reached(
        phase: Phase,
        nowMillis: Long = System.currentTimeMillis(),
        elapsedSinceProcessStartMillis: Long = defaultElapsedSinceProcessStartMillis(phase),
    ) {
        runCatching {
            updateLocked { current -> current.advanceTo(phase, nowMillis, elapsedSinceProcessStartMillis) }
        }
    }

    private fun defaultElapsedSinceProcessStartMillis(phase: Phase): Long {
        if (phase != Phase.ActivityCreated && phase != Phase.FirstFrame) return -1L
        return runCatching {
            (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime()).coerceAtLeast(0L)
        }.getOrDefault(-1L)
    }

    /**
     * Marks this process as having entered `RaftBackgroundConnectionService`'s sticky-restart
     * stop path (`intent == null`). Updates the in-memory record synchronously and persists the
     * latest record on a single-thread background writer so `Service.onStartCommand` performs zero
     * main-thread disk I/O. Never throws.
     */
    fun markStickyServiceRestart() {
        runCatching {
            val changed = markStickyInMemoryLocked()
            if (changed) {
                asyncWriter.execute { runCatching { writeCurrentSynchronized() } }
            }
        }
    }

    /**
     * Records why the system started this process ([RaftProcessStartInfo], Android 15+): in memory at
     * once, on disk on the background writer. A later call (the start completed) replaces it. Never throws.
     */
    fun recordStartFacts(facts: ProcessStartFacts) {
        runCatching {
            val changed = recordStartInMemoryLocked(facts)
            if (changed) {
                asyncWriter.execute { runCatching { writeCurrentSynchronized() } }
            }
        }
    }

    /**
     * Records that this app's own foreground service [serviceName] (class simple name) is running with
     * [foregroundServiceType] ([android.content.pm.ServiceInfo] `FOREGROUND_SERVICE_TYPE_*` bits), so
     * an exit at importance 125 can name what held the process (#wg-mobile-feedback:#383). In memory at
     * once, on disk on the background writer (no main-thread disk I/O from `Service.onStartCommand`).
     * Only the class name and the type: never the intent or its extras. Never throws.
     */
    fun foregroundServiceStarted(serviceName: String, foregroundServiceType: Int) {
        runCatching {
            val entry = foregroundServiceEntry(serviceName, foregroundServiceType)
            val changed =
                updateForegroundServicesInMemoryLocked { services ->
                    services.filterNot { it.substringBefore(':') == entry.substringBefore(':') } + entry
                }
            if (changed) asyncWriter.execute { runCatching { writeCurrentSynchronized() } }
        }
    }

    /** [foregroundServiceStarted] for [service] right after its `startForeground` succeeded: its class and current type. */
    fun foregroundServiceStarted(service: Service) {
        runCatching {
            val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) service.foregroundServiceType else 0
            foregroundServiceStarted(service.javaClass.simpleName, type)
        }
    }

    /** [foregroundServiceStopped] for [service] (`stopForeground`, or `onDestroy`). */
    fun foregroundServiceStopped(service: Service) {
        runCatching { foregroundServiceStopped(service.javaClass.simpleName) }
    }

    /** Records that [serviceName] left the foreground (stopped or destroyed). Never throws. */
    fun foregroundServiceStopped(serviceName: String) {
        runCatching {
            val name = foregroundServiceEntry(serviceName, 0).substringBefore(':')
            val changed = updateForegroundServicesInMemoryLocked { services -> services.filterNot { it.substringBefore(':') == name } }
            if (changed) asyncWriter.execute { runCatching { writeCurrentSynchronized() } }
        }
    }

    @Synchronized
    private fun updateForegroundServicesInMemoryLocked(transform: (List<String>) -> List<String>): Boolean {
        val current = record
        if (current == null) {
            // No record yet: keep it for when the record is created (nothing to write now).
            pendingForegroundServices = transform(pendingForegroundServices)
            return false
        }
        val next = transform(current.foregroundServices)
        if (next == current.foregroundServices) return false
        record = current.copy(foregroundServices = next)
        return true
    }

    /** The single background writer thread, also used to read this process's start info off the main thread. */
    val backgroundExecutor: Executor get() = asyncWriter

    @Synchronized
    private fun recordStartInMemoryLocked(facts: ProcessStartFacts): Boolean {
        val current = record ?: return false
        if (current.start == facts) return false
        record = current.copy(start = facts)
        return true
    }

    @Synchronized
    private fun markStickyInMemoryLocked(): Boolean {
        val current = record ?: return false
        if (current.stickyServiceRestart) return false
        record = current.copy(stickyServiceRestart = true)
        return true
    }

    @Synchronized
    private fun writeCurrentSynchronized() {
        writeLocked()
    }

    @Synchronized
    private fun updateLocked(transform: (StartupPhaseRecord) -> StartupPhaseRecord?) {
        val current = record ?: return
        val next = transform(current) ?: return
        record = next
        writeLocked()
    }

    private fun writeLocked() {
        val target = dir ?: return
        val current = record ?: return
        RaftStrictMode.allowDiskWrites {
            if (!target.isDirectory && !target.mkdirs()) return@allowDiskWrites
            val tmp = File(target, "${current.pid}.tmp")
            FileOutputStream(tmp).use { it.write(current.encode().toByteArray(Charsets.UTF_8)) }
            tmp.renameTo(File(target, current.pid.toString()))
        }
    }

    /** All records on disk (unreadable ones skipped). Off the main thread. */
    fun readAll(filesDir: File): List<StartupPhaseRecord> {
        val target = File(filesDir, DirName)
        val files = target.listFiles { file -> file.isFile && !file.name.endsWith(".tmp") } ?: return emptyList()
        return files.mapNotNull { file -> runCatching { StartupPhaseRecord.decode(file.readText()) }.getOrNull() }
    }

    /** Deletes all but the newest [keep] records (by process start). Off the main thread. */
    fun prune(filesDir: File, keep: Int = MaxRecords, selfPid: Int = Process.myPid()) {
        val target = File(filesDir, DirName)
        val files = target.listFiles() ?: return
        files.filter { it.name.endsWith(".tmp") && it.name.removeSuffix(".tmp") != selfPid.toString() }
            .forEach { it.delete() }
        val records = files.filter { !it.name.endsWith(".tmp") }
            .map { it to runCatching { StartupPhaseRecord.decode(it.readText()) }.getOrNull() }
        val keepNames =
            newestStartupRecords(records.mapNotNull { it.second }, keep)
                .map { it.pid.toString() }
                .toSet() + selfPid.toString()
        records.filter { (file, _) -> file.name !in keepNames }.forEach { (file, _) -> file.delete() }
    }
}

/** One process's startup progress. Wall-clock millis (comparable with exit timestamps). */
internal data class StartupPhaseRecord(
    val pid: Int,
    val processStartMillis: Long,
    val processName: String,
    val phase: RaftStartupPhaseMarker.Phase,
    val phaseAtMillis: Long,
    /** Wall-clock time of the first [RaftStartupPhaseMarker.Phase.ActivityCreated] in this process; -1 when none. */
    val firstActivityAtMillis: Long = -1L,
    /** Monotonic elapsed millis from process start to first [RaftStartupPhaseMarker.Phase.ActivityCreated]; -1 when unknown. */
    val firstActivityAfterStartMs: Long = -1L,
    /** True when this process hit the sticky-service restart stop path (`intent == null`). */
    val stickyServiceRestart: Boolean = false,
    /** Why the system started this process (Android 15+, [RaftProcessStartInfo]); null when not recorded. */
    val start: ProcessStartFacts? = null,
    /**
     * This process's importance read in `Application.attachBaseContext` (all API levels this record
     * exists on); -1 when not read (records written before format v5, or the read failed).
     */
    val startImportance: Int = -1,
    /** Monotonic elapsed millis from process start to [RaftStartupPhaseMarker.Phase.FirstFrame]; -1 when none. */
    val firstFrameAfterStartMs: Long = -1L,
    /**
     * This app's own foreground services running when the record was last written, as
     * `SimpleName:type` ([foregroundServiceEntry]); empty when none (or written before format v6).
     */
    val foregroundServices: List<String> = emptyList(),
) {
    /**
     * Advances to [nextPhase] when it is strictly further than [phase]; returns null otherwise.
     * [firstActivityAtMillis] and [firstActivityAfterStartMs] are captured once on the first
     * [RaftStartupPhaseMarker.Phase.ActivityCreated] and never overwritten by later phases
     * (including [RaftStartupPhaseMarker.Phase.FirstFrame]).
     */
    fun advanceTo(
        nextPhase: RaftStartupPhaseMarker.Phase,
        nowMillis: Long,
        elapsedSinceProcessStartMillis: Long = -1L,
    ): StartupPhaseRecord? {
        if (nextPhase.ordinal <= phase.ordinal) return null
        val capturingFirstActivity =
            nextPhase == RaftStartupPhaseMarker.Phase.ActivityCreated && firstActivityAtMillis < 0L
        val activityAt = if (capturingFirstActivity) nowMillis else firstActivityAtMillis
        val activityOffset =
            if (capturingFirstActivity && firstActivityAfterStartMs < 0L && elapsedSinceProcessStartMillis >= 0L) {
                elapsedSinceProcessStartMillis
            } else {
                firstActivityAfterStartMs
            }
        val frameOffset =
            if (nextPhase == RaftStartupPhaseMarker.Phase.FirstFrame && firstFrameAfterStartMs < 0L) {
                elapsedSinceProcessStartMillis.coerceAtLeast(-1L)
            } else {
                firstFrameAfterStartMs
            }
        return copy(
            phase = nextPhase,
            phaseAtMillis = nowMillis,
            firstActivityAtMillis = activityAt,
            firstActivityAfterStartMs = activityOffset,
            firstFrameAfterStartMs = frameOffset,
        )
    }

    /**
     * `6|pid|start|phase|phaseAt|firstActivityAt|firstActivityAfterStartMs|sticky|` +
     * `startImportance|firstFrameAfterStartMs|` +
     * `startReason|startType|startupState|forceStopped|startComponent|foregroundServices|processName`
     * (start fields empty when not recorded; foreground services comma separated, empty when none;
     * process name last: it may contain anything but a newline, including `|`).
     */
    fun encode(): String =
        "6|$pid|$processStartMillis|${phase.label}|$phaseAtMillis|$firstActivityAtMillis|" +
            "$firstActivityAfterStartMs|${if (stickyServiceRestart) 1 else 0}|" +
            "$startImportance|$firstFrameAfterStartMs|" +
            "${start?.encode() ?: EmptyStartFields}|" +
            "${foregroundServices.joinToString(",") { it.replace(Regex("[|,\n]"), "_") }}|" +
            processName.replace('\n', ' ')

    companion object {
        fun decode(text: String): StartupPhaseRecord? {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return null
            val version = trimmed.substringBefore('|', "")
            return when (version) {
                "1" -> {
                    val parts = trimmed.split('|', limit = 6)
                    if (parts.size != 6) return null
                    StartupPhaseRecord(
                        pid = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null,
                        processStartMillis = parts[2].toLongOrNull() ?: return null,
                        phase = RaftStartupPhaseMarker.Phase.fromLabel(parts[3]) ?: return null,
                        phaseAtMillis = parts[4].toLongOrNull() ?: return null,
                        processName = parts[5],
                    )
                }
                "2" -> {
                    val parts = trimmed.split('|', limit = 8)
                    if (parts.size != 8) return null
                    val sticky =
                        when (parts[6]) {
                            "0" -> false
                            "1" -> true
                            else -> return null
                        }
                    StartupPhaseRecord(
                        pid = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null,
                        processStartMillis = parts[2].toLongOrNull() ?: return null,
                        phase = RaftStartupPhaseMarker.Phase.fromLabel(parts[3]) ?: return null,
                        phaseAtMillis = parts[4].toLongOrNull() ?: return null,
                        firstActivityAtMillis = parts[5].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        stickyServiceRestart = sticky,
                        processName = parts[7],
                    )
                }
                "3" -> {
                    val parts = trimmed.split('|', limit = 9)
                    if (parts.size != 9) return null
                    val sticky =
                        when (parts[7]) {
                            "0" -> false
                            "1" -> true
                            else -> return null
                        }
                    StartupPhaseRecord(
                        pid = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null,
                        processStartMillis = parts[2].toLongOrNull() ?: return null,
                        phase = RaftStartupPhaseMarker.Phase.fromLabel(parts[3]) ?: return null,
                        phaseAtMillis = parts[4].toLongOrNull() ?: return null,
                        firstActivityAtMillis = parts[5].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        firstActivityAfterStartMs = parts[6].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        stickyServiceRestart = sticky,
                        processName = parts[8],
                    )
                }
                "4" -> {
                    val parts = trimmed.split('|', limit = 14)
                    if (parts.size != 14) return null
                    val sticky =
                        when (parts[7]) {
                            "0" -> false
                            "1" -> true
                            else -> return null
                        }
                    StartupPhaseRecord(
                        pid = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null,
                        processStartMillis = parts[2].toLongOrNull() ?: return null,
                        phase = RaftStartupPhaseMarker.Phase.fromLabel(parts[3]) ?: return null,
                        phaseAtMillis = parts[4].toLongOrNull() ?: return null,
                        firstActivityAtMillis = parts[5].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        firstActivityAfterStartMs = parts[6].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        stickyServiceRestart = sticky,
                        start = ProcessStartFacts.decode(parts.subList(8, 13)),
                        processName = parts[13],
                    )
                }
                "5" -> {
                    val parts = trimmed.split('|', limit = 16)
                    if (parts.size != 16) return null
                    val sticky =
                        when (parts[7]) {
                            "0" -> false
                            "1" -> true
                            else -> return null
                        }
                    StartupPhaseRecord(
                        pid = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null,
                        processStartMillis = parts[2].toLongOrNull() ?: return null,
                        phase = RaftStartupPhaseMarker.Phase.fromLabel(parts[3]) ?: return null,
                        phaseAtMillis = parts[4].toLongOrNull() ?: return null,
                        firstActivityAtMillis = parts[5].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        firstActivityAfterStartMs = parts[6].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        stickyServiceRestart = sticky,
                        startImportance = parts[8].toIntOrNull()?.takeIf { it >= -1 } ?: return null,
                        firstFrameAfterStartMs = parts[9].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        start = ProcessStartFacts.decode(parts.subList(10, 15)),
                        processName = parts[15],
                    )
                }
                "6" -> {
                    val parts = trimmed.split('|', limit = 17)
                    if (parts.size != 17) return null
                    val sticky =
                        when (parts[7]) {
                            "0" -> false
                            "1" -> true
                            else -> return null
                        }
                    StartupPhaseRecord(
                        pid = parts[1].toIntOrNull()?.takeIf { it > 0 } ?: return null,
                        processStartMillis = parts[2].toLongOrNull() ?: return null,
                        phase = RaftStartupPhaseMarker.Phase.fromLabel(parts[3]) ?: return null,
                        phaseAtMillis = parts[4].toLongOrNull() ?: return null,
                        firstActivityAtMillis = parts[5].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        firstActivityAfterStartMs = parts[6].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        stickyServiceRestart = sticky,
                        startImportance = parts[8].toIntOrNull()?.takeIf { it >= -1 } ?: return null,
                        firstFrameAfterStartMs = parts[9].toLongOrNull()?.takeIf { it >= -1L } ?: return null,
                        start = ProcessStartFacts.decode(parts.subList(10, 15)),
                        foregroundServices = parts[15].split(',').filter(String::isNotEmpty),
                        processName = parts[16],
                    )
                }
                else -> null
            }
        }

        /** The five start fields of a record whose start info was not recorded. */
        private const val EmptyStartFields = "||||"
    }
}

/**
 * One running foreground service as the startup record keeps it: `SimpleName:type`, the class's
 * simple name (a fully qualified name is cut to its last segment) and [foregroundServiceTypeLabel].
 */
internal fun foregroundServiceEntry(serviceName: String, foregroundServiceType: Int): String {
    val simple = serviceName.substringAfterLast('.').replace(Regex("[^A-Za-z0-9_\$]"), "_").take(80)
    return "$simple:${foregroundServiceTypeLabel(foregroundServiceType)}"
}

/**
 * [android.content.pm.ServiceInfo] `FOREGROUND_SERVICE_TYPE_*` bits as the manifest spells them
 * (`remoteMessaging`, `dataSync`, `microphone`, ...), joined with `+`; `none` for 0 (a
 * `startForeground` without a type, below Android 10/14).
 */
internal fun foregroundServiceTypeLabel(type: Int): String {
    if (type == 0) return "none"
    val labels = mutableListOf<String>()
    var rest = type
    for ((bit, label) in ForegroundServiceTypeLabels) {
        if (rest and bit != 0) {
            labels += label
            rest = rest and bit.inv()
        }
    }
    if (rest != 0) labels += "0x" + Integer.toHexString(rest)
    return labels.joinToString("+")
}

// The values of ServiceInfo.FOREGROUND_SERVICE_TYPE_*, kept literal so the labels need no API-level checks.
private val ForegroundServiceTypeLabels =
    listOf(
        0x1 to "dataSync",
        0x2 to "mediaPlayback",
        0x4 to "phoneCall",
        0x8 to "location",
        0x10 to "connectedDevice",
        0x20 to "mediaProjection",
        0x40 to "camera",
        0x80 to "microphone",
        0x100 to "health",
        0x200 to "remoteMessaging",
        0x400 to "systemExempted",
        0x800 to "shortService",
        0x1000 to "fileManagement",
        0x2000 to "mediaProcessing",
        0x40000000 to "specialUse",
    )

/** The newest [keep] records by process start (ties: higher pid first). */
internal fun newestStartupRecords(records: List<StartupPhaseRecord>, keep: Int): List<StartupPhaseRecord> =
    records.sortedWith(compareByDescending<StartupPhaseRecord> { it.processStartMillis }.thenByDescending { it.pid })
        .take(keep.coerceAtLeast(0))

/**
 * The record of the process an exit belongs to: same pid, started at or before the exit, and the
 * newest such one (a pid can be reused by a later process). Null when none matches.
 */
internal fun startupRecordForExit(
    records: List<StartupPhaseRecord>,
    pid: Int,
    exitTimestampMillis: Long,
): StartupPhaseRecord? =
    records.filter { it.pid == pid && it.processStartMillis <= exitTimestampMillis }
        .maxByOrNull { it.processStartMillis }
