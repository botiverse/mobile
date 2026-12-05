package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.TaskId
import build.raft.app.model.ThreadId
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import build.raft.app.network.sync.SyncCoreViewerStateWrite
import build.raft.app.network.sync.SyncCoreViewerStateWriteCoordinator
import build.raft.app.network.sync.SyncCoreViewerWriteSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Sync Core Cut 4 (`dm:@artin:#191`):
 * - Unified [SyncCoreViewerStateWriteCoordinator] coordinates cross-surface `MarkedUnread`
 *   (both counted and dot-only), `MarkedDone`, and `ThreadFollowChanged` atomically at 0ms
 *   between [SharedHomeStore], [SharedActivityStore], and [SharedFollowedTaskUnreadStore].
 * - Strict `(environmentId, serverId, principalId)` owner isolation prevents cross-server and
 *   cross-account leaks, and source tagging prevents redundant self-projection.
 */
@OptIn(ExperimentalCoroutinesApi::class, RaftCoreInternalApi::class)
class SyncCoreViewerStateWriteCoordinationTest {
    @Test
    fun markUnreadAndMarkDoneCoordinateBidirectionallyBetweenHomeAndActivity() = runTest {
        val home = homeHarness(unread = 0)
        val activity = activityHarness(unread = 0)
        val coordinator =
            SyncCoreViewerStateWriteCoordinator(
                onWrite = { write ->
                    home.store.applyLocalViewerStateWrite(write)
                    activity.store.applyLocalViewerStateWrite(write)
                }
            )

        // 1. Mark unread from Home -> Activity row flips unread at 0ms (Home ignores its own source).
        coordinator.publish(
            SyncCoreViewerStateWrite.MarkedUnread(
                owner = home.owner,
                channelId = ChannelId("channel-1"),
                unreadCount = 1,
                source = SyncCoreViewerWriteSource.Home,
            )
        )
        assertEquals(0, home.channel().unreadCount, "Home skips self-originated MarkedUnread")
        assertEquals(1, activity.row().unreadCount, "Activity reflects Home MarkedUnread at 0ms")
        assertEquals(1, activity.store.state.value.totalUnreadCount)

        // 2. Mark unread from Activity -> Home row flips unread at 0ms (Activity ignores its own source).
        coordinator.publish(
            SyncCoreViewerStateWrite.MarkedUnread(
                owner = home.owner,
                channelId = ChannelId("channel-1"),
                unreadCount = 2,
                source = SyncCoreViewerWriteSource.Activity,
            )
        )
        assertEquals(2, home.channel().unreadCount, "Home reflects Activity MarkedUnread at 0ms")
        assertEquals(1, activity.row().unreadCount, "Activity skips self-originated MarkedUnread")

        // 3. Mark Done from Activity -> Home channel unread and markedUnread dot clear to 0 at 0ms.
        coordinator.publish(
            SyncCoreViewerStateWrite.MarkedDone(
                owner = home.owner,
                channelId = ChannelId("channel-1"),
            )
        )
        assertEquals(0, home.channel().unreadCount, "Home clears unread on Activity MarkedDone at 0ms")
        assertFalse("channel-1" in home.snapshot().markedUnreadIds)

        // 4. Dot-only MarkedUnread (`markedUnread = true`, `unreadCount = 0`) projects without inflating counts.
        coordinator.publish(
            SyncCoreViewerStateWrite.MarkedUnread(
                owner = home.owner,
                channelId = ChannelId("channel-1"),
                unreadCount = 0,
                markedUnread = true,
                source = SyncCoreViewerWriteSource.Activity,
            )
        )
        assertEquals(0, home.channel().unreadCount)
        assertTrue("channel-1" in home.snapshot().markedUnreadIds)

        coordinator.publish(
            SyncCoreViewerStateWrite.MarkedUnread(
                owner = home.owner,
                channelId = ChannelId("channel-1"),
                unreadCount = 0,
                markedUnread = true,
                source = SyncCoreViewerWriteSource.Home,
            )
        )
        assertTrue(activity.row().markedUnread)
        assertEquals(1, activity.store.state.value.totalUnreadCount)

        home.scope.cancel()
        activity.scope.cancel()
    }

