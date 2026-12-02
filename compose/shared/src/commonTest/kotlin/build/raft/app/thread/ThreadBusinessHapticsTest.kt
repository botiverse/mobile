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
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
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
    fun aTaskChecksOnlyThroughTheDirectControlAndARefusedWriteBuzzesFailure() {
        val haptics = RecordingRaftHaptics()
        val done = SharedTasksEvent.StatusApplied("t-1", TaskStatus.Done, checkedDirectly = true)
        ThreadTaskHaptics.onEvent(done, haptics)
        // The same event reaching a second collector of the view model plays nothing more.
        ThreadTaskHaptics.onEvent(done, haptics)
        assertEquals(listOf("tick"), haptics.played)

        // Done chosen from a status menu: menu items never vibrate.
        ThreadTaskHaptics.onEvent(SharedTasksEvent.StatusApplied("t-3", TaskStatus.Done, checkedDirectly = false), haptics)
        // Moving to any other status is not a check.
        ThreadTaskHaptics.onEvent(SharedTasksEvent.StatusApplied("t-1", TaskStatus.InProgress), haptics)
        ThreadTaskHaptics.onEvent(SharedTasksEvent.StatusApplied("t-1", TaskStatus.Todo, checkedDirectly = true), haptics)
        assertEquals(listOf("tick"), haptics.played)

        ThreadTaskHaptics.onEvent(SharedTasksEvent.OperationFailed(code = "tasks_403", operation = SharedTasksOperation.UpdateStatus), haptics)
        assertEquals(listOf("tick", "result(false)"), haptics.played)
        // A load failure, and a signed-out session (sign-in takes over): silent.
        ThreadTaskHaptics.onEvent(SharedTasksEvent.OperationFailed(code = "tasks_load", operation = SharedTasksOperation.Load), haptics)
        ThreadTaskHaptics.onEvent(SharedTasksEvent.OperationFailed(code = "auth_required", operation = SharedTasksOperation.UpdateStatus), haptics)
        assertEquals(listOf("tick", "result(false)"), haptics.played)

        // A second Done is its own event: it ticks again.
        ThreadTaskHaptics.onEvent(SharedTasksEvent.StatusApplied("t-2", TaskStatus.Done, checkedDirectly = true), haptics)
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
        val first = SharedTasksEvent.StatusApplied("t-1", TaskStatus.Done, checkedDirectly = true)
        val refused = SharedTasksEvent.OperationFailed(code = "tasks_403", operation = SharedTasksOperation.UpdateStatus)
        val second = SharedTasksEvent.StatusApplied("t-2", TaskStatus.Done, checkedDirectly = true)
        events.emit(first)
        events.emit(refused)
        events.emit(second)
        runCurrent()
        assertEquals(listOf("tick", "result(false)", "tick"), haptics.played)

        // By hand, in the order that fooled the last-event check: A e1, A e2, B e1, C e2, B e2, C e1.
        val byHand = RecordingRaftHaptics()
        val e1 = SharedTasksEvent.StatusApplied("t-4", TaskStatus.Done, checkedDirectly = true)
        val e2 = SharedTasksEvent.StatusApplied("t-5", TaskStatus.Done, checkedDirectly = true)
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

    @Test
    fun pushToTalkStartsOnceTheHeldRecordingCountsAndStopsWhenTheControllerKeepsIt() {
        val haptics = RecordingRaftHaptics()
        val hold = ThreadVoiceDictationHoldHaptics(haptics, minRecordingMs = 500L)
        fun frame(nowMs: Long, holding: Boolean = true, listening: Boolean = true, active: Boolean = true, kept: Int = 0, transcript: Boolean = false) =
            hold.update(active = active, holding = holding, listening = listening, hasTranscript = transcript, keptRecordings = kept, nowMs = nowMs)
        // Pressed, the mic still connecting: nothing yet.
        frame(0L, holding = false, listening = false)
        // The controller's mic goes live at 100 (micReadyAtMs), before the hold engages at 350.
        frame(100L, holding = false)
        frame(350L)
        assertTrue(haptics.played.isEmpty())
        assertEquals(250L, hold.msUntilStart(holding = true, nowMs = 350L))
        // 0.5 s after the mic went live the controller keeps the recording: one threshold.
        frame(600L)
        frame(700L)
        // The mic dropping and coming back under the same hold doesn't fire the start again.
        frame(800L, listening = false)
        frame(900L)
        assertEquals(listOf("threshold"), haptics.played)
        assertNull(hold.msUntilStart(holding = true, nowMs = 900L))
        // A 0.6 s recording (released at 700 ms after the mic) the controller keeps: the stop buzz.
        frame(950L, holding = false, listening = false, active = false, kept = 1)
        assertEquals(listOf("threshold", "threshold"), haptics.played)
        // Later frames play nothing more.
        frame(1_000L, holding = false, listening = false, active = false, kept = 1)
        assertEquals(listOf("threshold", "threshold"), haptics.played)
    }

    @Test
    fun anIgnoredShortTapATapLockedSessionAndACancelPlayNothing() {
        // Held, released 0.4 s after the mic went live: the controller ignores it (kept stays 0).
        val haptics = RecordingRaftHaptics()
        val hold = ThreadVoiceDictationHoldHaptics(haptics, minRecordingMs = 500L)
        hold.update(active = true, holding = true, listening = true, hasTranscript = false, keptRecordings = 0, nowMs = 1_000L)
        hold.update(active = true, holding = true, listening = true, hasTranscript = false, keptRecordings = 0, nowMs = 1_300L)
        hold.update(active = false, holding = false, listening = false, hasTranscript = false, keptRecordings = 0, nowMs = 1_400L)
        assertEquals(emptyList(), haptics.played)

        // A short hold with text already back: the controller keeps it, so both ends play.
        val quick = RecordingRaftHaptics()
        val withText = ThreadVoiceDictationHoldHaptics(quick, minRecordingMs = 500L)
        withText.update(active = true, holding = true, listening = true, hasTranscript = false, keptRecordings = 3, nowMs = 0L)
        withText.update(active = true, holding = true, listening = true, hasTranscript = true, keptRecordings = 3, nowMs = 200L)
        withText.update(active = false, holding = false, listening = false, hasTranscript = false, keptRecordings = 4, nowMs = 300L)
        assertEquals(listOf("threshold", "threshold"), quick.played)

        // Tap-locked dictation never holds: no buzz at start or stop, even when kept.
        val tapped = RecordingRaftHaptics()
        val locked = ThreadVoiceDictationHoldHaptics(tapped, minRecordingMs = 500L)
        locked.update(active = true, holding = false, listening = true, hasTranscript = false, keptRecordings = 0, nowMs = 0L)
        locked.update(active = true, holding = false, listening = true, hasTranscript = false, keptRecordings = 0, nowMs = 5_000L)
        locked.update(active = false, holding = false, listening = false, hasTranscript = false, keptRecordings = 1, nowMs = 5_100L)
        assertEquals(emptyList(), tapped.played)

        // A held session cancelled (or failed) after its start: no stop buzz.
        val failed = RecordingRaftHaptics()
        val ended = ThreadVoiceDictationHoldHaptics(failed, minRecordingMs = 500L)
        ended.update(active = true, holding = true, listening = true, hasTranscript = false, keptRecordings = 0, nowMs = 0L)
        ended.update(active = true, holding = true, listening = true, hasTranscript = false, keptRecordings = 0, nowMs = 600L)
        ended.update(active = false, holding = true, listening = false, hasTranscript = false, keptRecordings = 0, nowMs = 900L)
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
