package build.raft.app.thread

import build.raft.app.data.ActionCardExecuteOutcome
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedTasksEvent
import build.raft.app.data.SharedTasksOperation
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.VOICE_DICTATION_DEFAULT_MIN_RECORDING_MS
import build.raft.app.data.VOICE_DICTATION_HOLD_THRESHOLD_MS
import build.raft.app.data.VoiceDictationButtonGesture
import build.raft.app.data.VoiceDictationGestureMode
import build.raft.app.data.VoiceDictationV2Error
import build.raft.app.data.VoiceDictationV2Phase
import build.raft.app.data.VoiceDictationV2PermitFailure
import build.raft.app.model.TaskStatus
import build.raft.designsystem.haptics.RaftHaptics
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A [RaftHaptics] that writes down what played, in order. With [onMain] set, a call made outside the
 * main dispatcher is written down with an "@background" suffix.
 */
internal class RecordingRaftHaptics(private val onMain: (() -> Boolean)? = null) : RaftHaptics {
    val played = mutableListOf<String>()

    private fun record(name: String) {
        played += if (onMain == null || onMain.invoke()) name else "$name@background"
    }

    override fun longPress() = record("longPress")

    override fun threshold() = record("threshold")

    override fun tick() = record("tick")

    override fun result(success: Boolean) = record("result($success)")
}

/** A stand-in main dispatcher that knows when it is running a block. */
private class MarkingMainDispatcher : CoroutineDispatcher() {
    var running = false
        private set

    override fun isDispatchNeeded(context: CoroutineContext): Boolean = !running

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        val was = running
        running = true
        try {
            block.run()
        } finally {
            running = was
        }
    }
}

/** The business layer's haptics (#proj-mobile #467): which level plays, and only once, where it takes effect. */
class ThreadBusinessHapticsTest {
    private val executedCard = ThreadActionCard(type = "channel:create", state = "executed", confirmationVersion = 3)

