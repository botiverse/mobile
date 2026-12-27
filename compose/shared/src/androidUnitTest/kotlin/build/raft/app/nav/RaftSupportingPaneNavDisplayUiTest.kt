package build.raft.app.nav

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import build.raft.app.CHANNEL_SETTINGS_PAGE
import build.raft.app.RAFT_ARTIFACT_VIEWER_PAGE
import build.raft.app.RAFT_FILE_PREVIEW_PAGE
import build.raft.app.RAFT_IN_APP_BROWSER_OUTBOUND_KEY
import build.raft.app.RAFT_IN_APP_BROWSER_PAGE
import build.raft.app.RaftBackHandler
import build.raft.app.RaftPaneGridColumns
import build.raft.app.RobolectricComposeActivityRule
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
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.members.MEMBER_DETAIL_PAGE
import build.raft.app.resources.StringDesc
import build.raft.app.runRobolectricComposeUiTest
import build.raft.app.shell.LocalRaftPaneGridStore
import build.raft.app.shell.LocalRaftSidePanePage
import build.raft.app.shell.RaftArtifactColumnCell
import build.raft.app.shell.RaftArtifactColumnPane
import build.raft.app.shell.RaftPaneEntry
import build.raft.app.shell.RaftPaneGridCell
import build.raft.app.shell.RaftPaneGridColumn
import build.raft.app.shell.RaftPaneGridStore
import build.raft.app.shell.RaftProfileColumnCell
import build.raft.app.shell.RaftProfileColumnPanes
import build.raft.app.shell.RaftWorkspaceDetailGrid
import build.raft.app.thread.THREAD_FORWARD_BUNDLE_PAGE
import build.raft.app.thread.THREAD_MEMBERS_PAGE
import build.raft.app.thread.THREAD_PAGE
import build.raft.designsystem.components.LocalRaftPaneGridHeadTabs
import build.raft.designsystem.components.RAFT_PANE_GRID_COLUMN_TEST_TAG
import build.raft.designsystem.components.RAFT_PANE_GRID_MAIN_TEST_TAG
import build.raft.designsystem.components.RAFT_PANE_GRID_TABS_TEST_TAG
import build.raft.designsystem.components.RaftPaneGridExpand
import build.raft.designsystem.components.RaftPaneGridHeadRowTabs
import build.raft.designsystem.components.raftClickable
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric Compose UI verification for PR 5 (#proj-mobile:#774): supporting panes hosted on
 * [RaftPaneNavDisplay] (`handlesBack = false`) inside a real [RaftPaneGrid] + [RaftWorkspaceDetailGrid]
 * with outer [RaftWideOverlayBackArbiter] (fullscreen + row-expand) + cell-level persistent
 * [RaftSupportingCellBackHandler] delegating to [raftArbitrateWideBack], explicitly covering all
 * three required design-system acceptance scenarios:
 * 1. Drag-resize (`拖拽改宽`): widening/narrowing a Supporting column via its real `RaftPaneSplitter`
 *    preserves its `depth = 2` sub-stack, covered-entry state, and `‹` + `×` chrome.
 * 2. Row-tab switching (`标签页切换`): narrowing `RaftPaneGrid` so a `depth = 2` Supporting column
 *    folds behind a row tab (`LocalRaftPaneGridColumnShown == false`) prevents hidden-column Back
 *    interception; switching the tab back preserves `depth = 2` and re-enables Back (`2 -> 1 -> 0`).
 * 3. Expand then press Back (`展开后按返回`): expanding a column restores row expand FIRST on Back #1
 *    while preserving `depth = 2`, pops `2 -> 1` on Back #2, and closes the cell on Back #3.
 * 4. Presentation routing: `THREAD_FORWARD_BUNDLE_PAGE` -> Details cell, outbound
 *    `RAFT_IN_APP_BROWSER_PAGE` / `RAFT_FILE_PREVIEW_PAGE` -> escape to outer window, `THREAD_PAGE`
 *    inside Profile -> `openDetail`, `covering = true` Artifact -> `FullWindow` (`‹` only, no `×`),
 *    and top-page internal dialogs winning Step 1 before supporting-pane Back arbitration
 *    ([raftArbitrateWideBack]).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
class RaftSupportingPaneNavDisplayUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    private val data = JsonObject(mapOf("serverId" to JsonPrimitive("s1"), "channelId" to JsonPrimitive("c1")))
    private val artifactData = JsonObject(mapOf("artifactId" to JsonPrimitive("pt_a1")))
    private val outboundBrowserData =
        JsonObject(mapOf("url" to JsonPrimitive("https://example.com"), RAFT_IN_APP_BROWSER_OUTBOUND_KEY to JsonPrimitive(true)))
    private val inAppBrowserData =
        JsonObject(mapOf("url" to JsonPrimitive("https://app.raft.build/x"), RAFT_IN_APP_BROWSER_OUTBOUND_KEY to JsonPrimitive(false)))

    private var panes by mutableStateOf(RaftProfileColumnPanes())
    private var artifact by mutableStateOf(RaftArtifactColumnPane())
    private var threadOpen by mutableStateOf(false)
    private var rowWidth by mutableStateOf(1280f)
    private val expand = RaftPaneGridExpand()
    private var profileShown = false
    private var artifactShown = false
    private var pageBacks = 0
    private val platformOpened = mutableListOf<Pair<String, JsonObject>>()
    private val openedDetails = mutableListOf<Pair<String, JsonObject>>()
    private var inPageDialogOpen by mutableStateOf(false)
    private var settingsRememberedTokenCreations = 0

    @BeforeTest
    fun setUp() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.English.stringDescLocaleType
        panes = RaftProfileColumnPanes()
        artifact = RaftArtifactColumnPane()
        threadOpen = false
        rowWidth = 1280f
        expand.restore()
        profileShown = false
        artifactShown = false
        pageBacks = 0
        platformOpened.clear()
        openedDetails.clear()
        inPageDialogOpen = false
        settingsRememberedTokenCreations = 0
    }

    @AfterTest
    fun tearDown() {
        StringDesc.localeType = previousLocale
    }

    private fun ComposeUiTest.mountWorkspace(): () -> Unit {
        var dispatcher: OnBackPressedDispatcher? = null
        val transport = HostBridgeTransport { _, _, _ -> }
        val platform =
            object : RaftCmpNavigator {
                override fun openPage(pageName: String, pageData: JsonObject) {
                    platformOpened += pageName to pageData
                }

                override fun closePage() = Unit
            }
        val host = RaftCmpHost(BridgeWireHostCapabilities(transport), platform, bridgeTransport = transport)
        setContent {
            dispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            RaftBackHandler(enabled = true, label = "test_outer_shell") { pageBacks++ }
            val pager =
                remember {
                    object : Pager() {}.apply {
                        pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                    }
                }
            val grid = remember { RaftPaneGridStore() }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftHost provides host,
                LocalRaftPaneGridStore provides grid,
            ) {
                RaftDesignSystemTheme {
                    Box(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(rowWidth.dp, 720.dp)) {
                        val threadColumn =
                            if (threadOpen) {
                                RaftPaneGridColumn(
                                    bounds = RaftPaneGridColumns.Thread,
                                    resizeLabel = "Resize thread",
                                    cells =
                                        listOf(
                                            RaftPaneGridCell(id = "thread") {
                                                Box(Modifier.fillMaxSize().testTag("fixture-thread")) {
                                                    BasicText("thread")
                                                }
                                            },
                                        ),
                                    tabLabel = "Thread",
                                    headCarriesTabs = false,
                                )
                            } else {
                                null
                            }
                        RaftWorkspaceDetailGrid(
                            modifier = Modifier.fillMaxSize(),
                            wide = true,
                            panes = { panes },
                            onPanesChange = { panes = it },
                            columnOpen = panes.isOpen,
                            tabSelected = true,
                            active = true,
                            sideThreadColumn = threadColumn,
                            reportHost = true,
                            onShown = { profileShown = it },
                            openDetail = { name, pageData ->
                                openedDetails += name to pageData
                                true
                            },
                            artifact = { artifact },
                            onArtifactChange = { artifact = it },
                            artifactOpen = artifact.isOpen,
                            onArtifactShown = { artifactShown = it },
                            expand = expand,
                            page = { entry, _ -> FixtureSupportingPage(entry) },
                        ) {
                            FixtureConversation()
                        }
                    }
                }
            }
        }
        waitForIdle()
        return {
            runOnIdle { assertNotNull(dispatcher, "Back dispatcher").onBackPressed() }
            waitForIdle()
        }
    }

    @Composable
    private fun FixtureConversation() {
        val navigator = LocalRaftHost.current.navigator
        Column(Modifier.fillMaxSize().testTag("conversation")) {
            ActionButton("open-details") { navigator.openPage(CHANNEL_SETTINGS_PAGE, data) }
            ActionButton("open-profile") { navigator.openPage(MEMBER_DETAIL_PAGE, data) }
            ActionButton("open-forward-bundle") { navigator.openPage(THREAD_FORWARD_BUNDLE_PAGE, data) }
            ActionButton("open-artifact") { navigator.openPage(RAFT_ARTIFACT_VIEWER_PAGE, artifactData) }
            ActionButton("open-in-app-browser") { navigator.openPage(RAFT_IN_APP_BROWSER_PAGE, inAppBrowserData) }
            ActionButton("open-outbound-browser") { navigator.openPage(RAFT_IN_APP_BROWSER_PAGE, outboundBrowserData) }
            ActionButton("open-file-preview") { navigator.openPage(RAFT_FILE_PREVIEW_PAGE, data) }
        }
    }

    @Composable
    private fun FixtureSupportingPage(entry: RaftPaneEntry) {
        val navigator = LocalRaftHost.current.navigator
        val context = raftEffectivePaneContext()
        val chrome = context.headChrome()
        val headTabs = LocalRaftPaneGridHeadTabs.current
        val token =
            remember {
                if (entry.pageName == CHANNEL_SETTINGS_PAGE) settingsRememberedTokenCreations++
                settingsRememberedTokenCreations
            }
        var clicks by remember { mutableIntStateOf(0) }
        if (entry.pageName == THREAD_MEMBERS_PAGE && inPageDialogOpen) {
            RaftBackHandler(enabled = true, label = "fixture_in_page_dialog") {
                inPageDialogOpen = false
            }
        }
        Column(Modifier.fillMaxSize().testTag("page:${entry.pageName}:depth=${context.depth}")) {
            if (headTabs != null) {
                RaftPaneGridHeadRowTabs(tabs = headTabs, contentDescription = "Row tabs")
            }
            BasicText("token:$token clicks:$clicks", Modifier.testTag("state:${entry.pageName}:$token:$clicks"))
            if (chrome.showBack) {
                ActionButton("back:${entry.pageName}") {
                    context.resolveBackAction()?.invoke() ?: navigator.closePage()
                }
            }
            if (chrome.showClose) {
                ActionButton("close:${entry.pageName}") {
                    context.resolveCloseAction()?.invoke()
                }
            }
            when (entry.pageName) {
                CHANNEL_SETTINGS_PAGE -> {
                    ActionButton("bump-settings") { clicks++ }
                    ActionButton("push-members") { navigator.openPage(THREAD_MEMBERS_PAGE, data) }
                }
                THREAD_MEMBERS_PAGE -> {
                    ActionButton("open-in-page-dialog") { inPageDialogOpen = true }
                }
                MEMBER_DETAIL_PAGE -> {
                    ActionButton("message-member") { navigator.openPage(THREAD_PAGE, data) }
                }
                RAFT_ARTIFACT_VIEWER_PAGE -> {
                    ActionButton("artifact-open-outbound") { navigator.openPage(RAFT_IN_APP_BROWSER_PAGE, outboundBrowserData) }
                }
            }
        }
    }

    @Composable
    private fun ActionButton(tag: String, onClick: () -> Unit) {
        BasicText(tag, Modifier.fillMaxWidth().testTag(tag).raftClickable(onClick = onClick))
    }

    private fun ComposeUiTest.click(tag: String) {
        onNodeWithTag(tag, useUnmergedTree = true).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.widthDp(tag: String): Float =
        with(density) { onAllNodesWithTag(tag, useUnmergedTree = true)[0].fetchSemanticsNode().size.width.toDp().value }

    private fun near(expected: Float, actual: Float, what: String) =
        assertTrue(abs(expected - actual) <= 2f, "$what: expected ~$expected, was $actual")

    private val profileColumnTag = RAFT_PANE_GRID_COLUMN_TEST_TAG + RaftPaneGridColumns.Profile.id

    /**
     * Scenario 1 (`拖拽改宽`): Drag-resizing the `RaftPaneGrid` column seam handle preserves a
     * `depth = 2` Details sub-stack, its covered entry's remembered state, sibling Profile cell,
     * and `‹` + `×` chrome, and tapping `‹` pops cleanly back to `depth = 1` (`×` only).
     */
    @Test
    fun dragResizingSupportingColumnPreservesDepthTwoSubStackAndHeaderChrome() =
        runRobolectricComposeUiTest {
            rowWidth = 1280f
            mountWorkspace()

            click("open-profile")
            click("open-details")
            click("bump-settings")
            onNodeWithTag("state:$CHANNEL_SETTINGS_PAGE:1:1", useUnmergedTree = true).assertExists()

            // Push Thread Members onto Details cell -> depth = 2 (both ‹ and × shown).
            click("push-members")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(listOf(MEMBER_DETAIL_PAGE), panes.profile.entries.map { it.pageName })
            onNodeWithTag("page:$THREAD_MEMBERS_PAGE:depth=2", useUnmergedTree = true).assertExists()
            onNodeWithTag("back:$THREAD_MEMBERS_PAGE", useUnmergedTree = true).assertExists()
            onNodeWithTag("close:$THREAD_MEMBERS_PAGE", useUnmergedTree = true).assertExists()
            onNodeWithTag("close:$MEMBER_DETAIL_PAGE", useUnmergedTree = true).assertExists()
            onNodeWithTag("back:$MEMBER_DETAIL_PAGE", useUnmergedTree = true).assertDoesNotExist()

            val initialWidth = widthDp(profileColumnTag)
            near(400f, initialWidth, "initial profile column width")

            // Locate the vertical column resize splitter (range > 10dp, distinct from the 0..1 vertical cell split).
            val columnSplitterMatcher =
                SemanticsMatcher("vertical column splitter") { node ->
                    val range = node.config.getOrNull(SemanticsProperties.ProgressBarRangeInfo)
                    SemanticsActions.SetProgress in node.config && range != null && range.range.endInclusive > 10f
                }
            // Drag the left seam leftward to widen the column.
            onNode(columnSplitterMatcher, useUnmergedTree = true).performTouchInput {
                swipeLeft(startX = centerX, endX = centerX - 120f)
            }
            waitForIdle()
            val widenedWidth = widthDp(profileColumnTag)
            assertTrue(widenedWidth > initialWidth + 40f, "column should widen on left drag: before=$initialWidth after=$widenedWidth")

            // Drag the left seam rightward to narrow it again.
            onNode(columnSplitterMatcher, useUnmergedTree = true).performTouchInput {
                swipeRight(startX = centerX, endX = centerX + 80f)
            }
            waitForIdle()
            val narrowedWidth = widthDp(profileColumnTag)
            assertTrue(narrowedWidth < widenedWidth - 20f, "column should narrow on right drag: widened=$widenedWidth narrowed=$narrowedWidth")

            // Sub-stack and chrome survive drag-resizing intact without recreating covered entry.
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(listOf(MEMBER_DETAIL_PAGE), panes.profile.entries.map { it.pageName })
            assertEquals(1, settingsRememberedTokenCreations, "covered depth=1 entry must not be recreated during drag resize")
            onNodeWithTag("page:$THREAD_MEMBERS_PAGE:depth=2", useUnmergedTree = true).assertExists()
            onNodeWithTag("back:$THREAD_MEMBERS_PAGE", useUnmergedTree = true).assertExists()
            onNodeWithTag("close:$THREAD_MEMBERS_PAGE", useUnmergedTree = true).assertExists()

            // Tapping ‹ pops depth 2 -> 1 and restores the covered Channel Settings entry with its remembered state.
            click("back:$THREAD_MEMBERS_PAGE")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(1, settingsRememberedTokenCreations, "popping reveals preserved depth=1 composition")
            onNodeWithTag("page:$CHANNEL_SETTINGS_PAGE:depth=1", useUnmergedTree = true).assertExists()
            onNodeWithTag("state:$CHANNEL_SETTINGS_PAGE:1:1", useUnmergedTree = true).assertExists()
            onNodeWithTag("back:$CHANNEL_SETTINGS_PAGE", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("close:$CHANNEL_SETTINGS_PAGE", useUnmergedTree = true).assertExists()
        }

    /**
     * Scenario 2 (`标签页切换`): Narrowing `RaftPaneGrid` so a `depth = 2` Supporting column folds
     * behind another column's row tab flips `LocalRaftPaneGridColumnShown` to `false`. System Back
     * MUST NOT pop or close the hidden column; switching the row tab back preserves `depth = 2`
     * and lets Back pop `2 -> 1 -> 0`.
     */
    @Test
    fun hiddenRowTabSupportingColumnDoesNotInterceptBackAndPreservesSubStackWhenReselected() =
        runRobolectricComposeUiTest {
            rowWidth = 1280f
            threadOpen = true
            val back = mountWorkspace()

            click("open-details")
            click("push-members")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })
            assertTrue(profileShown, "Details column is initially visible")

            // Narrow the container so 2 columns (>=160dp each) fit in 420dp and the rightmost Details column
            // folds behind Thread as an inactive row tab (LocalRaftPaneGridColumnShown == false).
            runOnIdle { rowWidth = 420f }
            waitForIdle()
            onNodeWithTag(RAFT_PANE_GRID_TABS_TEST_TAG + RaftPaneGridColumns.Thread.id, useUnmergedTree = true).assertExists()
            assertFalse(profileShown, "hidden row-tab Supporting column must report shown=false")

            // Press system Back while Details is hidden behind the Thread row tab -> must NOT pop or close Details!
            back()
            assertEquals(
                listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE),
                panes.details.entries.map { it.pageName },
                "hidden row-tab column must not pop on Back",
            )
            assertEquals(1, pageBacks, "Back fell through to outer shell while Supporting column was hidden")

            // Switch the row tab to Details -> column becomes shown again with depth = 2 intact.
            onNodeWithText("Details").performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            assertTrue(profileShown, "selecting the Details row tab restores shown=true")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })
            onNodeWithTag("page:$THREAD_MEMBERS_PAGE:depth=2", useUnmergedTree = true).assertExists()

            // System Back now pops depth 2 -> 1, then closes depth 1 -> 0 without triggering outer shell.
            back()
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(1, pageBacks)
            onNodeWithTag("page:$CHANNEL_SETTINGS_PAGE:depth=1", useUnmergedTree = true).assertExists()

            back()
            assertFalse(panes.isOpen)
            assertEquals(1, pageBacks)
        }

    /**
     * Scenario 3 (`展开后按返回`): With a `depth = 2` Supporting pane open and a column expanded via
     * `RaftPaneGridExpand`, Back #1 restores row expand first while keeping `depth = 2` intact;
     * Back #2 pops `2 -> 1`; Back #3 closes the cell; Back #4 reaches the outer shell.
     */
    @Test
    fun expandThenBackRestoresRowExpandBeforePoppingSupportingPaneSubStack() =
        runRobolectricComposeUiTest {
            rowWidth = 1280f
            val back = mountWorkspace()

            click("open-details")
            click("push-members")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })

            runOnIdle { expand.expand(RaftProfileColumnCell.Details.id) }
            waitForIdle()
            assertEquals(RaftProfileColumnCell.Details.id, expand.region)
            near(1120f, widthDp(profileColumnTag), "expanded Supporting column fills row")
            near(160f, widthDp(RAFT_PANE_GRID_MAIN_TEST_TAG), "main conversation shrinks to 160dp while expanded")

            // Back #1: restores row expand FIRST; Supporting pane stays at depth = 2.
            back()
            assertNull(expand.region, "Back #1 must restore row expand first")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(0, pageBacks)
            near(400f, widthDp(profileColumnTag), "Supporting column returns to saved width")

            // Back #2: pops depth 2 -> 1.
            back()
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(0, pageBacks)
            onNodeWithTag("page:$CHANNEL_SETTINGS_PAGE:depth=1", useUnmergedTree = true).assertExists()
            onNodeWithTag("back:$CHANNEL_SETTINGS_PAGE", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithTag("close:$CHANNEL_SETTINGS_PAGE", useUnmergedTree = true).assertExists()

            // Back #3: closes Details cell (depth 1 -> 0).
            back()
            assertFalse(panes.isOpen)
            assertEquals(0, pageBacks)

            // Back #4: falls through to outer shell.
            back()
            assertEquals(1, pageBacks)
        }

    /**
     * Verifies presentation-based routing and Step-1 dialog precedence:
     * - `THREAD_FORWARD_BUNDLE_PAGE` opens in the Details cell (not full-window);
     * - outbound `RAFT_IN_APP_BROWSER_PAGE` (`raftInAppBrowserOutbound = true`) and
     *   `RAFT_FILE_PREVIEW_PAGE` escape cleanly to the outer window (both from conversation and
     *   from inside the Artifact column);
     * - in-app `RAFT_IN_APP_BROWSER_PAGE` opens in the Artifact column;
     * - `THREAD_PAGE` opened from inside Profile routes to `openDetail`;
     * - an in-page dialog `RaftBackHandler` inside `depth = 2` wins Step 1 before supporting-pane
     *   Back arbitration (`raftArbitrateWideBack`).
     */
    @Test
    fun routesForwardBundleOutboundBrowserProfileMessageAndRespectsInPageDialogFirst() =
        runRobolectricComposeUiTest {
            rowWidth = 1280f
            val back = mountWorkspace()

            // Forwarded bundle opens in Details supporting cell.
            click("open-forward-bundle")
            assertEquals(listOf(THREAD_FORWARD_BUNDLE_PAGE), panes.details.entries.map { it.pageName })
            assertTrue(platformOpened.isEmpty())
            onNodeWithTag("page:$THREAD_FORWARD_BUNDLE_PAGE:depth=1", useUnmergedTree = true).assertExists()
            onNodeWithTag("close:$THREAD_FORWARD_BUNDLE_PAGE", useUnmergedTree = true).assertExists()
            onNodeWithTag("back:$THREAD_FORWARD_BUNDLE_PAGE", useUnmergedTree = true).assertDoesNotExist()

            // Outbound browser and file preview escape cleanly to the outer window.
            click("open-outbound-browser")
            click("open-file-preview")
            assertEquals(listOf(RAFT_IN_APP_BROWSER_PAGE, RAFT_FILE_PREVIEW_PAGE), platformOpened.map { it.first })
            assertFalse(artifact.isOpen, "outbound browser must never be trapped in Artifact column")

            // In-app browser opens in the Artifact column; outbound browser from Artifact escapes.
            click("open-in-app-browser")
            assertTrue(artifact.isOpen)
            assertTrue(artifactShown)
            assertEquals(RAFT_IN_APP_BROWSER_PAGE, artifact.entry?.pageName)
            click("open-artifact")
            assertEquals(RAFT_ARTIFACT_VIEWER_PAGE, artifact.entry?.pageName)
            click("artifact-open-outbound")
            assertEquals(RAFT_IN_APP_BROWSER_PAGE, platformOpened.last().first)
            assertEquals(RAFT_ARTIFACT_VIEWER_PAGE, artifact.entry?.pageName, "Artifact column stays intact on outbound escape")

            // Opening THREAD_PAGE from inside Profile routes to openDetail (main conversation).
            click("open-profile")
            click("message-member")
            assertEquals(listOf(THREAD_PAGE), openedDetails.map { it.first })

            // Top-page internal dialog inside depth = 2 runs BEFORE supporting-pane Back arbitration.
            click("open-details")
            click("push-members")
            click("open-in-page-dialog")
            assertTrue(inPageDialogOpen)

            back()
            assertFalse(inPageDialogOpen, "Step 1: internal dialog closes first")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })

            back()
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE), panes.details.entries.map { it.pageName })
        }

    /**
     * Verifies `RaftArtifactColumnCell(covering = true)` (folded Activity results list) hosts the
     * viewer on [RaftPaneNavDisplay] with [RaftPanePlacement.FullWindow]: leading Back (`‹`), no
     * trailing Close (`×`), and `LocalRaftSidePanePage == null`.
     */
    @Test
    fun coveringArtifactCellUsesFullWindowPlacementWithBackOnlyAndNoClose() =
        runRobolectricComposeUiTest {
            var cellPane by mutableStateOf(RaftArtifactColumnPane().open(RAFT_ARTIFACT_VIEWER_PAGE, artifactData))
            var observedContext: RaftPaneContext? = null
            var observedLegacySidePanePresent: Boolean? = null
            val transport = HostBridgeTransport { _, _, _ -> }
            val platform =
                object : RaftCmpNavigator {
                    override fun openPage(pageName: String, pageData: JsonObject) = Unit
                    override fun closePage() = Unit
                }
            val host = RaftCmpHost(BridgeWireHostCapabilities(transport), platform, bridgeTransport = transport)
            setContent {
                val pager =
                    remember {
                        object : Pager() {}.apply {
                            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                        }
                    }
                val grid = remember { RaftPaneGridStore() }
                CompositionLocalProvider(
                    LocalActivity provides RaftPageActivity(pager),
                    LocalRaftHost provides host,
                    LocalRaftPaneGridStore provides grid,
                ) {
                    RaftDesignSystemTheme {
                        RaftArtifactColumnCell(
                            pane = { cellPane },
                            active = true,
                            backOn = { true },
                            onChange = { cellPane = it },
                            openArtifact = { name, data -> cellPane = cellPane.open(name, data) },
                            openSupporting = { _, _ -> },
                            covering = true,
                            page = { _, _ ->
                                val ctx = raftEffectivePaneContext()
                                val legacy = LocalRaftSidePanePage.current
                                SideEffect {
                                    observedContext = ctx
                                    observedLegacySidePanePresent = legacy != null
                                }
                                Column(Modifier.fillMaxSize()) {
                                    if (ctx.headChrome().showBack) {
                                        ActionButton("covering-back") { ctx.resolveBackAction()?.invoke() }
                                    }
                                    if (ctx.headChrome().showClose) {
                                        ActionButton("covering-close") { ctx.resolveCloseAction()?.invoke() }
                                    }
                                }
                            },
                        )
                    }
                }
            }
            waitForIdle()

            assertEquals(RaftPanePlacement.FullWindow, observedContext?.placement)
            assertEquals(false, observedLegacySidePanePresent)
            onNodeWithTag("covering-back", useUnmergedTree = true).assertExists()
            onNodeWithTag("covering-close", useUnmergedTree = true).assertDoesNotExist()

            click("covering-back")
            assertFalse(cellPane.isOpen, "tapping leading Back closes the covering viewer")
        }

    /**
     * Regression test (PR #7244 review): with Details at `depth = 2` and an open in-page step
     * (`RaftBackHandler` inside the `depth = 2` page), expanding another region and restoring it
     * must NOT re-register the supporting-pane Back handler above the in-page step.
     * Back #1 closes ONLY the in-page step (`details.entries.size == 2`); Back #2 pops `2 -> 1`.
     */
    @Test
    fun inPageStepStillBeatsSupportingPaneBackAfterExpandAndRestore() =
        runRobolectricComposeUiTest {
            rowWidth = 1280f
            threadOpen = true
            val back = mountWorkspace()

            click("open-details")
            click("push-members")
            click("open-in-page-dialog")
            assertEquals(2, panes.details.entries.size)
            assertTrue(inPageDialogOpen)

            // Expand another column (Thread), then restore it.
            runOnIdle { expand.expand("thread") }
            waitForIdle()
            assertEquals("thread", expand.region)
            runOnIdle { expand.restore() }
            waitForIdle()
            assertNull(expand.region)

            // Back #1: closes ONLY the in-page step; Details stays at depth = 2.
            back()
            assertFalse(inPageDialogOpen, "Back #1 must close only the open in-page step after expand/restore")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(0, pageBacks)

            // Back #2: pops Details depth 2 -> 1.
            back()
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(0, pageBacks)
        }

    /**
     * Regression test (PR #7244 review): with Details at `depth = 2` and an open in-page step,
     * folding into row tabs, switching away from Details, and switching back to Details must keep
     * the in-page step registered AFTER the cell's Back handler.
     * Back #1 closes ONLY the in-page step (`details.entries.size == 2`); Back #2 pops `2 -> 1`.
     */
    @Test
    fun inPageStepStillBeatsSupportingPaneBackAfterRowTabSwitchAwayAndBack() =
        runRobolectricComposeUiTest {
            rowWidth = 1280f
            threadOpen = true
            val back = mountWorkspace()

            click("open-details")
            click("push-members")
            click("open-in-page-dialog")
            assertEquals(2, panes.details.entries.size)
            assertTrue(inPageDialogOpen)

            // Fold into row tabs so Details starts hidden behind the Thread tab.
            runOnIdle { rowWidth = 420f }
            waitForIdle()
            assertFalse(profileShown, "Details folded behind Thread row tab")

            // While Details is hidden behind the Thread tab, neither its cell Back handler nor
            // its in-page step may intercept Back.
            back()
            assertTrue(inPageDialogOpen, "Hidden row-tab in-page step must not intercept Back")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(1, pageBacks)

            // Switch to the Details tab -> both cell Back handler and in-page step re-enable in tree order.
            onNodeWithText("Details").performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            assertTrue(profileShown, "Details tab active")

            // Switch away to Thread tab, then switch back to Details tab.
            onNodeWithText("Thread").performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            assertFalse(profileShown, "switched away from Details tab")

            onNodeWithText("Details").performSemanticsAction(SemanticsActions.OnClick)
            waitForIdle()
            assertTrue(profileShown, "switched back to Details tab")

            // Back #1: closes ONLY the in-page step; Details stays at depth = 2.
            back()
            assertFalse(inPageDialogOpen, "Back #1 must close only the open in-page step after row-tab switch")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(1, pageBacks)

            // Back #2: pops Details depth 2 -> 1.
            back()
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(1, pageBacks)
        }

    /**
     * Regression test (PR #7244 review): with Details at `depth = 2` and an open in-page step,
     * opening the Artifact column and then closing it must NOT re-register the Details cell Back
     * handler above the open in-page step.
     * Back #1 closes ONLY the in-page step (`details.entries.size == 2`); Back #2 pops `2 -> 1`.
     */
    @Test
    fun inPageStepStillBeatsSupportingPaneBackAfterOpeningAndClosingArtifactColumn() =
        runRobolectricComposeUiTest {
            rowWidth = 1280f
            val back = mountWorkspace()

            click("open-details")
            click("push-members")
            click("open-in-page-dialog")
            assertEquals(2, panes.details.entries.size)
            assertTrue(inPageDialogOpen)

            // Open the Artifact column beside Details, then close the Artifact column.
            click("open-artifact")
            assertTrue(artifact.isOpen)
            click("close:$RAFT_ARTIFACT_VIEWER_PAGE")
            assertFalse(artifact.isOpen)

            // Back #1: closes ONLY the in-page step; Details stays at depth = 2.
            back()
            assertFalse(inPageDialogOpen, "Back #1 must close only the open in-page step after Artifact open/close")
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE, THREAD_MEMBERS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(0, pageBacks)

            // Back #2: pops Details depth 2 -> 1.
            back()
            assertEquals(listOf(CHANNEL_SETTINGS_PAGE), panes.details.entries.map { it.pageName })
            assertEquals(0, pageBacks)
        }
}
