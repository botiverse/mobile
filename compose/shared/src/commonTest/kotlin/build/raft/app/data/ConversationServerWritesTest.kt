package build.raft.app.data

import build.raft.app.HomeMessageOpenRequest
import build.raft.app.MemberDetailAccessMode
import build.raft.app.MemberDetailIdentity
import build.raft.app.RaftAdaptivePaneLayout
import build.raft.app.RaftAdaptivePaneState
import build.raft.app.RaftAdaptiveWorkspaceState
import build.raft.app.RaftCreatedAgentToastCopy
import build.raft.app.ThreadLaunchConversationIdentity
import build.raft.app.base.BridgeModule
import build.raft.app.buildThreadLaunchConversationIdentity
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.members.MemberDetailRouteState
import build.raft.app.members.MembersDirectMessageEligibility
import build.raft.app.members.loadRemoteAgentProfileOnlyRoute
import build.raft.app.members.memberDetailInitialRouteState
import build.raft.app.members.memberDetailStoreScope
import build.raft.app.members.membersDirectMessageEligibility
import build.raft.app.members.openMembersDirectMessageResult
import build.raft.app.members.openMembersLoungeResult
import build.raft.app.members.openMembersMessageTarget
import build.raft.app.members.reminders.openMemberDetailReminderRunTask
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.ThreadId
import build.raft.app.network.HEADER_SERVER_ID
import build.raft.app.network.MultipartFile
import build.raft.app.network.RaftHttpExecutor
import build.raft.app.network.RaftHttpExecutorResponse
import build.raft.app.network.RaftRequestPriority
import build.raft.app.network.RaftWireTransferProgress
import build.raft.app.openChannelSettingsConversation
import build.raft.app.openCreatedAgentDirectMessage
import build.raft.app.openAgentLounge
import build.raft.app.openMemberDirectMessage
import build.raft.app.openPinnedMemberDirectMessage
import build.raft.app.settings.SearchEntityResult
import build.raft.app.settings.SearchEntityType
import build.raft.app.settings.appShellDirectMessageOpenInShellAllowed
import build.raft.app.settings.openHomeSearchEntity
import build.raft.app.settings.openSettingsArchivedChannel
import build.raft.app.settings.openStandaloneHomeMessageRequest
import build.raft.app.shell.AppShellPushSelectionHold
import build.raft.app.shell.raftConversationServerIdOrNull
import build.raft.app.shell.raftConversationStoreScope
import build.raft.app.shell.withRaftConversationServer
import build.raft.app.shell.withRaftShellStoreScope
import build.raft.app.thread.RaftThreadWebLinkTarget
import build.raft.app.thread.THREAD_PAGE
import build.raft.app.thread.threadLaunchPayloadOrNull
import build.raft.app.toKuiklyJson
import build.raft.app.toRaftAdaptiveDetailIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #proj-mobile:#746 and #proj-mobile:#748: every write a conversation page or Activity row makes
 * carries the `X-Server-Id` of the server the conversation was opened under, whichever server its
 * window has selected. The session, the selection, the page data and the request signing are the
 * production ones; only the HTTP executor is fake.
 */
