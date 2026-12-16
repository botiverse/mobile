package build.raft.app.core.data.diagnostics

import android.app.ActivityManager
import android.app.ApplicationStartInfo
import android.content.Context
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import java.util.concurrent.Executor

/**
 * Why the system started this process (Android 15+, [ApplicationStartInfo]), kept in this process's
 * startup record ([RaftStartupPhaseMarker]) so the next launch's exit report can say what started a
 * process that was then killed (#wg-mobile-feedback:#382: processes the system starts in the
 * background and kills within seconds, with no Activity).
 *
 * System facts only. [component] is the class name of this app's own component the system started
 * (a service, receiver or provider, or the Activity); the start intent's action, data and extras are
 * never read, since a deep link or share carries user content.
 */
internal data class ProcessStartFacts(
    /** [startReasonLabel] of [ApplicationStartInfo.getReason], e.g. `push`, `service`, `launcher`. */
    val reason: String,
    /** [startTypeLabel] of [ApplicationStartInfo.getStartType]: `cold`, `warm`, `hot` or `unset`. */
    val startType: String,
    /** [startupStateLabel] of [ApplicationStartInfo.getStartupState]: `started`, `error` or `first_frame_drawn`. */
    val startupState: String,
    /** [ApplicationStartInfo.wasForceStopped]: the app was force-stopped before this start. */
    val wasForceStopped: Boolean,
    /** The started component's class name when it belongs to this app's package or its libraries; null otherwise. */
    val component: String? = null,
) {
    /** `reason|type|state|forced|component` (component last; never contains `|`). */
    fun encode(): String =
        listOf(reason, startType, startupState, if (wasForceStopped) "1" else "0", component.orEmpty())
            .joinToString("|") { it.replace('|', '_').replace('\n', ' ') }

    companion object {
        /** Parses [encode]'s five fields; null when the start info was not recorded or is malformed. */
        fun decode(parts: List<String>): ProcessStartFacts? {
            if (parts.size != 5) return null
            val (reason, type, state, forced, component) = parts
            if (reason.isEmpty()) return null
            return ProcessStartFacts(
                reason = reason,
                startType = type,
                startupState = state,
                wasForceStopped =
                    when (forced) {
                        "0" -> false
                        "1" -> true
                        else -> return null
                    },
                component = component.ifEmpty { null },
            )
        }
    }
}

/** [ApplicationStartInfo.getReason] as a stable label (the constant's name, lower case). */
internal fun startReasonLabel(reason: Int): String =
    when (reason) {
        ApplicationStartInfo.START_REASON_ALARM -> "alarm"
        ApplicationStartInfo.START_REASON_BACKUP -> "backup"
        ApplicationStartInfo.START_REASON_BOOT_COMPLETE -> "boot_complete"
        ApplicationStartInfo.START_REASON_BROADCAST -> "broadcast"
        ApplicationStartInfo.START_REASON_CONTENT_PROVIDER -> "content_provider"
        ApplicationStartInfo.START_REASON_JOB -> "job"
        ApplicationStartInfo.START_REASON_LAUNCHER -> "launcher"
        ApplicationStartInfo.START_REASON_LAUNCHER_RECENTS -> "launcher_recents"
        ApplicationStartInfo.START_REASON_OTHER -> "other"
        ApplicationStartInfo.START_REASON_PUSH -> "push"
        ApplicationStartInfo.START_REASON_SERVICE -> "service"
        ApplicationStartInfo.START_REASON_START_ACTIVITY -> "start_activity"
        else -> "unknown_$reason"
    }

/** [ApplicationStartInfo.getStartType] as a label. */
internal fun startTypeLabel(type: Int): String =
    when (type) {
        ApplicationStartInfo.START_TYPE_UNSET -> "unset"
        ApplicationStartInfo.START_TYPE_COLD -> "cold"
        ApplicationStartInfo.START_TYPE_WARM -> "warm"
        ApplicationStartInfo.START_TYPE_HOT -> "hot"
        else -> "unknown_$type"
    }

/** [ApplicationStartInfo.getStartupState] as a label. */
internal fun startupStateLabel(state: Int): String =
    when (state) {
        ApplicationStartInfo.STARTUP_STATE_STARTED -> "started"
        ApplicationStartInfo.STARTUP_STATE_ERROR -> "error"
        ApplicationStartInfo.STARTUP_STATE_FIRST_FRAME_DRAWN -> "first_frame_drawn"
        else -> "unknown_$state"
    }

