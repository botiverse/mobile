package build.raft.app.thread

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

/**
 * #proj-mobile:#269: the reply-open read of a covered parent page runs exactly once: after the push
 * settles, or when the page leaves first, never twice and never lost.
 */
class ThreadDeferredReplyReadsTest {
    private class Recorder {
        val applied = mutableListOf<Pair<String, String?>>()
        val reads = ThreadDeferredReplyReads { parent, thread -> applied += parent to thread }
    }

    @Test
    fun aPendingReadIsAppliedOnceWhetherTheWaitOrTheLeaveComesFirst() {
        val recorder = Recorder()
        recorder.reads.defer("m1", "thread-1")
        assertEquals(1, recorder.reads.pendingCount)

        assertTrue(recorder.reads.applyPending("m1"))
        assertFalse(recorder.reads.applyPending("m1"), "the wait ending twice applies nothing more")
        recorder.reads.applyAll()
        assertEquals(listOf<Pair<String, String?>>("m1" to "thread-1"), recorder.applied, "the page leaving after the wait adds nothing")

        recorder.reads.defer("m2", null)
        recorder.reads.applyAll()
        assertFalse(recorder.reads.applyPending("m2"), "the wait ending after the page left applies nothing more")
        assertEquals(listOf<Pair<String, String?>>("m1" to "thread-1", "m2" to null), recorder.applied)
    }

    @Test
    fun aKnownThreadChannelWinsOverAnUnknownOne() {
        val recorder = Recorder()
        recorder.reads.defer("m1", "thread-1")
        recorder.reads.defer("m1", null)
        recorder.reads.defer("m1", " ".trim())
        assertEquals(1, recorder.reads.pendingCount, "one read per parent")
        recorder.reads.applyAll()
        assertEquals(listOf<Pair<String, String?>>("m1" to "thread-1"), recorder.applied)
    }

    @Test
    fun withoutAPageStackTheReadWaitsTheFixedDelay() = runTest {
        val recorder = Recorder()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        recorder.reads.deferUntilPushSettled(scope, cover = null, parentMessageId = "m1", threadChannelId = "thread-1")
        runCurrent()
        advanceTimeBy(ThreadReplyReadFallbackDelayMillis - 1)
        runCurrent()
        assertTrue(recorder.applied.isEmpty(), "not before the wait")
        advanceTimeBy(2)
        runCurrent()
        assertEquals(listOf<Pair<String, String?>>("m1" to "thread-1"), recorder.applied)
        recorder.reads.applyAll()
        assertEquals(1, recorder.applied.size, "applied once")
        scope.cancel()
    }

    @Test
    fun aPageThatLeavesBeforeTheWaitEndsStillAppliesTheReadOnce() = runTest {
        val recorder = Recorder()
        val scope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        recorder.reads.deferUntilPushSettled(scope, cover = null, parentMessageId = "m1", threadChannelId = "thread-1")
        runCurrent()
        // The page leaves composition: its scope ends, its DisposableEffect applies what is pending.
        scope.cancel()
        recorder.reads.applyAll()
        advanceTimeBy(ThreadReplyReadFallbackDelayMillis * 2)
        runCurrent()
        assertEquals(listOf<Pair<String, String?>>("m1" to "thread-1"), recorder.applied)
    }
}
