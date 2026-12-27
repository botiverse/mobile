package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.ArtifactsHomeCounts
import build.raft.app.data.ArtifactsHomeState
import build.raft.app.data.ArtifactsHomeStatus
import build.raft.app.data.ArtifactsHomeView
import build.raft.app.data.RaftCoreInternalApi
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.LocalRaftMemberAppBotResolver
import build.raft.app.members.MEMBERS_PAGE
import build.raft.app.members.MembersDetailHeader
import build.raft.app.members.MembersHumanDetailHeader
import build.raft.app.members.RaftAppBotIdentity
import build.raft.app.members.membersDetailNativeNavBarActions
import build.raft.app.members.raftStaticMemberAppBotResolver
import build.raft.app.model.AgentReadiness
import build.raft.app.model.AgentReadinessFact
import build.raft.app.model.AgentStatus
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.TaskStatus
import build.raft.app.resources.StringDesc
import build.raft.app.settings.HOME_ACTIVITY_PAGE
import build.raft.app.settings.HOME_DRAFTS_PAGE
import build.raft.app.settings.HOME_SAVED_PAGE
import build.raft.app.settings.SETTINGS_ACCOUNT_PAGE
import build.raft.app.settings.SETTINGS_HANDS_FEEDBACK_PAGE
import build.raft.app.settings.SETTINGS_HOME_PAGE
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_ITEM_ID
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE
import build.raft.app.settings.SETTINGS_NATIVE_DETAIL_PAGE_KEY
import build.raft.app.settings.SETTINGS_STORAGE_PAGE
import build.raft.app.settings.SettingsNativeDetailPage
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.RaftNativeNavBarAction
import build.raft.app.shell.RaftNativeNavBarBridge
import build.raft.app.shell.RaftNativeNavBarListener
import build.raft.app.shell.RaftNativeNavBarPlacement
import build.raft.app.shell.RaftNativeNavBarPrefillStrings
import build.raft.app.shell.RaftNativeNavBarSubtitleId
import build.raft.app.shell.RaftNativeNavBarTitleCopyId
import build.raft.app.shell.RaftNativeNavBarTitleLeading
import build.raft.app.shell.RaftNativeTabBarAvatar
import build.raft.app.shell.buildNativeNavBarPrefillHead
import build.raft.app.shell.buildThreadNativeNavBarPrefillHead
import build.raft.app.thread.DELETE_TASK_MENU_ITEM_ID
import build.raft.app.thread.FOCUS_MODE_MENU_ITEM_ID
import build.raft.app.thread.FOLLOW_THREAD_MENU_ITEM_ID
import build.raft.app.thread.LocalThreadAgentFollowersFoldSlot
import build.raft.app.thread.MARK_THREAD_UNREAD_MENU_ITEM_ID
import build.raft.app.thread.NOTIFICATION_LEVEL_MENU_ITEM_ID
import build.raft.app.thread.PIN_ACTIVITY_MENU_ITEM_ID
import build.raft.app.thread.RaftTaskConversationChannelKind
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SEARCH_IN_TASK_MENU_ITEM_ID
import build.raft.app.thread.THREAD_FOLLOWERS_MENU_ITEM_ID
import build.raft.app.thread.THREAD_TIMELINE_MENU_ITEM_ID
import build.raft.app.thread.ThreadPageHeader
import build.raft.app.thread.VIEW_TASK_IN_CHANNEL_MENU_ITEM_ID
import build.raft.app.thread.buildThreadHeaderNativeNavBarActions
import build.raft.designsystem.components.LocalRaftCopyHandler
import build.raft.designsystem.components.RaftCopyHandler
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.flowOf
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit and Robolectric Compose UI tests covering PR 2 (P1/P2 parity & polish) for iOS native
 * navigation (`mobile_ios_native_nav_v1`):
 * - ReplyThread & TaskConversation phone overflow folding, `dividerBefore` section boundaries,
 *   `destructive = true` on `DELETE_TASK_MENU_ITEM_ID`, and `THREAD_FOLLOWERS_MENU_ITEM_ID`.
 * - Agent DM status subtitle, clickable computer-offline readiness link, App Bot badge, and
 *   long-press `copyText` / `title-copy` dispatch.
 * - Home native nav bar `hasOtherServerUnread`, security alert bell state, and compact landscape
 *   popover offsets.
 * - Activity interactive count subtitle publishing & Artifacts count subtitle publishing.
 * - MembersDetailHeader / MembersHumanDetailHeader leading avatar, `enabled` preservation, and
 *   no `⋯`-inside-`⋯` nested overflow.
 * - Prefill coverage for `agent_conversation` placeholder titleMenu, ReplyThread/TaskConversation
 *   overflow folding, and remaining pushed mapped pages.
 * - Tightened `raftTopPageHeaderNativeMapped` guard against embedded/closable/unmapped headers.
 */