    @Test
    fun ownerPartitionIsolatesCrossServerAndCrossPrincipalViewerWrites() = runTest {
        val home = homeHarness(unread = 2)
        val activity = activityHarness(unread = 0)
        val coordinator =
            SyncCoreViewerStateWriteCoordinator(
                onWrite = { write ->
                    home.store.applyLocalViewerStateWrite(write)
                    activity.store.applyLocalViewerStateWrite(write)
                }
            )

        coordinator.publish(
            SyncCoreViewerStateWrite.MarkedDone(
                owner = home.owner.copy(serverId = "server-other"),
                channelId = ChannelId("channel-1"),
            )
        )
        coordinator.publish(
            SyncCoreViewerStateWrite.MarkedDone(
                owner = home.owner.copy(principalId = "user-other"),
                channelId = ChannelId("channel-1"),
            )
        )
        assertEquals(2, home.channel().unreadCount)

        coordinator.publish(
            SyncCoreViewerStateWrite.MarkedUnread(
                owner = home.owner.copy(serverId = "server-other"),
                channelId = ChannelId("channel-1"),
                unreadCount = 1,
                source = SyncCoreViewerWriteSource.Home,
            )
        )
        coordinator.publish(
            SyncCoreViewerStateWrite.MarkedUnread(
                owner = home.owner.copy(principalId = "user-other"),
                channelId = ChannelId("channel-1"),
                unreadCount = 1,
                source = SyncCoreViewerWriteSource.Home,
            )
        )
        assertEquals(0, activity.row().unreadCount)

        home.scope.cancel()
        activity.scope.cancel()
    }

    @Test
    fun markDoneAndUnfollowClearFollowedTaskUnreadStoreImmediately() = runTest {
        val entries =
            setOf(
                FollowedTaskUnreadEntry(conversationId = "task-conv-1", taskId = "task-1"),
                FollowedTaskUnreadEntry(conversationId = "task-conv-2", taskId = "task-2"),
            )
        val dataSource =
            object : FollowedTaskUnreadDataSource {
                override suspend fun readUnreadTaskConversationIds(
                    serverId: ServerId,
                    fetchReason: InboxFetchReason,
                ): Set<String> = entries.mapTo(linkedSetOf()) { it.conversationId }

                override suspend fun readUnreadTaskEntries(
                    serverId: ServerId,
                    fetchReason: InboxFetchReason,
                ): Set<FollowedTaskUnreadEntry> = entries
            }
        val taskUnreadStore =
            SharedFollowedTaskUnreadStore(
                dataSource = dataSource,
                scope = this,
                appForeground = MutableStateFlow(true),
            )
        taskUnreadStore.load("server-1")
        runCurrent()
        assertTrue(taskUnreadStore.state.value.hasUnreadFor("server-1"))
        assertTrue("task-conv-1" in taskUnreadStore.state.value.unreadConversationIdsFor("server-1"))
        assertTrue("task-conv-2" in taskUnreadStore.state.value.unreadConversationIdsFor("server-1"))

        val coordinator =
            SyncCoreViewerStateWriteCoordinator(
                onWrite = { write ->
                    when (write) {
                        is SyncCoreViewerStateWrite.MarkedDone ->
                            taskUnreadStore.markConversationRead(write.owner.serverId, write.channelId, write.taskId)
                        is SyncCoreViewerStateWrite.ThreadFollowChanged ->
                            if (!write.following) {
                                taskUnreadStore.markConversationUnfollowed(write.owner.serverId, write.channelId, write.taskId)
                            }
                        else -> Unit
                    }
                }
            )
        val owner =
            SyncCoreLocalWriteOwner(
                environmentId = "https://api.raft.build",
                serverId = "server-1",
                principalId = "user-1",
            )

        coordinator.publish(
            SyncCoreViewerStateWrite.MarkedDone(
                owner = owner,
                channelId = ChannelId("task-conv-1"),
                taskId = TaskId("task-1"),
            )
        )
        assertFalse("task-conv-1" in taskUnreadStore.state.value.unreadConversationIdsFor("server-1"))
        assertFalse("task-1" in taskUnreadStore.state.value.unreadTaskIdsFor("server-1"))
        assertTrue(taskUnreadStore.state.value.hasUnreadFor("server-1"))

        coordinator.publish(
            SyncCoreViewerStateWrite.ThreadFollowChanged(
                owner = owner,
                channelId = ChannelId("task-conv-2"),
                following = false,
                taskId = TaskId("task-2"),
            )
        )
        assertFalse("task-conv-2" in taskUnreadStore.state.value.unreadConversationIdsFor("server-1"))
        assertFalse("task-2" in taskUnreadStore.state.value.unreadTaskIdsFor("server-1"))
        assertFalse(taskUnreadStore.state.value.hasUnreadFor("server-1"))
    }

