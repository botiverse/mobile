package build.raft.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.AppLocale
import build.raft.app.data.RaftAgentLounge
import build.raft.app.data.RaftConversationHeaderAction
import build.raft.app.data.RaftConversationHeaderActionSelectedProperties
import build.raft.app.data.RaftConversationHeaderKind
import build.raft.app.data.RaftConversationHeaderSurface
import build.raft.app.data.RaftEventBus
import build.raft.app.data.RaftProductEvent
import build.raft.app.data.RaftProductEvents
import build.raft.app.data.RealtimeSubscription
import build.raft.app.data.stringDescLocaleType
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import build.raft.app.resources.StringDesc
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.LocalRaftNativeNavBarScript
import build.raft.app.shell.RaftNativeNavBarBridge
import build.raft.app.shell.RaftNativeNavBarListener
import build.raft.app.shell.RaftNativeNavBarTitleId
import build.raft.app.shell.RaftNativeTabBarAvatar
import build.raft.app.thread.LocalThreadHeaderMenuEventBus
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadHeaderDisplayModel
import build.raft.app.thread.ThreadHeaderDmAvatarTestTag
import build.raft.app.thread.ThreadPageHeader
import build.raft.designsystem.components.LocalRaftCopyHandler
import build.raft.designsystem.components.RaftCopyHandler
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * End-to-end Robolectric Compose UI and iOS native navigation bar contract verification for
 * `#proj-mobile:#771`:
 * - Non-Lounge DM headers (both Agent DM and Human DM) open the peer profile/config page when
 *   tapping either the avatar or the name in Compose, preserve long-press name copy, and publish
 *   `titleTap = true` (`RaftNativeNavBarTitleId`) on the iOS native navigation bar.
 * - Agent DM with an active Lounge conversation switcher keeps its switcher menu on the avatar
 *   pill while allowing title tap to open the agent profile.
 * - Agent Lounge channels with the switcher keep `titleTap` absent; regular channels publish
 *   `titleTap = true` to open Channel Settings; LoadingShell (`showActions = false`) suppresses
 *   no-op DM header taps.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class ThreadDmHeaderProfileTapUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType
    private var previousObserver: ((RaftProductEvent<*>) -> Unit)? = null
    private val recorded = mutableListOf<RaftProductEvent<*>>()

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        recorded.clear()
        previousObserver = RaftProductEvents.testEntryEventObserver
        RaftProductEvents.testEntryEventObserver = { recorded += it }
    }

    @AfterTest
    fun tearDown() {
        RaftProductEvents.testEntryEventObserver = previousObserver
        StringDesc.localeType = previousLocale
    }

    private object QuietEventBus : RaftEventBus {
        override fun observe(eventName: String, crossProcess: Boolean, listener: (JsonObject?) -> Unit) = RealtimeSubscription {}

        override fun post(eventName: String, eventData: JsonObject, crossProcess: Boolean, source: String) = Unit
    }

    private class NativeNavRecorder : RaftNativeNavBarListener {
        var lastExtrasJson: String = "{}"
        var lastTitleMenuJson: String = "[]"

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
            lastExtrasJson = extrasJson
            lastTitleMenuJson = titleMenuJson
        }

        override fun onNativeNavBarCleared() = Unit

        override fun onNativeNavBarScroll(offset: Double, contentHeight: Double, dragging: Boolean) = Unit
    }

    private fun headerEvents(): List<RaftConversationHeaderActionSelectedProperties> =
        recorded.filterIsInstance<RaftProductEvent.ConversationHeaderActionSelected>().map { it.properties }

    @Test
    fun nonLoungeAgentDmComposeAvatarAndNameTapOpenProfileAndLongPressCopies() =
        runRobolectricComposeUiTest {
            val openedProfiles = mutableListOf<MemberDetailIdentity>()
            val copied = mutableListOf<String>()
            val agentIdentity = MemberDetailIdentity(MemberId("agent-lagoon"), MemberKind.Agent, ServerId("srv-1"))
            val dmPayload =
                RaftThreadScreenPayload(
                    instanceId = "dm-lagoon",
                    title = "Lagoon",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = "dm-lagoon",
                    streamChannelId = "dm-lagoon",
                    showModeTabs = true,
                    showSettingsAction = true,
                )
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                    LocalRaftCopyHandler provides RaftCopyHandler { copied += it },
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize()) {
                            ThreadPageHeader(
                                payload = dmPayload,
                                headerDisplay =
                                    ThreadHeaderDisplayModel(
                                        title = "Lagoon",
                                        subtitle = null,
                                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                                        channelKind = "dm",
                                        dmPeerIdentity = agentIdentity,
                                    ),
                                applyTopSafeArea = false,
                                onBack = {},
                                onOpenInChannel = {},
                                onOpenMemberProfile = { openedProfiles += it },
                                onOpenSearch = {},
                                onShowMembers = {},
                                onShowSettings = {},
                            )
                        }
                    }
                }
            }

            onNodeWithTag(ThreadHeaderDmAvatarTestTag).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithText("Lagoon").assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithText("Lagoon").performTouchInput { longClick() }
            waitForIdle()

            assertEquals(listOf(agentIdentity, agentIdentity), openedProfiles)
            assertEquals(listOf("Lagoon"), copied)
            assertEquals(
                listOf(
                    RaftConversationHeaderActionSelectedProperties(
                        action = RaftConversationHeaderAction.OpenProfile,
                        surface = RaftConversationHeaderSurface.Title,
                        conversation = RaftConversationHeaderKind.Dm,
                        compact = true,
                    ),
                    RaftConversationHeaderActionSelectedProperties(
                        action = RaftConversationHeaderAction.OpenProfile,
                        surface = RaftConversationHeaderSurface.Title,
                        conversation = RaftConversationHeaderKind.Dm,
                        compact = true,
                    ),
                    RaftConversationHeaderActionSelectedProperties(
                        action = RaftConversationHeaderAction.CopyName,
                        surface = RaftConversationHeaderSurface.Title,
                        conversation = RaftConversationHeaderKind.Dm,
                        compact = true,
                    ),
                ),
                headerEvents(),
            )
        }

    @Test
    fun nonLoungeHumanDmComposeAvatarAndNameTapOpenProfileAndLongPressCopies() =
        runRobolectricComposeUiTest {
            val openedProfiles = mutableListOf<MemberDetailIdentity>()
            val copied = mutableListOf<String>()
            val humanIdentity = MemberDetailIdentity(MemberId("user-artin"), MemberKind.Human, ServerId("srv-1"))
            val dmPayload =
                RaftThreadScreenPayload(
                    instanceId = "dm-artin",
                    title = "Artin",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = "dm-artin",
                    streamChannelId = "dm-artin",
                    showModeTabs = true,
                    showSettingsAction = true,
                )
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                    LocalRaftCopyHandler provides RaftCopyHandler { copied += it },
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize()) {
                            ThreadPageHeader(
                                payload = dmPayload,
                                headerDisplay =
                                    ThreadHeaderDisplayModel(
                                        title = "Artin",
                                        subtitle = null,
                                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                                        channelKind = "dm",
                                        dmPeerIdentity = humanIdentity,
                                    ),
                                applyTopSafeArea = false,
                                onBack = {},
                                onOpenInChannel = {},
                                onOpenMemberProfile = { openedProfiles += it },
                                onOpenSearch = {},
                                onShowMembers = {},
                                onShowSettings = {},
                            )
                        }
                    }
                }
            }

            onNodeWithTag(ThreadHeaderDmAvatarTestTag).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithText("Artin").assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithText("Artin").performTouchInput { longClick() }
            waitForIdle()

            assertEquals(listOf(humanIdentity, humanIdentity), openedProfiles)
            assertEquals(listOf("Artin"), copied)
            assertEquals(
                listOf(
                    RaftConversationHeaderActionSelectedProperties(
                        action = RaftConversationHeaderAction.OpenProfile,
                        surface = RaftConversationHeaderSurface.Title,
                        conversation = RaftConversationHeaderKind.Dm,
                        compact = true,
                    ),
                    RaftConversationHeaderActionSelectedProperties(
                        action = RaftConversationHeaderAction.OpenProfile,
                        surface = RaftConversationHeaderSurface.Title,
                        conversation = RaftConversationHeaderKind.Dm,
                        compact = true,
                    ),
                    RaftConversationHeaderActionSelectedProperties(
                        action = RaftConversationHeaderAction.CopyName,
                        surface = RaftConversationHeaderSurface.Title,
                        conversation = RaftConversationHeaderKind.Dm,
                        compact = true,
                    ),
                ),
                headerEvents(),
            )
        }

    @Test
    fun nonLoungeAgentDmFallsBackToLoungeOnOpenAgentProfileWhenPeerIdentityMissing() =
        runRobolectricComposeUiTest {
            var loungeProfileOpens = 0
            val dmPayload =
                RaftThreadScreenPayload(
                    instanceId = "dm-fallback",
                    title = "Lagoon",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = "dm-fallback",
                    streamChannelId = "dm-fallback",
                    showModeTabs = true,
                    showSettingsAction = true,
                )
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                val lounge =
                    ThreadPageLounge(
                        lounge = null,
                        agentAvatarWireValue = null,
                        cacheServerId = null,
                        canUnarchive = false,
                        unarchiving = false,
                        onUnarchive = {},
                        onOpenAgentProfile = { loungeProfileOpens += 1 },
                        conversationSwitch = null,
                    )
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize()) {
                            ThreadPageHeader(
                                payload = dmPayload,
                                headerDisplay =
                                    ThreadHeaderDisplayModel(
                                        title = "Lagoon",
                                        subtitle = null,
                                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                                        channelKind = "dm",
                                        dmPeerIdentity = null,
                                    ),
                                applyTopSafeArea = false,
                                onBack = {},
                                onOpenInChannel = {},
                                onOpenMemberProfile = {},
                                onOpenSearch = {},
                                onShowMembers = {},
                                onShowSettings = {},
                                lounge = lounge,
                            )
                        }
                    }
                }
            }

            onNodeWithTag(ThreadHeaderDmAvatarTestTag).performClick()
            waitForIdle()
            onNodeWithText("Lagoon").performClick()
            waitForIdle()

            assertEquals(2, loungeProfileOpens)
        }

    @Test
    fun nativeNavBarNonLoungeAgentDmPublishesTitleTapAndOpensAgentProfile() =
        runRobolectricComposeUiTest {
            val bridge = RaftNativeNavBarBridge()
            val recorder = NativeNavRecorder()
            bridge.attachListener(recorder)
            val openedProfiles = mutableListOf<MemberDetailIdentity>()
            val agentIdentity = MemberDetailIdentity(MemberId("agent-lagoon"), MemberKind.Agent, ServerId("srv-1"))
            val dmPayload =
                RaftThreadScreenPayload(
                    instanceId = "dm-ios-agent",
                    title = "Lagoon",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = "dm-ios-agent",
                    streamChannelId = "dm-ios-agent",
                    showModeTabs = true,
                    showSettingsAction = true,
                )
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                    LocalRaftNativeNavBar provides bridge,
                    LocalRaftNativeNavBarScript provides bridge,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize()) {
                            ThreadPageHeader(
                                payload = dmPayload,
                                headerDisplay =
                                    ThreadHeaderDisplayModel(
                                        title = "Lagoon",
                                        subtitle = null,
                                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                                        channelKind = "dm",
                                        dmPeerIdentity = agentIdentity,
                                    ),
                                applyTopSafeArea = false,
                                onBack = {},
                                onOpenInChannel = {},
                                onOpenMemberProfile = { openedProfiles += it },
                                onOpenSearch = {},
                                onShowMembers = {},
                                onShowSettings = {},
                            )
                        }
                    }
                }
            }

            runOnIdle {
                val extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
                assertEquals("avatar", extras["leading"]?.jsonObject?.get("kind")?.jsonPrimitive?.content)
                assertEquals(JsonPrimitive(true), extras["titleTap"])
                assertTrue(Json.parseToJsonElement(recorder.lastTitleMenuJson).jsonArray.isEmpty())
                assertTrue(bridge.actionTapped(RaftNativeNavBarTitleId))
            }
            waitForIdle()

            assertEquals(listOf(agentIdentity), openedProfiles)
            assertEquals(
                listOf(
                    RaftConversationHeaderActionSelectedProperties(
                        action = RaftConversationHeaderAction.OpenProfile,
                        surface = RaftConversationHeaderSurface.Title,
                        conversation = RaftConversationHeaderKind.Dm,
                        compact = true,
                    )
                ),
                headerEvents(),
            )
        }

    @Test
    fun nativeNavBarNonLoungeHumanDmPublishesTitleTapAndOpensMemberProfile() =
        runRobolectricComposeUiTest {
            val bridge = RaftNativeNavBarBridge()
            val recorder = NativeNavRecorder()
            bridge.attachListener(recorder)
            val openedProfiles = mutableListOf<MemberDetailIdentity>()
            val humanIdentity = MemberDetailIdentity(MemberId("user-artin"), MemberKind.Human, ServerId("srv-1"))
            val dmPayload =
                RaftThreadScreenPayload(
                    instanceId = "dm-ios-human",
                    title = "Artin",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = "dm-ios-human",
                    streamChannelId = "dm-ios-human",
                    showModeTabs = true,
                    showSettingsAction = true,
                )
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                    LocalRaftNativeNavBar provides bridge,
                    LocalRaftNativeNavBarScript provides bridge,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize()) {
                            ThreadPageHeader(
                                payload = dmPayload,
                                headerDisplay =
                                    ThreadHeaderDisplayModel(
                                        title = "Artin",
                                        subtitle = null,
                                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                                        channelKind = "dm",
                                        dmPeerIdentity = humanIdentity,
                                    ),
                                applyTopSafeArea = false,
                                onBack = {},
                                onOpenInChannel = {},
                                onOpenMemberProfile = { openedProfiles += it },
                                onOpenSearch = {},
                                onShowMembers = {},
                                onShowSettings = {},
                            )
                        }
                    }
                }
            }

            runOnIdle {
                val extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
                assertEquals("avatar", extras["leading"]?.jsonObject?.get("kind")?.jsonPrimitive?.content)
                assertEquals(JsonPrimitive(true), extras["titleTap"])
                assertTrue(Json.parseToJsonElement(recorder.lastTitleMenuJson).jsonArray.isEmpty())
                assertTrue(bridge.actionTapped(RaftNativeNavBarTitleId))
            }
            waitForIdle()

            assertEquals(listOf(humanIdentity), openedProfiles)
            assertEquals(
                listOf(
                    RaftConversationHeaderActionSelectedProperties(
                        action = RaftConversationHeaderAction.OpenProfile,
                        surface = RaftConversationHeaderSurface.Title,
                        conversation = RaftConversationHeaderKind.Dm,
                        compact = true,
                    )
                ),
                headerEvents(),
            )
        }

    @Test
    fun agentDmWithLoungeSwitcherKeepsAvatarMenuAndAllowsTitleTapToOpenProfile() =
        runRobolectricComposeUiTest {
            val bridge = RaftNativeNavBarBridge()
            val recorder = NativeNavRecorder()
            bridge.attachListener(recorder)
            val openedProfiles = mutableListOf<MemberDetailIdentity>()
            var switchedToLounge = 0
            val agentIdentity = MemberDetailIdentity(MemberId("agent-tenny"), MemberKind.Agent, ServerId("srv-1"))
            val dmPayload =
                RaftThreadScreenPayload(
                    instanceId = "dm-lounge-switch",
                    title = "Tenny",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = "dm-lounge-switch",
                    streamChannelId = "dm-lounge-switch",
                    showModeTabs = true,
                    showSettingsAction = true,
                )
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                val switch =
                    AgentLoungeConversationSwitch(
                        activeSide = AgentLoungeConversationSide.Private,
                        loungeUnread = AgentLoungeSwitchUnread(count = 1),
                        onSelectLounge = { switchedToLounge += 1 },
                        onSelectPrivate = {},
                    )
                val lounge =
                    ThreadPageLounge(
                        lounge = null,
                        agentAvatarWireValue = null,
                        cacheServerId = null,
                        canUnarchive = false,
                        unarchiving = false,
                        onUnarchive = {},
                        onOpenAgentProfile = { openedProfiles += agentIdentity },
                        conversationSwitch = switch,
                    )
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                    LocalRaftNativeNavBar provides bridge,
                    LocalRaftNativeNavBarScript provides bridge,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize()) {
                            ThreadPageHeader(
                                payload = dmPayload,
                                headerDisplay =
                                    ThreadHeaderDisplayModel(
                                        title = "Tenny",
                                        subtitle = null,
                                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                                        channelKind = "dm",
                                        dmPeerIdentity = agentIdentity,
                                    ),
                                applyTopSafeArea = false,
                                onBack = {},
                                onOpenInChannel = {},
                                onOpenMemberProfile = { openedProfiles += it },
                                onOpenSearch = {},
                                onShowMembers = {},
                                onShowSettings = {},
                                lounge = lounge,
                            )
                        }
                    }
                }
            }

            runOnIdle {
                val extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
                assertEquals("agent_conversation", extras["leading"]?.jsonObject?.get("kind")?.jsonPrimitive?.content)
                assertEquals(JsonPrimitive(true), extras["titleTap"])
                val menuIds =
                    Json.parseToJsonElement(recorder.lastTitleMenuJson).jsonArray.map {
                        it.jsonObject["id"]?.jsonPrimitive?.content
                    }
                assertEquals(
                    listOf("agent-conversation-lounge", "agent-conversation-private", "agent-conversation-profile"),
                    menuIds,
                )
                assertTrue(bridge.actionTapped("agent-conversation-lounge"))
                assertTrue(bridge.actionTapped(RaftNativeNavBarTitleId))
            }
            waitForIdle()

            assertEquals(1, switchedToLounge)
            assertEquals(listOf(agentIdentity), openedProfiles)
        }

    @Test
    fun composeAgentDmWithLoungeSwitcherKeepsAvatarMenuAndOpensProfileOnNameTap() =
        runRobolectricComposeUiTest {
            val openedProfiles = mutableListOf<MemberDetailIdentity>()
            var switchedToLounge = 0
            val agentIdentity = MemberDetailIdentity(MemberId("agent-tenny"), MemberKind.Agent, ServerId("srv-1"))
            val dmPayload =
                RaftThreadScreenPayload(
                    instanceId = "dm-compose-lounge-switch",
                    title = "Tenny",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = "dm-compose-lounge-switch",
                    streamChannelId = "dm-compose-lounge-switch",
                    showModeTabs = true,
                    showSettingsAction = true,
                )
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                val switch =
                    AgentLoungeConversationSwitch(
                        activeSide = AgentLoungeConversationSide.Private,
                        loungeUnread = AgentLoungeSwitchUnread(count = 1),
                        onSelectLounge = { switchedToLounge += 1 },
                        onSelectPrivate = {},
                    )
                val lounge =
                    ThreadPageLounge(
                        lounge = null,
                        agentAvatarWireValue = null,
                        cacheServerId = null,
                        canUnarchive = false,
                        unarchiving = false,
                        onUnarchive = {},
                        onOpenAgentProfile = { openedProfiles += agentIdentity },
                        conversationSwitch = switch,
                    )
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize()) {
                            ThreadPageHeader(
                                payload = dmPayload,
                                headerDisplay =
                                    ThreadHeaderDisplayModel(
                                        title = "Tenny",
                                        subtitle = null,
                                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                                        channelKind = "dm",
                                        dmPeerIdentity = agentIdentity,
                                    ),
                                applyTopSafeArea = false,
                                onBack = {},
                                onOpenInChannel = {},
                                onOpenMemberProfile = { openedProfiles += it },
                                onOpenSearch = {},
                                onShowMembers = {},
                                onShowSettings = {},
                                lounge = lounge,
                            )
                        }
                    }
                }
            }

            // Avatar trigger still opens the Lounge conversation switcher menu.
            onNodeWithTag(AgentLoungeTestTags.ConversationMenuTrigger).assertIsDisplayed().performClick()
            waitForIdle()
            onNodeWithTag(AgentLoungeTestTags.ConversationMenuLounge).assertIsDisplayed().performClick()
            waitForIdle()

            // Tapping the agent name opens the agent profile directly.
            onNodeWithText("Tenny").assertIsDisplayed().performClick()
            waitForIdle()

            assertEquals(1, switchedToLounge)
            assertEquals(listOf(agentIdentity), openedProfiles)
        }

    @Test
    fun nativeNavBarLoungeChannelKeepsSwitcherOnlyAndRegularChannelOpensSettings() =
        runRobolectricComposeUiTest {
            val loungeBridge = RaftNativeNavBarBridge()
            val loungeRecorder = NativeNavRecorder()
            loungeBridge.attachListener(loungeRecorder)
            val loungeRecord =
                RaftAgentLounge(
                    channelId = ChannelId("lounge-tenny"),
                    agentId = "agent-tenny",
                    agentName = "Tenny",
                    channelName = "tenny-lounge",
                )
            val loungePayload =
                RaftThreadScreenPayload(
                    instanceId = "lounge-ios",
                    title = "tenny-lounge",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    sourceThreadId = "lounge-tenny",
                    streamChannelId = "lounge-tenny",
                    showModeTabs = true,
                    showSettingsAction = true,
                )
            val channelBridge = RaftNativeNavBarBridge()
            val channelRecorder = NativeNavRecorder()
            channelBridge.attachListener(channelRecorder)
            var settingsOpens = 0
            val channelPayload =
                RaftThreadScreenPayload(
                    instanceId = "ch-ios",
                    title = "engineering",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    sourceThreadId = "ch-ios",
                    streamChannelId = "ch-ios",
                    showModeTabs = true,
                    showSettingsAction = true,
                )
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                val switch =
                    AgentLoungeConversationSwitch(
                        activeSide = AgentLoungeConversationSide.Lounge,
                        onSelectLounge = {},
                        onSelectPrivate = {},
                    )
                val lounge =
                    ThreadPageLounge(
                        lounge = loungeRecord,
                        agentAvatarWireValue = null,
                        cacheServerId = null,
                        canUnarchive = false,
                        unarchiving = false,
                        onUnarchive = {},
                        onOpenAgentProfile = {},
                        conversationSwitch = switch,
                    )
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize()) {
                            CompositionLocalProvider(
                                LocalRaftNativeNavBar provides loungeBridge,
                                LocalRaftNativeNavBarScript provides loungeBridge,
                            ) {
                                ThreadPageHeader(
                                    payload = loungePayload,
                                    headerDisplay =
                                        ThreadHeaderDisplayModel(
                                            title = "tenny-lounge",
                                            subtitle = null,
                                            surfaceKind = RaftThreadSurfaceKind.Channel,
                                            channelKind = "public",
                                        ),
                                    applyTopSafeArea = false,
                                    onBack = {},
                                    onOpenInChannel = {},
                                    onOpenMemberProfile = {},
                                    onOpenSearch = {},
                                    onShowMembers = {},
                                    onShowSettings = {},
                                    lounge = lounge,
                                )
                            }
                            CompositionLocalProvider(
                                LocalRaftNativeNavBar provides channelBridge,
                                LocalRaftNativeNavBarScript provides channelBridge,
                            ) {
                                ThreadPageHeader(
                                    payload = channelPayload,
                                    headerDisplay =
                                        ThreadHeaderDisplayModel(
                                            title = "engineering",
                                            subtitle = null,
                                            surfaceKind = RaftThreadSurfaceKind.Channel,
                                            channelKind = "public",
                                        ),
                                    applyTopSafeArea = false,
                                    onBack = {},
                                    onOpenInChannel = {},
                                    onOpenMemberProfile = {},
                                    onOpenSearch = {},
                                    onShowMembers = {},
                                    onShowSettings = { settingsOpens += 1 },
                                    onTitleClick = { settingsOpens += 1 },
                                )
                            }
                        }
                    }
                }
            }

            runOnIdle {
                val loungeExtras = Json.parseToJsonElement(loungeRecorder.lastExtrasJson).jsonObject
                assertEquals("agent_conversation", loungeExtras["leading"]?.jsonObject?.get("kind")?.jsonPrimitive?.content)
                assertNull(loungeExtras["titleTap"])
                assertFalse(loungeBridge.actionTapped(RaftNativeNavBarTitleId))

                val channelExtras = Json.parseToJsonElement(channelRecorder.lastExtrasJson).jsonObject
                assertEquals("channel", channelExtras["leading"]?.jsonObject?.get("kind")?.jsonPrimitive?.content)
                assertEquals(JsonPrimitive(true), channelExtras["titleTap"])
                assertTrue(channelBridge.actionTapped(RaftNativeNavBarTitleId))
            }
            waitForIdle()

            assertEquals(1, settingsOpens)
            assertEquals(
                listOf(
                    RaftConversationHeaderActionSelectedProperties(
                        action = RaftConversationHeaderAction.OpenDetails,
                        surface = RaftConversationHeaderSurface.Title,
                        conversation = RaftConversationHeaderKind.Channel,
                        compact = true,
                    )
                ),
                headerEvents(),
            )
        }

    @Test
    fun loadingShellDmDoesNotPublishNativeTitleTap() =
        runRobolectricComposeUiTest {
            val bridge = RaftNativeNavBarBridge()
            val recorder = NativeNavRecorder()
            bridge.attachListener(recorder)
            val dmPayload =
                RaftThreadScreenPayload(
                    instanceId = "dm-loading",
                    title = "Lagoon",
                    status = "loading",
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    sourceThreadId = "dm-loading",
                    streamChannelId = "dm-loading",
                    showModeTabs = true,
                    showSettingsAction = true,
                )
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                    }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalThreadHeaderMenuEventBus provides QuietEventBus,
                    LocalRaftNativeNavBar provides bridge,
                    LocalRaftNativeNavBarScript provides bridge,
                ) {
                    RaftDesignSystemTheme {
                        Column(Modifier.fillMaxSize()) {
                            ThreadPageHeader(
                                payload = dmPayload,
                                headerDisplay =
                                    ThreadHeaderDisplayModel(
                                        title = "Lagoon",
                                        subtitle = null,
                                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                                        channelKind = "dm",
                                        dmPeerIdentity = MemberDetailIdentity(MemberId("agent-lagoon"), MemberKind.Agent),
                                    ),
                                applyTopSafeArea = false,
                                showActions = false,
                                onBack = {},
                                onOpenInChannel = {},
                                onOpenMemberProfile = {},
                                onOpenSearch = {},
                                onShowMembers = {},
                                onShowSettings = {},
                            )
                        }
                    }
                }
            }

            runOnIdle {
                val extras = Json.parseToJsonElement(recorder.lastExtrasJson).jsonObject
                assertNull(extras["titleTap"])
                assertFalse(bridge.actionTapped(RaftNativeNavBarTitleId))
            }
        }
}
