package build.raft.app

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.LocalRaftHost
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.ArtifactLinkTarget
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.KeyValueChatLayoutPreferenceStore
import build.raft.app.data.RaftListPaneKind
import build.raft.app.data.RaftShellStoreScope
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.shell.LocalRaftPaneGridStore
import build.raft.app.shell.LocalRaftSidePanePage
import build.raft.app.shell.RaftAdaptiveListDetailSplit
import build.raft.app.shell.RaftAppShellScope
import build.raft.app.shell.RaftAppShellSurface
import build.raft.app.shell.RaftArtifactColumnPane
import build.raft.app.shell.RaftArtifactFullscreenState
import build.raft.app.shell.RaftListPaneWidths
import build.raft.app.shell.RaftPaneEntry
import build.raft.app.shell.RaftPaneGridStore
import build.raft.app.shell.RaftProfileColumnPanes
import build.raft.app.shell.RaftWorkspaceDetailGrid
import build.raft.designsystem.components.LocalRaftWindowTitleBar
import build.raft.designsystem.components.RaftPaneGridExpand
import build.raft.designsystem.components.RaftWindowTitleBar
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * In-window Artifact full screen across all three wide surfaces (Chat, Activity, Artifacts) inside
 * [RaftAppShellSurface]:
 * - Tapping Expand (`#host=row-expand`) hides the top bar (unless a macOS window title bar owns
 *   the band), left rail, sidebar / Activity list, and sibling pane-grid columns so the Artifact
 *   fills the full window without recreating the viewer slot.
 * - Restore or first Back returns to the exact split layout with the Artifact still open; second
 *   Back closes the Artifact.
 * - Closing the Artifact or opening a supporting pane releases full screen automatically.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
class RaftArtifactFullscreenUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var observedHostExpanded: Boolean? = null
    private var observedColumnWidthDp: Float? = null

    private fun testHost(): RaftCmpHost {
        val transport = HostBridgeTransport { _, _, _ -> }
        val platform =
            object : RaftCmpNavigator {
                override fun openPage(pageName: String, pageData: JsonObject) = Unit
                override fun closePage() = Unit
            }
        return RaftCmpHost(BridgeWireHostCapabilities(transport), platform, bridgeTransport = transport)
    }

    @Composable
    private fun FixtureViewer(entry: RaftPaneEntry) {
        val navigator = LocalRaftHost.current.navigator
        val expand = LocalRaftArtifactColumnExpand.current
        val widthDp = LocalRaftArtifactViewerColumnWidthDp.current
        val pane = LocalRaftSidePanePage.current
        SideEffect {
            observedHostExpanded = raftArtifactViewerHostExpanded(expand)
            observedColumnWidthDp = widthDp
        }
        val id = entry.pageData.toKuiklyJson().raftArtifactViewerTargetOrNull()?.id.orEmpty()
        Column(Modifier.fillMaxSize().testTag(VIEWER_TAG)) {
            BasicText("viewer:$id", Modifier.testTag("viewer-id:$id"))
            BasicText(
                "expand",
                Modifier.fillMaxWidth().height(40.dp).testTag(EXPAND_TAG).clickable {
                    expand?.takeIf { it.shown }?.toggle()
                },
            )
            BasicText(
                "close",
                Modifier.fillMaxWidth().height(40.dp).testTag(CLOSE_TAG).clickable {
                    pane?.close() ?: navigator.closePage()
                },
            )
            BasicText(
                "open-profile",
                Modifier.fillMaxWidth().height(40.dp).testTag(OPEN_PROFILE_TAG).clickable {
                    navigator.openPage(MEMBER_DETAIL_PAGE, buildJsonObject { put("memberId", "m1") })
                },
            )
        }
    }

    private fun ComposeUiTest.shown(tag: String): Boolean =
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().any { node ->
            node.layoutInfo.isPlaced && node.boundsInRoot.width > 0f && node.boundsInRoot.height > 0f
        }

    private fun ComposeUiTest.click(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performClick()
        waitForIdle()
    }

    @Test
    fun chatArtifactFullscreenCoversWindowRestoresOnBackAndExitsOnSupportingOrClose() =
        runRobolectricComposeUiTest {
            var artifact by mutableStateOf(
                RaftArtifactColumnPane().open(
                    RAFT_ARTIFACT_VIEWER_PAGE,
                    raftArtifactViewerPageData(ArtifactLinkTarget("pt_chat_1")).toJsonObject(),
                ),
            )
            var profile by mutableStateOf(RaftProfileColumnPanes())
            val fullscreen = RaftArtifactFullscreenState()
            val expand = RaftPaneGridExpand()
            var dispatcher: OnBackPressedDispatcher? = null

            setContent {
                dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
                val host = remember { testHost() }
                val grid = remember { RaftPaneGridStore() }
                val widths = remember { RaftListPaneWidths(KeyValueChatLayoutPreferenceStore(InMemoryRaftKeyValueStore())) }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftHost provides host,
                    LocalRaftPaneGridStore provides grid,
                ) {
                    RaftDesignSystemTheme {
                        RaftAppShellSurface(
                            shellScope = RaftAppShellScope(topSafeArea = 24.dp, bottomSafeArea = 0.dp, bottomTabBarContentInset = 0.dp, bottomTabBarOverlaysContent = false),
                            bottomTabs = emptyList(),
                            onBottomTabSelected = {},
                            showBottomTabs = false,
                            artifactFullscreen = fullscreen,
                            topNavigation = {
                                Box(Modifier.fillMaxWidth().height(56.dp).background(RaftColor.Canvas).testTag(TOP_BAR_TAG))
                            },
                            leadingNavigation = {
                                Box(Modifier.width(72.dp).fillMaxHeight().testTag(RAIL_TAG))
                            },
                        ) {
                            RaftAdaptiveListDetailSplit(
                                kind = RaftListPaneKind.Sidebar,
                                widths = widths,
                                dualPane = true,
                                active = true,
                                hasSelection = true,
                                detailBottomInset = 0.dp,
                                listPane = {
                                    Box(Modifier.fillMaxSize().testTag(SIDEBAR_TAG))
                                },
                                detailPane = { detailModifier ->
                                    RaftWorkspaceDetailGrid(
                                        modifier = detailModifier,
                                        wide = true,
                                        panes = { profile },
                                        onPanesChange = { profile = it },
                                        columnOpen = profile.isOpen,
                                        tabSelected = true,
                                        active = true,
                                        sideThreadColumn = null,
                                        reportHost = true,
                                        onShown = {},
                                        artifact = { artifact },
                                        onArtifactChange = { artifact = it },
                                        artifactOpen = artifact.isOpen,
                                        onArtifactShown = {},
                                        expand = expand,
                                        page = { entry, _ ->
                                            if (entry.pageName == RAFT_ARTIFACT_VIEWER_PAGE) {
                                                FixtureViewer(entry)
                                            } else {
                                                Box(Modifier.fillMaxSize().testTag(PROFILE_TAG))
                                            }
                                        },
                                    ) {
                                        Box(Modifier.fillMaxSize().testTag(CONVERSATION_TAG))
                                    }
                                },
                            )
                        }
                    }
                }
            }
            waitForIdle()

            // Initial split state: all shell chrome and conversation visible, viewer not expanded.
            assertTrue(shown(TOP_BAR_TAG), "top bar visible initially")
            assertTrue(shown(RAIL_TAG), "rail visible initially")
            assertTrue(shown(SIDEBAR_TAG), "sidebar visible initially")
            assertTrue(shown(CONVERSATION_TAG), "conversation visible initially")
            assertEquals(false, observedHostExpanded)
            val splitBounds = onNodeWithTag(VIEWER_TAG, useUnmergedTree = true).getBoundsInRoot()
            assertTrue(splitBounds.left > 200.dp, "artifact starts beside rail/sidebar/conversation: ${splitBounds.left}")

            // Tap Expand: full screen hides top bar, rail, sidebar, conversation; viewer spans full window.
            click(EXPAND_TAG)
            assertTrue(fullscreen.isActive)
            assertEquals(true, observedHostExpanded)
            assertFalse(shown(TOP_BAR_TAG), "top bar hidden in full screen on tablet")
            assertFalse(shown(RAIL_TAG), "rail laid aside in full screen")
            assertFalse(shown(SIDEBAR_TAG), "sidebar laid aside in full screen")
            assertFalse(shown(CONVERSATION_TAG), "conversation hidden in full screen")
            val fullBounds = onNodeWithTag(VIEWER_TAG, useUnmergedTree = true).getBoundsInRoot()
            assertTrue(fullBounds.left <= 1.dp, "full screen starts at left edge: ${fullBounds.left}")
            assertTrue(fullBounds.right >= 1279.dp, "full screen reaches right edge: ${fullBounds.right}")
            assertTrue(fullBounds.top <= 25.dp, "full screen starts under status bar: ${fullBounds.top}")
            assertTrue((observedColumnWidthDp ?: 0f) >= 1279f, "column width reflects full window: $observedColumnWidthDp")

            // First Back exits full screen while keeping Artifact open.
            runOnIdle { assertNotNull(dispatcher).onBackPressed() }
            waitForIdle()
            assertFalse(fullscreen.isActive)
            assertTrue(artifact.isOpen, "artifact stays open after exiting full screen")
            assertEquals(false, observedHostExpanded)
            assertTrue(shown(TOP_BAR_TAG) && shown(RAIL_TAG) && shown(SIDEBAR_TAG) && shown(CONVERSATION_TAG))

            // Enter full screen again, then open Supporting profile: exits full screen so profile shows.
            click(EXPAND_TAG)
            assertTrue(fullscreen.isActive)
            click(OPEN_PROFILE_TAG)
            assertFalse(fullscreen.isActive, "opening profile exits full screen")
            assertTrue(profile.isOpen)
            assertTrue(shown(PROFILE_TAG), "profile pane visible after exiting full screen")

            // Enter full screen again, then close Artifact: exits full screen and closes Artifact.
            click(EXPAND_TAG)
            assertTrue(fullscreen.isActive)
            click(CLOSE_TAG)
            assertFalse(fullscreen.isActive, "closing artifact releases full screen")
            assertFalse(artifact.isOpen)
            assertTrue(shown(TOP_BAR_TAG) && shown(RAIL_TAG) && shown(SIDEBAR_TAG) && shown(CONVERSATION_TAG))
        }

    @Test
    fun activityArtifactOffersExpandAndEntersInWindowFullscreen() =
        runRobolectricComposeUiTest {
            val activityState = ActivityWideArtifactState()
            val storeScope = RaftShellStoreScope.create(shellInstanceId = "shell-activity-fullscreen-test", initialServerId = "s-1")
            activityState.open(ArtifactLinkTarget("pt_act_1"), storeScope, null)
            val fullscreen = RaftArtifactFullscreenState()
            var dispatcher: OnBackPressedDispatcher? = null

            setContent {
                dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
                val host = remember { testHost() }
                val grid = remember { RaftPaneGridStore() }
                val widths = remember { RaftListPaneWidths(KeyValueChatLayoutPreferenceStore(InMemoryRaftKeyValueStore())) }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftHost provides host,
                    LocalRaftPaneGridStore provides grid,
                ) {
                    RaftDesignSystemTheme {
                        RaftAppShellSurface(
                            shellScope = RaftAppShellScope(topSafeArea = 0.dp, bottomSafeArea = 0.dp, bottomTabBarContentInset = 0.dp, bottomTabBarOverlaysContent = false),
                            bottomTabs = emptyList(),
                            onBottomTabSelected = {},
                            showBottomTabs = false,
                            artifactFullscreen = fullscreen,
                            topNavigation = {
                                Box(Modifier.fillMaxWidth().height(56.dp).testTag(TOP_BAR_TAG))
                            },
                            leadingNavigation = {
                                Box(Modifier.width(72.dp).fillMaxHeight().testTag(RAIL_TAG))
                            },
                        ) {
                            RaftAdaptiveListDetailSplit(
                                kind = RaftListPaneKind.List,
                                widths = widths,
                                dualPane = true,
                                active = true,
                                hasSelection = activityState.isOpen,
                                detailBottomInset = 0.dp,
                                listPane = {
                                    Box(Modifier.fillMaxSize().testTag(ACTIVITY_LIST_TAG))
                                },
                                detailPane = { detailModifier ->
                                    if (activityState.isOpen) {
                                        RaftActivityArtifactDetailPane(
                                            state = activityState,
                                            active = true,
                                            modifier = detailModifier,
                                            page = { entry, _ -> FixtureViewer(entry) },
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
            waitForIdle()

            // Activity now offers Expand (`hostExpanded == false`).
            assertEquals(false, observedHostExpanded, "Activity Artifact must offer Expand")
            assertTrue(shown(TOP_BAR_TAG) && shown(RAIL_TAG) && shown(ACTIVITY_LIST_TAG))

            // Expand covers full window.
            click(EXPAND_TAG)
            assertTrue(fullscreen.isActive)
            assertEquals(true, observedHostExpanded)
            assertFalse(shown(TOP_BAR_TAG))
            assertFalse(shown(RAIL_TAG))
            assertFalse(shown(ACTIVITY_LIST_TAG))
            val fullBounds = onNodeWithTag(VIEWER_TAG, useUnmergedTree = true).getBoundsInRoot()
            assertTrue(fullBounds.left <= 1.dp && fullBounds.right >= 1279.dp, "full width: $fullBounds")

            // First Back exits full screen; second Back closes the Activity Artifact.
            runOnIdle { assertNotNull(dispatcher).onBackPressed() }
            waitForIdle()
            assertFalse(fullscreen.isActive)
            assertTrue(activityState.isOpen)
            assertTrue(shown(TOP_BAR_TAG) && shown(RAIL_TAG) && shown(ACTIVITY_LIST_TAG))

            runOnIdle { assertNotNull(dispatcher).onBackPressed() }
            waitForIdle()
            assertFalse(activityState.isOpen)
        }

    @Test
    fun artifactsHomeSplitFullscreenCoversListAndKeepsMacOsTitleBar() =
        runRobolectricComposeUiTest {
            var artifactPane by mutableStateOf(
                RaftArtifactColumnPane().open(
                    RAFT_ARTIFACT_VIEWER_PAGE,
                    raftArtifactViewerPageData(ArtifactLinkTarget("pt_home_1")).toJsonObject(),
                ),
            )
            val fullscreen = RaftArtifactFullscreenState()
            val expand = RaftPaneGridExpand()

            setContent {
                val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
                val host = remember { testHost() }
                val grid = remember { RaftPaneGridStore() }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftHost provides host,
                    LocalRaftPaneGridStore provides grid,
                    // Simulate windowed macOS where traffic lights occupy the top bar.
                    LocalRaftWindowTitleBar provides RaftWindowTitleBar(height = 44.dp, startInset = 70.dp),
                ) {
                    RaftDesignSystemTheme {
                        RaftAppShellSurface(
                            shellScope = RaftAppShellScope(topSafeArea = 0.dp, bottomSafeArea = 0.dp, bottomTabBarContentInset = 0.dp, bottomTabBarOverlaysContent = false),
                            bottomTabs = emptyList(),
                            onBottomTabSelected = {},
                            showBottomTabs = false,
                            artifactFullscreen = fullscreen,
                            topNavigation = {
                                Box(Modifier.fillMaxWidth().height(44.dp).testTag(TOP_BAR_TAG))
                            },
                            leadingNavigation = {
                                Box(Modifier.width(72.dp).fillMaxHeight().testTag(RAIL_TAG))
                            },
                        ) {
                            ArtifactsHomeSplitLayout(
                                wide = true,
                                artifact = { artifactPane },
                                onArtifactChange = { artifactPane = it },
                                active = true,
                                expand = expand,
                                modifier = Modifier.fillMaxSize(),
                                page = { entry, _ -> FixtureViewer(entry) },
                            ) {
                                Box(Modifier.fillMaxSize().testTag(ARTIFACTS_LIST_TAG))
                            }
                        }
                    }
                }
            }
            waitForIdle()

            assertTrue(shown(TOP_BAR_TAG) && shown(RAIL_TAG) && shown(ARTIFACTS_LIST_TAG))
            assertEquals(false, observedHostExpanded)

            // Expand hides rail and Artifacts list, while keeping windowed macOS top bar for traffic lights.
            click(EXPAND_TAG)
            assertTrue(fullscreen.isActive)
            assertEquals(true, observedHostExpanded)
            assertTrue(shown(TOP_BAR_TAG), "windowed macOS top bar stays so traffic lights do not overlap Artifact")
            assertFalse(shown(RAIL_TAG), "rail hidden in full screen")
            assertFalse(shown(ARTIFACTS_LIST_TAG), "Artifacts list hidden in full screen")
            val fullBounds = onNodeWithTag(VIEWER_TAG, useUnmergedTree = true).getBoundsInRoot()
            assertTrue(fullBounds.left <= 1.dp && fullBounds.right >= 1279.dp, "full width: $fullBounds")
            assertTrue(fullBounds.top >= 43.dp, "starts below macOS title bar: ${fullBounds.top}")

            // Restore brings everything back.
            click(EXPAND_TAG)
            assertFalse(fullscreen.isActive)
            assertEquals(false, observedHostExpanded)
            assertTrue(shown(TOP_BAR_TAG) && shown(RAIL_TAG) && shown(ARTIFACTS_LIST_TAG))
        }

    private companion object {
        const val TOP_BAR_TAG = "test-top-bar"
        const val RAIL_TAG = "test-rail"
        const val SIDEBAR_TAG = "test-sidebar"
        const val ACTIVITY_LIST_TAG = "test-activity-list"
        const val ARTIFACTS_LIST_TAG = "test-artifacts-list"
        const val CONVERSATION_TAG = "test-conversation"
        const val PROFILE_TAG = "test-profile"
        const val VIEWER_TAG = "test-artifact-viewer"
        const val EXPAND_TAG = "test-artifact-expand"
        const val CLOSE_TAG = "test-artifact-close"
        const val OPEN_PROFILE_TAG = "test-artifact-open-profile"
    }
}