    @Test
    fun anActionCardBuzzesSuccessOnlyWhenItsOwnRunExecutedAndFailureOnARefusal() {
        assertEquals(true, actionCardSettledHaptic(DataResult.Content(ActionCardExecuteOutcome.Executed(executedCard)), null))
        // Someone else ran it first, card ended meanwhile, or the server wants the form: not this person's decision.
        assertNull(actionCardSettledHaptic(DataResult.Content(ActionCardExecuteOutcome.AlreadyExecuted(executedCard, "Already")), null))
        assertNull(
            actionCardSettledHaptic(
                DataResult.Content(ActionCardExecuteOutcome.Ended(executedCard.copy(state = "withdrawn"), "The agent withdrew this card")),
                null,
            ),
        )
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
    fun completingATaskTicksFromTheStatusMenuAndARefusedWriteBuzzesFailure() {
        val haptics = RecordingRaftHaptics()
        // 「已完成」 picked in the status menu (Kirby 12-02: completing the task is the moment).
        val done = SharedTasksEvent.StatusApplied("t-1", TaskStatus.Done)
        ThreadTaskHaptics.onEvent(done, haptics)
        // The same event reaching a second collector of the view model plays nothing more.
        ThreadTaskHaptics.onEvent(done, haptics)
        assertEquals(listOf("tick"), haptics.played)

        // Any other status from the menu (in progress, closed, back to todo, backlog): silent.
        for (status in TaskStatus.entries.filter { it != TaskStatus.Done }) {
            ThreadTaskHaptics.onEvent(SharedTasksEvent.StatusApplied("t-1", status), haptics)
        }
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

    /**
     * uiEvents is a broadcast with up to three collectors; they run interleaved (A sees e1 and e2
     * before B sees e1), so a "same as the last one" check would play e1 twice. Each event plays once.
     */
    @Test
    fun aTaskHapticPlaysOnceAcrossInterleavedCollectors() = runTest {
        val haptics = RecordingRaftHaptics()
        val events = MutableSharedFlow<SharedTasksEvent>(extraBufferCapacity = 8)
        val collectors =
            List(3) {
                launch(start = CoroutineStart.UNDISPATCHED) { events.collect { ThreadTaskHaptics.onEvent(it, haptics) } }
            }
        val first = SharedTasksEvent.StatusApplied("t-1", TaskStatus.Done)
        val refused = SharedTasksEvent.OperationFailed(code = "tasks_403", operation = SharedTasksOperation.UpdateStatus)
        val second = SharedTasksEvent.StatusApplied("t-2", TaskStatus.Done)
        events.emit(first)
        events.emit(refused)
        events.emit(second)
        runCurrent()
        assertEquals(listOf("tick", "result(false)", "tick"), haptics.played)

        // By hand, in the order that fooled the last-event check: A e1, A e2, B e1, C e2, B e2, C e1.
        val byHand = RecordingRaftHaptics()
        val e1 = SharedTasksEvent.StatusApplied("t-4", TaskStatus.Done)
        val e2 = SharedTasksEvent.StatusApplied("t-5", TaskStatus.Done)
        for (event in listOf(e1, e2, e1, e2, e2, e1)) ThreadTaskHaptics.onEvent(event, byHand)
        assertEquals(listOf("tick", "tick"), byHand.played)
        collectors.forEach { it.cancel() }
    }

    /**
     * Own action only: the tap handler is the one caller of [reactionToggled]. A realtime echo of the
     * person's reaction (from the server or another device) and anyone else's reaction are applied
     * as reaction data (SharedThreadIntent.ApplyMessageReactions / ApplyMessageMutation), which plays
     * nothing.
     */
    @Test
    fun aReactionTicksOnlyWhenThePersonAddsOne() {
        val haptics = RecordingRaftHaptics()
        // The person's own tap adds it: the pill pops, one tick.
        haptics.reactionToggled(nextSelected = true)
        assertEquals(listOf("tick"), haptics.played)
        // Their own tap removes it: silent.
        haptics.reactionToggled(nextSelected = false)
        assertEquals(listOf("tick"), haptics.played)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aRefusedSendBuzzesOnTheMainDispatcher() = runTest {
        val main = MarkingMainDispatcher()
        Dispatchers.setMain(main)
        try {
            val haptics = RecordingRaftHaptics(onMain = { main.running })
            // Called the way the pending sender calls it: from the send's Default-dispatcher coroutine.
            withContext(Dispatchers.Default) { haptics.resultOnMain(false) }
            assertEquals(listOf("result(false)"), haptics.played)

            // The check itself: the same call made straight from Default would be caught.
            val direct = RecordingRaftHaptics(onMain = { main.running })
            withContext(Dispatchers.Default) { direct.result(false) }
            assertEquals(listOf("result(false)@background"), direct.played)
        } finally {
            Dispatchers.resetMain()
        }
    }

    /**
     * Drives [ThreadVoiceDictationHaptics] the way the button does: the real gesture state machine on a
     * virtual clock, with a stand-in controller whose state each frame reads (Kirby 12-02).
     */
    private class DictationRig(scope: kotlinx.coroutines.CoroutineScope) {
        val haptics = RecordingRaftHaptics()
        private val dictation = ThreadVoiceDictationHaptics(haptics)
        var phase = VoiceDictationV2Phase.Idle
            private set
        val active: Boolean
            get() = phase != VoiceDictationV2Phase.Idle
        var kept = 0
            private set
        var hasText = false
        var startedAt = 0L
        var now: () -> Long = { 0L }
        val modes = mutableListOf<VoiceDictationGestureMode>()
        val gesture =
            VoiceDictationButtonGesture(
                scope = scope,
                isActive = { active },
                onStart = {
                    // The controller connects, then the mic comes up within the same press-down.
                    phase = VoiceDictationV2Phase.Connecting
                    startedAt = now()
                    frame()
                    phase = VoiceDictationV2Phase.Listening
                    frame()
                },
                onStop = {
                    // The controller's rule (#6306, slock#17797): a < 0.5 s stop with no text is
                    // dropped silently (no error, kept stays); anything else is kept.
                    val ignored = !hasText && now() - startedAt < VOICE_DICTATION_DEFAULT_MIN_RECORDING_MS
                    phase = VoiceDictationV2Phase.Idle
                    if (!ignored) kept += 1
                    hasText = false
                    frame()
                },
                onModeChange = {
                    modes += it
                    frame()
                },
            )

        fun frame() = dictation.update(phase = phase, keptRecordings = kept)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aTapBuzzesOnPressDownLocksSilentlyAndBuzzesOnTheStoppingTap() = runTest {
        val rig = DictationRig(this).apply { now = { testScheduler.currentTime } }
        assertTrue(rig.gesture.handlePointerDown(pointerId = 1L))
        // Press-down: recording starts and the waveform shows, with the start buzz on that frame.
        assertEquals(listOf("threshold"), rig.haptics.played)
        advanceTimeBy(100L)
        rig.gesture.handlePointerUp(pointerId = 1L)
        assertEquals(VoiceDictationGestureMode.Locked, rig.gesture.mode)
        // Locking into continuous dictation plays nothing more.
        assertEquals(listOf("threshold"), rig.haptics.played)
        advanceTimeBy(3_000L)
        rig.hasText = true
        // The second tap stops the locked session; the controller keeps it: the stop buzz.
        assertTrue(rig.gesture.handlePointerDown(pointerId = 2L))
        assertEquals(listOf("threshold"), rig.haptics.played)
        rig.gesture.handlePointerUp(pointerId = 2L)
        assertEquals(VoiceDictationGestureMode.Idle, rig.gesture.mode)
        assertEquals(listOf("threshold", "threshold"), rig.haptics.played)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aTwoSecondHoldWithTextBuzzesOnPressDownAndOnRelease() = runTest {
        val rig = DictationRig(this).apply { now = { testScheduler.currentTime } }
        assertTrue(rig.gesture.handlePointerDown(pointerId = 1L))
        assertEquals(listOf("threshold"), rig.haptics.played)
        // Settling into the hold at 350 ms plays nothing.
        advanceTimeBy(VOICE_DICTATION_HOLD_THRESHOLD_MS + 1L)
        runCurrent()
        assertEquals(VoiceDictationGestureMode.Holding, rig.gesture.mode)
        assertEquals(listOf("threshold"), rig.haptics.played)
        advanceTimeBy(2_000L - VOICE_DICTATION_HOLD_THRESHOLD_MS - 1L)
        rig.hasText = true
        rig.gesture.handlePointerUp(pointerId = 1L)
        assertEquals(1, rig.kept)
        assertEquals(listOf("threshold", "threshold"), rig.haptics.played)
        // Later frames play nothing more.
        rig.frame()
        assertEquals(listOf("threshold", "threshold"), rig.haptics.played)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aShortNoTextHoldTheControllerDropsBuzzesOnlyAtTheStart() = runTest {
        val rig = DictationRig(this).apply { now = { testScheduler.currentTime } }
        assertTrue(rig.gesture.handlePointerDown(pointerId = 1L))
        advanceTimeBy(VOICE_DICTATION_HOLD_THRESHOLD_MS + 1L)
        runCurrent()
        assertEquals(VoiceDictationGestureMode.Holding, rig.gesture.mode)
        // Released at 450 ms with no text: the controller drops it (no error, nothing kept).
        advanceTimeBy(450L - VOICE_DICTATION_HOLD_THRESHOLD_MS - 1L)
        rig.gesture.handlePointerUp(pointerId = 1L)
        assertEquals(0, rig.kept)
        assertFalse(rig.active)
        assertEquals(listOf("threshold"), rig.haptics.played)
    }

    @Test
    fun theStartBuzzWaitsForListeningAndASessionEndingUnkeptPlaysNoStopBuzz() {
        val connecting = VoiceDictationV2Phase.Connecting
        val listening = VoiceDictationV2Phase.Listening
        val idle = VoiceDictationV2Phase.Idle

        // A session that fails while still connecting (the mic never came up): no start buzz at all.
        val neverLive = RecordingRaftHaptics()
        val failedEarly = ThreadVoiceDictationHaptics(neverLive)
        failedEarly.update(phase = connecting, keptRecordings = 0)
        failedEarly.update(phase = connecting, keptRecordings = 0)
        failedEarly.update(phase = idle, keptRecordings = 0)
        assertEquals(emptyList(), neverLive.played)

        // A session that went live, then was cancelled or failed: the start, but no stop buzz.
        // Dropping back to Connecting mid-session (a reconnect) does not start it again.
        val wentLive = RecordingRaftHaptics()
        val ended = ThreadVoiceDictationHaptics(wentLive)
        ended.update(phase = connecting, keptRecordings = 0)
        assertEquals(emptyList(), wentLive.played)
        ended.update(phase = listening, keptRecordings = 0)
        ended.update(phase = connecting, keptRecordings = 0)
        ended.update(phase = listening, keptRecordings = 0)
        ended.update(phase = idle, keptRecordings = 0)
        assertEquals(listOf("threshold"), wentLive.played)

        // A session already running when the control appeared started elsewhere: silent at both ends.
        val elsewhere = RecordingRaftHaptics()
        val running = ThreadVoiceDictationHaptics(elsewhere, initialKeptRecordings = 2, initialActive = true)
        running.update(phase = listening, keptRecordings = 2)
        running.update(phase = idle, keptRecordings = 3)
        assertEquals(emptyList(), elsewhere.played)
        // Its next session is this control's: both ends play.
        running.update(phase = connecting, keptRecordings = 3)
        running.update(phase = listening, keptRecordings = 3)
        running.update(phase = idle, keptRecordings = 4)
        assertEquals(listOf("threshold", "threshold"), elsewhere.played)
    }

    @Test
    fun aDictationRefusalBuzzesOnceAsItsBannerShows() {
        val haptics = RecordingRaftHaptics()
        // An error already showing when the control appears does not buzz again.
        val hold = ThreadVoiceDictationHaptics(haptics, initialError = VoiceDictationV2Error.PermissionDenied)
        hold.errorShown(VoiceDictationV2Error.PermissionDenied)
        assertTrue(haptics.played.isEmpty())
        hold.errorShown(null)
        hold.errorShown(VoiceDictationV2Error.PermitRefused(VoiceDictationV2PermitFailure.RateLimited()))
        hold.errorShown(VoiceDictationV2Error.PermitRefused(VoiceDictationV2PermitFailure.RateLimited()))
        assertEquals(listOf("result(false)"), haptics.played)
        // A dropped connection is not a refusal: the app falls back by itself.
        hold.errorShown(VoiceDictationV2Error.ConnectionLost())
        assertEquals(listOf("result(false)"), haptics.played)
        // The mic unavailable or failing to capture fails the start too.
        hold.errorShown(VoiceDictationV2Error.DeviceUnavailable)
        hold.errorShown(VoiceDictationV2Error.AudioCaptureFailed("hal_busy"))
        assertEquals(listOf("result(false)", "result(false)", "result(false)"), haptics.played)
    }
}
