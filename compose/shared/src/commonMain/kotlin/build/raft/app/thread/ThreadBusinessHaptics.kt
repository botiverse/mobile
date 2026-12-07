package build.raft.app.thread

import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.DataResult
import build.raft.app.data.SharedTasksEvent
import build.raft.app.data.VoiceDictationV2Error
import build.raft.app.data.VoiceDictationV2Phase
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
// - a task the person completes: tick, on the frame the row updates to done (the status menu closes
//   on 「已完成」, or any completion control; [SharedTasksEvent.StatusApplied], mobile has no
//   strike-through). Kirby 12-02: completing a task is the moment, whatever control did it. Any other
//   status, other menu items, and someone else's change arriving in realtime stay silent;
// - an Action Card the person decided (confirm, approve, answer): result(true) when the server
//   confirms and the card turns submitted ([actionCardSettledHaptic]);
// - dictation (hold or tap-locked): threshold on the frame the mic is confirmed live (the session
//   reaches Listening and the waveform shows, a few tens of ms after press-down), never while it is
//   still connecting; threshold again on the frame recording stops, when the controller keeps it,
//   including a stop the server makes (max duration) ([ThreadVoiceDictationHaptics]);
// - a failure that comes back after the finger left (a refused send, mic permission denied, the mic
//   unavailable or failing to capture, a quota or limit, a reverted reaction or task check):
//   result(false). An error shown at once beside the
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
                // Someone else's earlier run, ended card, or server asking for the form again: not this decision.
                is ActionCardExecuteOutcome.AlreadyExecuted,
                is ActionCardExecuteOutcome.Ended,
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

/**
 * A dictation error that fails the person's start: mic permission denied, the mic unavailable or its
 * capture failing, or the permit refused (quota, plan, access). All arrive after the press-down.
 */
internal fun voiceDictationErrorBuzzes(error: VoiceDictationV2Error?): Boolean =
    when (error) {
        VoiceDictationV2Error.PermissionDenied,
        VoiceDictationV2Error.DeviceUnavailable,
        is VoiceDictationV2Error.AudioCaptureFailed,
        is VoiceDictationV2Error.PermitRefused -> true
        else -> false
    }

/**
 * A task write's event: a tick when the person's own change made a task Done (from the status menu
 * or any completion control), a failure buzz when a write was refused, else nothing (any other
 * status included).
 */
internal fun taskEventHaptic(event: SharedTasksEvent): TaskEventHaptic? =
    when (event) {
        is SharedTasksEvent.StatusApplied ->
            if (event.status == TaskStatus.Done) TaskEventHaptic.Checked else null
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
 * Dictation's two buzzes (Artea 12-02; foundations/haptics: both `threshold`; Kirby 12-02 on timing).
 * Exactly one start and one stop per recording; settling into a hold or a tap lock plays nothing:
 *
 * - start: on the frame the mic is confirmed live, when the session first reaches
 *   [VoiceDictationV2Phase.Listening] and the waveform shows (both modes record from press-down; the
 *   mic comes up a few tens of ms later). [VoiceDictationV2Phase.Connecting] plays nothing: a start
 *   that fails there (permission denied, mic unavailable, capture failed) gets only the failure
 *   buzz, from [errorShown]. A failure after Listening (a refused permit) follows the start with
 *   result(false): it started, then failed. Dropping back to Connecting and coming back mid-session
 *   does not start again;
 * - stop: on the frame recording stops, when the controller keeps it ([VoiceDictationV2State.keptRecordings]
 *   goes up): releasing a hold, the second tap that stops a locked session, or the server stopping it
 *   (max duration), so the person knows recording stopped. A short no-text recording the controller
 *   discards (< 0.5 s, slock#17797) plays no stop buzz and shows no error.
 */
internal class ThreadVoiceDictationHaptics(
    private val haptics: RaftHaptics,
    /** The error already on screen when the control appeared: it buzzed then, or never concerned this view. */
    initialError: VoiceDictationV2Error? = null,
    /** The controller's kept-recording count when the control appeared. */
    initialKeptRecordings: Int = 0,
    /** A session already running when the control appeared: its start was not on this control. */
    initialActive: Boolean = false,
) {
    private var wasActive = initialActive
    /** This session's start buzz is still owed: it plays when the mic is confirmed live. */
    private var startPending = false
    private var startPlayed = false
    private var keptRecordings = initialKeptRecordings
    private var lastError: VoiceDictationV2Error? = initialError

    /** Each frame's controller state: its [phase], and [keptRecordings], its count of stops it kept. */
    fun update(phase: VoiceDictationV2Phase, keptRecordings: Int) {
        if (keptRecordings != this.keptRecordings) {
            val kept = keptRecordings > this.keptRecordings
            this.keptRecordings = keptRecordings
            if (kept && startPlayed) haptics.threshold()
            startPlayed = false
        }
        if (phase != VoiceDictationV2Phase.Connecting && phase != VoiceDictationV2Phase.Listening) {
            wasActive = false
            startPending = false
            startPlayed = false
            return
        }
        if (!wasActive) {
            wasActive = true
            startPending = true
        }
        if (startPending && phase == VoiceDictationV2Phase.Listening) {
            startPending = false
            startPlayed = true
            haptics.threshold()
        }
    }

    /** The control's current error: a new refusal buzzes once, as its banner shows. */
    fun errorShown(error: VoiceDictationV2Error?) {
        if (error == lastError) return
        lastError = error
        if (voiceDictationErrorBuzzes(error)) haptics.result(false)
    }
}
