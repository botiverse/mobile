package build.raft.app

import build.raft.app.SharedThreadStoreTest.Companion.basePayload
import build.raft.app.SharedThreadStoreTest.Companion.messagesResponse
import build.raft.app.SharedThreadStoreTest.Companion.sampleSession
import build.raft.app.SharedThreadStoreTest.FakeThreadApi
import build.raft.app.data.InMemoryRaftAuthSessionStore
import build.raft.app.data.TaskConversationHeaderState
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.thread.SharedThreadIntent
import build.raft.app.thread.SharedThreadStore
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ThreadChannelRenameLiveTest {
    @Test
    fun channelUpdatedWithArchivedNullAndNewNameUpdatesOpenChannelTitleAndSubtitle() = runTest {
        val dataSource =
            testSharedThreadDataSource(
                networkApi = FakeThreadApi(bodyText = messagesResponse("hello", channelId = "channel-1", historyLimited = false)),
                storeScope = backgroundScope,
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                cacheEnvironmentIdProvider = { TestThreadEnvironmentId },
            )
        val store = SharedThreadStore(dataSource = dataSource, scope = backgroundScope)
        store.accept(
            SharedThreadIntent.Start(
                basePayload().copy(
                    title = "old-name",
                    subtitle = "old desc",
                )
            )
        )

        val renameFrame =
            assertIs<RealtimeRefreshRequired>(
                RealtimeEventMapper().map(
                    RealtimeSocketEvents.ChannelUpdated,
                    """
                    {
                      "channel": {
                        "id": "channel-1",
                        "serverId": "server-1",
                        "name": "new-name",
                        "description": "new desc",
                        "archivedAt": null
                      }
                    }
                    """.trimIndent()
                )
            )
        store.accept(SharedThreadIntent.ApplyRealtimeEvent(renameFrame))

        assertEquals("new-name", store.state.value.payload.title)
        assertEquals("new desc", store.state.value.payload.subtitle)
        assertFalse(store.state.value.payload.channelArchived)

        val archiveAndRenameFrame =
            assertIs<RealtimeRefreshRequired>(
                RealtimeEventMapper().map(
                    RealtimeSocketEvents.ChannelUpdated,
                    """
                    {
                      "channel": {
                        "id": "channel-1",
                        "serverId": "server-1",
                        "name": "archived-name",
                        "description": null,
                        "archivedAt": "2026-12-25T10:00:00.000Z"
                      }
                    }
                    """.trimIndent()
                )
            )
        store.accept(SharedThreadIntent.ApplyRealtimeEvent(archiveAndRenameFrame))

        assertEquals("archived-name", store.state.value.payload.title)
        assertEquals(null, store.state.value.payload.subtitle)
        assertTrue(store.state.value.payload.channelArchived)
    }

    @Test
    fun taskConversationHeaderChromeAppliesChannelNameOverrideForChannelsOnly() {
        val headerState = TaskConversationHeaderState(conversationChannelId = ChannelId("task-conv-1"))
        val channelTask =
            TaskSummary(
                id = TaskId("t-7"),
                title = "Fix rename",
                status = TaskStatus.InProgress,
                taskNumber = 7,
                channelId = ChannelId("ch-1"),
                channelName = "old-name",
                channelType = "channel",
                updatedAtLabel = "now",
            )
        val channelChrome =
            channelTask.taskConversationHeaderChrome(
                state = headerState,
                summarized = false,
                headFloatOpen = false,
                onToggleHeadFloat = {},
                onViewInChannel = {},
                onToggleFollow = {},
                channelNameOverride = "#new-name",
            )
        assertEquals("#new-name:#7", channelChrome.ref)

        val dmTask =
            channelTask.copy(
                channelId = ChannelId("dm-1"),
                channelName = "dm-slug",
                channelType = "dm",
            )
        val dmChrome =
            dmTask.taskConversationHeaderChrome(
                state = headerState,
                summarized = false,
                headFloatOpen = false,
                onToggleHeadFloat = {},
                onViewInChannel = {},
                onToggleFollow = {},
                dmPeerName = "alice",
                channelNameOverride = "should-not-override-dm",
            )
        assertEquals("dm:@alice:#7", dmChrome.ref)
    }
}
