package build.raft.app.core.data.diagnostics

import android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND

/**
 * Whether a process was a user's launch or a background start (#wg-mobile-feedback:#382: processes
 * the system starts in the background, e.g. a vendor's app pre-load, and kills within seconds),
 * decided the way Sentry's and Firebase Performance's Android SDKs decide whether a process start
 * counts as an app launch:
 *
 * - **Started in the foreground?** Sentry (`AppStartMetrics.registerLifecycleCallbacks`) uses the
 *   Android 15+ start reason first: `launcher`, `launcher_recents` and `start_activity` are a
 *   foreground start, but only when the start did not fail: sentry-java `AppStartMetrics.java` L551
 *   guards L557 `appLaunchedInForeground = isForegroundStartReason(info.getReason())` with
 *   `getStartupState() == STARTUP_STATE_STARTED`, and L571-574 fall back to the importance otherwise.
 *   Sentry reads the record at SDK init, so `started` is the state it normally sees. Ours is
 *   replaced by the system's completion callback (RaftProcessStartInfo), so a process that got
 *   as far as its first frame stores `first_frame_drawn` for the same start: we accept `started`
 *   and `first_frame_drawn`, and treat `error` or an unknown state as untrusted. `alarm`, `backup`, `boot_complete`, `broadcast`, `content_provider`,
 *   `job`, `push` and `service` are a background one; `other` (or unknown) falls back to the importance read at
 *   startup (`ContextUtils.isForegroundImportance`: `IMPORTANCE_FOREGROUND` or not). Firebase
 *   (`AppStartCause.capture`) uses the importance alone on API 34+.
 * - **Opened within one minute?** Both stop treating the process start as this launch's start when
 *   the first Activity `onCreate` came more than one minute after it (Sentry
 *   `AppStartMetrics.onActivityCreated` re-times it as a warm start from the Activity, Firebase
 *   `AppStartTrace.MAX_LATENCY_BEFORE_UI_INIT` skips the app start trace). That is a timing boundary,
 *   not "the user did not open it": the user may well have opened it then. Here it only decides that
 *   the process was already running before the open, i.e. `background_then_opened`, never `never_opened`.
 *
 * Neither proves a vendor pre-load: the start reason has no pre-load value, and an alarm, broadcast
 * or provider start also has no Activity. `background_never_opened` is the candidate set; the
 * device check (pre-load on and off on the same device) is what confirms it.
 */
internal enum class RaftStartClass(val label: String) {
    /**
     * Started in the foreground and (if it reached one) its first Activity within [UserLaunchActivityWindowMillis].
     * Includes foreground starts that never reached an Activity, so a count of real opens must also
     * filter `crash_start_activity != never`.
     */
    UserLaunch("user_launch"),
    /** Started in the background (or its first Activity came later than the window), then an Activity opened in it. */
    BackgroundThenOpened("background_then_opened"),
    /** Started in the background and never created an Activity. */
    BackgroundNeverOpened("background_never_opened"),
    /**
     * Neither the start reason nor the importance was recorded (records from builds before this field,
     * or an incomplete record), or no startup record matched the exit.
     */
    Unknown("unknown"),
}

/** Where [startForeground] got its answer: `start_reason`, `importance`, or `none`. */
internal data class StartForeground(val foreground: Boolean?, val source: String)

/** Sentry's `AppStartMetrics.isForegroundStartReason` over our [startReasonLabel] labels; null for `other`/unknown. */
internal fun isForegroundStartReasonLabel(reason: String?): Boolean? =
    when (reason) {
        "launcher", "launcher_recents", "start_activity" -> true
        "alarm", "backup", "boot_complete", "broadcast", "content_provider", "job", "push", "service" -> false
        else -> null
    }

/**
 * The start reason when it decides and [startupState] is `started` or `first_frame_drawn` (the start did
 * not fail; Sentry reads at init and trusts only `started`), else the importance read at startup (-1: not read).
 */
internal fun startForeground(startReason: String?, startupState: String?, startImportance: Int): StartForeground {
    if (startupState == "started" || startupState == "first_frame_drawn") {
        isForegroundStartReasonLabel(startReason)?.let { return StartForeground(it, "start_reason") }
    }
    if (startImportance > 0) return StartForeground(startImportance == IMPORTANCE_FOREGROUND, "importance")
    return StartForeground(null, "none")
}

/** Whether [record]'s process created an Activity. */
internal fun StartupPhaseRecord.openedActivity(): Boolean =
    firstActivityAfterStartMs >= 0L ||
        firstActivityAtMillis >= 0L ||
        phase.ordinal >= RaftStartupPhaseMarker.Phase.ActivityCreated.ordinal

/** Millis from process start to the first Activity `onCreate` (monotonic when recorded); null when none/unknown. */
internal fun StartupPhaseRecord.firstActivityMs(): Long? =
    when {
        firstActivityAfterStartMs >= 0L -> firstActivityAfterStartMs
        firstActivityAtMillis >= 0L -> (firstActivityAtMillis - processStartMillis).takeIf { it >= 0L }
        else -> null
    }

internal fun StartupPhaseRecord.startClass(): RaftStartClass {
    val foreground =
        startForeground(start?.reason, start?.startupState, startImportance).foreground ?: return RaftStartClass.Unknown
    val opened = openedActivity()
    val activityMs = firstActivityMs()
    return when {
        foreground && (!opened || activityMs == null || activityMs <= UserLaunchActivityWindowMillis) ->
            RaftStartClass.UserLaunch
        opened -> RaftStartClass.BackgroundThenOpened
        else -> RaftStartClass.BackgroundNeverOpened
    }
}

/** Sentry `TimeUnit.MINUTES.toMillis(1)` / Firebase `MAX_LATENCY_BEFORE_UI_INIT`: one minute. */
internal const val UserLaunchActivityWindowMillis = 60_000L
