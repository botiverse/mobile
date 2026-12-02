package build.raft.app.thread

import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedTasksEvent
import build.raft.app.data.SharedTasksOperation
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.VoiceDictationV2Error
import build.raft.app.data.VoiceDictationV2PermitFailure
import build.raft.app.model.TaskStatus
import build.raft.designsystem.haptics.RaftHaptics
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A [RaftHaptics] that writes down what played, in order. */
internal class RecordingRaftHaptics : RaftHaptics {
    val played = mutableListOf<String>()

    override fun longPress() {
        played += "longPress"
    }

    override fun threshold() {
        played += "threshold"
    }

    override fun tick() {
        played += "tick"
    }

    override fun result(success: Boolean) {
        played += "result($success)"
    }
}

/** The business layer's haptics (#proj-mobile #467): which level plays, and only once, where it takes effect. */
class ThreadBusinessHapticsTest {
    private val executedCard = ThreadActionCard(type = "channel:create", state = "executed", confirmationVersion = 3)

    @Test
    fun anActionCardBuzzesSuccessOnlyWhenItsOwnRunExecutedAndFailureOnARefusal() {
        assertEquals(true, actionCardSettledHaptic(DataResult.Content(ActionCardExecuteOutcome.Executed(executedCard)), null))
        // Someone else ran it first, or the server wants the form: not this person's decision.
        assertNull(actionCardSettledHaptic(DataResult.Content(ActionCardExecuteOutcome.AlreadyExecuted(executedCard, "Already")), null))
        assertNull(
            actionCardSettledHaptic(
                DataResult.Content(ActionCardExecuteOutcome.FormRequired(null)),
                ThreadActionCardSpecError.FormRequired,
            ),
        )
        assertNull(actionCardSettledHaptic(DataResult.Content(ActionCardExecuteOutcome.FormInvalid(emptyList(), null)), null))
        // A refusal (even one as expired, which leaves no error under the card) and an empty answer.
        assertEquals(false, actionCardSettledHaptic(DataResult.Error(ScreenError(code = "x")), ThreadActionCardSpecError.Failed()))
        assertEquals(false, actionCardSettledHaptic(DataResult.Error(ScreenError(code = "action_expired")), null))
        assertEquals(false, actionCardSettledHaptic(DataResult.Empty(EmptyReason.NoMessages), ThreadActionCardSpecError.Failed()))
    }

    @Test
    fun theTypedActionCardPathBuzzesOnTheServersAnswer() {
        assertEquals(true, typedActionCardSettledHaptic(DataResult.Content(executedCard), routeTookNoPermission = false))
        assertEquals(false, typedActionCardSettledHaptic(DataResult.Error(ScreenError(code = "x")), routeTookNoPermission = false))
        assertEquals(false, typedActionCardSettledHaptic(DataResult.Empty(EmptyReason.NoMessages), routeTookNoPermission = false))
    }

    @Test
    fun onlyASendTheServerRefusedBuzzesNetworkTroubleRetriesQuietly() {
        for (code in listOf("permission_denied", "channel_archived", "channel_read_only", "upload_quota_exceeded", "rate_limited", "attachment_expired")) {
            assertTrue(threadSendFailureBuzzes(code), code)
        }
        for (code in listOf(null, "", "thread_send_network", "thread_send_timeout", "thread_send_cancelled", "server_unavailable", "auth_required", "something_else")) {
            assertFalse(threadSendFailureBuzzes(code), code.toString())
        }
    }

    @Test
    fun aTaskCheckedDoneTicksOnceAndARefusedWriteBuzzesFailure() {
        val haptics = RecordingRaftHaptics()
        val done = SharedTasksEvent.StatusApplied("t-1", TaskStatus.Done)
        ThreadTaskHaptics.onEvent(done, haptics)
        // The same event reaching a second collector of the view model plays nothing more.
        ThreadTaskHaptics.onEvent(done, haptics)
        assertEquals(listOf("tick"), haptics.played)

        // Moving to any other status is not a check.
        ThreadTaskHaptics.onEvent(SharedTasksEvent.StatusApplied("t-1", TaskStatus.InProgress), haptics)
        ThreadTaskHaptics.onEvent(SharedTasksEvent.StatusApplied("t-1", TaskStatus.Todo), haptics)
        assertEquals(listOf("tick"), haptics.played)

        ThreadTaskHaptics.onEvent(SharedTasksEvent.OperationFailed(code = "tasks_403", operation = SharedTasksOperation.UpdateStatus), haptics)
        assertEquals(listOf("tick", "result(false)"), haptics.played)
        // A load failure, and a signed-out session (sign-in takes over): silent.
        ThreadTaskHaptics.onEvent(SharedTasksEvent.OperationFailed(code = "tasks_load", operation = SharedTasksOperation.Load), haptics)
        ThreadTaskHaptics.onEvent(SharedTasksEvent.OperationFailed(code = "auth_required", operation = SharedTasksOperation.UpdateStatus), haptics)
        assertEquals(listOf("tick", "result(false)"), haptics.played)

        // A second Done is its own event: it ticks again.
        ThreadTaskHaptics.onEvent(SharedTasksEvent.StatusApplied("t-2", TaskStatus.Done), haptics)
        assertEquals(listOf("tick", "result(false)", "tick"), haptics.played)
    }

