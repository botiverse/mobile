package build.raft.app.thread

import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.DataResult
import build.raft.app.data.SharedTasksEvent
import build.raft.app.data.VOICE_DICTATION_DEFAULT_MIN_RECORDING_MS
import build.raft.app.data.VoiceDictationV2Error
import build.raft.app.data.isAssignFailure
import build.raft.app.data.isAuthSessionErrorCode
import build.raft.app.data.isStatusFailure
import build.raft.app.model.TaskStatus
import build.raft.designsystem.haptics.RaftHaptics
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Business-layer haptics (#proj-mobile #467; Artea's 12-02 decisions, Kirby's foundations/haptics
// frames). Each buzz lands where the thing takes effect, never on the tap that asked for it:
//
// - a reaction the person adds: tick, on the frame the pill pops ([reactionToggled]); removing one,
//   and reactions arriving in realtime (someone else's, or this person's own echoed back), stay silent;
// - a task checked Done through a direct complete control: tick, on the frame the row updates to
//   done ([SharedTasksEvent.StatusApplied]; mobile has no strike-through). Done chosen from a status
//   menu stays silent: menu items never vibrate;
// - an Action Card the person decided (confirm, approve, answer): result(true) when the server
//   confirms and the card turns submitted ([actionCardSettledHaptic]);
// - push-to-talk dictation: threshold when the held recording is live and one the controller
//   keeps, threshold again when the controller keeps it on stop ([ThreadVoiceDictationHoldHaptics]);
// - a failure that comes back after the finger left (a refused send, permission denied, a quota
//   or limit, a reverted reaction or task check): result(false). An error shown at once beside the
//   control, form validation, and network trouble the app retries by itself stay silent.
//
// RaftHaptics itself honours the system's touch-feedback switch on both platforms. Levels and
// frames: https://raft-design.botiverse.build/design/foundations/haptics (Kirby).

/** What an Action Card's own run settles to: true buzzes success, false failure, null nothing. */
internal fun actionCardSettledHaptic(
    result: DataResult<ActionCardExecuteOutcome>,
    /** What stays under the card (or in its sheet); null when nothing does. */
    error: ThreadActionCardSpecError?,
): Boolean? =
    when (result) {
        is DataResult.Content ->
            when (result.data) {
                is ActionCardExecuteOutcome.Executed -> true
                // Someone else's earlier run, or the server asking for the form again: not this decision.
                is ActionCardExecuteOutcome.AlreadyExecuted,
                is ActionCardExecuteOutcome.FormRequired,
                is ActionCardExecuteOutcome.FormInvalid -> null
            }
        // A refusal, including one as expired (the card then draws expired, with no error).
        is DataResult.Empty,
        is DataResult.Error -> false
        // The route took it (signed out): no failure buzz on top of the sign-in.
        is DataResult.NoPermission -> if (error != null) false else null
    }

/** The typed Action Card path's answer (commit / reconfirm): as [actionCardSettledHaptic]. */
internal fun <T> typedActionCardSettledHaptic(result: DataResult<T>, routeTookNoPermission: Boolean): Boolean? =
    when (result) {
        is DataResult.Content -> true
        is DataResult.Empty,
        is DataResult.Error -> false
        is DataResult.NoPermission -> if (routeTookNoPermission) null else false
    }

internal fun RaftHaptics.settled(success: Boolean?) {
    if (success != null) result(success)
}

/**
 * [RaftHaptics.result] from a background coroutine (a send's, on the Default dispatcher): iOS's
 * feedback generators only play on the main thread, so it switches to [main] first.
 */
internal suspend fun RaftHaptics.resultOnMain(success: Boolean, main: CoroutineContext = Dispatchers.Main) {
    withContext(main) { result(success) }
}

/**
 * The person's own reaction tap (handleToggleReaction), as the pill changes: a tick when it adds
 * one (the pill pops), nothing when it removes one. Reactions applied from realtime (someone else's,
 * or the person's own coming back from the server or another device) never reach here.
 */
internal fun RaftHaptics.reactionToggled(nextSelected: Boolean) {
    if (nextSelected) tick()
}

/**
 * Send refusals that buzz: the server said no for a reason a retry won't fix (blocked, no
 * permission, a quota or limit, a read-only or archived channel, a dead attachment). Network,
 * timeout and server trouble retry by themselves, and a signed-out session goes to sign-in: silent.
 */
private val ThreadSendRefusalReasons =
    setOf(
        ThreadUserFacingErrorReason.PermissionDenied,
        ThreadUserFacingErrorReason.AttachmentTooLarge,
        ThreadUserFacingErrorReason.AttachmentMonthlyQuotaExceeded,
        ThreadUserFacingErrorReason.AttachmentNeedsReupload,
        ThreadUserFacingErrorReason.ChannelReadOnly,
        ThreadUserFacingErrorReason.ChannelArchived,
        ThreadUserFacingErrorReason.RateLimited,
    )

internal fun threadSendFailureBuzzes(errorCode: String?): Boolean =
    threadUserFacingErrorCodeReason(errorCode) in ThreadSendRefusalReasons

/** A dictation error that is a refusal (mic permission denied, the permit refused: quota, plan, access). */
internal fun voiceDictationErrorBuzzes(error: VoiceDictationV2Error?): Boolean =
    error is VoiceDictationV2Error.PermissionDenied || error is VoiceDictationV2Error.PermitRefused

/**
 * A task write's event: a tick when a task was checked Done through a direct complete control, a
 * failure buzz when a write was refused, else nothing (Done from a status menu included).
 */
internal fun taskEventHaptic(event: SharedTasksEvent): TaskEventHaptic? =
    when (event) {
        is SharedTasksEvent.StatusApplied ->
            if (event.status == TaskStatus.Done && event.checkedDirectly) TaskEventHaptic.Checked else null
        // A signed-out session goes to sign-in instead (no failure buzz on top of it).
        is SharedTasksEvent.OperationFailed ->
            if ((event.isStatusFailure() || event.isAssignFailure()) && !event.code.isAuthSessionErrorCode()) TaskEventHaptic.Failed else null
    }

internal enum class TaskEventHaptic { Checked, Failed }

/**
 * Plays a task event's haptic once. [SharedTasksViewModel.uiEvents] is a broadcast with up to three
 * collectors at a time (a thread beside the Tasks page, a task conversation's head, the shell): each
 * calls this, and only the one that claims the event ([SharedTasksEvent.claimHaptic]) plays it, in
 * whatever order they run.
 */
internal object ThreadTaskHaptics {
    fun onEvent(event: SharedTasksEvent, haptics: RaftHaptics) {
        val haptic = taskEventHaptic(event) ?: return
        if (!event.claimHaptic()) return
        when (haptic) {
            TaskEventHaptic.Checked -> haptics.tick()
            TaskEventHaptic.Failed -> haptics.result(false)
        }
    }
}

/**
 * Push-to-talk dictation's two buzzes (Artea 12-02; foundations/haptics: both `threshold`), driven
 * by the controller's outcome rather than the gesture's clock:
 *
 * - start: the finger is holding, the mic is live (the controller's Listening, its `micReadyAtMs`),
 *   and the recording is one the controller won't drop as a short tap: [minRecordingMs] since the mic
 *   went live, or a transcript already came back. A tap released before that, which the controller
 *   ignores, plays nothing at all;
 * - stop: only when the controller keeps the recording ([VoiceDictationV2State.keptRecordings] goes
 *   up), for a hold whose start played.
 *
 * A tap-locked session never holds, so it stays silent at both ends.
 */
internal class ThreadVoiceDictationHoldHaptics(
    private val haptics: RaftHaptics,
    private val minRecordingMs: Long = VOICE_DICTATION_DEFAULT_MIN_RECORDING_MS,
    /** The error already on screen when the control appeared: it buzzed then, or never concerned this view. */
    initialError: VoiceDictationV2Error? = null,
    /** The controller's kept-recording count when the control appeared. */
    initialKeptRecordings: Int = 0,
) {
    /** When this session's mic went live (ms on the caller's clock); null while it isn't. */
    private var liveSinceMs: Long? = null
    private var startPlayed = false
    private var keptRecordings = initialKeptRecordings
    private var lastError: VoiceDictationV2Error? = initialError

    /**
     * Each change of the hold or the controller's state. [active]: a session is connecting or
     * listening; [listening]: its mic is live; [hasTranscript]: text already came back for it;
     * [keptRecordings]: the controller's count of stops it kept.
     */
    fun update(
        active: Boolean,
        holding: Boolean,
        listening: Boolean,
        hasTranscript: Boolean,
        keptRecordings: Int,
        nowMs: Long,
    ) {
        if (keptRecordings != this.keptRecordings) {
            val kept = keptRecordings > this.keptRecordings
            this.keptRecordings = keptRecordings
            if (kept && startPlayed) haptics.threshold()
            endSession()
        }
        if (!active) {
            endSession()
            return
        }
        if (listening && liveSinceMs == null) liveSinceMs = nowMs
        val since = liveSinceMs ?: return
        if (!startPlayed && holding && (hasTranscript || nowMs - since >= minRecordingMs)) {
            startPlayed = true
            haptics.threshold()
        }
    }

    /**
     * How long until a held, live recording becomes one the controller keeps (the start buzz is due
     * then); null when nothing is pending.
     */
    fun msUntilStart(holding: Boolean, nowMs: Long): Long? {
        val since = liveSinceMs ?: return null
        if (startPlayed || !holding) return null
        return (since + minRecordingMs - nowMs).coerceAtLeast(0L)
    }

    private fun endSession() {
        liveSinceMs = null
        startPlayed = false
    }

    /** The control's current error: a new refusal buzzes once, as its banner shows. */
    fun errorShown(error: VoiceDictationV2Error?) {
        if (error == lastError) return
        lastError = error
        if (voiceDictationErrorBuzzes(error)) haptics.result(false)
    }
}
