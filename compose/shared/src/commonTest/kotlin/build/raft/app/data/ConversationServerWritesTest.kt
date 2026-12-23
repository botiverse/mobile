package build.raft.app.data

import build.raft.app.compat.json.JSONObject
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.network.HEADER_SERVER_ID
import build.raft.app.network.MultipartFile
import build.raft.app.network.RaftHttpExecutor
import build.raft.app.network.RaftHttpExecutorResponse
import build.raft.app.network.RaftRequestPriority
import build.raft.app.network.RaftWireTransferProgress
import build.raft.app.shell.raftConversationStoreScope
import build.raft.app.shell.withRaftConversationServer
import build.raft.app.shell.withRaftShellStoreScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * #proj-mobile:#746: every write a conversation page makes carries the `X-Server-Id` of the server
 * the page was opened under, whichever server its window has selected. The session, the selection,
 * the page data and the request signing are the production ones; only the HTTP executor is fake.
 */
class ConversationServerWritesTest {
    @Test
    fun aPageKeepsNamingItsServerAfterTheWindowSwitches() = runBlocking {
        val window = Window(selected = OPENED)
        val page = window.openPage()

        window.select(OTHER)

        window.assertEveryWriteNames(OPENED, page, this)
    }

    @Test
    fun aSidePaneNamesItsOwnServerWhileTheWindowShowsAnother() = runBlocking {
        val window = Window(selected = OTHER)

        window.assertEveryWriteNames(OPENED, window.openPage(conversationServerId = OPENED), this)
    }

    /** A parent or a pending task: its server travels through the opener's restamp of the live selection. */
    @Test
    fun aConversationOpenedFromAPageOfAnotherServerNamesThatServer() = runBlocking {
        val window = Window(selected = OPENED)
        val first = window.openPage()
        window.select(OTHER)

        val opened = window.openPage(conversationServerId = first.conversationServerId)

        assertEquals(OPENED, opened.initialServerId)
        window.assertEveryWriteNames(OPENED, opened, this)
    }

    /** The host server owns a joint channel; the person writes as the server they opened it from. */
    @Test
    fun aJointChannelNamesTheServerItWasOpenedFromNotItsHost() = runBlocking {
        val window = Window(selected = OPENED)
        val page = window.openPage()

        window.assertEveryWriteNames(OPENED, page, this)
        window.select(JOINT_HOST)
        window.assertEveryWriteNames(OPENED, page, this)
    }

    @Test
    fun aPageOutsideAConversationStillFollowsTheWindow() = runBlocking {
        val window = Window(selected = OPENED)
        val page = window.openPage().windowScope()

        window.select(OTHER)

        assertNull(page.conversationServerId)
        assertEquals(OTHER, window.shellStore.readSession()?.currentServerId)
    }

    @Test
    fun theIdentityOfAPageOutlivesASwitchAndEndsWithTheMembership() = runBlocking {
        val window = Window(selected = OPENED)
        val binding = window.bindings.forServer(OPENED)
        val atOpen = assertNotNull(binding.identity(window.identity()))

        window.select(OTHER)
        val afterSwitch = assertNotNull(binding.identity(window.identity()))

        assertEquals(OPENED, afterSwitch.serverId)
        assertEquals(OPENED, afterSwitch.session.currentServerId)
        assertEquals(atOpen.selectionGeneration, afterSwitch.selectionGeneration, "a send in flight stays admitted")

        val session = assertNotNull(window.processStore.readSession())
        window.processStore.saveSession(session.copy(servers = session.servers.filterNot { it.id == OPENED }))
        assertNull(binding.identity(window.identity()), "the account left the page's server")
    }

    /** A settings page is not a conversation page: once the window moved on, its writes are refused on the device. */
    @Test
    fun aSettingsRouteOfTheOldServerIsStillRefusedAfterASwitch() = runBlocking {
        val window = Window(selected = OPENED)
        val route = AuthenticatedRouteOwner(ENVIRONMENT, "user-1", OPENED)
        assertNotNull(window.identity()?.toAuthenticatedRouteAuthorityReceipt(route))

        window.select(OTHER)

        assertNull(window.identity()?.toAuthenticatedRouteAuthorityReceipt(route))
    }

    private class Window(selected: String) {
        val processStore =
            InMemoryRaftAuthSessionStore(
                StoredAuthSession(
                    user = StoredAuthUser(id = "user-1", email = "user@example.invalid"),
                    accessToken = "access",
                    refreshToken = "refresh",
                    selectedServerId = selected,
                    servers = listOf(OPENED, OTHER, JOINT_HOST).map { StoredAuthServer(id = it, name = it, slug = it) },
                )
            )
        private val executor = RecordingExecutor()
        private val scope = RaftShellStoreScope.create("window", selected)
        private val selection = SelectedServerStore(scope)
        val shellStore = RaftShellAuthSessionStore(processStore, selection)
        val bindings = ConversationServerBindings(shellStore, ::client)

        private fun client(store: RaftAuthSessionStore): RaftNetworkClient =
            SharedRaftNetworkClient(sessionStore = store, baseUrlProvider = { ENVIRONMENT }, executor = executor)