    private class HomeHarness(
        val scope: CoroutineScope,
        val store: SharedHomeStore,
        val owner: SyncCoreLocalWriteOwner,
    ) {
        fun snapshot(): HomeSnapshot = (store.state.value.content as SharedHomeContentState.Content).snapshot

        fun channel(): HomeChannelRow = snapshot().channels.single()
    }

    private class ActivityHarness(
        val scope: CoroutineScope,
        val store: SharedActivityStore,
    ) {
        fun row(): InboxItem = store.state.value.items.single()
    }

    private suspend fun TestScope.homeHarness(unread: Int): HomeHarness {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val session = authSessionFixture()
        val viewer =
            MemberProfile(
                id = MemberId("user-1"),
                displayName = "Me",
                handle = "me@example.com",
                kind = MemberKind.Human,
                presence = Presence.Active,
            )
        val snapshot =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "One", unreadCount = unread),
                currentMember = viewer,
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("channel-1"),
                            channelId = ChannelId("channel-1"),
                            name = "general",
                            unreadCount = unread,
                            unreadCountKnown = true,
                            lastMessageId = MessageId("m-10"),
                            lastMessageSeq = 10L,
                            lastMessagePreview = "hi",
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = unread,
                serverUnreadCounts = mapOf("server-1" to unread),
            )
        val store =
            SharedHomeStore(
                authStore = InMemoryRaftAuthSessionStore(session),
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = InMemoryRaftAuthSessionStore(session),
                        api = GatedChannelsHomeApi(gateFromCall = Int.MAX_VALUE),
                        parseHome = { _, _ -> DataResult.Content(snapshot) },
                    ),
                scope = scope,
            )
        store.accept(SharedHomeIntent.Start)
        return HomeHarness(
            scope = scope,
            store = store,
            owner =
                SyncCoreLocalWriteOwner(
                    environmentId = "https://api.raft.build",
                    serverId = "server-1",
                    principalId = "user-1",
                ),
        )
    }

    private suspend fun TestScope.activityHarness(unread: Int): ActivityHarness {
        val scope = CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler))
        val auth = InMemoryRaftAuthSessionStore(authSessionFixture())
        val item =
            InboxItem(
                key = "channel:channel-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("channel-1"),
                channelName = "general",
                unreadCount = unread,
                lastMessageId = MessageId("m-10"),
                lastMessagePreview = "hi",
                latestActivitySeq = "10",
            )
        val inbox =
            FakeInboxRepository(
                initialSnapshots =
                    listOf(
                        InboxSnapshot(
                            server = ServerSummary(ServerId("server-1"), "One", unreadCount = unread),
                            items = listOf(item),
                            totalUnreadCount = unread,
                            hasMore = false,
                        )
                    )
            )
        val store = activityStore(scope, inbox, authStore = auth)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        return ActivityHarness(scope = scope, store = store)
    }
}
