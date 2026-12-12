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
            startElapsedNanos =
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
     * When the process started, [android.os.SystemClock.elapsedRealtimeNanos] based (the earliest of
     * the fork / launch / bind-application timestamps in [ApplicationStartInfo.getStartupTimestamps]);
     * null when the record carries none. Without it the start cannot be placed before or after an exit.
     */
    val startElapsedNanos: Long?,
    val facts: ProcessStartFacts,
)

/** The device clocks at the moment the history was read, to place boot-relative start times on the wall clock. */
internal data class StartHistoryClock(val nowWallMillis: Long, val nowElapsedMillis: Long) {
    /** Wall-clock time of this boot. */
    val bootWallMillis: Long get() = nowWallMillis - nowElapsedMillis

    /** [elapsedNanos] (this boot) on the wall clock; null when it lies in the future. */
    fun wallMillisOf(elapsedNanos: Long): Long? {
        val elapsedMillis = elapsedNanos / 1_000_000L
        if (elapsedNanos < 0L || elapsedMillis > nowElapsedMillis) return null
        return nowWallMillis - (nowElapsedMillis - elapsedMillis)
    }
}

/**
 * Where an exit report's start info came from (`crash_start_info_source`), or why none was backfilled
 * (`crash_start_info_backfill`).
 */
internal data class StartInfoBackfill(val facts: ProcessStartFacts?, val outcome: Outcome) {
    enum class Outcome(val label: String) {
        /** Exactly one history entry fits the exit by pid, uid, process name and time. */
        Matched("matched"),
        /** No history entry fits (none with this pid, or only starts after the exit / of another process). */
        None("none"),
        /** More than one entry fits (pid reuse, or several starts recorded for one process): left unknown. */
        Ambiguous("ambiguous"),
        /** The exit predates this boot: boot-relative start times cannot be compared with it. */
        OtherBoot("other_boot"),
        /** The history could not be read (below Android 15, or the call failed). */
        Unavailable("unavailable"),
    }
}

/**
 * The start of the process [exit] belongs to, from the system's start history, only when exactly one
 * entry is credible:
 * - same pid; same process name, real uid and package uid whenever both sides know them;
 * - a start time that places it at or before the exit, in this boot (an exit before this boot is not
 *   compared at all: [StartInfoBackfill.Outcome.OtherBoot]);
 * - an entry without a start time cannot be placed and is never used.
 *
 * A start after the exit is a later process (pid reuse, or the launch that followed the kill) and is
 * never attributed to it. Two or more entries that fit leave the start unknown
 * ([StartInfoBackfill.Outcome.Ambiguous]): the pid was reused within the boot, or one process recorded
 * several starts (warm / hot starts carry the same pid), and which one started the exited process
 * cannot be told. Residual: an entry kept from a previous boot is placed as if in this boot; when the
 * real entry is also there the two are ambiguous, when it is missing the old one could fit. The
 * process name, uids and the `start <= exit` bound keep that rare.
 */
internal fun backfillStartInfo(
    exit: SystemKillExit,
    history: List<HistoricalProcessStart>?,
    clock: StartHistoryClock,
): StartInfoBackfill {
    if (history == null) return StartInfoBackfill(null, StartInfoBackfill.Outcome.Unavailable)
    if (exit.timestampMillis < clock.bootWallMillis) return StartInfoBackfill(null, StartInfoBackfill.Outcome.OtherBoot)
    val fits =
        history.filter { start ->
            start.pid == exit.pid &&
                sameWhenKnown(start.processName.ifEmpty { null }, exit.processName.ifEmpty { null }) &&
                sameWhenKnown(start.realUid, exit.realUid) &&
                sameWhenKnown(start.packageUid, exit.packageUid) &&
                start.startElapsedNanos?.let(clock::wallMillisOf)?.let { it <= exit.timestampMillis } == true
        }
    return when (fits.size) {
        0 -> StartInfoBackfill(null, StartInfoBackfill.Outcome.None)
        1 -> StartInfoBackfill(fits.single().facts, StartInfoBackfill.Outcome.Matched)
        else -> StartInfoBackfill(null, StartInfoBackfill.Outcome.Ambiguous)
    }
}

private fun <T : Any> sameWhenKnown(a: T?, b: T?): Boolean = a == null || b == null || a == b