        suspend fun select(serverId: String) {
            // As in the app: the window has read its session before the person can switch servers.
            assertNotNull(shellStore.readSession())
            shellStore.updateSelectedServer(serverId, serverId)
        }

        /** Page data as `openRaftPage` leaves it: the shell fields always name the live selection. */
        fun openPage(conversationServerId: String? = null): RaftShellStoreScope =
            JSONObject()
                .withRaftConversationServer(conversationServerId)
                .withRaftShellStoreScope(childNavigationStoreScope(scope, selection))
                .raftConversationStoreScope("fallback")

        suspend fun identity(): ThreadReplyCacheIdentitySnapshot? =
            ThreadReplyCacheIdentityAuthority(
                sessionStore = processStore,
                selectedServerStore = selection,
                authContextProvider = {
                    ProcessPresenceAuthContext(
                        environmentId = ENVIRONMENT,
                        accountId = "user-1",
                        authorityGeneration = 1L,
                        writeGeneration = 1L,
                    )
                },
                environmentIdProvider = { ENVIRONMENT },
            ).capture()

        suspend fun assertEveryWriteNames(serverId: String, page: RaftShellStoreScope, tasks: CoroutineScope) {
            executor.writes.clear()
            val pageServer = assertNotNull(page.conversationServerId)
            val binding = bindings.forServer(pageServer)
            // The coordinator is process-wide, so its own client follows the last selected server.
            val coordinator =
                ReadReceiptCoordinator(
                    scope = tasks,
                    repository = RealReadReceiptRepository(processStore, client(processStore)),
                )
            sendPageWrites(binding.authStore, binding.networkClient)
            coordinator.markUnread(ReadReceiptOwner(ENVIRONMENT, "user-1", pageServer), CHANNEL)

            assertEquals(PageWrites.associateWith { setOf<String?>(serverId) }, executor.writes.toMap())
        }

        private suspend fun sendPageWrites(session: RaftAuthSessionStore, client: RaftNetworkClient) {
            val thread = NetworkRaftThreadApi(client)
            thread.sendMessage(CHANNEL.value, "hello", asTask = false, attachmentIds = emptyList(), randomId = "random-1")
            thread.addReaction("message-1", "👍")
            thread.markChannelReadToSeq(CHANNEL.value, 7L)
            RealConversationRepository(session, client).getReplyThread(CHANNEL, MessageId("message-1"), limit = 25)
            RaftMessageMutationNetworkApi(client).edit(
                serverId = ServerId(assertNotNull(session.readSession()?.currentServerId)),
                messageId = "message-1",
                content = "edited",
                expectedRevision = 1L,
                requestId = "request-1",
            )
            NetworkRaftTasksApi(client).updateTaskStatus(TaskId("task-1"), TaskStatus.InReview)
            val channels = RealChannelRepository(session, client)
            channels.updateChannel(CHANNEL, ChannelVisibility.Private)
            channels.archiveChannel(CHANNEL)
            channels.leaveChannel(CHANNEL)
            channels.deleteChannel(CHANNEL)
            RealMemberRepository(session, client).changeChannelMemberRole(
                DataRequestPriority.Foreground,
                ChangeChannelMemberRoleRequest(CHANNEL, MemberId("user-2"), MemberKind.Human, ChannelMemberRole.Admin),
            )
            RealJointChannelRepository(client).disconnect(CHANNEL)
        }
    }

    /** Every write's `X-Server-Id`, by method and path. */
    private class RecordingExecutor : RaftHttpExecutor {
        val writes = mutableMapOf<String, MutableSet<String?>>()

        override suspend fun execute(
            priority: RaftRequestPriority,
            url: String,
            method: String,
            headers: Map<String, String>,
            bodyText: String?,
            jsonBody: Boolean,
        ): RaftHttpExecutorResponse {
            if (method != "GET") {
                val path = url.removePrefix(ENVIRONMENT).trimStart('/').substringBefore('?')
                writes.getOrPut("$method $path") { mutableSetOf() } += headers[HEADER_SERVER_ID]
            }
            return RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
        }

        override suspend fun executeMultipart(
            priority: RaftRequestPriority,
            url: String,
            fields: Map<String, String>,
            files: List<MultipartFile>,
            headers: Map<String, String>,
            onUploadProgress: ((RaftWireTransferProgress) -> Unit)?,
        ): RaftHttpExecutorResponse = error("no upload in this test")
    }

    private companion object {
        const val ENVIRONMENT = "https://api.raft.build/api"
        const val OPENED = "server-opened"
        const val OTHER = "server-other"
        const val JOINT_HOST = "server-joint-host"
        val CHANNEL = ChannelId("channel-1")
        val PageWrites =
            setOf(
                "POST v2/messages",
                "POST messages/message-1/reactions",
                "POST channels/channel-1/read",
                "POST channels/channel-1/unread",
                "POST channels/channel-1/threads",
                "PATCH messages/message-1",
                "PATCH tasks/task-1/status",
                "PATCH channels/channel-1",
                "POST channels/channel-1/archive",
                "POST channels/channel-1/leave",
                "DELETE channels/channel-1",
                "PATCH channels/channel-1/members/user/user-2/role",
                "POST channels/channel-1/disconnect",
            )
    }
}