/**
 * The started component's class name, only when the component is this app's: the component's package
 * is the app's for its own classes and for the library components its manifest declares (Firebase,
 * AndroidX), which are reported with their library class name. Another package's component gives null.
 */
internal fun startComponentLabel(componentPackage: String?, componentClass: String?, ownPackage: String): String? {
    if (componentPackage.isNullOrEmpty() || componentClass.isNullOrEmpty()) return null
    if (componentPackage != ownPackage) return null
    return componentClass.take(MaxStartComponentChars)
}

private const val MaxStartComponentChars = 160

/** Reads this process's [ApplicationStartInfo] into its startup record. */
internal object RaftProcessStartInfo {
    private const val Tag = "RaftProcessStartInfo"

    /** The start records asked for; the current process's is normally the newest. */
    private const val MaxStartsQueried = 4

    /**
     * Android 15+ only, never throws. Runs on [executor] (the startup marker's writer thread): the
     * system call is a binder transaction, kept off the main thread. Records the start as the system
     * saw it now, then again when the system reports this start complete, so the startup state moves
     * from `started` to `first_frame_drawn` (or `error`) in the record if the process lives that long.
     */
    fun capture(context: Context, executor: Executor) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val appContext = context.applicationContext ?: context
        runCatching {
            executor.execute {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    runCatching { captureNow(appContext, executor) }
                }
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun captureNow(context: Context, executor: Executor) {
        val activityManager = context.getSystemService(ActivityManager::class.java) ?: return
        val pid = Process.myPid()
        val own =
            activityManager.getHistoricalProcessStartReasons(MaxStartsQueried)
                .firstOrNull { it.pid == pid }
        if (own == null) {
            RaftAndroidLocalDiagnostics.recordLog("info", Tag, "process_start_info none pid=$pid")
            return
        }
        record(context, own, "read")
        activityManager.addApplicationStartInfoCompletionListener(executor) { completed ->
            runCatching { if (completed.pid == pid) record(context, completed, "complete") }
        }
    }

    /** How many history entries the exit report reads (the system keeps a bounded number per package). */
    private const val MaxStartsForBackfill = 32

    /**
     * The system's start history for this package, for [backfillStartInfo]; null below Android 15 or
     * when the call fails. A binder call: off the main thread.
     */
    fun readHistory(context: Context): List<HistoricalProcessStart>? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return null
        return runCatching {
            val activityManager = context.getSystemService(ActivityManager::class.java) ?: return null
            activityManager.getHistoricalProcessStartReasons(MaxStartsForBackfill)
                .map { it.toHistoricalStart(context.packageName) }
        }.getOrNull()
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun ApplicationStartInfo.toHistoricalStart(ownPackage: String): HistoricalProcessStart =
        HistoricalProcessStart(
            pid = pid,
            realUid = realUid,
            packageUid = packageUid,
            processName = processName.orEmpty(),
            // System timestamps only: an app may add its own from START_TIMESTAMP_RESERVED_RANGE_DEVELOPER_START on.
            startTimestampNanos =
                runCatching {
                    startupTimestamps
                        .filterKeys { it < ApplicationStartInfo.START_TIMESTAMP_RESERVED_RANGE_DEVELOPER_START }
                        .values
                        .filter { it > 0L }
                        .minOrNull()
                }.getOrNull(),
            facts = toFacts(ownPackage),
        )

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun record(context: Context, info: ApplicationStartInfo, stage: String) {
        val facts = info.toFacts(context.packageName)
        RaftStartupPhaseMarker.recordStartFacts(facts)
        RaftAndroidLocalDiagnostics.recordLog(
            "info",
            Tag,
            "process_start_info stage=$stage reason=${facts.reason} type=${facts.startType} " +
                "state=${facts.startupState} force_stopped=${facts.wasForceStopped} " +
                "component=${facts.component ?: "none"}",
        )
    }

    @RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun ApplicationStartInfo.toFacts(ownPackage: String): ProcessStartFacts {
        // Only the component is read from the start intent: never its action, data or extras.
        val component = runCatching { intent?.component }.getOrNull()
        return ProcessStartFacts(
            reason = startReasonLabel(reason),
            startType = startTypeLabel(startType),
            startupState = startupStateLabel(startupState),
            wasForceStopped = runCatching { wasForceStopped() }.getOrDefault(false),
            component = startComponentLabel(component?.packageName, component?.className, ownPackage),
        )
    }
}

/**
 * One entry of [ActivityManager.getHistoricalProcessStartReasons] as the exit report uses it to
 * backfill the start of a process that died before it wrote its own startup record
 * (#wg-mobile-feedback:#383: Huawei importance-100 SIGKILLs right after fork, before
 * `Application.attachBaseContext`).
 */
internal data class HistoricalProcessStart(
    val pid: Int,
    /** [ApplicationStartInfo.getRealUid]; null when unavailable. */
    val realUid: Int?,
    /** [ApplicationStartInfo.getPackageUid]; null when unavailable. */
    val packageUid: Int?,
    /** [ApplicationStartInfo.getProcessName]; "" when the system gave none. */
    val processName: String,
    /**
     * The earliest system timestamp in [ApplicationStartInfo.getStartupTimestamps], in nanoseconds
     * since this boot; null when the record carries none (it then cannot be placed and is never used).
     * Its clock is not known: AOSP writes the Activity launch and fork timestamps from
     * `SystemClock.uptimeNanos()` (deep sleep not counted) and the service / broadcast / provider
     * launch timestamps from `SystemClock.elapsedRealtimeNanos()` ([StartHistoryClock.latestWallMillisOf]).
     */
    val startTimestampNanos: Long?,
    val facts: ProcessStartFacts,
)

/**
 * The wall clock and the boot-relative clocks read together. [wallMillis] - [elapsedMillis] is the
 * wall-clock time of the boot; it stays the same within a boot unless the wall clock was changed.
 */
internal data class ClockAnchor(
    val wallMillis: Long,
    val elapsedMillis: Long,
    /** `Settings.Global.BOOT_COUNT` when this anchor was saved; null on older persisted anchors. */
    val bootCount: Int? = null,
) {
    val bootWallMillis: Long get() = wallMillis - elapsedMillis
}

/**
 * The device clocks when the start history was read, and [previousAnchor], the clocks an earlier
 * launch recorded ([AndroidSystemKillReporter]), to check the wall clock was not changed since.
 */
internal data class StartHistoryClock(
    val nowWallMillis: Long,
    val nowElapsedMillis: Long,
    /** `SystemClock.uptimeMillis()`: [nowElapsedMillis] minus the deep sleep since boot. */
    val nowUptimeMillis: Long,
    val previousAnchor: ClockAnchor?,
    /** Current `Settings.Global.BOOT_COUNT`, when readable; distinguishes reboots from wall-clock drift. */
    val nowBootCount: Int? = null,
) {
    /** Wall-clock time of this boot. */
    val bootWallMillis: Long get() = nowWallMillis - nowElapsedMillis

    /** All deep sleep since boot. */
    private val sleptMillis: Long get() = (nowElapsedMillis - nowUptimeMillis).coerceAtLeast(0L)

    /**
     * The latest wall-clock time a start timestamp [nanos] can stand for, whichever clock wrote it:
     * read as elapsed realtime it is boot + [nanos]; read as uptime it is boot + [nanos] + the deep
     * sleep before it, at most all the sleep since boot. Null when it lies past now on either clock.
     */
    fun latestWallMillisOf(nanos: Long): Long? {
        if (nanos < 0L) return null
        val millis = nanos / 1_000_000L
        if (millis > nowElapsedMillis) return null
        return bootWallMillis + millis + sleptMillis
    }

    /** The earliest wall-clock time [nanos] can stand for (either clock: boot + [nanos]); null when it cannot be placed. */
    fun earliestWallMillisOf(nanos: Long): Long? {
        if (nanos < 0L) return null
        val millis = nanos / 1_000_000L
        if (millis > nowElapsedMillis) return null
        return bootWallMillis + millis
    }

    /**
     * Why [exitWallMillis] cannot be verified against [previousAnchor], or `null` when verified.
     * Checked in strict order: missing anchor → different boot (`bootCount` mismatch or elapsed
     * rolled back) → anchor taken after the exit → boot wall-clock drift past [ClockToleranceMillis].
     */
    fun checkWallClockAt(exitWallMillis: Long): StartInfoBackfill.ClockUnverifiedReason? {
        val anchor = previousAnchor ?: return StartInfoBackfill.ClockUnverifiedReason.NoAnchor
        if (nowBootCount != null && anchor.bootCount != null && anchor.bootCount != nowBootCount) {
            return StartInfoBackfill.ClockUnverifiedReason.AnchorOtherBoot
        }
        if (anchor.elapsedMillis > nowElapsedMillis) {
            return StartInfoBackfill.ClockUnverifiedReason.AnchorOtherBoot
        }
        if (anchor.wallMillis > exitWallMillis) {
            return StartInfoBackfill.ClockUnverifiedReason.AnchorAfterExit
        }
        if (kotlin.math.abs(bootWallMillis - anchor.bootWallMillis) > ClockToleranceMillis) {
            return StartInfoBackfill.ClockUnverifiedReason.ClockDrift
        }
        return null
    }

    /**
     * Whether a wall-clock time recorded at or before [exitWallMillis] is in the same frame as now:
     * the previous launch's anchor is from this boot (same boot count / elapsed time not past now),
     * was taken no later than the exit, and places the boot where now does. A changed wall clock
     * (set back or forward after that launch), a reboot, or no anchor: not verified.
     */
    fun verifiesWallClockAt(exitWallMillis: Long): Boolean = checkWallClockAt(exitWallMillis) == null

    /** Signed boot wall-clock shift (`nowBootWall - anchorBootWall`) when [previousAnchor] is present. */
    fun bootWallDriftMillisOrNull(): Long? = previousAnchor?.let { anchor -> bootWallMillis - anchor.bootWallMillis }

    companion object {
        /** Wall vs elapsed drift tolerated within a boot (NTP slewing), and the margin a start must keep before an exit. */
        const val ClockToleranceMillis = 2_000L
    }
}

/**
 * Where an exit report's start info came from (`crash_start_info_source`), or why none was backfilled
 * (`crash_start_info_backfill`).
 */
internal data class StartInfoBackfill(
    val facts: ProcessStartFacts?,
    val outcome: Outcome,
    /** Sub-cause when [outcome] is [Outcome.ClockUnverified]; null otherwise (#wg-mobile-feedback:#382). */
    val clockUnverifiedReason: ClockUnverifiedReason? = null,
    /** Signed `bootWallMillis - anchor.bootWallMillis` when [clockUnverifiedReason] is [ClockUnverifiedReason.ClockDrift]. */
    val clockDriftMillis: Long? = null,
) {
    enum class ClockUnverifiedReason(val label: String) {
        /** No prior launch had saved a clock anchor yet. */
        NoAnchor("no_anchor"),
        /** The saved anchor came from a previous boot (boot count mismatch or elapsed rollback). */
        AnchorOtherBoot("anchor_other_boot"),
        /** The saved anchor was taken after the exit being backfilled. */
        AnchorAfterExit("anchor_after_exit"),
        /** Same boot, anchor before exit, but boot wall clock shifted past [StartHistoryClock.ClockToleranceMillis]. */
        ClockDrift("clock_drift"),
    }

    enum class Outcome(val label: String) {
        /** Exactly one history entry fits the exit by pid, uid, process name and time. */
        Matched("matched"),
        /** No history entry fits (none with this pid, or only starts that may be after the exit / of another process). */
        None("none"),
        /**
         * More than one entry fits (pid reuse, or several starts recorded for one process), or an entry
         * of the same pid / name / uids can be placed neither before nor after the exit: left unknown.
         */
        Ambiguous("ambiguous"),
        /** The exit predates this boot: boot-relative start times cannot be compared with it. */
        OtherBoot("other_boot"),
        /** The wall clock cannot be shown unchanged since before the exit ([StartHistoryClock.verifiesWallClockAt]). */
        ClockUnverified("clock_unverified"),
        /** The history could not be read (below Android 15, or the call failed). */
        Unavailable("unavailable"),
    }
}

/**
 * The start of the process [exit] belongs to, from the system's start history, only when exactly one
 * entry is credible:
 * - same pid; same process name, real uid and package uid whenever both sides know them;
 * - a start that is before the exit whichever clock wrote its timestamp: its latest possible wall
 *   time ([StartHistoryClock.latestWallMillisOf], deep sleep counted in full for an uptime stamp)
 *   is at least [StartHistoryClock.ClockToleranceMillis] before the exit;
 * - the exit in this boot ([StartInfoBackfill.Outcome.OtherBoot] otherwise) and the wall clock
 *   unchanged since before it ([StartInfoBackfill.Outcome.ClockUnverified] otherwise);
 * - every other entry with the same pid, name and uids shown to start after the exit; one that
 *   can be placed neither before nor after it (no timestamp, overlapping the exit) may be the
 *   exited process itself and leaves the start unknown.
 *
 * A start that may be after the exit (a later process, pid reuse, the launch that followed the kill)
 * is never attributed to it. Two or more entries that fit leave the start unknown
 * ([StartInfoBackfill.Outcome.Ambiguous]): the pid was reused within the boot, or one process recorded
 * several starts (warm / hot starts carry the same pid). Residual: an entry kept from a previous boot
 * is placed as if in this boot; when the real entry is also there the two are ambiguous, when it is
 * missing the old one could fit. The process name, uids and the time bound keep that rare.
 */
internal fun backfillStartInfo(
    exit: SystemKillExit,
    history: List<HistoricalProcessStart>?,
    clock: StartHistoryClock,
    /**
     * Whether the exited process left no startup record at all. It then died before
     * `Application.attachBaseContext`, seconds after its start: a single match whose latest possible
     * start is more than [NoRecordMaxStartAgeMillis] before the exit is an older process with the same
     * pid, so it is vetoed ([StartInfoBackfill.Outcome.None]). The window only vetoes; it never removes
     * an entry from the count, so it cannot turn an ambiguous result into a unique match.
     */
    noStartupRecord: Boolean = false,
): StartInfoBackfill {
    if (history == null) return StartInfoBackfill(null, StartInfoBackfill.Outcome.Unavailable)
    if (exit.timestampMillis < clock.bootWallMillis) return StartInfoBackfill(null, StartInfoBackfill.Outcome.OtherBoot)
    val clockReason = clock.checkWallClockAt(exit.timestampMillis)
    if (clockReason != null) {
        val driftMillis =
            if (clockReason == StartInfoBackfill.ClockUnverifiedReason.ClockDrift) {
                clock.bootWallDriftMillisOrNull()
            } else {
                null
            }
        return StartInfoBackfill(
            facts = null,
            outcome = StartInfoBackfill.Outcome.ClockUnverified,
            clockUnverifiedReason = clockReason,
            clockDriftMillis = driftMillis,
        )
    }
    // Every entry that could be the exited process (same pid, name and uids), placed against the exit.
    // One that can be neither shown before nor shown after it (overlapping the exit, an uptime stamp
    // within the sleep, no or impossible timestamp) may be the exited process itself, so it blocks a
    // match: counting only the entries shown before would hand an older same-pid process's start to it.
    var before: HistoricalProcessStart? = null
    var beforeCount = 0
    var undetermined = 0
    for (start in history) {
        if (start.pid != exit.pid) continue
        if (!sameWhenKnown(start.processName.ifEmpty { null }, exit.processName.ifEmpty { null })) continue
        if (!sameWhenKnown(start.realUid, exit.realUid)) continue
        if (!sameWhenKnown(start.packageUid, exit.packageUid)) continue
        val stamp = start.startTimestampNanos
        val latest = stamp?.let(clock::latestWallMillisOf)
        val earliest = stamp?.let(clock::earliestWallMillisOf)
        when {
            latest != null && latest + StartHistoryClock.ClockToleranceMillis <= exit.timestampMillis -> {
                before = start
                beforeCount++
            }
            // A later process (pid reuse, the launch after the kill): never this exit's, and no doubt.
            earliest != null && earliest > exit.timestampMillis + StartHistoryClock.ClockToleranceMillis -> Unit
            else -> undetermined++
        }
    }
    return when {
        undetermined > 0 || beforeCount > 1 -> StartInfoBackfill(null, StartInfoBackfill.Outcome.Ambiguous)
        // No startup record: the exited process started just before it died, so a lone match that old is another process.
        beforeCount == 1 && noStartupRecord && isOlderThanNoRecordWindow(before!!, exit, clock) ->
            StartInfoBackfill(null, StartInfoBackfill.Outcome.None)
        beforeCount == 1 -> StartInfoBackfill(before!!.facts, StartInfoBackfill.Outcome.Matched)
        else -> StartInfoBackfill(null, StartInfoBackfill.Outcome.None)
    }
}

private fun isOlderThanNoRecordWindow(start: HistoricalProcessStart, exit: SystemKillExit, clock: StartHistoryClock): Boolean {
    val latest = start.startTimestampNanos?.let(clock::latestWallMillisOf) ?: return false
    return latest < exit.timestampMillis - NoRecordMaxStartAgeMillis
}

/** How long before its exit a process that wrote no startup record can have started ([backfillStartInfo]). */
internal const val NoRecordMaxStartAgeMillis = 5 * 60_000L

private fun <T : Any> sameWhenKnown(a: T?, b: T?): Boolean = a == null || b == null || a == b
