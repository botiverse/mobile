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

// Business-layer haptics (#proj-mobile #467; Artea's 12-02 decisions, Kirby's foundations/haptics
// frames). Each buzz lands where the thing takes effect, never on the tap that asked for it:
//
// - a reaction added or removed: tick, on the frame the pill updates (handleToggleReaction);
// - a task checked Done: tick, on the frame its strike-through starts ([SharedTasksEvent.StatusApplied]);
// - an Action Card the person decided (confirm, approve, answer): result(true) when the server
//   confirms and the card turns submitted ([actionCardSettledHaptic]);
// - push-to-talk dictation: threshold when the mic goes live under the finger, threshold again
//   when the release stops it ([ThreadVoiceDictationHoldHaptics]);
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

/** A task write's event: a tick when a task was checked Done, a failure buzz when a write was refused, else nothing. */
internal fun taskEventHaptic(event: SharedTasksEvent): TaskEventHaptic? =
    when (event) {
        is SharedTasksEvent.StatusApplied -> if (event.status == TaskStatus.Done) TaskEventHaptic.Checked else null
        // A signed-out session goes to sign-in instead (no failure buzz on top of it).
        is SharedTasksEvent.OperationFailed ->
            if ((event.isStatusFailure() || event.isAssignFailure()) && !event.code.isAuthSessionErrorCode()) TaskEventHaptic.Failed else null
    }

internal enum class TaskEventHaptic { Checked, Failed }

/**
 * Plays a task event's haptic once. The same event can reach two collectors of one view model (a
 * thread beside the Tasks page); it buzzes for the first.
 */
internal object ThreadTaskHaptics {
    private var lastEvent: SharedTasksEvent? = null

    fun onEvent(event: SharedTasksEvent, haptics: RaftHaptics) {
        val haptic = taskEventHaptic(event) ?: return
        if (event === lastEvent) return
        lastEvent = event
        when (haptic) {
            TaskEventHaptic.Checked -> haptics.tick()
            TaskEventHaptic.Failed -> haptics.result(false)
        }
    }
}

/**
 * Push-to-talk dictation's two buzzes (Artea 12-02; foundations/haptics: both `threshold`, the
 * same level): on the first frame the finger is holding and the mic is live, and when the release
 * stops a recording that counted. A
 * tap-locked session, and a release under [minRecordingMs] that the controller drops, stay silent.
 */
internal class ThreadVoiceDictationHoldHaptics(
    private val haptics: RaftHaptics,
    private val minRecordingMs: Long = VOICE_DICTATION_DEFAULT_MIN_RECORDING_MS,
    /** The error already on screen when the control appeared: it buzzed then, or never concerned this view. */
    initialError: VoiceDictationV2Error? = null,
) {
    /** When the held mic went live (ms on the caller's clock); null while no hold is recording. */
    private var liveSinceMs: Long? = null
    private var lastError: VoiceDictationV2Error? = initialError

    /** Each change of the hold or the mic. */
    fun update(holding: Boolean, listening: Boolean, nowMs: Long) {
        if (holding && listening && liveSinceMs == null) {
            liveSinceMs = nowMs
            haptics.threshold()
        }
    }

    /** The finger left a holding press, stopping it. */
    fun released(nowMs: Long) {
        val since = liveSinceMs ?: return
        liveSinceMs = null
        if (nowMs - since >= minRecordingMs) haptics.threshold()
    }

    /** The session ended some other way (cancelled, failed, the page left). */
    fun reset() {
        liveSinceMs = null
    }

    /** The control's current error: a new refusal buzzes once, as its banner shows. */
    fun errorShown(error: VoiceDictationV2Error?) {
        if (error == lastError) return
        lastError = error
        if (voiceDictationErrorBuzzes(error)) haptics.result(false)
    }
}
