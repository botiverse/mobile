package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.SharedHomeSearchPanelState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.profilev2.AgentProfileV2HeaderControls
import build.raft.app.members.profilev2.AgentProfileV2PushedPageHeader
import build.raft.app.members.profilev2.AgentProfileV2RootHeader
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.TaskStatus
import build.raft.app.resources.StringDesc
import build.raft.app.settings.LocalRaftPhoneTabRoot
import build.raft.app.settings.SettingsDetailShell
import build.raft.app.settings.SettingsWebViewPageScaffold
import build.raft.app.settings.SettingsWebViewSurface
import build.raft.app.settings.SharedHomeSearchPanel
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.RaftNativeNavBarBackId
import build.raft.app.shell.RaftNativeNavBarBridge
import build.raft.app.shell.RaftNativeNavBarListener
import build.raft.app.shell.RaftNativeNavBarSubtitleId
import build.raft.app.shell.RaftNativeNavBarTitleId
import build.raft.app.shell.RaftNativeTabBarAvatar
import build.raft.app.thread.RaftForwardPickerHeader
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadPageHeader
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric Compose UI tests covering the P0 fixes for iOS native navigation
 * (`mobile_ios_native_nav_v1`):
 * - Agent Profile v2 root & pushed sub-page headers publish to the native bar (no double header)
 *   and sub-pages set `interceptsBack = true`.
 * - ChannelMembersPageHeader (Add Member), SettingsDetailShell, and ThreadPageHeader propagate
 *   `nativeInterceptsBack`.
 * - RaftForwardPickerHeader always declines the host bar regardless of multi-select state.
 * - Task conversation headers publish title, clickable `#channel:#N` subtitle, status badge,
 *   and summarized pull-down title tap + Up/Down chevron.
 * - Search tab and chromeless WebView tabs call `RaftNativeNavBarDecline()` on cold launch.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class IosNativeNavBarP0FixesUiTest {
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
            lastHasBack = hasBack
            lastNested = nested
        }

        override fun onNativeNavBarCleared() {
            clearedCount += 1
        }

        override fun onNativeNavBarScroll(offset: Double, contentHeight: Double, dragging: Boolean) = Unit
    }

    @Test
    fun agentProfileV2PublishesRootAndPushedSubPageWithoutDoubleHeader() = runRobolectricComposeUiTest {
        val bridge = RaftNativeNavBarBridge()
        val recorder = NativeNavRecorder()
        bridge.attachListener(recorder)

        val member =
            MemberProfile(
                id = MemberId("agent-1"),
                displayName = "Atlas",
                handle = "atlas",
                kind = MemberKind.Agent,
                serverId = ServerId("srv-1"),
                serverRole = "member",
            )
        var pushed by mutableStateOf(false)
        var rootBackCalls = 0
        var subPageBackCalls = 0
        var messageCalls = 0
        var callCalls = 0
        var startStopCalls = 0

        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftNativeNavBar provides bridge,
            ) {
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize()) {
                        if (!pushed) {
                            AgentProfileV2RootHeader(
                                member = member,
                                deleted = false,
                                onBack = { rootBackCalls += 1 },
                                onMessage = { messageCalls += 1 },
                                onCall = { callCalls += 1 },
                                controls = AgentProfileV2HeaderControls(start = false, stop = true, restartReset = true),
                                onStartStop = { startStopCalls += 1 },
                                onRestartReset = {},
                            )
                        } else {
                            AgentProfileV2PushedPageHeader(
                                title = "Activity",
                                onBack = {
                                    subPageBackCalls += 1
                                    pushed = false
                                },
                            )
                        }
                        Text("Profile Body")
                    }
                }
            }
        }

        waitForIdle()
        onNodeWithTag("agent-profile-v2-header").assertDoesNotExist()
        assertEquals("Atlas", recorder.lastTitle)
        assertEquals("@atlas", recorder.lastSubtitle)
        assertTrue(recorder.lastHasBack)
        assertFalse(recorder.lastNested)
        val extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertEquals(JsonPrimitive("avatar"), extras["leading"]?.jsonObject?.get("kind"))

        val actionRows = Json.parseToJsonElement(recorder.lastActionsJson).jsonArray.map { it.jsonObject }
        val messageRow = actionRows.first { it["id"] == JsonPrimitive("agent-profile-message") }
        assertEquals(JsonPrimitive("trailing"), messageRow["placement"])
        val callRow = actionRows.first { it["id"] == JsonPrimitive("agent-profile-call") }
        assertEquals(JsonPrimitive("overflow"), callRow["placement"])
        val startStopRow = actionRows.first { it["id"] == JsonPrimitive("agent-profile-start-stop") }
        assertEquals(JsonPrimitive("overflow"), startStopRow["placement"])
        assertEquals(JsonPrimitive(true), startStopRow["dividerBefore"])
        assertTrue(actionRows.any { it["id"] == JsonPrimitive("agent-profile-restart-reset") })

        runOnIdle {
            assertTrue(bridge.actionTapped("agent-profile-message"))
            assertTrue(bridge.actionTapped("agent-profile-call"))
            assertTrue(bridge.actionTapped("agent-profile-start-stop"))
        }
        assertEquals(1, messageCalls)
        assertEquals(1, callCalls)
        assertEquals(1, startStopCalls)

        // Push sub-page: publishes sub-page title with interceptsBack = true (nested = true), no Compose header.
        runOnIdle { pushed = true }
        waitForIdle()
        onNodeWithTag("agent-profile-v2-pushed-header").assertDoesNotExist()
        assertEquals("Activity", recorder.lastTitle)
        assertNull(recorder.lastSubtitle)
        assertTrue(recorder.lastHasBack)
        assertTrue(recorder.lastNested, "AgentProfileV2PushedPageHeader must intercept native Back")

        // Native Back pops only the sub-page, returning to the root profile header.
        runOnIdle { assertTrue(bridge.actionTapped(RaftNativeNavBarBackId)) }
        waitForIdle()
        assertEquals(1, subPageBackCalls)
        assertEquals(0, rootBackCalls)
        assertEquals("Atlas", recorder.lastTitle)
        assertFalse(recorder.lastNested)
    }

    @Test
    fun channelMembersAddMemberAndSettingsDetailShellPropagateNativeInterceptsBack() = runRobolectricComposeUiTest {
        val bridge = RaftNativeNavBarBridge()
        val recorder = NativeNavRecorder()
        bridge.attachListener(recorder)

        var addVisible by mutableStateOf(false)
        var memberBackCalls = 0
        var showSettingsShell by mutableStateOf(false)
        var settingsIntercept by mutableStateOf(true)
        var settingsBackCalls = 0

        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftNativeNavBar provides bridge,
            ) {
                RaftDesignSystemTheme {
                    if (!showSettingsShell) {
                        ChannelMembersPageHeader(
                            title = if (addVisible) "Add Member" else "Members",
                            count = if (addVisible) null else 12,
                            refreshing = false,
                            onBack = {
                                memberBackCalls += 1
                                if (addVisible) addVisible = false
                            },
                            nativeInterceptsBack = addVisible,
                        )
                    } else {
                        CompositionLocalProvider(LocalRaftPhoneTabRoot provides true) {
                            SettingsDetailShell(
                                title = "Override",
                                subtitle = "",
                                onBack = { settingsBackCalls += 1 },
                                nativeInterceptsBack = settingsIntercept,
                            ) {
                                Text("Override Body")
                            }
                        }
                    }
                }
            }
        }

        waitForIdle()
        assertEquals("Members", recorder.lastTitle)
        assertTrue(recorder.lastHasBack)
        assertFalse(recorder.lastNested)

        runOnIdle { addVisible = true }
        waitForIdle()
        assertEquals("Add Member", recorder.lastTitle)
        assertTrue(recorder.lastHasBack)
        assertTrue(recorder.lastNested, "Add Member sub-step must intercept native Back")

        runOnIdle { assertTrue(bridge.actionTapped(RaftNativeNavBarBackId)) }
        waitForIdle()
        assertEquals(1, memberBackCalls)
        assertFalse(addVisible)
        assertFalse(recorder.lastNested)

        // SettingsDetailShell forwards nativeInterceptsBack and nativeOnBack even on phoneTabRoot.
        runOnIdle { showSettingsShell = true }
        waitForIdle()
        assertEquals("Override", recorder.lastTitle)
        assertTrue(recorder.lastHasBack)
        assertTrue(recorder.lastNested)
        runOnIdle { assertTrue(bridge.actionTapped(RaftNativeNavBarBackId)) }
        waitForIdle()
        assertEquals(1, settingsBackCalls)

        runOnIdle { settingsIntercept = false }
        waitForIdle()
        assertFalse(recorder.lastNested)
    }

    @Test
    fun taskConversationPublishesTitleClickableRefStatusBadgeAndSummarizedChevron() = runRobolectricComposeUiTest {
        val bridge = RaftNativeNavBarBridge()
        val recorder = NativeNavRecorder()
        bridge.attachListener(recorder)

        var summarized by mutableStateOf(false)
        var floatOpen by mutableStateOf(false)
        var viewInChannelCalls = 0
        var toggleFloatCalls = 0
        var interceptBack by mutableStateOf(false)

        val payload =
            RaftThreadScreenPayload(
                instanceId = "task-thread-7",
                sourceThreadId = "task-thread-7",
                streamChannelId = "task-thread-7",
                parentChannelId = "ch-general",
                title = "Fix swipe-back",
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
                        payload = payload,
                        applyTopSafeArea = false,
                        showBack = true,
                        onBack = {},
                        nativeBackIntercepts = interceptBack,
                        onOpenInChannel = {},
                        onOpenMemberProfile = {},
                        onOpenSearch = {},
                        onShowMembers = {},
                        onShowSettings = {},
                        taskConversationChrome =
                            TaskConversationHeaderChrome(
                                ref = "#general:#7",
                                taskNumber = 7,
                                status = TaskStatus.InProgress,
                                assigneeName = "Lagoon",
                                summarized = summarized,
                                headFloatOpen = floatOpen,
                                followed = true,
                                onToggleHeadFloat = {
                                    toggleFloatCalls += 1
                                    floatOpen = !floatOpen
                                },
                                onViewInChannel = { viewInChannelCalls += 1 },
                                onToggleFollow = {},
                            ),
                    )
                }
            }
        }

        waitForIdle()
        assertEquals("Fix swipe-back", recorder.lastTitle)
        assertEquals("#general:#7", recorder.lastSubtitle)
        assertFalse(recorder.lastNested)

        var extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertEquals(JsonPrimitive("In progress"), extras["badge"])
        assertEquals(JsonPrimitive(true), extras["subtitleTap"])
        assertNull(extras["titleTap"])
        assertNull(extras["chevron"])

        runOnIdle { assertTrue(bridge.actionTapped(RaftNativeNavBarSubtitleId)) }
        assertEquals(1, viewInChannelCalls)

        // When scrolled down (summarized), title becomes tappable with Down chevron, flipping to Up when open.
        runOnIdle { summarized = true }
        waitForIdle()
        extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertEquals(JsonPrimitive(true), extras["titleTap"])
        assertEquals(JsonPrimitive("down"), extras["chevron"])

        runOnIdle { assertTrue(bridge.actionTapped(RaftNativeNavBarTitleId)) }
        waitForIdle()
        assertEquals(1, toggleFloatCalls)
        assertTrue(floatOpen)
        extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
        assertEquals(JsonPrimitive("up"), extras["chevron"])

        // Transient state back interception flag propagates cleanly.
        runOnIdle { interceptBack = true }
        waitForIdle()
        assertTrue(recorder.lastNested)
    }

    @Test
    fun forwardPickerAlwaysDeclinesNativeNavBarAcrossMultiSelectModes() = runRobolectricComposeUiTest {
        val bridge = RaftNativeNavBarBridge()
        val recorder = NativeNavRecorder()
        bridge.attachListener(recorder)

        var multiSelect by mutableStateOf(false)
        var multiSelectAvailable by mutableStateOf(true)

        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftNativeNavBar provides bridge,
            ) {
                RaftDesignSystemTheme {
                    RaftForwardPickerHeader(
                        subtitle = "2 messages",
                        multiSelect = multiSelect,
                        multiSelectAvailable = multiSelectAvailable,
                        dismissEnabled = true,
                        onBack = {},
                        onStartMultiSelect = { multiSelect = true },
                    )
                }
            }
        }

        waitForIdle()
        assertEquals(0, recorder.changeCount, "Forward picker must never publish onto the parent conversation's native bar")
        assertEquals(1, recorder.clearedCount, "Forward picker must decline the native nav bar")
        onNodeWithText("2 messages").assertIsDisplayed()

        // Toggling into multi-select removes trailingContent; it must STILL decline and keep its Compose header.
        runOnIdle { multiSelect = true }
        waitForIdle()
        assertEquals(0, recorder.changeCount)
        onNodeWithText("2 messages").assertIsDisplayed()

        // Same when multiSelectAvailable is false.
        runOnIdle {
            multiSelect = false
            multiSelectAvailable = false
        }
        waitForIdle()
        assertEquals(0, recorder.changeCount)
        onNodeWithText("2 messages").assertIsDisplayed()
    }

    @Test
    fun coldLaunchSearchTabAndChromelessWebViewDeclineNativeNavBarImmediately() = runRobolectricComposeUiTest {
        val searchBridge = RaftNativeNavBarBridge()
        val searchRecorder = NativeNavRecorder()
        searchBridge.attachListener(searchRecorder)

        val webBridge = RaftNativeNavBarBridge()
        val webRecorder = NativeNavRecorder()
        webBridge.attachListener(webRecorder)

        var showWebView by mutableStateOf(false)

        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftNativeNavBar provides if (showWebView) webBridge else searchBridge,
            ) {
                RaftDesignSystemTheme {
                    if (!showWebView) {
                        SharedHomeSearchPanel(
                            state = SharedHomeSearchPanelState(),
                            homeState = SharedHomeState(),
                            onIntent = {},
                            onOpenItem = {},
                            onOpenEntity = {},
                            bottomContentPadding = 0.dp,
                            tabHead = true,
                            includeTopSafeArea = false,
                        )
                    } else {
                        SettingsWebViewPageScaffold(
                            pager = pager,
                            surface = SettingsWebViewSurface.Marketplace,
                            title = "Apps",
                            iconName = RaftLucideIconName.Blocks,
                            showHeader = false,
                        ) { _, _ ->
                            Text("Chromeless App")
                        }
                    }
                }
            }
        }

        waitForIdle()
        assertEquals(1, searchRecorder.clearedCount, "Cold-launched Search tab must decline the native nav bar")
        assertEquals(0, searchRecorder.changeCount)

        runOnIdle { showWebView = true }
        waitForIdle()
        assertEquals(1, webRecorder.clearedCount, "Chromeless WebView scaffold must decline the native nav bar")
        assertEquals(0, webRecorder.changeCount)
    }
}