@OptIn(ExperimentalTestApi::class, RaftCoreInternalApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class IosNativeNavBarP1P2PolishUiTest {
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

    private class NativeNavRecorder : RaftNativeNavBarListener {
        var lastTitle: String? = null
        var lastSubtitle: String? = null
        var lastActionsJson: String = "[]"
        var lastExtrasJson: String = "{}"
        var lastTitleMenuJson: String = "[]"
        var lastHasBack: Boolean = false
        var lastNested: Boolean = false
        var changeCount: Int = 0
        var clearedCount: Int = 0

        override fun onNativeNavBarChanged(
            title: String,
            subtitle: String?,
            actionsJson: String,
            extrasJson: String,
            titleMenuJson: String,
            hasBack: Boolean,
            nested: Boolean,
            titleImage: RaftNativeTabBarAvatar?,
        ) {
            changeCount += 1
            lastTitle = title
            lastSubtitle = subtitle
            lastActionsJson = actionsJson
            lastExtrasJson = extrasJson
            lastTitleMenuJson = titleMenuJson
            lastHasBack = hasBack
            lastNested = nested
        }

        override fun onNativeNavBarCleared() {
            clearedCount += 1
        }

        override fun onNativeNavBarScroll(offset: Double, contentHeight: Double, dragging: Boolean) = Unit
    }

    @Test
    fun replyThreadAndTaskConversationFoldActionsIntoOverflowWithDividersDestructiveAndFollowers() =
        runRobolectricComposeUiTest {
            // Pure builder assertions for ReplyThread: attention group -> divider -> navigation + followers -> divider -> notifications.
            val replyActions =
                buildThreadHeaderNativeNavBarActions(
                    sideActions =
                        listOf(
                            RaftNativeNavBarAction(FOCUS_MODE_MENU_ITEM_ID, "Focus", "arrow.up.left.and.arrow.down.right", {}),
                            RaftNativeNavBarAction(FOLLOW_THREAD_MENU_ITEM_ID, "Follow", "bell.badge", {}),
                            RaftNativeNavBarAction(MARK_THREAD_UNREAD_MENU_ITEM_ID, "Mark unread", "message.badge", {}),
                            RaftNativeNavBarAction(PIN_ACTIVITY_MENU_ITEM_ID, "Pin", "pin", {}),
                            RaftNativeNavBarAction("thread-open-in-channel", "Open in channel", "arrow.up.right.square", {}),
                            RaftNativeNavBarAction("thread-search", "Search", "magnifyingglass", {}),
                        ),
                    isTopLevelConversation = false,
                    taskConversation = false,
                    wideWindow = false,
                    sideCardToggles = null,
                    settingsOpen = false,
                    followersAction = RaftNativeNavBarAction(THREAD_FOLLOWERS_MENU_ITEM_ID, "Followers", "person.2", {}),
                    notificationLevelAction = RaftNativeNavBarAction(NOTIFICATION_LEVEL_MENU_ITEM_ID, "Notifications", "bell", {}),
                )
            assertEquals(
                listOf(FOCUS_MODE_MENU_ITEM_ID),
                replyActions.filter { it.placement == RaftNativeNavBarPlacement.Trailing }.map { it.id },
            )
            val replyOverflow = replyActions.filter { it.placement == RaftNativeNavBarPlacement.Overflow }
            assertEquals(
                listOf(
                    FOLLOW_THREAD_MENU_ITEM_ID,
                    MARK_THREAD_UNREAD_MENU_ITEM_ID,
                    PIN_ACTIVITY_MENU_ITEM_ID,
                    "thread-open-in-channel",
                    "thread-search",
                    THREAD_FOLLOWERS_MENU_ITEM_ID,
                    NOTIFICATION_LEVEL_MENU_ITEM_ID,
                ),
                replyOverflow.map { it.id },
            )
            assertFalse(replyOverflow.first { it.id == FOLLOW_THREAD_MENU_ITEM_ID }.dividerBefore)
            assertTrue(replyOverflow.first { it.id == "thread-open-in-channel" }.dividerBefore)
            assertFalse(replyOverflow.first { it.id == "thread-search" }.dividerBefore)
            assertTrue(replyOverflow.first { it.id == NOTIFICATION_LEVEL_MENU_ITEM_ID }.dividerBefore)

            // Live ThreadPageHeader for TaskConversation: folds into overflow, exposes Followers + Delete task (destructive + divider).
            val bridge = RaftNativeNavBarBridge()
            val recorder = NativeNavRecorder()
            bridge.attachListener(recorder)
            var followersOpened = 0
            var deleteTapped = 0
            val payload =
                RaftThreadScreenPayload(
                    instanceId = "task-thread-9",
                    sourceThreadId = "task-thread-9",
                    streamChannelId = "task-thread-9",
                    parentChannelId = "ch-general",
                    title = "Polish nav bar",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    channelKind = RaftTaskConversationChannelKind,
                    selectedTab = "chat",
                )

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftNativeNavBar provides bridge,
                ) {
                    RaftDesignSystemTheme {
                        ThreadPageHeader(
                            agentFollowersHeader = {
                                val slot = LocalThreadAgentFollowersFoldSlot.current
                                if (slot != null) {
                                    slot.hasFollowers = true
                                    slot.openFromMenu = { followersOpened += 1 }
                                }
                            },
                            payload = payload,
                            applyTopSafeArea = false,
                            showBack = true,
                            onBack = {},
                            onOpenInChannel = {},
                            onOpenMemberProfile = {},
                            onOpenSearch = {},
                            onShowMembers = {},
                            onShowSettings = {},
                            threadFollowed = true,
                            onToggleThreadFollow = {},
                            onOpenTimeline = {},
                            taskConversationChrome =
                                TaskConversationHeaderChrome(
                                    ref = "#general:#9",
                                    taskNumber = 9,
                                    status = TaskStatus.InProgress,
                                    assigneeName = "Lagoon",
                                    summarized = false,
                                    followed = true,
                                    onToggleHeadFloat = {},
                                    onViewInChannel = {},
                                    onToggleFollow = {},
                                    onDeleteTask = { deleteTapped += 1 },
                                ),
                        )
                    }
                }
            }

            waitForIdle()
            val rows = Json.parseToJsonElement(recorder.lastActionsJson).jsonArray.map { it.jsonObject }
            assertTrue(
                rows.all { it["placement"] == JsonPrimitive("overflow") },
                "Task conversation phone actions should fold into overflow",
            )
            assertTrue(rows.any { it["id"] == JsonPrimitive(SEARCH_IN_TASK_MENU_ITEM_ID) })
            assertTrue(rows.any { it["id"] == JsonPrimitive(VIEW_TASK_IN_CHANNEL_MENU_ITEM_ID) })
            assertTrue(rows.any { it["id"] == JsonPrimitive(THREAD_TIMELINE_MENU_ITEM_ID) })
            val followersRow = rows.first { it["id"] == JsonPrimitive(THREAD_FOLLOWERS_MENU_ITEM_ID) }
            assertEquals(JsonPrimitive("person.2"), followersRow["systemSymbol"])
            val deleteRow = rows.first { it["id"] == JsonPrimitive(DELETE_TASK_MENU_ITEM_ID) }
            assertEquals(JsonPrimitive(true), deleteRow["destructive"])
            assertEquals(JsonPrimitive(true), deleteRow["dividerBefore"])
            assertEquals(JsonPrimitive("trash"), deleteRow["systemSymbol"])

            runOnIdle {
                assertTrue(bridge.actionTapped(THREAD_FOLLOWERS_MENU_ITEM_ID))
                assertTrue(bridge.actionTapped(DELETE_TASK_MENU_ITEM_ID))
            }
            assertEquals(1, followersOpened)
            assertEquals(1, deleteTapped)
        }

    @Test
    fun agentDmPublishesStatusSubtitleReadinessClickAppBotBadgeAndTitleCopy() = runRobolectricComposeUiTest {
        val bridge = RaftNativeNavBarBridge()
        val recorder = NativeNavRecorder()
        bridge.attachListener(recorder)

        var useAppBot by mutableStateOf(false)
        var openedComputerId: String? = null
        val copiedValues = mutableListOf<String>()

        val agentId = "agent-lagoon"
        val dmPayload =
            RaftThreadScreenPayload(
                instanceId = "dm-1",
                sourceThreadId = "dm-1",
                streamChannelId = "dm-1",
                title = "Lagoon",
                status = "content",
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                peerIdentity = MemberDetailIdentity(MemberId(agentId), MemberKind.Agent, ServerId("srv-1")),
                selectedTab = "chat",
            )
        val offlineState =
            RaftAgentStatusIndicatorState(
                status = AgentStatus.Offline,
                color = Color.Gray,
                label = "Offline",
                external = false,
                machineId = "machine-42",
                readiness =
                    AgentReadiness(
                        state = "blocked",
                        primary = AgentReadinessFact(code = "computer_offline"),
                    ),
            )

        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            val appBotResolver =
                remember(useAppBot) {
                    if (useAppBot) {
                        raftStaticMemberAppBotResolver(
                            mapOf(
                                agentId to
                                    RaftAppBotIdentity(
                                        handle = "lagoon",
                                        appName = "Linear",
                                        removed = false,
                                    )
                            )
                        )
                    } else {
                        raftStaticMemberAppBotResolver(emptyMap())
                    }
                }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftNativeNavBar provides bridge,
                LocalRaftMemberAppBotResolver provides appBotResolver,
                LocalRaftCopyHandler provides RaftCopyHandler { copiedValues += it },
            ) {
                RaftDesignSystemTheme {
                    ThreadPageHeader(
                        payload = dmPayload,
                        agentStatusResolver = { id -> flowOf(if (id == agentId) offlineState else null) },
                        applyTopSafeArea = false,
                        showBack = true,
                        onBack = {},
                        onOpenInChannel = {},
                        onOpenMemberProfile = {},
                        onOpenSearch = {},
                        onShowMembers = {},
                        onShowSettings = {},
                        onOpenComputer = { openedComputerId = it },
                    )
                }
            }
        }

        waitForIdle()
        assertEquals("Lagoon", recorder.lastTitle)
        assertTrue(!recorder.lastSubtitle.isNullOrBlank(), "Offline readiness title should populate DM subtitle")
        var extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertEquals(JsonPrimitive(true), extras["subtitleTap"])
        assertEquals(JsonPrimitive("Lagoon"), extras["copyText"])

        runOnIdle {
            assertTrue(bridge.actionTapped(RaftNativeNavBarSubtitleId))
            assertTrue(bridge.actionTapped(RaftNativeNavBarTitleCopyId))
        }
        assertEquals("machine-42", openedComputerId)
        assertEquals(listOf("Lagoon"), copiedValues)

        // Switching to an App Bot publishes the App Bot badge instead of agent liveness subtitle.
        runOnIdle { useAppBot = true }
        waitForIdle()
        extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertNotNull(extras["badge"])
        assertTrue(extras["badge"].toString().contains("Linear"))
    }

    @Test
    fun homeNativeNavBarPublishesOtherServerUnreadSecurityAlertAndCompactLandscapeOffsets() =
        runRobolectricComposeUiTest {
            val bridge = RaftNativeNavBarBridge()
            val recorder = NativeNavRecorder()
            bridge.attachListener(recorder)

            val server = RaftServerSwitcherItem(id = "srv-1", name = "Raft HQ", slug = "raft-hq")
            val securityNotice =
                RaftHomeNotificationItem(
                    id = "sec-1",
                    title = "Password changed",
                    body = "Your password was just updated.",
                    security = true,
                    unread = true,
                )

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftNativeNavBar provides bridge,
                ) {
                    RaftDesignSystemTheme {
                        HomeNativeNavBarHead(
                            serverName = "Raft HQ",
                            serverIdentity = server,
                            hasOtherServerUnread = true,
                            serverSwitcherOpen = false,
                            notifications = listOf(securityNotice),
                            headerStatus = null,
                            headerStatusShowDelayMillis = 0L,
                            topSafeArea = 0.dp,
                            onServerSwitcherToggle = {},
                            onNotificationToggle = {},
                        )
                    }
                }
            }

            waitForIdle()
            val extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
            val leading = extras["leading"]?.jsonObject
            assertEquals(JsonPrimitive("server"), leading?.get("kind"))
            assertEquals(JsonPrimitive(true), leading?.get("attention"))

            val actions = Json.parseToJsonElement(recorder.lastActionsJson).jsonArray.map { it.jsonObject }
            val bell = actions.first { it["id"] == JsonPrimitive("home-bell") }
            assertEquals(JsonPrimitive("exclamationmark.shield.fill"), bell["systemSymbol"])
            assertEquals(JsonPrimitive(true), bell["attention"])
            assertEquals(JsonPrimitive(1), bell["badge"])

            // Compact landscape native bar (32dp) anchors popovers right under 32dp, not inflated by 56dp head height.
            val landscapeServerTop =
                homeServerSwitcherEffectiveTopOffset(
                    nativeHomeHead = true,
                    nativeBarBottom = 32.dp,
                    topSafeArea = 0.dp,
                )
            val landscapeBellTop =
                homeNotificationEffectiveTopOffset(
                    nativeHomeHead = true,
                    nativeBarBottom = 32.dp,
                    topSafeArea = 0.dp,
                )
            assertTrue(landscapeServerTop < 48.dp, "Landscape server popover offset was $landscapeServerTop")
            assertTrue(landscapeBellTop < 48.dp, "Landscape notification popover offset was $landscapeBellTop")
        }

    @Test
    fun activityHeaderPublishesInteractiveCountsAndArtifactsPublishesCountSubtitle() = runRobolectricComposeUiTest {
        val bridge = RaftNativeNavBarBridge()
        val recorder = NativeNavRecorder()
        bridge.attachListener(recorder)

        var showArtifacts by mutableStateOf(false)
        var toAnswerSelected = 0
        var unreadSelected = 0
        var expectedArtifactsCountLine: String? = null

        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftNativeNavBar provides bridge,
            ) {
                RaftDesignSystemTheme {
                    expectedArtifactsCountLine = artifactsHomeCountLine(total = 24, filtered = 5, narrowed = true)
                    Column(Modifier.fillMaxSize()) {
                        if (!showArtifacts) {
                            SharedActivityHeader(
                                totalUnreadCount = 5,
                                onClose = {},
                                topSafeAreaPadding = 0.dp,
                                refreshing = false,
                                mainTab = true,
                                toAnswerEnabled = true,
                                toAnswerCount = 2,
                                onSelectUnreadFilter = { unreadSelected += 1 },
                                onSelectToAnswerFilter = { toAnswerSelected += 1 },
                            )
                        } else {
                            ArtifactsHomeScreen(
                                state =
                                    ArtifactsHomeState(
                                        status = ArtifactsHomeStatus.Ready,
                                        rows = emptyList(),
                                        counts = ArtifactsHomeCounts(total = 24, filtered = 5, relevant = 5),
                                        countsNarrowed = true,
                                    ),
                                view = ArtifactsHomeView.Grid,
                                readerId = "user-1",
                                serverName = "Raft HQ",
                                wide = false,
                                onIntent = {},
                                onView = {},
                                onOpen = {},
                                onBack = {},
                            )
                        }
                    }
                }
            }
        }

        waitForIdle()
        assertEquals(0, recorder.clearedCount, "Activity header must not decline native nav bar when toAnswerEnabled is true")
        assertTrue(!recorder.lastSubtitle.isNullOrBlank())
        assertTrue(recorder.lastSubtitle != RaftHeaderBlankSubtitle)
        val activityExtras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertEquals(JsonPrimitive(true), activityExtras["subtitleTap"])

        runOnIdle { assertTrue(bridge.actionTapped(RaftNativeNavBarSubtitleId)) }
        assertEquals(1, toAnswerSelected)
        assertEquals(0, unreadSelected)

        // ArtifactsHomeScreen publishes the narrowed count subtitle ("5 of 24") to the native bar.
        runOnIdle { showArtifacts = true }
        waitForIdle()
        assertNotNull(expectedArtifactsCountLine)
        assertEquals(expectedArtifactsCountLine, recorder.lastSubtitle)
    }

    @Test
    fun membersDetailHeadersPublishAvatarPreserveEnabledStateAndPreventNestedOverflow() = runRobolectricComposeUiTest {
        // Pure action builder: 2 actions stay flat on bar; 3+ actions fold secondary + Settings into native ⋯.
        val twoActions =
            membersDetailNativeNavBarActions(
                callLabel = "Call",
                onStartCall = null,
                loungeLabel = "Lounge",
                onOpenLounge = null,
                loungeOpening = false,
                messageLabel = "Message",
                onOpenDirectMessage = {},
                directMessageOpening = true,
                moreLabel = "More",
                manageLabel = "Settings",
                onRequestManagementMenu = {},
            )
        assertEquals(listOf("member-message", "member-manage"), twoActions.map { it.id })
        assertTrue(twoActions.all { it.placement == RaftNativeNavBarPlacement.Trailing })
        assertFalse(twoActions.first { it.id == "member-message" }.enabled)

        val fourActions =
            membersDetailNativeNavBarActions(
                callLabel = "Call",
                onStartCall = {},
                loungeLabel = "Lounge",
                onOpenLounge = {},
                loungeOpening = true,
                messageLabel = "Message",
                onOpenDirectMessage = {},
                directMessageOpening = false,
                moreLabel = "More",
                manageLabel = "Settings",
                onRequestManagementMenu = {},
            )
        assertEquals(
            listOf("member-message"),
            fourActions.filter { it.placement == RaftNativeNavBarPlacement.Trailing }.map { it.id },
        )
        val overflow = fourActions.filter { it.placement == RaftNativeNavBarPlacement.Overflow }
        assertEquals(listOf("member-call", "member-lounge", "member-manage"), overflow.map { it.id })
        assertFalse(overflow.first { it.id == "member-lounge" }.enabled)
        val manageOverflow = overflow.first { it.id == "member-manage" }
        assertEquals("gearshape", manageOverflow.systemSymbol)
        assertTrue(manageOverflow.dividerBefore)

        // Live Compose check: both MembersHumanDetailHeader and MembersDetailHeader publish avatar & copyText.
        val bridge = RaftNativeNavBarBridge()
        val recorder = NativeNavRecorder()
        bridge.attachListener(recorder)
        var showAgent by mutableStateOf(false)

        val human =
            MemberProfile(
                id = MemberId("u-2"),
                displayName = "Artin",
                handle = "artin",
                kind = MemberKind.Human,
                serverId = ServerId("srv-1"),
                serverRole = "owner",
            )
        val agent =
            MemberProfile(
                id = MemberId("a-1"),
                displayName = "Lagoon",
                handle = "lagoon",
                kind = MemberKind.Agent,
                serverId = ServerId("srv-1"),
                serverRole = "member",
            )

        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftNativeNavBar provides bridge,
            ) {
                RaftDesignSystemTheme {
                    if (!showAgent) {
                        MembersHumanDetailHeader(
                            member = human,
                            currentUserId = "u-1",
                            currentServerId = "srv-1",
                            onBack = {},
                            onOpenDirectMessage = {},
                            directMessageOpening = true,
                        )
                    } else {
                        MembersDetailHeader(
                            member = agent,
                            currentUserId = "u-1",
                            currentServerId = "srv-1",
                            detail = null,
                            deleted = false,
                            canManage = true,
                            agentStatusIndicatorState = null,
                            onBack = {},
                            onOpenDirectMessage = {},
                            onStartCall = {},
                            onOpenLounge = {},
                            loungeOpening = true,
                            onCopyMemberId = {},
                            onManagementMenuAnchorResolverReady = {},
                            onRequestManagementMenu = {},
                        )
                    }
                }
            }
        }

        waitForIdle()
        assertEquals("Artin", recorder.lastTitle)
        var extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertEquals(JsonPrimitive("avatar"), extras["leading"]?.jsonObject?.get("kind"))
        assertEquals(JsonPrimitive("Artin"), extras["copyText"])
        var actionRows = Json.parseToJsonElement(recorder.lastActionsJson).jsonArray.map { it.jsonObject }
        assertEquals(JsonPrimitive(false), actionRows.first { it["id"] == JsonPrimitive("member-message") }["enabled"])

        runOnIdle { showAgent = true }
        waitForIdle()
        assertEquals("Lagoon", recorder.lastTitle)
        extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertEquals(JsonPrimitive("avatar"), extras["leading"]?.jsonObject?.get("kind"))
        assertEquals(JsonPrimitive("Lagoon"), extras["copyText"])
        actionRows = Json.parseToJsonElement(recorder.lastActionsJson).jsonArray.map { it.jsonObject }
        assertEquals(JsonPrimitive("trailing"), actionRows.first { it["id"] == JsonPrimitive("member-message") }["placement"])
        assertEquals(JsonPrimitive("overflow"), actionRows.first { it["id"] == JsonPrimitive("member-manage") }["placement"])
        assertEquals(JsonPrimitive("gearshape"), actionRows.first { it["id"] == JsonPrimitive("member-manage") }["systemSymbol"])
    }

    @Test
    fun prefillCoversAgentConversationPlaceholderMenuReplyTaskOverflowAndRemainingPushedPages() {
        val strings =
            RaftNativeNavBarPrefillStrings(
                replyThreadTitle = "Thread",
                channelTitle = "Channel",
                directMessageTitle = "Direct Message",
                searchLabel = "Search",
                searchInThreadLabel = "Search in thread",
                searchInTaskLabel = "Search in task",
                viewInChannelLabel = "View in Channel",
                settingsLabel = "Settings",
                openTasksLabel = "Open Tasks",
                openFilesLabel = "Open files",
                loungeLabel = "Lounge",
                loungeTitleForAgent = { "$it's Lounge" },
                channelDetailsTitle = "Details",
                membersTitle = "Members",
                privateChatLabel = "Private chat",
                viewProfileLabel = "View profile",
                activityTitle = "Activity",
                savedTitle = "Saved",
                draftsTitle = "Drafts",
                accountTitle = "Account",
                storageTitle = "Storage",
                computersTitle = "Computers",
                computerDetailTitle = "Computer",
                handsFeedbackTitle = "Send feedback",
                nativeDetailTitleForPage = { page, _ -> "Detail:${page.key}" },
            )

        // 1. Agent conversation prefill includes placeholder titleMenu so avatar menu chevron never pops in.
        val dmPeer = MemberDetailIdentity(MemberId("agent-1"), MemberKind.Agent, ServerId("srv-1"))
        val dmProjection =
            SharedConversationDirectoryProjection(
                serverId = "srv-1",
                canonicalChannelId = "dm-1",
                aliases = setOf("dm-1"),
                conversationKind = ConversationKind.DirectMessage,
                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                title = "Lagoon",
                peerIdentity = dmPeer,
            )
        val dmHead =
            buildThreadNativeNavBarPrefillHead(
                payload =
                    RaftThreadScreenPayload(
                        instanceId = "dm-1",
                        sourceThreadId = "dm-1",
                        streamChannelId = "dm-1",
                        title = "Lagoon",
                        status = "loading",
                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                        peerIdentity = dmPeer,
                    ),
                directoryProjection = dmProjection,
                loungeSwitchVisible = true,
                strings = strings,
            )
        assertTrue(dmHead.extras.leading is RaftNativeNavBarTitleLeading.AgentConversation)
        assertEquals(
            listOf("agent-conversation-lounge", "agent-conversation-private", "agent-conversation-profile"),
            dmHead.titleMenu.map { it.id },
        )

        // 2. ReplyThread & TaskConversation prefill fold non-Focus actions into Overflow.
        val replyHead =
            buildThreadNativeNavBarPrefillHead(
                payload =
                    RaftThreadScreenPayload(
                        instanceId = "reply-1",
                        sourceThreadId = "reply-1",
                        parentChannelId = "ch-1",
                        parentMessageId = "m-1",
                        title = "",
                        status = "loading",
                        surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                        showModeTabs = false,
                        showOpenInChannelAction = true,
                    ),
                strings = strings,
            )
        assertTrue(
            replyHead.actions.filter { it.id != FOCUS_MODE_MENU_ITEM_ID }.all { it.placement == RaftNativeNavBarPlacement.Overflow },
        )

        // 3. Remaining pushed mapped pages prefill their titles cleanly.
        assertEquals("Activity", buildNativeNavBarPrefillHead(HOME_ACTIVITY_PAGE, "{}", strings)?.title)
        assertEquals("Saved", buildNativeNavBarPrefillHead(HOME_SAVED_PAGE, "{}", strings)?.title)
        assertEquals("Drafts", buildNativeNavBarPrefillHead(HOME_DRAFTS_PAGE, "{}", strings)?.title)
        assertEquals("Members", buildNativeNavBarPrefillHead(MEMBERS_PAGE, "{}", strings)?.title)
        val settingsHead = buildNativeNavBarPrefillHead(SETTINGS_HOME_PAGE, "{}", strings)
        assertEquals("Settings", settingsHead?.title)
        assertNotNull(settingsHead?.onTitleClick)
        assertEquals("Account", buildNativeNavBarPrefillHead(SETTINGS_ACCOUNT_PAGE, "{}", strings)?.title)
        assertEquals("Storage", buildNativeNavBarPrefillHead(SETTINGS_STORAGE_PAGE, "{}", strings)?.title)
        assertEquals("Send feedback", buildNativeNavBarPrefillHead(SETTINGS_HANDS_FEEDBACK_PAGE, "{}", strings)?.title)
        assertEquals("Computers", buildNativeNavBarPrefillHead(SETTINGS_COMPUTERS_PAGE, "{}", strings)?.title)
        assertEquals(
            "Computer",
            buildNativeNavBarPrefillHead(
                SETTINGS_COMPUTERS_PAGE,
                JSONObject().put(SETTINGS_COMPUTER_ID, "mac-1").toString(),
                strings,
            )?.title,
        )
        assertEquals(
            "Detail:${SettingsNativeDetailPage.Appearance.key}",
            buildNativeNavBarPrefillHead(
                SETTINGS_NATIVE_DETAIL_PAGE,
                JSONObject()
                    .put(SETTINGS_NATIVE_DETAIL_PAGE_KEY, SettingsNativeDetailPage.Appearance.key)
                    .put(SETTINGS_NATIVE_DETAIL_ITEM_ID, "theme")
                    .toString(),
                strings,
            )?.title,
        )
        assertNull(buildNativeNavBarPrefillHead("unknown_unmapped_page", "{}", strings))
    }

    @Test
    fun raftSectionHeaderTightensNativeHeadMappedAgainstEmbeddedAndUnmappedChrome() {
        fun mapped(
            hasHeadRowTabs: Boolean = false,
            hasSubtitleContent: Boolean = false,
            sideColumnActive: Boolean = false,
            embeddedInWidePane: Boolean = false,
            paneCloses: Boolean = false,
            hasLeadingContent: Boolean = false,
            hasNativeLeading: Boolean = false,
            hasTitleLeadingContent: Boolean = false,
            hasNativeBack: Boolean = true,
            hasTitleContent: Boolean = false,
            titleBlank: Boolean = false,
            hasTitleBadge: Boolean = false,
            hasNativeBadge: Boolean = false,
            hasComposeTrailing: Boolean = false,
            nativeActions: List<RaftNativeNavBarAction> = emptyList(),
        ): Boolean =
            raftTopPageHeaderNativeMapped(
                hasHeadRowTabs = hasHeadRowTabs,
                hasSubtitleContent = hasSubtitleContent,
                sideColumnActive = sideColumnActive,
                embeddedInWidePane = embeddedInWidePane,
                paneCloses = paneCloses,
                hasLeadingContent = hasLeadingContent,
                hasNativeLeading = hasNativeLeading,
                hasTitleLeadingContent = hasTitleLeadingContent,
                hasNativeBack = hasNativeBack,
                hasTitleContent = hasTitleContent,
                titleBlank = titleBlank,
                hasTitleBadge = hasTitleBadge,
                hasNativeBadge = hasNativeBadge,
                hasComposeTrailing = hasComposeTrailing,
                nativeActions = nativeActions,
            )

        assertTrue(mapped())
        assertFalse(mapped(embeddedInWidePane = true))
        assertFalse(mapped(paneCloses = true))
        assertFalse(mapped(hasLeadingContent = true, hasNativeLeading = false))
        assertTrue(mapped(hasLeadingContent = true, hasNativeLeading = true))
        assertFalse(mapped(hasTitleLeadingContent = true, hasNativeBack = false, hasNativeLeading = false))
        assertTrue(mapped(hasTitleLeadingContent = true, hasNativeBack = true, hasNativeLeading = false))
        assertFalse(mapped(hasTitleContent = true, titleBlank = true))
        assertTrue(mapped(hasTitleContent = true, titleBlank = false))
        assertFalse(mapped(hasTitleBadge = true, hasNativeBadge = false))
        assertTrue(mapped(hasTitleBadge = true, hasNativeBadge = true))
        assertFalse(mapped(hasComposeTrailing = true, nativeActions = emptyList()))
        assertTrue(
            mapped(
                hasComposeTrailing = true,
                nativeActions = listOf(RaftNativeNavBarAction("a", "A", "gearshape", {})),
            )
        )
    }
}