@OptIn(ExperimentalCoroutinesApi::class)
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

    /**
     * #proj-mobile:#748: "Mark unread" on an Activity row names the row's own server (even after
     * the window switches, and for a joint channel names the opener's server rather than the host).
     */
    @Test
    fun activityRowMarkUnreadKeepsNamingTheRowsServerAfterASwitch() = runTest {
        val window =
            Window(
                selected = OPENED,
                responder = { method, path ->
                    if (method == "POST" && path.endsWith("/unread")) {
                        """{"ok":true,"readStateVersion":2,"maxReadSeq":10,"unreadCount":1,"markedUnread":true,"outcome":"marked"}"""
                    } else {
                        "{}"
                    }
                },
            )
        val regularRow =
            InboxItem(
                key = "channel:channel-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("channel-1"),
                channelName = "general",
                channelKind = ConversationKind.Channel,
                channelType = "channel",
                unreadCount = 0,
            )
        val jointRow =
            InboxItem(
                key = "channel:joint-channel-1",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("joint-channel-1"),
                channelName = "joint-general",
                channelKind = ConversationKind.Joint,
                channelType = "joint",
                unreadCount = 0,
            )
        val initialSnapshot =
            InboxSnapshot(
                server = ServerSummary(id = ServerId(OPENED), name = OPENED),
                items = listOf(regularRow, jointRow),
                totalUnreadCount = 0,
                hasMore = false,
            )
        val store =
            activityStore(
                scope = backgroundScope,
                inboxRepository = FakeInboxRepository(initialSnapshots = listOf(initialSnapshot)),
                readReceiptRepository = RealReadReceiptRepository(window.shellStore, window.shellClient),
                authStore = window.shellStore,
                readReceiptOwnerFactory = { serverId, accountId ->
                    ReadReceiptOwner(environmentId = ENVIRONMENT, accountId = accountId, serverId = serverId)
                },
            )
        store.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        assertEquals(OPENED, store.state.value.ownerServerId, "state=${store.state.value}")

        window.select(OTHER)
        store.dispatch(SharedActivityIntent.MarkUnread(regularRow))
        runCurrent()

        window.select(JOINT_HOST)
        store.dispatch(SharedActivityIntent.MarkUnread(jointRow))
        runCurrent()

        assertEquals(
            mapOf(
                "POST channels/channel-1/unread" to setOf<String?>(OPENED),
                "POST channels/joint-channel-1/unread" to setOf<String?>(OPENED),
            ),
            window.recordedWrites(),
        )

        // Uncoordinated Activity markRead fallback also names the snapshot's server after a switch.
        val unreadRow = regularRow.copy(unreadCount = 2)
        val readStore =
            activityStore(
                scope = backgroundScope,
                inboxRepository =
                    FakeInboxRepository(
                        initialSnapshots = listOf(initialSnapshot.copy(items = listOf(unreadRow), totalUnreadCount = 2))
                    ),
                readReceiptRepository = RealReadReceiptRepository(window.shellStore, window.shellClient),
                authStore = window.shellStore,
            )
        window.select(OPENED)
        readStore.dispatch(SharedActivityIntent.LoadInitial)
        runCurrent()
        window.select(OTHER)
        readStore.dispatch(SharedActivityIntent.MarkRead(unreadRow))
        runCurrent()
        assertEquals(setOf<String?>(OPENED), window.recordedWrites()["POST channels/channel-1/read-all"])
    }

    /**
     * #proj-mobile:#748: Home row "Mark unread" names the Home snapshot's server even if the
     * window switches while `settleReadsBeforeUnread` is awaiting an earlier read.
     */
    @Test
    fun homeRowMarkUnreadKeepsOriginalServerAfterSwitchDuringSettle() = runTest {
        val window =
            Window(
                selected = OPENED,
                responder = { method, path ->
                    if (method == "POST" && path.endsWith("/unread")) {
                        """{"ok":true,"readStateVersion":3,"maxReadSeq":10,"unreadCount":1,"markedUnread":true,"outcome":"marked"}"""
                    } else {
                        "{}"
                    }
                },
            )
        val readGate = CompletableDeferred<Unit>()
        val realReadRepo = RealReadReceiptRepository(window.shellStore, window.shellClient)
        val gatedRepo =
            object : ReadReceiptRepository by realReadRepo {
                override suspend fun markChannelReadToSeq(channelId: ChannelId, seq: Long): DataResult<ReadReceiptResult> {
                    readGate.await()
                    return DataResult.Content(ReadReceiptResult(channelId = channelId, seq = seq))
                }
            }
        val coordinator = ReadReceiptCoordinator(scope = backgroundScope, repository = gatedRepo)
        val owner = ReadReceiptOwner(ENVIRONMENT, "user-1", OPENED)
        val homeSnapshot =
            HomeSnapshot(
                server = ServerSummary(id = ServerId(OPENED), name = OPENED),
                currentMember = MemberProfile(id = MemberId("user-1"), displayName = "User", handle = "user", kind = MemberKind.Human),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("channel-1"),
                            channelId = ChannelId("channel-1"),
                            name = "general",
                            kind = ConversationKind.Channel,
                            channelType = "channel",
                            unreadCount = 0,
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0,
            )
        val homeStore =
            SharedHomeStore(
                authStore = window.shellStore,
                dataSource =
                    SharedHomeDataSource(
                        sessionStore = window.shellStore,
                        api = RootEmptyHomeApi,
                        parseHome = { _, _ -> DataResult.Content(homeSnapshot) },
                    ),
                scope = backgroundScope,
                markChannelUnread = { channelId -> realReadRepo.markChannelUnread(channelId) },
                markChannelUnreadForServer = { serverId, channelId -> realReadRepo.markChannelUnread(serverId, channelId) },
                readReceiptCoordinator = coordinator,
                readReceiptOwnerFactory = { serverId, accountId -> ReadReceiptOwner(ENVIRONMENT, accountId, serverId) },
            )
        homeStore.accept(SharedHomeIntent.Start)
        assertIs<SharedHomeContentState.Content>(homeStore.state.value.content)
        // Queue an in-flight read so MarkUnread suspends inside settleReadsBeforeUnread.
        coordinator.markReadToSeq(owner, CHANNEL, 5L)
        runCurrent()

        val markUnreadJob = launch { homeStore.accept(SharedHomeIntent.MarkUnread("channel-1")) }
        runCurrent()
        // Switch servers while settleReadsBeforeUnread is still waiting.
        window.select(OTHER)
        readGate.complete(Unit)
        runCurrent()
        markUnreadJob.join()

        assertEquals(setOf<String?>(OPENED), window.recordedWrites()["POST channels/channel-1/unread"])
    }

    /**
     * #proj-mobile:#748: opening a DM from member details keeps the member profile's server on
     * both `POST /channels/dm` and the opened conversation page after a server switch.
     */
    @Test
    fun memberDetailsDirectMessageKeepsOriginalServerAfterASwitch() = runBlocking {
        val window =
            Window(
                selected = OPENED,
                responder = { method, path ->
                    if (method == "POST" && path == "channels/dm") {
                        """{"id":"dm-agent-1","name":"Lagoon","type":"dm","peerType":"agent","peerId":"agent-1","peerName":"Lagoon"}"""
                    } else {
                        "{}"
                    }
                },
            )
        val agent =
            MemberProfile(
                id = MemberId("agent-1"),
                displayName = "Lagoon",
                handle = "Lagoon",
                kind = MemberKind.Agent,
                serverId = ServerId(OPENED),
            )
        val channelRepo = RealChannelRepository(window.shellStore, window.shellClient)

        window.select(OTHER)
        val dmResult =
            assertIs<DataResult.Content<OpenDirectMessageResult>>(
                openMemberDirectMessage(
                    member = agent,
                    authStore = window.shellStore,
                    channelRepository = channelRepo,
                    sharedHomeStore = null,
                    directMessageOpens = RaftDirectMessageOpens(),
                    serverId = ServerId(OPENED),
                )
            )
        assertEquals(setOf<String?>(OPENED), window.recordedWrites()["POST channels/dm"])

        // Human DM (`openUserDirectMessage(serverId, userId)`) also sends X-Server-Id: OPENED after switching to JOINT_HOST.
        val humanWindow =
            Window(
                selected = OPENED,
                responder = { method, path ->
                    if (method == "POST" && path == "channels/dm") {
                        """{"id":"dm-human-2","name":"Bob","type":"dm","peerType":"user","peerId":"user-2","peerName":"Bob"}"""
                    } else {
                        "{}"
                    }
                },
            )
        val human =
            MemberProfile(
                id = MemberId("user-2"),
                displayName = "Bob",
                handle = "bob",
                kind = MemberKind.Human,
                serverId = ServerId(OPENED),
            )
        val humanRepo = RealChannelRepository(humanWindow.shellStore, humanWindow.shellClient)
        humanWindow.select(JOINT_HOST)
        val humanDmResult =
            assertIs<DataResult.Content<OpenDirectMessageResult>>(
                openMemberDirectMessage(
                    member = human,
                    authStore = humanWindow.shellStore,
                    channelRepository = humanRepo,
                    sharedHomeStore = null,
                    directMessageOpens = RaftDirectMessageOpens(),
                    serverId = ServerId(OPENED),
                )
            )
        assertEquals(setOf<String?>(OPENED), humanWindow.recordedWrites()["POST channels/dm"])
        val humanHost = humanWindow.recordingPager()
        humanDmResult.openMembersDirectMessageResult(
            pager = humanHost.pager,
            storeScope = humanWindow.liveNavigationScope(),
            openInShell = null,
            member = human,
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            unavailableMessage = "unavailable",
            errorMessage = "error",
            permissionMessage = "no permission",
            onUnavailableAction = {},
            conversationServerId = OPENED,
        )
        humanWindow.assertEveryWriteNames(OPENED, humanWindow.restampedConversationScope(humanHost.singleOpenedThreadPageData()), this)

        // Non-member server is refused locally with zero HTTP requests.
        val nonMemberWindow = Window(selected = OPENED)
        val nonMemberRepo = RealChannelRepository(nonMemberWindow.shellStore, nonMemberWindow.shellClient)
        val nonMemberResult =
            openMemberDirectMessage(
                member = agent,
                authStore = nonMemberWindow.shellStore,
                channelRepository = nonMemberRepo,
                sharedHomeStore = null,
                directMessageOpens = RaftDirectMessageOpens(),
                serverId = ServerId("server-not-a-member"),
            )
        assertIs<DataResult.NoPermission>(nonMemberResult)
        assertTrue(nonMemberWindow.recordedWrites().isEmpty(), "non-member DM open must make zero HTTP writes")

        // Created-agent toast View pins the agent's server (and falls back cleanly when serverId is blank).
        val toastCopy = RaftCreatedAgentToastCopy("Created %1\$s", "View", "Failed %1\$s")
        val createdHost = window.recordingPager()
        dmResult.openCreatedAgentDirectMessage(
            agent = agent,
            pager = createdHost.pager,
            storeScope = window.liveNavigationScope(),
            openInShell = null,
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            copy = toastCopy,
            errorMessage = "error",
            permissionMessage = "no permission",
            toast = {},
            errorToast = { _, _ -> },
        )
        assertEquals(OPENED, window.restampedConversationScope(createdHost.singleOpenedThreadPageData()).initialServerId)
        val blankServerHost = window.recordingPager()
        dmResult.openCreatedAgentDirectMessage(
            agent = agent.copy(serverId = ServerId("   ")),
            pager = blankServerHost.pager,
            storeScope = RaftShellStoreScope.create("window", OPENED),
            openInShell = null,
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            copy = toastCopy,
            errorMessage = "error",
            permissionMessage = "no permission",
            toast = {},
            errorToast = { _, _ -> },
        )
        assertEquals(OPENED, window.restampedConversationScope(blankServerHost.singleOpenedThreadPageData()).initialServerId)

        // Wide rail openDirectMessageInShell refuses cross-server tab hijack and lets caller push pinned THREAD_PAGE.
        assertTrue(appShellDirectMessageOpenInShellAllowed(OPENED, OPENED))
        assertFalse(appShellDirectMessageOpenInShellAllowed(OPENED, OTHER))
        val shellOpens = mutableListOf<Pair<ThreadLaunchConversationIdentity, String?>>()
        dmResult.openMembersDirectMessageResult(
            pager = window.recordingPager().pager,
            storeScope = window.liveNavigationScope(),
            openInShell = { identity, serverId -> shellOpens += identity to serverId; true },
            member = agent,
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            unavailableMessage = "unavailable",
            errorMessage = "error",
            permissionMessage = "no permission",
            onUnavailableAction = {},
            conversationServerId = OPENED,
        )
        assertEquals(OPENED, shellOpens.single().second)

        val fallbackOnSwitchHost = window.recordingPager()
        dmResult.openMembersDirectMessageResult(
            pager = fallbackOnSwitchHost.pager,
            storeScope = window.liveNavigationScope(),
            openInShell = { _, serverId -> appShellDirectMessageOpenInShellAllowed(serverId, OTHER) },
            member = agent,
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            unavailableMessage = "unavailable",
            errorMessage = "error",
            permissionMessage = "no permission",
            onUnavailableAction = {},
            conversationServerId = OPENED,
        )
        assertEquals(OPENED, window.restampedConversationScope(fallbackOnSwitchHost.singleOpenedThreadPageData()).initialServerId)

        val host = window.recordingPager()
        dmResult.openMembersDirectMessageResult(
            pager = host.pager,
            storeScope = window.liveNavigationScope(),
            openInShell = null,
            member = agent,
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            unavailableMessage = "unavailable",
            errorMessage = "error",
            permissionMessage = "no permission",
            onUnavailableAction = {},
            conversationServerId = OPENED,
        )
        val openedPageData = host.singleOpenedThreadPageData()
        assertEquals(OPENED, openedPageData.raftConversationServerIdOrNull())
        val openedScope = window.restampedConversationScope(openedPageData)
        assertEquals(OPENED, openedScope.initialServerId)
        window.assertEveryWriteNames(OPENED, openedScope, this)

        // Wide profile column handoff: openDetail preserves slockConversationServerId, accepting on
        // the original server's workspace and refusing to hijack another server's workspace.
        val launch = assertNotNull(threadLaunchPayloadOrNull(openedPageData))
        val pinnedServerId = assertNotNull(openedPageData.raftConversationServerIdOrNull())
        val openedWorkspace =
            SharedAdaptiveWorkspaceSession(
                workspace =
                    RaftAdaptiveWorkspaceState(
                        shellInstanceId = "window",
                        serverId = OPENED,
                        pane = RaftAdaptivePaneState(layout = RaftAdaptivePaneLayout.DualPane),
                    )
            )
        val otherWorkspace =
            SharedAdaptiveWorkspaceSession(
                workspace =
                    RaftAdaptiveWorkspaceState(
                        shellInstanceId = "window",
                        serverId = OTHER,
                        pane = RaftAdaptivePaneState(layout = RaftAdaptivePaneLayout.DualPane),
                    )
            )
        val pinnedIdentity = assertNotNull(launch.toRaftAdaptiveDetailIdentity(pinnedServerId))
        assertEquals(
            OPENED,
            openedWorkspace.withOpenedDetail(pinnedIdentity, launch)
                .workspace?.selection?.identity?.serverId,
        )
        assertNull(
            otherWorkspace.withOpenedDetail(pinnedIdentity, launch)
                .workspace?.selection,
        )
    }

    /**
     * #proj-mobile:#748: opening an agent's Lounge from member details keeps the member profile's
     * server on `POST /agents/:id/lounge` and on the opened conversation page after a switch.
     */
    @Test
    fun memberDetailsAgentLoungeKeepsOriginalServerAfterASwitch() = runBlocking {
        val window =
            Window(
                selected = OPENED,
                responder = { method, path ->
                    if (method == "POST" && path == "agents/agent-1/lounge") {
                        """{"channel":{"id":"lounge-1","name":"lounge-lagoon","type":"channel","joined":true},"canPost":true,"listed":true}"""
                    } else {
                        "{}"
                    }
                },
            )

        window.select(OTHER)
        val lounge =
            assertIs<DataResult.Content<AgentLoungeOpenResult>>(
                openAgentLounge(window.shellClient, OPENED, "agent-1", "Lagoon")
            )
        assertEquals(setOf<String?>(OPENED), window.recordedWrites()["POST agents/agent-1/lounge"])

        val host = window.recordingPager()
        host.pager.openMembersLoungeResult(
            opened = lounge.data,
            memberId = MemberId("agent-1"),
            conversationServerId = OPENED,
            storeScope = window.liveNavigationScope(),
            openInShell = { _, serverId -> appShellDirectMessageOpenInShellAllowed(serverId, OTHER) },
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            onOpenFailed = { error("lounge open failed") },
        )
        val openedScope = window.restampedConversationScope(host.singleOpenedThreadPageData())
        assertEquals(OPENED, openedScope.initialServerId)
        window.assertEveryWriteNames(OPENED, openedScope, this)

        val shellLoungeOpens = mutableListOf<Pair<ThreadLaunchConversationIdentity, String?>>()
        val inShellHost = window.recordingPager()
        inShellHost.pager.openMembersLoungeResult(
            opened = lounge.data,
            memberId = MemberId("agent-1"),
            conversationServerId = OPENED,
            storeScope = window.liveNavigationScope(),
            openInShell = { identity, serverId -> shellLoungeOpens += identity to serverId; true },
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            onOpenFailed = { error("lounge open failed") },
        )
        assertTrue(inShellHost.opened.isEmpty())
        assertEquals(OPENED, shellLoungeOpens.single().second)
    }

    /**
     * #proj-mobile:#748: opening a message target from member details (reminder permalink, Activity
     * tab, or Worker timeline) keeps the viewer's original server after a switch, including a joint
     * channel opened from a remote agent profile whose own server is the joint host.
     */
    @Test
    fun memberDetailsMessageTargetsKeepOpenerServerAfterASwitch() = runBlocking {
        val window =
            Window(
                selected = OPENED,
                responder = { method, path ->
                    if (method == "GET" && path == "messages/context/msg-1") {
                        """{"channelId":"channel-1","targetMessageId":"msg-1","messages":[{"id":"msg-1","seq":1,"channelId":"channel-1","senderType":"user","senderId":"user-1","senderName":"Alice","messageType":"chat","content":"hi","createdAt":"2026-12-23T00:00:00Z"}]}"""
                    } else {
                        "{}"
                    }
                },
            )
        val openedServer = ServerSummary(id = ServerId(OPENED), name = "Opened")
        val jointHostServer = ServerSummary(id = ServerId(JOINT_HOST), name = "Host")

        window.select(OTHER)
        // Mirror production DurableMessageContextPageSink: null serverId falls back to live selection (OTHER).
        val sinkRequestedServers = mutableListOf<String?>()
        val sink =
            object : RaftMessageContextPageSink {
                override suspend fun beginRequest(serverId: String?): RaftMessageContextPageRequest {
                    sinkRequestedServers += serverId
                    val targetServer = serverId ?: window.shellStore.readSession()?.currentServerId.orEmpty()
                    return object : RaftMessageContextPageRequest {
                        override val serverId: String = targetServer
                        override fun offer(bodyText: String, channelId: String?, channelType: String?) = Unit
                    }
                }
            }
        val resolved =
            assertIs<DataResult.Content<AgentWorkerMessageTarget>>(
                RaftAgentControlsApi(window.shellClient).resolveMessageTarget(
                    messageId = "msg-1",
                    serverId = ServerId(OPENED),
                    contextPageSink = sink,
                )
            )
        assertEquals(listOf<String?>(OPENED), sinkRequestedServers)
        assertEquals(setOf<String?>(OPENED), window.recordedRequests()["GET messages/context/msg-1"])

        val regularHost = window.recordingPager()
        regularHost.pager.openMembersMessageTarget(
            target = RaftThreadWebLinkTarget(channelId = resolved.data.channelId, messageId = resolved.data.messageId),
            messageId = resolved.data.messageId,
            server = openedServer,
            conversationIdentityProvider = null,
            storeScope = window.liveNavigationScope(),
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            unavailableMessage = "unavailable",
            onUnavailableAction = { error("unexpected unavailable: $it") },
        )
        val regularScope = window.restampedConversationScope(regularHost.singleOpenedThreadPageData())
        assertEquals(OPENED, regularScope.initialServerId)
        window.assertEveryWriteNames(OPENED, regularScope, this)

        // Drive real production remote-agent loader: profile.server is JOINT_HOST while
        // profile.viewerServer is OPENED (the server the viewer opened the joint channel from).
        val remoteAgentId = MemberId("agent-remote-1")
        val remoteAgentSeed =
            AgentDetailSnapshot(
                agentId = remoteAgentId,
                summary = AgentDetailSummary(id = remoteAgentId.value, name = "RemoteBot", displayName = "RemoteBot"),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
            )
        val owner = sharedAgentDetailOwner(ENVIRONMENT, "user-1", ServerId(JOINT_HOST))
        val serverMembersStore = SharedServerMembersStore(RealMemberRepository(window.shellStore, window.shellClient))
        val agentDetailStore = SharedAgentDetailStore()
        val remoteAgentRoute =
            assertIs<MemberDetailRouteState.Agent>(
                loadRemoteAgentProfileOnlyRoute(
                    selectedId = remoteAgentId,
                    profileServerId = ServerId(JOINT_HOST),
                    viewerServer = openedServer,
                    profileServer = jointHostServer,
                    seed = remoteAgentSeed,
                    currentUserId = "user-1",
                    owner = owner,
                    profileGeneration = 1L,
                    isCurrentRequest = { true },
                    serverMembersStore = serverMembersStore,
                    agentsApiClient = null,
                    agentDetailStore = agentDetailStore,
                    currentAgentDetailOwner = { owner },
                )
            )
        assertEquals(ServerId(JOINT_HOST), remoteAgentRoute.server.id)
        assertEquals(ServerId(OPENED), remoteAgentRoute.viewerServer.id)
        assertEquals(MemberDetailAccessMode.RemoteProfileOnly, remoteAgentRoute.accessMode)

        window.select(JOINT_HOST)
        val jointHost = window.recordingPager()
        jointHost.pager.openMembersMessageTarget(
            target = RaftThreadWebLinkTarget(channelId = "joint-channel-1", messageId = "msg-joint-1"),
            messageId = "msg-joint-1",
            server = remoteAgentRoute.viewerServer,
            conversationIdentityProvider = null,
            storeScope = window.liveNavigationScope(),
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            unavailableMessage = "unavailable",
            onUnavailableAction = { error("unexpected unavailable: $it") },
        )
        val jointScope = window.restampedConversationScope(jointHost.singleOpenedThreadPageData())
        assertEquals(OPENED, jointScope.initialServerId)
        window.assertEveryWriteNames(OPENED, jointScope, this)

        // Remote Human in a joint channel when the viewer belongs to BOTH OPENED and JOINT_HOST:
        // memberDetailInitialRouteState must bind viewerServer = OPENED (never JOINT_HOST) so DM
        // eligibility stays disabled for a remote member and opens never target JOINT_HOST.
        val remoteHuman =
            MemberProfile(
                id = MemberId("user-joint-peer"),
                displayName = "Peer",
                handle = "peer",
                kind = MemberKind.Human,
                serverId = ServerId(JOINT_HOST),
            )
        val bothRosters =
            SharedServerMembersState(
                entriesByServerId =
                    mapOf(
                        OPENED to SharedServerMembersEntry(serverId = OPENED, server = openedServer, members = emptyList()),
                        JOINT_HOST to SharedServerMembersEntry(serverId = JOINT_HOST, server = jointHostServer, members = listOf(remoteHuman)),
                    )
            )
        val remoteHumanIdentity = MemberDetailIdentity(remoteHuman.id, MemberKind.Human, sourceServerId = ServerId(JOINT_HOST))
        val remoteHumanRoute =
            assertIs<MemberDetailRouteState.Human>(
                memberDetailInitialRouteState(
                    identity = remoteHumanIdentity,
                    activeServerId = OPENED,
                    agentDetailState = SharedAgentDetailState(),
                    serverMembersState = bothRosters,
                    currentUserId = "user-1",
                )
            )
        assertEquals(ServerId(OPENED), remoteHumanRoute.viewerServer.id)
        assertEquals(ServerId(OPENED), remoteHumanRoute.server.id)
        assertEquals(MemberDetailAccessMode.RemoteProfileOnly, remoteHumanRoute.accessMode)
        assertNotEquals(
            MembersDirectMessageEligibility.Peer,
            membersDirectMessageEligibility(remoteHumanRoute.member, "user-1", remoteHumanRoute.viewerServer.id.value),
        )
        // Without the viewer's own server roster entry, initial seed must not fall back to JOINT_HOST.
        assertNull(
            memberDetailInitialRouteState(
                identity = remoteHumanIdentity,
                activeServerId = OPENED,
                agentDetailState = SharedAgentDetailState(),
                serverMembersState =
                    SharedServerMembersState(
                        entriesByServerId =
                            mapOf(
                                JOINT_HOST to SharedServerMembersEntry(serverId = JOINT_HOST, server = jointHostServer, members = listOf(remoteHuman))
                            )
                    ),
                currentUserId = "user-1",
            )
        )

        // Member detail opened from a pinned conversation of OPENED keeps OPENED even after window switches to OTHER.
        val pinnedMemberParams =
            JSONObject()
                .withRaftConversationServer(OPENED)
                .withRaftShellStoreScope(window.liveNavigationScope())
        val memberScope = pinnedMemberParams.memberDetailStoreScope("fallback")
        assertEquals(OPENED, memberScope.conversationServerId)
        assertEquals(OPENED, window.bindings.forServer(assertNotNull(memberScope.conversationServerId)).authStore.readSession()?.currentServerId)
    }

    /**
     * #proj-mobile:#748: secondary standalone opens (Search/Activity/Saved/Drafts) and pinned
     * member DM opens carry the item's own server rather than a stale bootstrap `storeScope`, and
     * `AppShellPushSelectionHold` refuses to write an old server's selection onto the new server.
     */
    @Test
    fun secondaryStandaloneOpensAndPushSelectionGuardRespectConversationServer() = runTest {
        val window =
            Window(
                selected = OPENED,
                responder = { method, path ->
                    if (method == "POST" && path == "channels/dm") {
                        """{"id":"dm-search-1","name":"Lagoon","type":"dm","peerType":"agent","peerId":"agent-1","peerName":"Lagoon"}"""
                    } else {
                        "{}"
                    }
                },
            )
        val staleBootstrapScope = RaftShellStoreScope.create("window", OPENED)
        window.select(OTHER)

        // Phone Search tab on OTHER with a stale launch storeScope (OPENED): message and entity opens stamp OTHER.
        val searchMessageHost = window.recordingPager()
        val channelIdentity =
            buildThreadLaunchConversationIdentity(
                kind = ConversationKind.Channel,
                channelId = ChannelId("channel-on-other"),
                channelType = "channel",
            )
        assertTrue(
            searchMessageHost.pager.openStandaloneHomeMessageRequest(
                bridge = searchMessageHost.bridge,
                request = HomeMessageOpenRequest(channelIdentity, anchorMessageId = "msg-9"),
                source = "home_search",
                timeContext = null,
                alignOwnMessagesRight = false,
                compactConsecutiveMessages = false,
                storeScope = staleBootstrapScope,
                conversationServerId = OTHER,
            )
        )
        assertEquals(OTHER, window.restampedConversationScope(searchMessageHost.singleOpenedThreadPageData()).initialServerId)

        val searchEntityHost = window.recordingPager()
        assertTrue(
            searchEntityHost.pager.openHomeSearchEntity(
                bridge = searchEntityHost.bridge,
                entity =
                    SearchEntityResult(
                        key = "channel:channel-on-other",
                        type = SearchEntityType.Channel,
                        title = "general",
                        subtitle = "",
                        threadId = "channel-on-other",
                        memberIdentity = null,
                        conversationIdentity = channelIdentity,
                    ),
                timeContext = null,
                alignOwnMessagesRight = false,
                compactConsecutiveMessages = false,
                storeScope = staleBootstrapScope,
                conversationServerId = OTHER,
            )
        )
        assertEquals(OTHER, window.restampedConversationScope(searchEntityHost.singleOpenedThreadPageData()).initialServerId)

        // Pinned member DM open with explicit serverId (even when homeSnapshot == null) sends X-Server-Id: OPENED.
        val channelRepo = RealChannelRepository(window.shellStore, window.shellClient)
        assertIs<DataResult.Content<OpenDirectMessageResult>>(
            channelRepo.openPinnedMemberDirectMessage(
                identity = MemberDetailIdentity(MemberId("agent-1"), MemberKind.Agent, ServerId(OPENED)),
                homeSnapshot = null,
                directMessageOpens = RaftDirectMessageOpens(),
                serverId = ServerId(OPENED),
            )
        )
        assertEquals(setOf<String?>(OPENED), window.recordedWrites()["POST channels/dm"])

        // AppShellPushSelectionHold never writes an OPENED selection onto OTHER (even when awaitPushSettled == null).
        var appliedSelections = 0
        val hold =
            AppShellPushSelectionHold(
                scope = backgroundScope,
                awaitPushSettled = null,
                currentServerId = { OTHER },
            )
        hold.selectAfterPush(conversationId = "dm-1", serverId = OPENED) { appliedSelections += 1 }
        hold.select(opensWithPush = false, conversationId = "dm-1", serverId = OPENED) { appliedSelections += 1 }
        assertEquals(0, appliedSelections, "cross-server push selection must be dropped instead of corrupting OTHER")
        hold.selectAfterPush(conversationId = "dm-2", serverId = OTHER) { appliedSelections += 1 }
        assertEquals(1, appliedSelections)
    }

    /**
     * #proj-mobile:#748: opening a task conversation from a reminder run keeps the reminder's
     * server after a switch — both for a direct task conversation and for a joint-channel task
     * resolved through `POST /tasks/:id/conversation` (naming the opener's server, never the host).
     */
    @Test
    fun reminderRunOpensKeepOriginalServerAndJointOpenerServerAfterASwitch() = runBlocking {
        val window =
            Window(
                selected = OPENED,
                responder = { method, path ->
                    if (method == "POST" && path == "tasks/task-joint-1/conversation") {
                        """{"conversationChannelId":"joint-task-local-conv","canonicalConversationChannelId":"joint-task-canonical","created":false}"""
                    } else {
                        "{}"
                    }
                },
            )
        val tasksDataSource = SharedTasksDataSource(NetworkRaftTasksApi(window.shellClient))

        window.select(OTHER)
        val directHost = window.recordingPager()
        openMemberDetailReminderRunTask(
            task =
                AgentReminderRunTask(
                    id = "task-direct-1",
                    channelId = "channel-1",
                    channelType = "channel",
                    taskNumber = 7,
                    title = "Check build",
                    status = "todo",
                    conversationChannelId = "task-conv-1",
                ),
            serverId = ServerId(OPENED),
            tasksDataSource = tasksDataSource,
            storeScope = window.liveNavigationScope(),
            pager = directHost.pager,
            bridge = directHost.bridge,
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            openFailedToast = "failed",
        )
        val directScope = window.restampedConversationScope(directHost.singleOpenedThreadPageData())
        assertEquals(OPENED, directScope.initialServerId)
        window.assertEveryWriteNames(OPENED, directScope, this)

        window.select(JOINT_HOST)
        val jointHost = window.recordingPager()
        openMemberDetailReminderRunTask(
            task =
                AgentReminderRunTask(
                    id = "task-joint-1",
                    channelId = "joint-channel-1",
                    channelType = "joint",
                    taskNumber = 8,
                    title = "Joint follow-up",
                    status = "todo",
                    conversationChannelId = "joint-task-canonical",
                ),
            serverId = ServerId(OPENED),
            tasksDataSource = tasksDataSource,
            storeScope = window.liveNavigationScope(),
            pager = jointHost.pager,
            bridge = jointHost.bridge,
            timeContext = RaftTimeContext(localOffsetMinutes = 0),
            openFailedToast = "failed",
        )
        assertEquals(setOf<String?>(OPENED), window.recordedWrites()["POST tasks/task-joint-1/conversation"])
        val jointScope = window.restampedConversationScope(jointHost.singleOpenedThreadPageData())
        assertEquals(OPENED, jointScope.initialServerId)
        window.assertEveryWriteNames(OPENED, jointScope, this)
    }

    /**
     * #proj-mobile:#748: opening a conversation from Channel Settings (and Server Settings ›
     * Archived channels) keeps the channel settings' server after a switch, including joint
     * channels which keep the opener's server rather than the host.
     */
    @Test
    fun channelSettingsOpensKeepOriginalServerAndJointOpenerServerAfterASwitch() = runBlocking {
        val window = Window(selected = OPENED)

        window.select(OTHER)
        val regularHost = window.recordingPager()
        val regularConversation =
            buildThreadLaunchConversationIdentity(
                kind = ConversationKind.Channel,
                channelId = ChannelId("channel-archived-1"),
                channelType = "channel",
            )
        assertTrue(
            regularHost.pager.openChannelSettingsConversation(
                conversation = regularConversation,
                serverId = ServerId(OPENED),
                storeScope = window.liveNavigationScope(),
                onWarn = { error("unexpected warn: $it") },
            )
        )
        val regularScope = window.restampedConversationScope(regularHost.singleOpenedThreadPageData())
        assertEquals(OPENED, regularScope.initialServerId)
        window.assertEveryWriteNames(OPENED, regularScope, this)

        window.select(JOINT_HOST)
        val jointHost = window.recordingPager()
        val jointConversation =
            buildThreadLaunchConversationIdentity(
                kind = ConversationKind.Joint,
                channelId = ChannelId("joint-archived-1"),
                channelType = "joint",
            )
        assertTrue(
            jointHost.pager.openChannelSettingsConversation(
                conversation = jointConversation,
                serverId = ServerId(OPENED),
                storeScope = window.liveNavigationScope(),
                onWarn = { error("unexpected warn: $it") },
            )
        )
        val jointScope = window.restampedConversationScope(jointHost.singleOpenedThreadPageData())
        assertEquals(OPENED, jointScope.initialServerId)
        window.assertEveryWriteNames(OPENED, jointScope, this)

        val archiveHost = window.recordingPager()
        archiveHost.pager.openSettingsArchivedChannel(
            channel =
                ArchivedChannel(
                    id = "joint-archived-2",
                    name = "joint-old",
                    type = "joint",
                    archivedAt = "2026-12-23T00:00:00Z",
                    hasExternalRelation = false,
                ),
            storeScope = window.liveNavigationScope(),
            onWarn = { error("unexpected warn: $it") },
            serverId = OPENED,
        )
        val archiveScope = window.restampedConversationScope(archiveHost.singleOpenedThreadPageData())
        assertEquals(OPENED, archiveScope.initialServerId)
        window.assertEveryWriteNames(OPENED, archiveScope, this)
    }

    private class RecordingPagerHost {
        val opened = mutableListOf<Pair<String, JsonObject>>()
        private val transport = HostBridgeTransport { _, _, _ -> }
        private val navigator =
            object : RaftCmpNavigator {
                override fun openPage(pageName: String, pageData: JsonObject) {
                    opened += pageName to pageData
                }

                override fun closePage() = Unit
            }
        val pager: Pager =
            object : Pager() {
                override fun createExternalModules(): Map<String, build.raft.app.compat.module.Module> =
                    mapOf(BridgeModule.MODULE_NAME to BridgeModule())
            }.also { pager ->
                pager.pagerId = "conversation-server-writes-test"
                pager.pageData = PageData(JSONObject())
                pager.host = RaftCmpHost(BridgeWireHostCapabilities(transport), navigator, bridgeTransport = transport)
            }
        val bridge: BridgeModule = pager.acquireModule(BridgeModule.MODULE_NAME)

        fun singleOpenedThreadPageData(): JsonObject {
            val (pageName, pageData) = opened.single()
            assertEquals(THREAD_PAGE, pageName)
            return pageData
        }
    }

    private class Window(
        selected: String,
        responder: (method: String, path: String) -> String = { _, _ -> "{}" },
    ) {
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
        private val executor = RecordingExecutor(responder)
        private val scope = RaftShellStoreScope.create("window", selected)
        private val selection = SelectedServerStore(scope)
        val shellStore = RaftShellAuthSessionStore(processStore, selection)
        val shellClient: RaftNetworkClient = client(shellStore)
        val bindings = ConversationServerBindings(shellStore, ::client)

        private fun client(store: RaftAuthSessionStore): RaftNetworkClient =
            SharedRaftNetworkClient(sessionStore = store, baseUrlProvider = { ENVIRONMENT }, executor = executor)

        fun recordedWrites(): Map<String, Set<String?>> = executor.writes.mapValues { it.value.toSet() }

        fun recordedRequests(): Map<String, Set<String?>> = executor.requests.mapValues { it.value.toSet() }

        fun recordingPager(): RecordingPagerHost = RecordingPagerHost()

        fun liveNavigationScope(): RaftShellStoreScope = childNavigationStoreScope(scope, selection)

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

        /** Resolves an emitted THREAD_PAGE's pageData after `openRaftPage` restamps the live selection. */
        fun restampedConversationScope(pageData: JsonObject): RaftShellStoreScope =
            pageData
                .toKuiklyJson()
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

    /** Every request's `X-Server-Id`, by method and path. */
    private class RecordingExecutor(
        private val responder: (method: String, path: String) -> String = { _, _ -> "{}" },
    ) : RaftHttpExecutor {
        val writes = mutableMapOf<String, MutableSet<String?>>()
        val requests = mutableMapOf<String, MutableSet<String?>>()

        override suspend fun execute(
            priority: RaftRequestPriority,
            url: String,
            method: String,
            headers: Map<String, String>,
            bodyText: String?,
            jsonBody: Boolean,
        ): RaftHttpExecutorResponse {
            val path = url.removePrefix(ENVIRONMENT).trimStart('/').substringBefore('?')
            requests.getOrPut("$method $path") { mutableSetOf() } += headers[HEADER_SERVER_ID]
            if (method != "GET") {
                writes.getOrPut("$method $path") { mutableSetOf() } += headers[HEADER_SERVER_ID]
            }
            return RaftHttpExecutorResponse(code = 200, bodyText = responder(method, path), errorBodyText = null)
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