    @Test
    fun pushToTalkBuzzesThresholdWhenTheHeldMicGoesLiveAndAgainOnRelease() {
        val haptics = RecordingRaftHaptics()
        val hold = ThreadVoiceDictationHoldHaptics(haptics, minRecordingMs = 500L)
        // Pressed, the mic still connecting: nothing yet.
        hold.update(holding = false, listening = false, nowMs = 0L)
        hold.update(holding = true, listening = false, nowMs = 350L)
        assertTrue(haptics.played.isEmpty())
        // The mic is live under the held finger: one threshold, however many frames follow.
        hold.update(holding = true, listening = true, nowMs = 400L)
        hold.update(holding = true, listening = true, nowMs = 600L)
        // The mic dropping and coming back under the same hold doesn't fire the start again.
        hold.update(holding = true, listening = false, nowMs = 700L)
        hold.update(holding = true, listening = true, nowMs = 800L)
        assertEquals(listOf("threshold"), haptics.played)
        hold.released(nowMs = 2_400L)
        assertEquals(listOf("threshold", "threshold"), haptics.played)
        // A second release (or a stray mode change) plays nothing.
        hold.released(nowMs = 2_500L)
        assertEquals(listOf("threshold", "threshold"), haptics.played)
    }

    @Test
    fun aHoldReleasedUnderHalfASecondAndATapLockedSessionDoNotBuzzTheStop() {
        val haptics = RecordingRaftHaptics()
        val hold = ThreadVoiceDictationHoldHaptics(haptics, minRecordingMs = 500L)
        hold.update(holding = true, listening = true, nowMs = 1_000L)
        hold.released(nowMs = 1_300L)
        // The controller drops a < 0.5 s recording: no stop buzz.
        assertEquals(listOf("threshold"), haptics.played)

        // Tap-locked dictation never holds: no buzz at start or stop.
        val tapped = RecordingRaftHaptics()
        val locked = ThreadVoiceDictationHoldHaptics(tapped)
        locked.update(holding = false, listening = true, nowMs = 0L)
        locked.released(nowMs = 5_000L)
        assertTrue(tapped.played.isEmpty())

        // A hold whose session ended some other way (an error) does not buzz on a later release.
        val failed = RecordingRaftHaptics()
        val ended = ThreadVoiceDictationHoldHaptics(failed)
        ended.update(holding = true, listening = true, nowMs = 0L)
        ended.reset()
        ended.released(nowMs = 5_000L)
        assertEquals(listOf("threshold"), failed.played)
    }

    @Test
    fun aDictationRefusalBuzzesOnceAsItsBannerShows() {
        val haptics = RecordingRaftHaptics()
        // An error already showing when the control appears does not buzz again.
        val hold = ThreadVoiceDictationHoldHaptics(haptics, initialError = VoiceDictationV2Error.PermissionDenied)
        hold.errorShown(VoiceDictationV2Error.PermissionDenied)
        assertTrue(haptics.played.isEmpty())
        hold.errorShown(null)
        hold.errorShown(VoiceDictationV2Error.PermitRefused(VoiceDictationV2PermitFailure.RateLimited()))
        hold.errorShown(VoiceDictationV2Error.PermitRefused(VoiceDictationV2PermitFailure.RateLimited()))
        assertEquals(listOf("result(false)"), haptics.played)
        // A dropped connection is not a refusal: the app falls back by itself.
        hold.errorShown(VoiceDictationV2Error.ConnectionLost())
        assertEquals(listOf("result(false)"), haptics.played)
    }
}
