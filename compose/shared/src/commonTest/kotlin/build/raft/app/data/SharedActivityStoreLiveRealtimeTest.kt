package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberPresenceUpdated
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.NotificationLevelChanged
import build.raft.app.model.Presence
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.model.ServerId
import build.raft.app.model.TaskDeleted
import build.raft.app.model.TaskId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Hands feedback bc6e392e (Android 1.15.2): the AppShell domain sink applies Activity realtime
 * under the realtime authority registry lock. Waiting there for an Activity load held every later
 * realtime event; the live apply returns as soon as the patch is applied.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SharedActivityStoreLiveRealtimeTest {
    @Test
    fun liveApplyPatchesWhileActivityLoadIsStillOnTheNetwork() = runTest {
        val row = threadItem("thread-1").copy(replyCount = 1, latestActivitySeq = "20")
        val secondLoad = CompletableDeferred<Unit>()
        val inbox =
            FakeInboxRepository(
                initialSnapshots = listOf(snapshot(listOf(row))),
                beforeInitialLoad = { call -> if (call >= 2) secondLoad.await() }
            )
        val store = activityStore(backgroundScope, inbox, nowMillis = { testScheduler.currentTime })
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        store.dispatch(SharedActivityIntent.Refresh)
        runCurrent()
        assertEquals(2, inbox.initialLoadCount, "the refresh load is on the network")
        val reply = SharedActivityIntent.ApplyRealtimeEvent(MessageNew(message("reply-2", channelId = "thread-1", seq = 21L)))

        val live = async { store.applyLiveRealtime(reply) }
        runCurrent()

        assertTrue(live.isCompleted, "the live apply must not wait for the in-flight Activity load")
        assertEquals(MessageId("reply-2"), store.state.value.items.single().latestActivityMessageId)
        val settled = async { store.acceptRealtime(reply) }
        runCurrent()
        assertFalse(settled.isCompleted, "acceptRealtime keeps its settle contract for callers that need it")
        secondLoad.complete(Unit)
        settled.cancel()
    }

    @Test
    fun presenceNoiseDoesNotBlockSilentPullAndTaskDeleteRemindersPrefsReconcileActivity() = runTest {
        val taskRow =
            threadItem("task-ch-1").copy(
                key = "task:task-1",
                taskConversation = InboxTaskConversation(taskId = TaskId("task-1"), taskTitle = "Fix"),
            )
        val inbox = FakeInboxRepository(initialSnapshots = listOf(snapshot(listOf(taskRow))))
        val store =
            activityStore(
                backgroundScope,
                inbox,
                realtimeBackgroundRefreshIntervalMillis = 1_000L,
                nowMillis = { testScheduler.currentTime },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(1, inbox.initialLoadCount)

        // Wait past LoadInitial's coalesce window, then deliver presence noise: must not block SilentPull.
        advanceTimeBy(RAFT_FRESHNESS_COALESCE_MILLIS + 1_000L)
        store.applyLiveRealtime(
            SharedActivityIntent.ApplyRealtimeEvent(
                MemberPresenceUpdated(memberId = MemberId("agent-1"), presence = Presence.Active),
            ),
        )
        advanceTimeBy(2_000L)
        store.dispatch(SharedActivityIntent.SilentPull)
        runCurrent()
        assertEquals(2, inbox.initialLoadCount, "presence noise must not block SilentPull")

        // TaskDeleted for a shown task row schedules background reconcile.
        store.applyLiveRealtime(
            SharedActivityIntent.ApplyRealtimeEvent(
                TaskDeleted(taskId = TaskId("task-1"), conversationChannelId = ChannelId("task-ch-1")),
            ),
        )
        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(3, inbox.initialLoadCount, "TaskDeleted reconciles shown task row")

        // Reminders refresh signal reconciles Activity.
        store.applyLiveRealtime(
            SharedActivityIntent.ApplyRealtimeEvent(
                RealtimeRefreshRequired(scope = RealtimeRefreshScope.Reminders, reason = "reminder:fired", serverId = ServerId("server-1")),
            ),
        )
        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(4, inbox.initialLoadCount, "Reminders refresh signal reconciles Activity")

        // NotificationLevelChanged reconciles Activity for the bound server.
        store.applyLiveRealtime(
            SharedActivityIntent.ApplyRealtimeEvent(
                NotificationLevelChanged(
                    serverId = ServerId("server-1"),
                    scope = "channel",
                    scopeId = "ch-1",
                    level = "muted",
                    prefsVersion = 3L,
                ),
            ),
        )
        advanceTimeBy(1_001L)
        runCurrent()
        assertEquals(5, inbox.initialLoadCount, "NotificationLevelChanged reconciles Activity")
    }
}
