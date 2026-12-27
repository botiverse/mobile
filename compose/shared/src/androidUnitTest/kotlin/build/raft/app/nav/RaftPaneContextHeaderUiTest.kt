package build.raft.app.nav

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.ChannelMembersPageHeader
import build.raft.app.RaftLucideIconName
import build.raft.app.RaftPanelBackHeader
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.RaftTopPageHeader
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.components.RaftSlotIcon
import build.raft.app.data.RaftEventBus
import build.raft.app.data.RealtimeSubscription
import build.raft.app.members.MembersDetailHeader
import build.raft.app.members.MembersHumanDetailHeader
import build.raft.app.members.profilev2.AgentProfileV2PushedPageHeader
import build.raft.app.members.profilev2.AgentProfileV2RootHeader
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.runRobolectricComposeUiTest
import build.raft.app.shell.ProvideRaftSidePanePage
import build.raft.app.shell.RaftPaneContextColumnHead
import build.raft.app.shell.RaftSidePanePage
import build.raft.app.thread.LocalThreadHeaderMenuEventBus
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadPageHeader
import build.raft.designsystem.components.RaftButtonVariant
import build.raft.designsystem.components.RaftIconButton
import build.raft.designsystem.components.RaftIconButtonSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies [LocalRaftPaneContext] top-bar chrome behavior in real compositions for
 * [RaftTopPageHeader], [RaftPanelBackHeader], and [RaftPaneContextColumnHead] (#proj-mobile:#774 PR 2).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w480dp-h844dp-xxhdpi")
class RaftPaneContextHeaderUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun supportingDepthOneShowsCloseOnlyAndDepthTwoShowsBackAndClose() =
        runRobolectricComposeUiTest {
            var backs = 0
            var closes = 0
            setContent {
                Host {
                    val context =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.Supporting,
                                depth = 1,
                                topBarCleared = true,
                                onNavigateBack = { fail("depth 1 supporting pane has no back") },
                                onClosePane = { closes += 1 },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        RaftTopPageHeader(title = "Channel details", onBack = { backs += 1 })
                    }
                }
            }
            onNodeWithText("Channel details").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(0 to 1, backs to closes) }
        }

    @Test
    fun supportingDepthTwoShowsLeadingBackAndTrailingClose() =
        runRobolectricComposeUiTest {
            var backs = 0
            var closes = 0
            setContent {
                Host {
                    val context =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.Supporting,
                                depth = 2,
                                topBarCleared = true,
                                onNavigateBack = { backs += 1 },
                                onClosePane = { closes += 1 },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        RaftPanelBackHeader(
                            title = "Members",
                            subtitle = null,
                            onBack = { backs += 1 },
                        )
                    }
                }
            }
            onNodeWithText("Members").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1 to 0, backs to closes) }
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1 to 1, backs to closes) }
        }

    @Test
    fun detailSubStackRootHidesBothBackAndClose() =
        runRobolectricComposeUiTest {
            setContent {
                Host {
                    val context =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.DetailSubStack,
                                depth = 1,
                                topBarCleared = true,
                                onNavigateBack = { fail("detail root has no back") },
                                onClosePane = { fail("detail pane cannot be closed") },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        RaftTopPageHeader(title = "Feedback", onBack = { fail("detail root has no back") })
                    }
                }
            }
            onNodeWithText("Feedback").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertDoesNotExist()
        }

    @Test
    fun detailSubStackChildShowsOnlyBackAndNeverClose() =
        runRobolectricComposeUiTest {
            var backs = 0
            setContent {
                Host {
                    val context =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.DetailSubStack,
                                depth = 2,
                                topBarCleared = true,
                                onNavigateBack = { backs += 1 },
                                onClosePane = { fail("detail pane cannot be closed") },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        RaftTopPageHeader(title = "Submit feedback", onBack = { backs += 1 })
                    }
                }
            }
            onNodeWithText("Submit feedback").assertIsDisplayed()
            onNodeWithContentDescription("Close").assertDoesNotExist()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1, backs) }
        }

    @Test
    fun columnHeadPlacesBackInsideLeadSlotAlongsideCollapseChevron() =
        runRobolectricComposeUiTest {
            var collapses = 0
            var backs = 0
            var closes = 0
            setContent {
                Host {
                    val context =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.Supporting,
                                depth = 2,
                                topBarCleared = true,
                                onNavigateBack = { backs += 1 },
                                onClosePane = { closes += 1 },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        RaftPaneContextColumnHead(
                            title = "Members",
                            cellId = "details",
                            closeLabel = "Close Details",
                            collapseLead = {
                                RaftIconButton(
                                    onClick = { collapses += 1 },
                                    tooltip = "Collapse Details",
                                    variant = RaftButtonVariant.Ghost,
                                    size = RaftIconButtonSize.Lg,
                                    modifier = Modifier.testTag("testCollapseLead"),
                                ) {
                                    RaftSlotIcon(RaftLucideIconName.ChevronDown)
                                }
                            },
                        )
                    }
                }
            }
            onNodeWithText("Members").assertIsDisplayed()
            onNodeWithTag("testCollapseLead").assertIsDisplayed().performClick()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            onNodeWithContentDescription("Close Details").assertIsDisplayed().performClick()
            runOnIdle {
                assertEquals(1, collapses)
                assertEquals(1, backs)
                assertEquals(1, closes)
            }
        }

    @Test
    fun nestedSidePaneInsideDetailSubStackRendersCloseAtDepthOneAndBackAndCloseAtDepthTwo() =
        runRobolectricComposeUiTest {
            var depth by mutableStateOf(1)
            var backs = 0
            var closes = 0
            var observedTopBarCleared = false
            setContent {
                Host {
                    val outerDetail =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.DetailSubStack,
                                depth = 1,
                                topBarCleared = true,
                                onNavigateBack = { fail("outer detail root has no back") },
                                onClosePane = { fail("outer detail cannot be closed") },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides outerDetail) {
                        val sidePane = remember(depth) { RaftSidePanePage(depth = depth) { closes += 1 } }
                        ProvideRaftSidePanePage(sidePane = sidePane) {
                            observedTopBarCleared = raftEffectivePaneContext().topBarCleared
                            RaftTopPageHeader(title = "Channel details", onBack = { backs += 1 })
                        }
                    }
                }
            }
            onNodeWithText("Channel details").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle {
                assertTrue(observedTopBarCleared)
                assertEquals(0 to 1, backs to closes)
            }

            runOnIdle { depth = 2 }
            waitForIdle()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1 to 2, backs to closes) }
        }

    @Test
    fun clearingSidePaneInsideDetailSubStackRestoresBackAndHidesClose() =
        runRobolectricComposeUiTest {
            var backs = 0
            setContent {
                Host {
                    val outerDetail =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.DetailSubStack,
                                depth = 1,
                                topBarCleared = true,
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides outerDetail) {
                        ProvideRaftSidePanePage(sidePane = null) {
                            RaftTopPageHeader(title = "plan.html", onBack = { backs += 1 })
                        }
                    }
                }
            }
            onNodeWithText("plan.html").assertIsDisplayed()
            onNodeWithContentDescription("Close").assertDoesNotExist()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1, backs) }
        }

    @Test
    fun pushedPaneDepthOverPureSupportingPaneContextShowsBackAndClose() =
        runRobolectricComposeUiTest {
            var addMemberStep by mutableStateOf(false)
            var backs = 0
            var closes = 0
            setContent {
                Host {
                    val supportingRoot =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.Supporting,
                                depth = 1,
                                topBarCleared = true,
                                onClosePane = { closes += 1 },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides supportingRoot) {
                        ProvideRaftPushedPaneDepth(
                            pushed = addMemberStep,
                            onNavigateBack = { backs += 1 },
                        ) {
                            ChannelMembersPageHeader(
                                title = if (addMemberStep) "Add member" else "Members",
                                count = null,
                                refreshing = false,
                                onBack = { backs += 1 },
                            )
                        }
                    }
                }
            }
            onNodeWithText("Members").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertIsDisplayed()

            runOnIdle { addMemberStep = true }
            waitForIdle()
            onNodeWithText("Add member").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1 to 1, backs to closes) }
        }

    @Test
    fun threadPageHeaderShowsCloseUnderPurePaneContextWithoutLegacySidePane() =
        runRobolectricComposeUiTest {
            var closes = 0
            val payload =
                RaftThreadScreenPayload(
                    instanceId = "t1",
                    sourceThreadId = "t1",
                    title = "Thread",
                    subtitle = "#general",
                    status = "content",
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    showModeTabs = false,
                    showSettingsAction = false,
                )
            setContent {
                Host {
                    val supportingRoot =
                        remember {
                            RaftPaneContext(
                                placement = RaftPanePlacement.Supporting,
                                depth = 1,
                                topBarCleared = true,
                                onClosePane = { closes += 1 },
                            )
                        }
                    CompositionLocalProvider(
                        LocalThreadHeaderMenuEventBus provides QuietEventBus,
                        LocalRaftPaneContext provides supportingRoot,
                    ) {
                        Column(Modifier.fillMaxSize()) {
                            ThreadPageHeader(
                                payload = payload,
                                applyTopSafeArea = false,
                                showBack = true,
                                onBack = { fail("supporting root thread header has no back") },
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
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1, closes) }
        }

    @Test
    fun membersDetailHeadersShowCloseUnderPurePaneContextWithoutLegacySidePane() =
        runRobolectricComposeUiTest {
            var showAgentHeader by mutableStateOf(false)
            var backs = 0
            var closes = 0
            val humanMember =
                MemberProfile(
                    id = MemberId("u1"),
                    kind = MemberKind.Human,
                    displayName = "Alice",
                    handle = "alice",
                )
            val agentMember =
                MemberProfile(
                    id = MemberId("a1"),
                    kind = MemberKind.Agent,
                    displayName = "Lagoon",
                    handle = "lagoon",
                )
            setContent {
                Host {
                    val context =
                        remember(showAgentHeader) {
                            RaftPaneContext(
                                placement = RaftPanePlacement.Supporting,
                                depth = if (showAgentHeader) 2 else 1,
                                topBarCleared = true,
                                onClosePane = { closes += 1 },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        if (!showAgentHeader) {
                            MembersHumanDetailHeader(
                                member = humanMember,
                                currentUserId = "me",
                                currentServerId = "s1",
                                onBack = { backs += 1 },
                                onOpenDirectMessage = {},
                            )
                        } else {
                            MembersDetailHeader(
                                member = agentMember,
                                currentUserId = "me",
                                currentServerId = "s1",
                                detail = null,
                                deleted = false,
                                canManage = true,
                                agentStatusIndicatorState = null,
                                onBack = { backs += 1 },
                                onOpenDirectMessage = {},
                                onCopyMemberId = {},
                                onManagementMenuAnchorResolverReady = {},
                                onRequestManagementMenu = {},
                            )
                        }
                    }
                }
            }
            onNodeWithText("Alice").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(0 to 1, backs to closes) }

            runOnIdle { showAgentHeader = true }
            waitForIdle()
            onNodeWithText("Lagoon").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1 to 2, backs to closes) }
        }

    @Test
    fun agentProfileV2HeadersShowCloseUnderPurePaneContextWithoutLegacySidePane() =
        runRobolectricComposeUiTest {
            var showPushedHeader by mutableStateOf(false)
            var backs = 0
            var closes = 0
            val agentMember =
                MemberProfile(
                    id = MemberId("a1"),
                    kind = MemberKind.Agent,
                    displayName = "Lagoon",
                    handle = "lagoon",
                )
            setContent {
                Host {
                    val context =
                        remember(showPushedHeader) {
                            RaftPaneContext(
                                placement = RaftPanePlacement.Supporting,
                                depth = if (showPushedHeader) 2 else 1,
                                topBarCleared = true,
                                onClosePane = { closes += 1 },
                            )
                        }
                    CompositionLocalProvider(LocalRaftPaneContext provides context) {
                        if (!showPushedHeader) {
                            AgentProfileV2RootHeader(
                                member = agentMember,
                                deleted = false,
                                onBack = { backs += 1 },
                            )
                        } else {
                            AgentProfileV2PushedPageHeader(
                                title = "Activity",
                                onBack = { backs += 1 },
                            )
                        }
                    }
                }
            }
            onNodeWithText("Lagoon").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertDoesNotExist()
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(0 to 1, backs to closes) }

            runOnIdle { showPushedHeader = true }
            waitForIdle()
            onNodeWithText("Activity").assertIsDisplayed()
            onNodeWithContentDescription("Back").assertIsDisplayed().performClick()
            onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
            runOnIdle { assertEquals(1 to 2, backs to closes) }
        }
}

private object QuietEventBus : RaftEventBus {
    override fun observe(eventName: String, crossProcess: Boolean, listener: (JsonObject?) -> Unit) = RealtimeSubscription {}

    override fun post(eventName: String, eventData: JsonObject, crossProcess: Boolean, source: String) = Unit
}

@Composable
private fun Host(content: @Composable () -> Unit) {
    val pager =
        remember {
            object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
        }
    CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
        RaftDesignSystemTheme { content() }
    }
}
