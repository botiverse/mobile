package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AgentAppEventPage
import build.raft.app.data.AgentActivityOverviewIntent
import build.raft.app.data.AgentActivityOverviewState
import build.raft.app.data.AgentDetailSnapshot
import build.raft.app.data.ChannelLoungeAgent
import build.raft.app.data.AgentDetailSummary
import build.raft.app.data.AgentReminderSummary
import build.raft.app.data.AppLocale
import build.raft.app.data.DataResult
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.SharedActivityPresentationStore
import build.raft.app.data.SharedActivityState
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedMembersChannelSuggestion
import build.raft.app.data.SharedMembersChannelSuggestionSlice
import build.raft.app.data.SharedMembersLoadStatus
import build.raft.app.data.SharedMembersMemberSuggestion
import build.raft.app.data.SharedMembersMemberSuggestionSlice
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MembersAgentActivityOverviewBinding
import build.raft.app.members.MembersAgentDetailCallbacks
import build.raft.app.members.MembersAgentDetailLoadState
import build.raft.app.members.MembersAgentDetailPresentation
import build.raft.app.members.MembersDetailActions
import build.raft.app.members.MembersDetailContent
import build.raft.app.members.MembersMachineRunLabel
import build.raft.app.members.MembersMachineStatusRow
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat24Hour
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.resources.StringDesc
import build.raft.app.thread.RaftThreadMemberItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadComposerContentWithSuggestions
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
class LocalCacheFrameZeroUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    private val fixedTimeContext =
        RaftTimeContext(
            localOffsetMinutes = 0,
            todayEpochDay = 20_623,
            nowEpochMillis = 1_781_872_200_000L,
            timeFormat = RaftTimeFormat24Hour,
        )

    private fun testPager(): Pager =
        object : Pager() {}.apply {
            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
        }

    @Test
    fun activityPanelRendersCachedSnapshotImmediatelyWhileHomeConversationListIsPending() =
        runRobolectricComposeUiTest {
            val snapshot =
                InboxSnapshot(
                    server = ServerSummary(ServerId("server-1"), "Raft"),
                    items =
                        listOf(
                            InboxItem(
                                key = "channel:proj-mobile",
                                kind = InboxItemKind.Channel,
                                channelId = ChannelId("proj-mobile"),
                                channelName = "#proj-mobile",
                                channelKind = ConversationKind.Channel,
                                unreadCount = 2,
                                lastMessageId = MessageId("m-1"),
                                lastMessagePreview = "Frame zero cached preview",
                                lastMessageSenderName = "Lagoon",
                                lastMessageSenderId = "agent-lagoon",
                                lastMessageSenderKind = MemberKind.Agent,
                            ),
                            InboxItem(
                                key = "dm:fable",
                                kind = InboxItemKind.DirectMessage,
                                channelId = ChannelId("dm-fable"),
                                channelName = "Fable",
                                channelKind = ConversationKind.DirectMessage,
                                unreadCount = 1,
                                lastMessageId = MessageId("m-2"),
                                lastMessagePreview = "DM preview without sender jump",
                                lastMessageSenderName = "Fable",
                                lastMessageSenderId = "agent-fable",
                                lastMessageSenderKind = MemberKind.Agent,
                                lastMessageSenderAvatarWireValue = "pixel:robot",
                                participantIds = listOf(MemberId("u-me"), MemberId("agent-fable")),
                            ),
                            InboxItem(
                                key = "channel:lounge-lagoon",
                                kind = InboxItemKind.Channel,
                                channelId = ChannelId("lounge-lagoon"),
                                channelName = "_lounge-agent-lagoon",
                                channelKind = ConversationKind.Channel,
                                unreadCount = 1,
                                lastMessageId = MessageId("m-3"),
                                lastMessagePreview = "Lounge preview on frame zero",
                                lastMessageSenderName = "Lagoon",
                                lastMessageSenderId = "agent-lagoon",
                                lastMessageSenderKind = MemberKind.Agent,
                                loungeAgent = ChannelLoungeAgent(id = "agent-lagoon", name = "Lagoon", displayName = "Lagoon"),
                            ),
                        ),
                    totalCount = 3,
                    totalUnreadCount = 4,
                )
            var conversationListPending by mutableStateOf(true)
            var conversationList by
                mutableStateOf(
                    ActivityConversationListPresentation(
                        context = ActivityConversationListContext(currentMemberId = "u-me"),
                    )
                )

            setContent {
                val pager = remember { testPager() }
                val presentationStore = remember { SharedActivityPresentationStore() }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        SharedActivityPanelContent(
                            state =
                                SharedActivityState(
                                    selectedFilter = InboxFilter.All,
                                    snapshot = snapshot,
                                    loaded = true,
                                    ownerUserId = "u-me",
                                ),
                            onOpenItem = {},
                            onClose = null,
                            onIntent = {},
                            bottomContentPadding = 16.dp,
                            topSafeAreaPadding = 0.dp,
                            timeContext = fixedTimeContext,
                            draftProjection = SharedThreadComposerDraftProjection.Empty,
                            stableOrderEnabled = true,
                            stableOrderDecisionRevision = 0L,
                            presentationStore = presentationStore,
                            foregroundEpoch = 0L,
                            mainTab = true,
                            conversationList = conversationList,
                            conversationListPending = conversationListPending,
                        )
                    }
                }
            }

            waitForIdle()
            onNodeWithText("Loading…").assertDoesNotExist()
            onNodeWithText("proj-mobile", substring = true).assertIsDisplayed()
            onNodeWithText("Frame zero cached preview", substring = true).assertIsDisplayed()
            // DM row renders peer title and preview without "Fable: " prefix jump while Home is pending.
            onNodeWithText("Fable", substring = true).assertIsDisplayed()
            onNodeWithText("DM preview without sender jump", substring = true).assertIsDisplayed()
            onNodeWithText("Fable: DM preview", substring = true).assertDoesNotExist()
            // Lounge row renders "Lagoon's Lounge" (never raw "#_lounge-agent-lagoon") while Home is pending.
            onNodeWithText("Lagoon's Lounge", substring = true).assertIsDisplayed()
            onNodeWithText("_lounge-agent-lagoon", substring = true).assertDoesNotExist()

            runOnIdle {
                conversationListPending = false
                conversationList =
                    ActivityConversationListPresentation(
                        context =
                            ActivityConversationListContext(
                                currentMemberId = "u-me",
                                mutedChannelIds = setOf("proj-mobile"),
                                dmPeersByChannelId =
                                    mapOf(
                                        "dm-fable" to
                                            ActivityConversationDmPeer(
                                                peerId = "agent-fable",
                                                peerIsAgent = true,
                                                avatarWireValue = "pixel:robot",
                                                displayName = "Fable",
                                                activityMuted = false,
                                            )
                                    ),
                            ),
                    )
            }
            waitForIdle()
            onNodeWithText("Fable", substring = true).assertIsDisplayed()
            onNodeWithText("DM preview without sender jump", substring = true).assertIsDisplayed()
            onNodeWithText("Lagoon's Lounge", substring = true).assertIsDisplayed()
        }

    @Test
    fun composerShowsLocalMentionAndChannelCandidatesWhileRemoteLoadInFlightAndLoadingOnlyWhenZeroMatch() =
        runRobolectricComposeUiTest {
            build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
            val memberSliceFlow =
                MutableStateFlow(SharedMembersMemberSuggestionSlice(status = SharedMembersLoadStatus.InFlight))
            val channelSliceFlow =
                MutableStateFlow(SharedMembersChannelSuggestionSlice(status = SharedMembersLoadStatus.InFlight))
            val session =
                StoredAuthSession(
                    user = StoredAuthUser(id = "u-me", email = "me@raft.test", displayName = "Me"),
                    accessToken = "access",
                    refreshToken = "refresh",
                    selectedServerId = "server-1",
                )
            val localHomeState =
                SharedHomeState(
                    content =
                        SharedHomeContentState.Content(
                            snapshot =
                                HomeSnapshot(
                                    server = ServerSummary(ServerId("server-1"), "Raft"),
                                    currentMember = MemberProfile(id = MemberId("u-me"), displayName = "Me", handle = "me", kind = MemberKind.Human),
                                    channels =
                                        listOf(
                                            HomeChannelRow(
                                                threadId = ThreadId("c-mobile"),
                                                channelId = ChannelId("c-mobile"),
                                                name = "proj-mobile",
                                            )
                                        ),
                                    directMessages = emptyList(),
                                    unreadTotal = 0,
                                ),
                            session = session,
                        )
                )
            val localMembersState =
                SharedServerMembersState(
                    entriesByServerId =
                        mapOf(
                            "server-1" to
                                SharedServerMembersEntry(
                                    serverId = "server-1",
                                    server = ServerSummary(ServerId("server-1"), "Raft", role = "member"),
                                    members =
                                        listOf(
                                            MemberProfile(
                                                id = MemberId("a-lagoon"),
                                                displayName = "Lagoon Agent",
                                                handle = "Lagoon",
                                                kind = MemberKind.Agent,
                                            )
                                        ),
                                )
                        )
                )
            var seedText by mutableStateOf("cc @Lag")
            var step by mutableStateOf(1)

            setContent {
                val pager = remember { testPager() }
                val portal = remember { ThreadComposerSuggestionPortalState() }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                            CompositionLocalProvider(LocalThreadComposerSuggestionPortal provides portal) {
                                ThreadComposerContentWithSuggestions(
                                    surface = ThreadComposerSurface(channelId = "c-mobile", mentionChannelLabel = "#proj-mobile"),
                                    state =
                                        ThreadComposerUiState(
                                            instanceId = "composer-local-first-$step",
                                            seedText = seedText,
                                            suggestionsOpen = true,
                                        ),
                                    threadMessages =
                                        listOf(
                                            RaftThreadMessageItem(
                                                id = "m-1",
                                                authorId = "u-artin",
                                                authorName = "Artin",
                                                authorHandle = "artin",
                                                authorKind = "human",
                                                body = "Check frame 0",
                                            )
                                        ),
                                    originMessage = null,
                                    payloadMembers =
                                        listOf(
                                            RaftThreadMemberItem(
                                                id = "u-cindy",
                                                displayName = "Cindy",
                                                handle = "cindy",
                                                kind = "human",
                                            )
                                        ),
                                    payloadMemberCandidates = emptyList(),
                                    prioritizeThreadParticipants = false,
                                    memberSuggestionsFlow = memberSliceFlow,
                                    channelSuggestionsFlow = channelSliceFlow,
                                    agentStatusResolver = EmptyRaftAgentStatusResolver,
                                    onEvent = { _, _, _, _ -> },
                                    onSendRequest = { ThreadComposerSendAdmission.Rejected },
                                    onKeyboardHeightChange = {},
                                    contentPaddingTop = 0.dp,
                                    contentPaddingBottom = 0.dp,
                                    serverId = "server-1",
                                    localHomeStateOverride = localHomeState,
                                    localServerMembersStateOverride = localMembersState,
                                )
                            }
                        }
                        ThreadComposerSuggestionPortalHost(portal)
                    }
                }
            }

            waitForIdle()
            onNodeWithText("Lagoon Agent", useUnmergedTree = true).assertExists()
            onNodeWithText("Loading…", useUnmergedTree = true).assertDoesNotExist()

            // Zero local @ matches while remote is still InFlight -> shows "Loading…".
            runOnIdle {
                seedText = "cc @remoteonly"
                step += 1
            }
            waitForIdle()
            onNodeWithText("Loading…", useUnmergedTree = true).assertExists()

            // Remote @ candidates finish in background and merge seamlessly.
            runOnIdle {
                memberSliceFlow.value =
                    SharedMembersMemberSuggestionSlice(
                        suggestions =
                            listOf(
                                SharedMembersMemberSuggestion(
                                    displayName = "Remote Only",
                                    handle = "remoteonly",
                                    inMentionChannel = true,
                                    memberId = "u-remote",
                                )
                            ),
                        status = SharedMembersLoadStatus.Loaded,
                    )
            }
            waitForIdle()
            onNodeWithText("Remote Only", useUnmergedTree = true).assertExists()
            onNodeWithText("Loading…", useUnmergedTree = true).assertDoesNotExist()

            // Local # channel candidates display immediately while remote channel slice is InFlight.
            runOnIdle {
                seedText = "see #proj"
                step += 1
            }
            waitForIdle()
            onNodeWithText("proj-mobile", useUnmergedTree = true).assertExists()
            onNodeWithText("Loading…", useUnmergedTree = true).assertDoesNotExist()

            // Zero local # matches while remote channel slice is InFlight -> shows "Loading…".
            runOnIdle {
                seedText = "see #archived-remote"
                step += 1
            }
            waitForIdle()
            onNodeWithText("Loading…", useUnmergedTree = true).assertExists()

            runOnIdle {
                channelSliceFlow.value =
                    SharedMembersChannelSuggestionSlice(
                        suggestions =
                            listOf(
                                SharedMembersChannelSuggestion(
                                    name = "archived-remote",
                                    channelId = "c-arch",
                                    archived = true,
                                )
                            ),
                        status = SharedMembersLoadStatus.Loaded,
                    )
            }
            waitForIdle()
            onNodeWithText("archived-remote", useUnmergedTree = true).assertExists()
            onNodeWithText("Loading…", useUnmergedTree = true).assertDoesNotExist()
        }

    @Test
    fun agentDetailReadsLocalTabOrderSynchronouslyAndRendersNeighborTabDuringHorizontalSwipeWithoutSpinner() =
        runRobolectricComposeUiTest {
            var farAppsFetchCount = 0
            var neighborActivityOverviewIntents = 0
            val overviewState = MutableStateFlow(AgentActivityOverviewState())
            val agent =
                MemberProfile(
                    id = MemberId("agent-lagoon"),
                    displayName = "Lagoon",
                    handle = "@Lagoon",
                    kind = MemberKind.Agent,
                    description = "Mobile DRI profile summary",
                )
            val detail =
                AgentDetailSnapshot(
                    agentId = agent.id,
                    summary =
                        AgentDetailSummary(
                            id = agent.id.value,
                            name = "Lagoon",
                            displayName = "Lagoon",
                            description = "Mobile DRI profile summary",
                            machineId = "m-1",
                            machineName = "hetzner-ex63",
                            status = "online",
                        ),
                    reminders =
                        listOf(
                            AgentReminderSummary(
                                id = "rem-1",
                                title = "Daily release check reminder",
                                status = "scheduled",
                            )
                        ),
                    directMessages = emptyList(),
                    activity = emptyList(),
                )

            setContent {
                val pager = remember { testPager() }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftDesignSystemTheme {
                        Box(Modifier.fillMaxSize().testTag("agent-detail-host")) {
                            MembersDetailContent(
                                member = agent,
                                currentUserId = "u-1",
                                currentServerId = "server-1",
                                serverMembersState = SharedServerMembersState(),
                                agentDetailState = MembersAgentDetailLoadState.Content(detail),
                                activityOverview =
                                    MembersAgentActivityOverviewBinding(
                                        state = overviewState,
                                        onIntent = { intent ->
                                            if (
                                                intent is AgentActivityOverviewIntent.Open ||
                                                intent is AgentActivityOverviewIntent.ObserveFreshness
                                            ) {
                                                neighborActivityOverviewIntents += 1
                                            }
                                        },
                                    ),
                                canViewPrivateAgentSurfaces = { _, _ -> true },
                                canManageAgent = { _, _ -> true },
                                machineStatusRow = {
                                    MembersMachineStatusRow.Machine(
                                        online = true,
                                        runLabel = MembersMachineRunLabel.ComputerOnline,
                                    )
                                },
                                actions =
                                    MembersDetailActions(
                                        onBack = {},
                                        onOpenDirectMessage = {},
                                        onOpenComputer = {},
                                        onCopyMemberId = {},
                                        onOpenUrl = {},
                                        onUnavailableAction = {},
                                    ),
                                agentCallbacks =
                                    MembersAgentDetailCallbacks(
                                        onUpdateAgentProfile = null,
                                        onAgentLifecycleAction = null,
                                        agentWorkspaceTreeLoader = null,
                                        agentWorkspaceChildrenLoader = null,
                                        onCopyAgentDiagnostics = {},
                                        onReportAgentIssue = null,
                                        onUploadAgentAvatar = null,
                                        agentAppEventsLoader = { _, _, _ ->
                                            farAppsFetchCount += 1
                                            DataResult.Content(AgentAppEventPage(events = emptyList(), nextCursor = null))
                                        },
                                    ),
                                timeContext = fixedTimeContext,
                                presentation =
                                    MembersAgentDetailPresentation(
                                        agentPanelTabOrderReady = false,
                                        localTabOrderReader = { serverId ->
                                            if (serverId == "server-1") {
                                                listOf("reminders", "activity", "profile", "chat", "workspace", "integrations")
                                            } else {
                                                null
                                            }
                                        },
                                        stableVisualCapture = false,
                                    ),
                            )
                        }
                    }
                }
            }

            // Frame 0: local tab order ("reminders" first, "activity" immediate neighbor second) renders without RaftCenteredLoading,
            // and neither the pre-composed neighbor Activity tab nor the far unvisited Apps tab triggers remote fetch effects.
            waitForIdle()
            onNodeWithText("Loading…").assertDoesNotExist()
            onNodeWithText("Daily release check reminder", substring = true).assertIsDisplayed()
            assertEquals(0, neighborActivityOverviewIntents)
            assertEquals(0, farAppsFetchCount)

            // Hold a mid-swipe horizontal drag toward the adjacent Activity tab: real neighbor content is rendered
            // throughout the drag with zero full-screen "Loading…" spinner.
            onNodeWithTag("agent-detail-host").performTouchInput {
                down(Offset(width * 0.8f, height * 0.6f))
                moveBy(Offset(-width * 0.2f, 0f))
            }
            waitForIdle()
            onNodeWithText("Loading…").assertDoesNotExist()
            onNodeWithTag("agent-detail-host").performTouchInput {
                // Pause before lifting so Compose 1.13's velocity tracker settles back to the
                // original Reminders tab instead of interpreting the 1-frame drag as a fling.
                advanceEventTime(200)
                up()
            }
            waitForIdle()
            onNodeWithText("Loading…").assertDoesNotExist()
            assertEquals(0, neighborActivityOverviewIntents)
            assertEquals(0, farAppsFetchCount)
        }
}
