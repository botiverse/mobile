package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.InboxItemKind
import build.raft.app.model.ServerId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * #wg-mobile-sync:#516: a conversation Done is sent to the conversation's own server. A Done
 * flushed from another server's Activity list (pressed on server A, sent after switching to B) goes
 * to A, as an object row's Done already does, not to the selected server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ActivityDoneOwnServerTest {

    @Test
    fun aConversationDoneFlushedAfterAServerSwitchGoesToTheRowsServer() = runTest {
        val auth = InMemoryRaftAuthSessionStore(twoServerSession(selected = "server-a"))
        val inbox =
            ServerRecordingInbox(
                initialSnapshots =
                    listOf(
                        snapshot(
                            listOf(
                                activityItem("channel-a").copy(readStateLatestActivitySeq = "10"),
                                threadItem("thread-a").copy(readStateLatestActivitySeq = "10"),
                            ),
                            serverId = "server-a",
                        ),
                        snapshot(listOf(activityItem("channel-b").copy(readStateLatestActivitySeq = "10")), serverId = "server-b"),
                    )
            )
        val conversations = ServerRecordingConversations()
        val store = activityStore(backgroundScope, inbox, conversationRepository = conversations, authStore = auth)
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        val channelA = store.state.value.items.first { it.kind == InboxItemKind.Channel }
        val threadA = store.state.value.items.first { it.kind == InboxItemKind.Thread }

        auth.saveSession(twoServerSession(selected = "server-b"))
        store.dispatch(SharedActivityIntent.ServerSelected("server-b"))
        runCurrent()
        assertEquals("server-b", store.state.value.ownerServerId)

        store.dispatch(SharedActivityIntent.MarkDone(channelA, listOwnerUserId = "user-1", listOwnerServerId = "server-a"))
        store.dispatch(SharedActivityIntent.MarkDone(threadA, listOwnerUserId = "user-1", listOwnerServerId = "server-a"))
        runCurrent()

        assertEquals(listOf(ChannelId("channel-a")), inbox.doneChannelIds)
        assertEquals(listOf<ServerId?>(ServerId("server-a")), inbox.doneServerIds, "not the selected server-b")
        assertEquals(listOf(ChannelId("thread-a")), conversations.doneThreadChannelIds)
        assertEquals(listOf<ServerId?>(ServerId("server-a")), conversations.doneThreadServerIds)

        val channelB = store.state.value.items.first { it.kind == InboxItemKind.Channel }
        store.dispatch(SharedActivityIntent.MarkDone(channelB))
        runCurrent()
        assertEquals(ServerId("server-b"), inbox.doneServerIds.last(), "a Done in the list shown names its server")
    }

    @Test
    fun theRepositoriesSendADoneToTheServerItNames() = runTest {
        val auth = InMemoryRaftAuthSessionStore(twoServerSession(selected = "server-b"))
        val network = RecordingNetworkClient()
        val inbox = RealInboxRepository(auth, network, parseDispatcher = UnconfinedTestDispatcher(testScheduler))
        val conversations = RealConversationRepository(auth, network)

        val inboxDone = inbox.markDone(ServerId("server-a"), ChannelId("channel-a"), InboxDoneFrontier.Storage("12"))
        val threadDone = conversations.markThreadDone(ServerId("server-a"), ChannelId("thread-a"), InboxDoneFrontier.Storage("12"))
        inbox.markDone(ChannelId("channel-b"), InboxDoneFrontier.Storage("12"))
        conversations.markThreadDone(ChannelId("thread-b"), InboxDoneFrontier.Storage("12"))

        assertTrue(inboxDone !is DataResult.Error && inboxDone !is DataResult.NoPermission, "$inboxDone")
        assertTrue(threadDone !is DataResult.Error && threadDone !is DataResult.NoPermission, "$threadDone")
        assertEquals(
            listOf(
                "channels/inbox/done" to ServerId("server-a"),
                "channels/threads/done" to ServerId("server-a"),
                "channels/inbox/done" to null,
                "channels/threads/done" to null,
            ),
            network.sent,
        )
    }

    @Test
    fun aDoneNamingAServerTheAccountDoesNotHaveIsNotSent() = runTest {
        val auth = InMemoryRaftAuthSessionStore(twoServerSession(selected = "server-b"))
        val network = RecordingNetworkClient()
        val inbox = RealInboxRepository(auth, network, parseDispatcher = UnconfinedTestDispatcher(testScheduler))
        val conversations = RealConversationRepository(auth, network)

        val inboxDone = inbox.markDone(ServerId("server-x"), ChannelId("channel-x"), InboxDoneFrontier.Legacy)
        val threadDone = conversations.markThreadDone(ServerId("server-x"), ChannelId("thread-x"), InboxDoneFrontier.Legacy)

        assertTrue(inboxDone is DataResult.NoPermission, "$inboxDone")
        assertTrue(threadDone is DataResult.NoPermission, "$threadDone")
        assertEquals(emptyList(), network.sent)
    }

    /**
     * Records the server each Done names. Not by overriding it in the shared fakes: a test
     * repository that delegates `by FakeInboxRepository` would then skip its own markDone.
     */
    private class ServerRecordingInbox(
        initialSnapshots: List<InboxSnapshot>,
        private val fake: FakeInboxRepository = FakeInboxRepository(initialSnapshots),
    ) : InboxRepository by fake {
        val doneChannelIds: List<ChannelId> get() = fake.doneChannelIds
        val doneServerIds = mutableListOf<ServerId?>()

        override suspend fun markDone(
            serverId: ServerId?,
            channelId: ChannelId,
            frontier: InboxDoneFrontier,
        ): DataResult<InboxDoneResult> {
            doneServerIds += serverId
            return fake.markDone(channelId, frontier)
        }
    }

    private class ServerRecordingConversations(
        private val fake: FakeConversationRepository = FakeConversationRepository(),
    ) : ConversationRepository by fake {
        val doneThreadChannelIds: List<ChannelId> get() = fake.doneThreadChannelIds
        val doneThreadServerIds = mutableListOf<ServerId?>()

        override suspend fun markThreadDone(
            serverId: ServerId?,
            threadChannelId: ChannelId,
            frontier: InboxDoneFrontier,
        ): DataResult<ThreadActionResult> {
            doneThreadServerIds += serverId
            return fake.markThreadDone(threadChannelId, frontier)
        }
    }

    private class RecordingNetworkClient : RaftNetworkClient {
        val sent = mutableListOf<Pair<String, ServerId?>>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            sent += path to serverIdOverride
            val body =
                if (path == "channels/threads/done") {
                    """{"ok":true,"threadChannelId":"${if (serverIdOverride != null) "thread-a" else "thread-b"}"}"""
                } else {
                    """{"ok":true}"""
                }
            return HomeNetworkResponse(code = 200, bodyText = body)
        }
    }

    private fun twoServerSession(selected: String): StoredAuthSession =
        sampleSession(userId = "user-1", serverId = selected).copy(
            servers = listOf(StoredAuthServer(id = "server-a", name = "A"), StoredAuthServer(id = "server-b", name = "B")),
        )
}
