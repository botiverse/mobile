package build.raft.app.thread

import build.raft.app.nav.RaftConversationOpenAttribution
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ThreadSyncCoreReplyWorkRunnerTest {
    @AfterTest
    fun tearDown() {
        RaftConversationOpenAttribution.endWindow(0L)
        RaftConversationOpenAttribution.clockNanos = null
    }

    @Test
    fun offMainThreadWorkRunsInline() {
        val scope = CoroutineScope(Job())
        val runner = ThreadSyncCoreReplyWorkRunner(scope, isOnMainThread = { false })
        var ran = false
        runner.run { ran = true }
        assertTrue(ran, "off the main thread the work runs before run() returns")
        scope.cancel()
    }

    @Test
    fun mainThreadWorkIsQueuedOnTheRunnerDispatcherInIssueOrder() = runTest {
        val queue = StandardTestDispatcher(testScheduler)
        val runner = ThreadSyncCoreReplyWorkRunner(this, dispatcher = queue, isOnMainThread = { true })
        val order = mutableListOf<String>()
        runner.run { order += "commit-1" }
        runner.run { order += "ingest-2" }
        runner.run { order += "commit-3" }
        assertEquals(emptyList(), order, "nothing runs on the calling (main) thread")
        advanceUntilIdle()
        assertEquals(listOf("commit-1", "ingest-2", "commit-3"), order)
    }

    @Test
    fun queuedWorkStillRunsWhenTheStoreScopeIsCancelled() {
        val testScope = TestScope()
        val queue = StandardTestDispatcher(testScope.testScheduler)
        val storeScope = CoroutineScope(Job())
        val runner = ThreadSyncCoreReplyWorkRunner(storeScope, dispatcher = queue, isOnMainThread = { true })
        var committed = false
        runner.run { committed = true }
        storeScope.cancel()
        testScope.advanceUntilIdle()
        assertTrue(committed, "a started rebaseline generation must not stay parked")
    }

    @Test
    fun reportsRebaselineTimeAndThreadInsideAnOpenWindow() = runTest {
        RaftConversationOpenAttribution.clockNanos = { 0L }
        RaftConversationOpenAttribution.beginWindow()
        val queue = StandardTestDispatcher(testScheduler)
        ThreadSyncCoreReplyWorkRunner(this, dispatcher = queue, isOnMainThread = { false }).run { }
        val snapshot = RaftConversationOpenAttribution.endWindow(0L)!!
        assertEquals(1, snapshot.replyRebaselineCount)
        assertEquals(false, snapshot.replyRebaselineOnMain)
    }
}
