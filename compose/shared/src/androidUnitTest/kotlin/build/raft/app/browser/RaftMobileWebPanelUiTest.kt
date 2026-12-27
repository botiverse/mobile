package build.raft.app

import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onChildren
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import build.raft.app.compat.ui.LocalRaftHostImeInsets
import build.raft.app.compat.ui.RaftHostImeInsets
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.settings.RAFT_WEB_PAGE_LOADING_BAR_TAG
import build.raft.app.settings.RaftWebPageLoadingBar
import build.raft.app.settings.raftWebPageLoadState
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.gesture.LocalRaftBackSwipeRegions
import build.raft.designsystem.gesture.RaftBackSwipeRegions
import build.raft.designsystem.gesture.RaftTakeBackSwipe
import build.raft.webcontainer.WEB_BEFORE_UNLOAD_TIMEOUT_MS
import build.raft.webcontainer.WebBeforeUnloadCheck
import build.raft.webcontainer.WebJsDialogKind
import build.raft.webcontainer.WebJsDialogRequest
import build.raft.webcontainer.WebJsDialogResult
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w400dp-h844dp")
class RaftMobileWebPanelUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun outboundChildTopBarDisplaysOnlyDomainAndOffersOpenInBrowser() = runRobolectricComposeUiTest {
        var currentUrl by mutableStateOf("https://www.docs.example.com/push/ios-setup")
        val actions = mutableListOf<String>()

        setContent {
            RaftDesignSystemTheme {
                RaftAppBrowserTopBar(
                    isRaftApp = false,
                    isOutboundChild = true,
                    currentUrl = currentUrl,
                    appName = "IgnoredApp",
                    appLogoUrl = null,
                    signedInAsName = "IgnoredUser",
                    onBack = { actions += "back" },
                    onClosePage = { actions += "close" },
                    onReload = { actions += "reload" },
                    onShare = { actions += "share" },
                    onCopyLink = { actions += "copy" },
                    onOpenInBrowser = { actions += "open_browser" },
                )
            }
        }

        // Cross-origin outbound child page displays ONLY the formatted domain (no App name or Signed in as).
        onNodeWithText("docs.example.com").assertIsDisplayed()
        onNodeWithText("IgnoredApp").assertDoesNotExist()
        onNodeWithText("Signed in as IgnoredUser").assertDoesNotExist()
        onNodeWithTag(RAFT_APP_BROWSER_SWITCHER_BUTTON_TAG).assertDoesNotExist()

        runOnIdle { currentUrl = "https://bücher.example/login" }
        onNodeWithText("xn--bcher-kva.example").assertIsDisplayed()
        val spoofHost = "accounts.google.com.sign-in.account-recovery.evil-example.net"
        runOnIdle { currentUrl = "https://$spoofHost/oauth" }
        onNodeWithTag(RAFT_WEB_PANEL_HOST_LABEL_TAG).assertIsDisplayed()
        onNodeWithText(spoofHost).assertIsDisplayed()

        // Overflow menu contains Reload, Share, Copy link, Open in browser (and no Float window or Close page).
        onNodeWithTag(RAFT_WEB_PANEL_MORE_BUTTON_TAG).performClick()
        onNodeWithText("Reload").assertIsDisplayed()
        onNodeWithText("Float window").assertDoesNotExist()
        onNodeWithText("Share").assertIsDisplayed()
        onNodeWithText("Copy link").assertIsDisplayed()
        onNodeWithText("Close page").assertDoesNotExist()
        onNodeWithText("Open in browser").assertIsDisplayed().performClick()

        // Leading back arrow returns to parent App.
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()

        assertEquals(listOf("open_browser", "back"), actions)
    }

    @Test
    fun raftAppTopBarShowsAppIdentitySignedInAsTabCountSwitcherAndClosePage() = runRobolectricComposeUiTest {
        val actions = mutableListOf<String>()

        setContent {
            RaftDesignSystemTheme {
                RaftAppBrowserTopBar(
                    isRaftApp = true,
                    isOutboundChild = false,
                    currentUrl = "https://tracker.example/views/19",
                    appName = "Tracker",
                    appLogoUrl = null,
                    signedInAsName = "Mia",
                    openTabCount = 3,
                    onOpenSwitcher = { actions += "switcher" },
                    onMinimizeToFloat = { actions += "float" },
                    onBack = { actions += "close_at_root" },
                    onClosePage = { actions += "close_page" },
                    onReload = { actions += "reload" },
                    onForwardToRaft = { actions += "forward_to_raft" },
                    onShare = { actions += "share" },
                    onCopyLink = { actions += "copy" },
                    onOpenInBrowser = { actions += "open_browser" },
                )
            }
        }

        onNodeWithTag(RAFT_WEB_PANEL_APP_NAME_TAG).assertIsDisplayed()
        onNodeWithText("Tracker").assertIsDisplayed()
        onNodeWithTag(RAFT_WEB_PANEL_SIGNED_IN_LABEL_TAG).assertIsDisplayed()
        onNodeWithText("Signed in as Mia").assertIsDisplayed()

        // Multi-page [3] switcher button is shown when >= 2 pages are open; Float lives in ⋮ menu, not top bar.
        onNodeWithText("Float window").assertDoesNotExist()
        onNodeWithTag(RAFT_APP_BROWSER_SWITCHER_BUTTON_TAG).assertIsDisplayed().performClick()

        // Overflow menu includes Reload, Float window, Forward to Raft, Open in browser, and Close page.
        onNodeWithTag(RAFT_WEB_PANEL_MORE_BUTTON_TAG).performClick()
        onNodeWithText("Reload").assertIsDisplayed()
        onNodeWithText("Float window").assertIsDisplayed().performClick()

        onNodeWithTag(RAFT_WEB_PANEL_MORE_BUTTON_TAG).performClick()
        onNodeWithText("Forward to Raft").assertIsDisplayed().performClick()

        onNodeWithTag(RAFT_WEB_PANEL_MORE_BUTTON_TAG).performClick()
        onNodeWithText("Close page").assertIsDisplayed().performClick()

        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()

        assertEquals(listOf("switcher", "float", "forward_to_raft", "close_page", "close_at_root"), actions)
    }

    @Test
    fun topBarAlignsWithNavStackShowingQuickExitOnlyWhenWebHistoryExists() = runRobolectricComposeUiTest {
        var canGoBack by mutableStateOf(false)
        var inColumn by mutableStateOf(false)
        val callbacks = mutableListOf<String>()

        setContent {
            RaftDesignSystemTheme {
                RaftAppBrowserTopBar(
                    isRaftApp = true,
                    isOutboundChild = false,
                    currentUrl = "https://stamp.build/pulls/42",
                    appName = "Stamp",
                    appLogoUrl = null,
                    signedInAsName = "artin",
                    inColumn = inColumn,
                    canGoBack = canGoBack,
                    onBack = {
                        if (canGoBack) {
                            callbacks += "web_back"
                            canGoBack = false
                        } else {
                            callbacks += "exit_to_raft"
                        }
                    },
                    onExitToHost = { callbacks += "quick_exit_to_raft" },
                    onClosePage = { callbacks += "close_page" },
                    onReload = { callbacks += "reload" },
                    onShare = { callbacks += "share" },
                    onCopyLink = { callbacks += "copy" },
                    onOpenInBrowser = { callbacks += "open_browser" },
                )
            }
        }

        // At root page on phone: only ← is shown (no redundant × next to it); tapping ← returns to Raft.
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).assertIsDisplayed()
        onNodeWithTag(RAFT_APP_BROWSER_EXIT_NAV_TAG).assertDoesNotExist()
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()

        // Inside sub-page with web history: both ← (web back) and compact × (1-tap return to Raft) appear.
        runOnIdle { canGoBack = true }
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).assertIsDisplayed()
        onNodeWithTag(RAFT_APP_BROWSER_EXIT_NAV_TAG).assertIsDisplayed().performClick()
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()
        onNodeWithTag(RAFT_APP_BROWSER_EXIT_NAV_TAG).assertDoesNotExist()

        // In wide side column: ← stays hidden at root and appears when canGoBack, while trailing × exits column.
        runOnIdle {
            inColumn = true
            canGoBack = false
        }
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).assertDoesNotExist()
        onNodeWithTag(RAFT_APP_BROWSER_EXIT_NAV_TAG).assertDoesNotExist()
        onNodeWithContentDescription("Close").assertIsDisplayed().performClick()

        runOnIdle { canGoBack = true }
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).assertIsDisplayed().performClick()
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).assertDoesNotExist()

        assertEquals(
            listOf("exit_to_raft", "quick_exit_to_raft", "web_back", "quick_exit_to_raft", "web_back"),
            callbacks,
        )
    }

    @Test
    fun floatingPillSingleAndMultiPageAndSwitcherSheetActionsWork() = runRobolectricComposeUiTest {
        val tab1 =
            RaftAppBrowserTab(
                tabId = 1L,
                launchUrl = "https://stamp.build/pulls/1",
                currentUrl = "https://stamp.build/pulls/1",
                pageTitle = "PR #1",
                appEntryToken = "tok-1",
                scopeOrigin = "https://stamp.build",
                appName = "Stamp",
                isLive = true,
                lastUsedSeq = 2L,
            )
        val tab2 =
            RaftAppBrowserTab(
                tabId = 2L,
                launchUrl = "https://deck.example/board",
                currentUrl = "https://deck.example/board",
                pageTitle = "Sprint Board",
                appEntryToken = "tok-2",
                scopeOrigin = "https://deck.example",
                appName = "Deck",
                isLive = false,
                lastUsedSeq = 1L,
            )
        var tabs by mutableStateOf(listOf(tab1))
        var sheetOpen by mutableStateOf(false)
        val events = mutableListOf<String>()

        setContent {
            RaftDesignSystemTheme {
                Column(modifier = Modifier.fillMaxWidth()) {
                    RaftFloatingBrowserTabPill(
                        tabs = tabs,
                        onClick = {
                            if (tabs.size == 1) {
                                events += "resume:${tabs.first().tabId}"
                            } else {
                                sheetOpen = true
                            }
                        },
                    )
                    if (sheetOpen) {
                        RaftAppBrowserSwitcherSheet(
                            tabs = tabs,
                            activeTabId = null,
                            onSelectTab = { selected ->
                                events += "select:${selected.tabId}"
                                sheetOpen = false
                            },
                            onCloseTab = { id ->
                                events += "close:$id"
                                tabs = tabs.filterNot { it.tabId == id }
                            },
                            onCloseAll = {
                                events += "close_all"
                                tabs = emptyList()
                                sheetOpen = false
                            },
                            onDismiss = { sheetOpen = false },
                        )
                    }
                }
            }
        }

        // Single suspended page: no count badge, tap immediately resumes.
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).assertIsDisplayed()
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_COUNT_TAG, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).performClick()
        assertEquals(listOf("resume:1"), events)

        // Two suspended pages: count badge [2] visible, tap opens multi-page switcher sheet.
        runOnIdle { tabs = listOf(tab1, tab2) }
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_COUNT_TAG, useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("2", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).performClick()

        onNodeWithTag(RAFT_APP_BROWSER_SWITCHER_SHEET_TAG).assertIsDisplayed()
        onNodeWithText("PR #1").assertIsDisplayed()
        onNodeWithText("Sprint Board").assertIsDisplayed()
        onNodeWithText("Active").assertIsDisplayed()
        onNodeWithText("Hibernated").assertIsDisplayed()

        // Close individual page via per-row ×, then Close all.
        onNodeWithTag(raftAppBrowserSwitcherCloseTag(2L)).performClick()
        onNodeWithTag(RAFT_APP_BROWSER_SWITCHER_CLOSE_ALL_TAG).performClick()
        assertEquals(listOf("resume:1", "close:2", "close_all"), events)
    }

    @Test
    fun jsDialogHostHandlesAlertConfirmAndPromptSingleShot() = runRobolectricComposeUiTest {
        val state = RaftWebJsDialogState(initialVisible = true)
        val outcomes = mutableListOf<WebJsDialogResult>()

        setContent {
            RaftDesignSystemTheme {
                RaftWebJsDialogHost(state = state)
            }
        }

        // 1. alert() -> shows OK only, clicking OK settles with AlertDismissed once.
        runOnIdle {
            state.show(
                WebJsDialogRequest(
                    kind = WebJsDialogKind.Alert,
                    originUrl = "https://docs.example.com/guide",
                    message = "Changes saved",
                    onResult = { outcomes += it },
                ),
            )
        }
        onNodeWithTag(RAFT_WEB_JS_DIALOG_TAG).assertIsDisplayed()
        onNodeWithText("docs.example.com").assertIsDisplayed()
        onNodeWithText("Changes saved").assertIsDisplayed()
        onNodeWithTag(RAFT_WEB_JS_DIALOG_CANCEL_TAG).assertDoesNotExist()
        onNodeWithTag(RAFT_WEB_JS_DIALOG_OK_TAG).performClick()
        onNodeWithTag(RAFT_WEB_JS_DIALOG_TAG).assertDoesNotExist()

        // 2. confirm() -> clicking Cancel settles with Confirm(false).
        runOnIdle {
            state.show(
                WebJsDialogRequest(
                    kind = WebJsDialogKind.Confirm,
                    originUrl = "https://docs.example.com/guide",
                    message = "Delete draft?",
                    onResult = { outcomes += it },
                ),
            )
        }
        onNodeWithTag(RAFT_WEB_JS_DIALOG_CANCEL_TAG).assertIsDisplayed().performClick()
        onNodeWithTag(RAFT_WEB_JS_DIALOG_TAG).assertDoesNotExist()

        // 3. prompt() -> edits default value and confirms with updated text.
        runOnIdle {
            state.show(
                WebJsDialogRequest(
                    kind = WebJsDialogKind.Prompt,
                    originUrl = "https://docs.example.com/guide",
                    message = "Rename file",
                    defaultPromptText = "old.txt",
                    onResult = { outcomes += it },
                ),
            )
        }
        onNodeWithTag(RAFT_WEB_JS_DIALOG_INPUT_TAG).assertIsDisplayed().performTextReplacement("new.txt")
        onNodeWithTag(RAFT_WEB_JS_DIALOG_OK_TAG).performClick()
        onNodeWithTag(RAFT_WEB_JS_DIALOG_TAG).assertDoesNotExist()

        assertEquals(
            listOf(
                WebJsDialogResult.AlertDismissed,
                WebJsDialogResult.Confirm(false),
                WebJsDialogResult.Prompt("new.txt"),
            ),
            outcomes,
        )
    }

    @Test
    fun zeroDelayLoadingBarAndPlaceholderRenderImmediatelyOnInitialOpen() = runRobolectricComposeUiTest {
        var loading by mutableStateOf(true)
        var progress by mutableStateOf(0)
        var committed by mutableStateOf(false)
        mainClock.autoAdvance = false

        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalRaftSpinnerStillStep provides 0) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (
                            shouldShowRaftMobileWebPanelLoadingPlaceholder(
                                hasLaunchUrl = true,
                                hasVisualCommit = committed,
                                hasLoadError = false,
                                isSignInResolving = false,
                                hasDeclinedSignIn = false,
                                isLoading = loading,
                                progress = progress,
                            )
                        ) {
                            RaftMobileWebPanelLoadingPlaceholder()
                        }
                        RaftWebPageLoadingBar(
                            state =
                                raftWebPageLoadState(
                                    isLoading = loading,
                                    progress = progress,
                                    failed = false,
                                    loadGeneration = 0,
                                ),
                            appearDelayMillis = 0,
                        )
                    }
                }
            }
        }

        // Visible immediately on frame 0 without advancing 200ms, as a clean canvas backdrop with no duplicate center spinner.
        mainClock.advanceTimeByFrame()
        onNodeWithTag(RAFT_MOBILE_WEB_PANEL_LOADING_PLACEHOLDER_TAG).assertIsDisplayed()
        onNodeWithTag(RAFT_MOBILE_WEB_PANEL_LOADING_PLACEHOLDER_TAG, useUnmergedTree = true).onChildren().assertCountEquals(0)
        onNodeWithTag(RAFT_WEB_PAGE_LOADING_BAR_TAG).assertExists()

        // Once the initial document commits, placeholder disappears while top bar continues loading.
        committed = true
        progress = 40
        Snapshot.sendApplyNotifications()
        mainClock.advanceTimeByFrame()
        waitForIdle()
        onNodeWithTag(RAFT_MOBILE_WEB_PANEL_LOADING_PLACEHOLDER_TAG).assertDoesNotExist()
        onNodeWithTag(RAFT_WEB_PAGE_LOADING_BAR_TAG).assertExists()
    }

    @Test
    fun floatingPillOverlayStartsSubsequentDragFromLivePositionAndClampsAcrossLiveImeFrames() = runRobolectricComposeUiTest {
        val tab =
            RaftAppBrowserTab(
                tabId = 1L,
                launchUrl = "https://stamp.build/pulls/1",
                currentUrl = "https://stamp.build/pulls/1",
                pageTitle = "PR #1",
                appEntryToken = "tok-1",
                scopeOrigin = "https://stamp.build",
                appName = "Stamp",
                isLive = true,
                lastUsedSeq = 1L,
            )
        var pillFraction by mutableFloatStateOf(RAFT_FLOATING_PILL_DEFAULT_Y_FRACTION)
        var clicks = 0
        val hostIme = RaftHostImeInsets()

        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalRaftHostImeInsets provides hostIme) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        RaftFloatingBrowserTabPillOverlay(
                            tabs = listOf(tab),
                            pillYFraction = pillFraction,
                            onPillYFractionChange = { pillFraction = it },
                            onClick = { clicks += 1 },
                            topSafeArea = 44.dp,
                            bottomSafeArea = 34.dp,
                        )
                    }
                }
            }
        }

        val initialBounds = onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).getBoundsInRoot()
        val stepPx = 10f * density.density

        // 1st drag: move pill up by ~160dp.
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).performTouchInput {
            down(center)
            repeat(16) { moveBy(Offset(0f, -stepPx)) }
            up()
        }
        waitForIdle()
        val afterFirstDrag = onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).getBoundsInRoot()
        assertTrue(
            afterFirstDrag.top < initialBounds.top - 100.dp,
            "Expected 1st drag to move pill upward: before=${initialBounds.top}, after=${afterFirstDrag.top}",
        )

        // 2nd drag: must start from the new docked position (not jump back to the stale initial Y).
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(0f, -stepPx)) }
            up()
        }
        waitForIdle()
        val afterSecondDrag = onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).getBoundsInRoot()
        assertTrue(
            afterSecondDrag.top < afterFirstDrag.top - 30.dp,
            "Expected 2nd drag to continue upward from ${afterFirstDrag.top}, got ${afterSecondDrag.top}",
        )

        // Drag to bottom, then open live IME: placement-only layout must lift pill above keyboard.
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).performTouchInput {
            down(center)
            repeat(60) { moveBy(Offset(0f, stepPx)) }
            up()
        }
        waitForIdle()
        val atBottomNoIme = onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).getBoundsInRoot()

        runOnIdle { hostIme.imeBottomPx = (300f * density.density).roundToInt() }
        waitForIdle()
        val liftedAboveIme = onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).getBoundsInRoot()
        assertTrue(
            liftedAboveIme.bottom < atBottomNoIme.bottom - 200.dp,
            "Expected live IME inset to lift floating pill: noIme=${atBottomNoIme.bottom}, ime=${liftedAboveIme.bottom}",
        )

        // Clicking the pill after dragging + IME transitions still resumes cleanly.
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun floatingPillOverlayDragsHorizontallyAndDocksToLeftAndRightEdges() = runRobolectricComposeUiTest {
        val tab =
            RaftAppBrowserTab(
                tabId = 1L,
                launchUrl = "https://stamp.build/pulls/1",
                currentUrl = "https://stamp.build/pulls/1",
                pageTitle = "PR #1",
                appEntryToken = "tok-1",
                scopeOrigin = "https://stamp.build",
                appName = "Stamp",
                isLive = true,
                lastUsedSeq = 1L,
            )
        var pillFraction by mutableFloatStateOf(RAFT_FLOATING_PILL_DEFAULT_Y_FRACTION)
        var pillEdge by mutableStateOf(RaftFloatingPillEdge.Right)
        var clicks = 0

        setContent {
            RaftDesignSystemTheme {
                Box(modifier = Modifier.fillMaxSize().testTag("floating-pill-overlay-host")) {
                    RaftFloatingBrowserTabPillOverlay(
                        tabs = listOf(tab),
                        pillYFraction = pillFraction,
                        onPillYFractionChange = { pillFraction = it },
                        pillEdge = pillEdge,
                        onPillDockPositionChange = { edge, y ->
                            pillEdge = edge
                            pillFraction = y
                        },
                        onClick = { clicks += 1 },
                        topSafeArea = 44.dp,
                        bottomSafeArea = 34.dp,
                    )
                }
            }
        }

        val hostBounds = onNodeWithTag("floating-pill-overlay-host").getBoundsInRoot()
        val initialBounds = onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).getBoundsInRoot()
        assertTrue(
            abs(initialBounds.right.value - hostBounds.right.value) <= 2f,
            "Expected pill initially docked flush to right edge (${hostBounds.right}), got right=${initialBounds.right}",
        )

        val stepPx = 10f * density.density

        // Drag horizontally past viewport midpoint from Right to Left -> docks flush to physical left edge.
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).performTouchInput {
            down(center)
            repeat(30) { moveBy(Offset(-stepPx, 0f)) }
            up()
        }
        waitForIdle()
        assertEquals(RaftFloatingPillEdge.Left, pillEdge)
        val dockedLeft = onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).getBoundsInRoot()
        assertTrue(
            abs(dockedLeft.left.value - hostBounds.left.value) <= 2f,
            "Expected pill docked flush to left edge (${hostBounds.left}), got left=${dockedLeft.left}",
        )

        // Short pull rightward without crossing midpoint snaps back cleanly to Left edge.
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).performTouchInput {
            down(center)
            repeat(6) { moveBy(Offset(stepPx, 0f)) }
            up()
        }
        waitForIdle()
        assertEquals(RaftFloatingPillEdge.Left, pillEdge)
        val snappedBackLeft = onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).getBoundsInRoot()
        assertTrue(
            abs(snappedBackLeft.left.value - hostBounds.left.value) <= 2f,
            "Expected short rightward pull to snap back to left edge (${hostBounds.left}), got left=${snappedBackLeft.left}",
        )

        // Drag horizontally past viewport midpoint from Left back to Right -> docks flush to right edge.
        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).performTouchInput {
            down(center)
            repeat(30) { moveBy(Offset(stepPx, 0f)) }
            up()
        }
        waitForIdle()
        assertEquals(RaftFloatingPillEdge.Right, pillEdge)
        val dockedRight = onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).getBoundsInRoot()
        assertTrue(
            abs(dockedRight.right.value - hostBounds.right.value) <= 2f,
            "Expected pill docked flush back to right edge (${hostBounds.right}), got right=${dockedRight.right}",
        )

        onNodeWithTag(RAFT_FLOATING_TAB_PILL_TAG).performClick()
        assertEquals(1, clicks)
    }

    @Test
    fun raftAppTopBarHidesAppBrandingAndShowsDomainWhileOffOriginDuringOAuthRoundTrip() = runRobolectricComposeUiTest {
        var currentUrl by mutableStateOf("https://stamp.build/settings")
        var isOnAppOrigin by mutableStateOf(true)

        setContent {
            RaftDesignSystemTheme {
                RaftAppBrowserTopBar(
                    isRaftApp = true,
                    isOutboundChild = false,
                    currentUrl = currentUrl,
                    appName = "Stamp",
                    appLogoUrl = null,
                    signedInAsName = "artin",
                    isOnAppOrigin = isOnAppOrigin,
                    onBack = {},
                    onClosePage = {},
                    onReload = {},
                    onShare = {},
                    onCopyLink = {},
                    onOpenInBrowser = {},
                )
            }
        }

        // On Stamp's own origin: displays App identity and Raft sign-in badge.
        onNodeWithTag(RAFT_WEB_PANEL_APP_NAME_TAG).assertIsDisplayed()
        onNodeWithText("Stamp").assertIsDisplayed()
        onNodeWithTag(RAFT_WEB_PANEL_SIGNED_IN_LABEL_TAG).assertIsDisplayed()
        onNodeWithText("Signed in as artin").assertIsDisplayed()

        // Temporarily on github.com during OAuth round trip: hide Stamp branding, show actual domain only.
        runOnIdle {
            currentUrl = "https://github.com/login/oauth/authorize?client_id=stamp"
            isOnAppOrigin = false
        }
        onNodeWithTag(RAFT_WEB_PANEL_HOST_LABEL_TAG).assertIsDisplayed()
        onNodeWithText("github.com").assertIsDisplayed()
        onNodeWithTag(RAFT_WEB_PANEL_APP_NAME_TAG).assertDoesNotExist()
        onNodeWithText("Stamp").assertDoesNotExist()
        onNodeWithTag(RAFT_WEB_PANEL_SIGNED_IN_LABEL_TAG).assertDoesNotExist()
        onNodeWithText("Signed in as artin").assertDoesNotExist()

        // Returning to stamp.build callback restores Stamp branding & Signed in as badge.
        runOnIdle {
            currentUrl = "https://stamp.build/auth/github/callback?code=ok"
            isOnAppOrigin = true
        }
        onNodeWithTag(RAFT_WEB_PANEL_APP_NAME_TAG).assertIsDisplayed()
        onNodeWithText("Stamp").assertIsDisplayed()
        onNodeWithTag(RAFT_WEB_PANEL_SIGNED_IN_LABEL_TAG).assertIsDisplayed()
        onNodeWithText("Signed in as artin").assertIsDisplayed()
        onNodeWithText("github.com").assertDoesNotExist()
    }

    @Test
    fun browserSignInSheetNamesSignInStepForNamedAndUnnamedApps() = runRobolectricComposeUiTest {
        var sheetState by mutableStateOf(
            RaftBrowserSignInSheetState(
                requestId = "req-sign-in-1",
                appName = "Stamp",
                logoUrl = null,
                description = "Code reviews for Raft agents",
                returnHost = "stamp.build",
                signedInAsLabel = "artin",
                scopes = listOf("openid", "profile"),
                mode = RaftBrowserSignInSheetMode.AccountReady(),
            ),
        )

        setContent {
            RaftBrowserSignInSheetHost(
                sheet = sheetState,
                stepUpState = null,
                onStepUpIntent = {},
                appForeground = true,
                onSelectServer = {},
                onApprove = {},
                onCancel = {},
                onOpenInBrowser = {},
            )
        }

        waitForIdle()
        onNodeWithTag(RAFT_BROWSER_SIGN_IN_APPROVE_BUTTON_TAG).assertIsDisplayed()
        onNodeWithText("Sign in to Stamp").assertIsDisplayed()
        onNodeWithText("Continue").assertDoesNotExist()

        runOnIdle { sheetState = sheetState.copy(requestId = "req-sign-in-2", appName = null) }
        waitForIdle()
        onNodeWithText("Sign in to the app").assertIsDisplayed()
    }

    @Test
    fun leavePageDialogAndJsDialogBeforeUnloadRenderLocalizedCopyAndSettle() = runRobolectricComposeUiTest {
        val state = RaftWebJsDialogState(initialVisible = true)
        val outcomes = mutableListOf<WebJsDialogResult>()

        setContent {
            RaftDesignSystemTheme {
                RaftWebJsDialogHost(state = state)
            }
        }

        // BeforeUnload ignores untrusted page message and displays Raft's Leave/Stay wording.
        runOnIdle {
            state.show(
                WebJsDialogRequest(
                    kind = WebJsDialogKind.BeforeUnload,
                    originUrl = "https://vault.example.com/keys/new",
                    message = "Spoofed custom prompt text",
                    onResult = { outcomes += it },
                ),
            )
        }
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertIsDisplayed()
        onNodeWithText("Leave this page?").assertIsDisplayed()
        onNodeWithText("Changes you made may not be saved.").assertIsDisplayed()
        onNodeWithText("Spoofed custom prompt text").assertDoesNotExist()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_STAY_TAG).assertIsDisplayed().performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()

        runOnIdle {
            state.show(
                WebJsDialogRequest(
                    kind = WebJsDialogKind.BeforeUnload,
                    originUrl = "https://vault.example.com/keys/new",
                    message = null,
                    onResult = { outcomes += it },
                ),
            )
        }
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_LEAVE_TAG).assertIsDisplayed().performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()

        assertEquals(
            listOf<WebJsDialogResult>(
                WebJsDialogResult.Confirm(false),
                WebJsDialogResult.Confirm(true),
            ),
            outcomes,
        )
    }

    @Test
    fun webPanelCloseControlsRunBeforeUnloadCheckPromptStayLeaveAndFailOpenOnTimeout() = runRobolectricComposeUiTest {
        var canGoBack by mutableStateOf(false)
        var pageMode by mutableStateOf("dirty")
        var closeCount = 0
        var webBackCount = 0
        var checkCount = 0

        setContent {
            RaftDesignSystemTheme {
                val scope = rememberCoroutineScope()
                val coordinator =
                    remember(scope) {
                        RaftMobileWebPanelBeforeUnloadCoordinator(
                            scope = scope,
                            timeoutMs = WEB_BEFORE_UNLOAD_TIMEOUT_MS,
                            dispatchCheck = { check: WebBeforeUnloadCheck ->
                                checkCount += 1
                                when (pageMode) {
                                    "dirty" -> {
                                        check.settle(true)
                                        true
                                    }
                                    "clean" -> {
                                        check.settle(false)
                                        true
                                    }
                                    "hang" -> true
                                    else -> false
                                }
                            },
                            onCloseConfirmed = { closeCount += 1 },
                        )
                    }
                fun requestClose() = coordinator.requestClose(canCheck = true)
                fun handleBack() {
                    if (coordinator.isBusyOrPrompting) return
                    when (resolveRaftAppBrowserBackAction(canGoBack = canGoBack, isOutboundChild = false)) {
                        RaftAppBrowserBackAction.WebGoBack -> webBackCount += 1
                        RaftAppBrowserBackAction.PopOutboundChild,
                        RaftAppBrowserBackAction.CloseAppPage -> requestClose()
                    }
                }
                RaftAppBrowserTopBar(
                    isRaftApp = true,
                    isOutboundChild = false,
                    currentUrl = "https://vault.example.com/keys/new",
                    appName = "Vault",
                    appLogoUrl = null,
                    signedInAsName = "artin",
                    canGoBack = canGoBack,
                    onBack = ::handleBack,
                    onExitToHost = ::requestClose,
                    onClosePage = ::requestClose,
                    onReload = {},
                    onShare = {},
                    onCopyLink = {},
                    onOpenInBrowser = {},
                )
                if (coordinator.isConfirmingLeave) {
                    RaftWebLeavePageDialog(
                        onStay = { coordinator.stay() },
                        onLeave = { coordinator.confirmLeave() },
                    )
                }
            }
        }

        // 1) Root page (canGoBack == false) dirty -> tapping ← prompts Leave/Stay; Stay keeps open.
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertIsDisplayed()
        assertEquals(0, closeCount)
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_STAY_TAG).performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()
        assertEquals(0, closeCount)

        // 2) Tapping ← again and choosing Leave closes once.
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_LEAVE_TAG).performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()
        assertEquals(1, closeCount)

        // 3) Deep page (canGoBack == true): ← goes back in web history without beforeunload close prompt,
        //    whereas compact × and ⋮ -> Close page both prompt Leave/Stay.
        runOnIdle { canGoBack = true }
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()
        assertEquals(1, webBackCount)
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()

        onNodeWithTag(RAFT_APP_BROWSER_EXIT_NAV_TAG).performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertIsDisplayed()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_LEAVE_TAG).performClick()
        assertEquals(2, closeCount)

        onNodeWithTag(RAFT_WEB_PANEL_MORE_BUTTON_TAG).performClick()
        onNodeWithText("Close page").performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertIsDisplayed()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_LEAVE_TAG).performClick()
        assertEquals(3, closeCount)

        // 4) Clean page closes immediately without showing a dialog.
        runOnIdle {
            canGoBack = false
            pageMode = "clean"
        }
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()
        assertEquals(4, closeCount)

        // 5) Unresponsive page fails open after 250ms and closes automatically without trapping user.
        runOnIdle { pageMode = "hang" }
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()
        assertEquals(4, closeCount)
        mainClock.advanceTimeBy(WEB_BEFORE_UNLOAD_TIMEOUT_MS + 50L)
        waitForIdle()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()
        assertEquals(5, closeCount)
        assertEquals(6, checkCount)
    }

    @Test
    fun iosBackSwipeAtRootAndWideColumnCloseTriggerBeforeUnloadGuard() = runRobolectricComposeUiTest {
        val regions = RaftBackSwipeRegions()
        var inColumn by mutableStateOf(false)
        var canGoBack by mutableStateOf(false)
        var canCheck by mutableStateOf(true)
        var closeCount = 0

        setContent {
            RaftDesignSystemTheme {
                CompositionLocalProvider(LocalRaftBackSwipeRegions provides regions) {
                    val scope = rememberCoroutineScope()
                    val coordinator =
                        remember(scope) {
                            RaftMobileWebPanelBeforeUnloadCoordinator(
                                scope = scope,
                                timeoutMs = WEB_BEFORE_UNLOAD_TIMEOUT_MS,
                                dispatchCheck = { check ->
                                    check.settle(true)
                                    true
                                },
                                onCloseConfirmed = { closeCount += 1 },
                            )
                        }
                    fun requestClose() = coordinator.requestClose(canCheck = canCheck)
                    fun handleBack() {
                        if (coordinator.isBusyOrPrompting) return
                        when (resolveRaftAppBrowserBackAction(canGoBack = canGoBack, isOutboundChild = false)) {
                            RaftAppBrowserBackAction.WebGoBack -> Unit
                            RaftAppBrowserBackAction.PopOutboundChild,
                            RaftAppBrowserBackAction.CloseAppPage -> requestClose()
                        }
                    }
                    RaftTakeBackSwipe(
                        enabled =
                            raftMobileWebPanelTakesBackSwipe(
                                inColumn = inColumn,
                                pageVisible = true,
                                canGoBack = canGoBack,
                                canCheckBeforeUnload = canCheck,
                            ),
                    ) {
                        handleBack()
                    }
                    RaftAppBrowserTopBar(
                        isRaftApp = true,
                        isOutboundChild = false,
                        currentUrl = "https://vault.example.com/keys/new",
                        appName = "Vault",
                        appLogoUrl = null,
                        signedInAsName = "artin",
                        inColumn = inColumn,
                        canGoBack = canGoBack,
                        onBack = { handleBack() },
                        onExitToHost = { requestClose() },
                        onClosePage = { requestClose() },
                        onReload = {},
                        onShare = {},
                        onCopyLink = {},
                        onOpenInBrowser = {},
                    )
                    if (coordinator.isConfirmingLeave) {
                        RaftWebLeavePageDialog(
                            onStay = { coordinator.stay() },
                            onLeave = { coordinator.confirmLeave() },
                        )
                    }
                }
            }
        }
        waitForIdle()

        // 1) Root committed stack page takes iOS back-swipe and prompts Leave/Stay instead of popping silently.
        assertTrue(regions.takeBackSwipe())
        waitForIdle()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertIsDisplayed()
        assertEquals(0, closeCount)
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_STAY_TAG).performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()

        // 2) With web history (canGoBack == true), RaftTakeBackSwipe releases so WKWebView handles swipe.
        runOnIdle { canGoBack = true }
        waitForIdle()
        assertFalse(regions.takeBackSwipe())

        // 3) Uncommitted root page (canCheck == false) releases to native interactive pop.
        runOnIdle {
            canGoBack = false
            canCheck = false
        }
        waitForIdle()
        assertFalse(regions.takeBackSwipe())

        // 4) Wide side-column (inColumn == true) never takes back-swipe, and trailing × runs beforeunload.
        runOnIdle {
            inColumn = true
            canCheck = true
        }
        waitForIdle()
        assertFalse(regions.takeBackSwipe())
        onNodeWithContentDescription("Close").assertIsDisplayed().performClick()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertIsDisplayed()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_LEAVE_TAG).performClick()
        assertEquals(1, closeCount)
    }

    private fun openTestBrowserTab(
        coordinator: RaftMobileWebPanelCoordinator,
        index: Int,
        accountId: String = "acct-1",
        serverId: String = "srv-1",
        envKey: String = "https://app.raft.build|https://api.raft.build/api",
    ): RaftAppBrowserTab =
        coordinator.openOrActivateApp(
            launchUrl = "https://app$index.example/home",
            appEntryToken = "tok-$index",
            request =
                RaftAppEntryRequest(
                    scopeOrigin = "https://app$index.example",
                    appName = "App $index",
                    preferredServerId = serverId,
                ),
            accountId = accountId,
            serverId = serverId,
            environmentKey = envKey,
        ).tab

    @Test
    fun inAppBrowserExplicitClosePathsInvokeClosePageExactlyOnce() = runRobolectricComposeUiTest {
        // Case 1: explicit onClose (plus duplicate async callback) closes tab & invokes closePage once.
        val coordinator1 = RaftMobileWebPanelCoordinator(releaseEntryToken = { _, _ -> }, evictKeepAlive = {})
        val floating1 = RaftFloatingWindowCoordinator(webPanelCoordinator = coordinator1, evictArtifactKeepAlive = { _, _ -> })
        val tab1 = openTestBrowserTab(coordinator1, 1)
        var closeCount1 = 0
        var capturedOnClose1: (() -> Unit)? = null

        var scenario by mutableStateOf(1)

        // Case 2: onCloseTab on 2 tabs -> closing first switches without closing page; closing last closes once.
        val coordinator2 = RaftMobileWebPanelCoordinator(releaseEntryToken = { _, _ -> }, evictKeepAlive = {})
        val floating2 = RaftFloatingWindowCoordinator(webPanelCoordinator = coordinator2, evictArtifactKeepAlive = { _, _ -> })
        val tab2a = openTestBrowserTab(coordinator2, 1)
        val tab2b = openTestBrowserTab(coordinator2, 2)
        var closeCount2 = 0

        // Case 3: onCloseAll removes all tabs & invokes closePage once.
        val coordinator3 = RaftMobileWebPanelCoordinator(releaseEntryToken = { _, _ -> }, evictKeepAlive = {})
        val floating3 = RaftFloatingWindowCoordinator(webPanelCoordinator = coordinator3, evictArtifactKeepAlive = { _, _ -> })
        val tab3a = openTestBrowserTab(coordinator3, 1)
        openTestBrowserTab(coordinator3, 2)
        var closeCount3 = 0

        // Case 4: onSuspend (Float window) followed by external removal while still composed invokes closePage once.
        val coordinator4 = RaftMobileWebPanelCoordinator(releaseEntryToken = { _, _ -> }, evictKeepAlive = {})
        val floating4 = RaftFloatingWindowCoordinator(webPanelCoordinator = coordinator4, evictArtifactKeepAlive = { _, _ -> })
        val tab4 = openTestBrowserTab(coordinator4, 1)
        var closeCount4 = 0
        var capturedOnSuspend4: (() -> Unit)? = null

        setContent {
            when (scenario) {
                1 ->
                    RaftInAppBrowserPageHost(
                        pagerId = "pager-close-1",
                        initialUrl = tab1.launchUrl,
                        initialAppEntryToken = tab1.appEntryToken,
                        initialTabId = tab1.tabId,
                        isOutboundChild = false,
                        inColumn = false,
                        topSafeArea = 0.dp,
                        coordinator = coordinator1,
                        floatingWindowCoordinator = floating1,
                        onClosePage = { closeCount1 += 1 },
                        evictKeepAlive = {},
                    ) { slot ->
                        capturedOnClose1 = slot.onClose
                        RaftAppBrowserTopBar(
                            isRaftApp = true,
                            isOutboundChild = false,
                            currentUrl = slot.launchUrl.orEmpty(),
                            appName = slot.fallbackAppName,
                            appLogoUrl = null,
                            signedInAsName = null,
                            onBack = slot.onClose,
                            onClosePage = slot.onClose,
                            onReload = {},
                            onShare = {},
                            onCopyLink = {},
                            onOpenInBrowser = null,
                        )
                    }
                2 ->
                    RaftInAppBrowserPageHost(
                        pagerId = "pager-close-2",
                        initialUrl = tab2a.launchUrl,
                        initialAppEntryToken = tab2a.appEntryToken,
                        initialTabId = tab2a.tabId,
                        isOutboundChild = false,
                        inColumn = false,
                        topSafeArea = 0.dp,
                        coordinator = coordinator2,
                        floatingWindowCoordinator = floating2,
                        onClosePage = { closeCount2 += 1 },
                        evictKeepAlive = {},
                    ) { slot ->
                        RaftAppBrowserTopBar(
                            isRaftApp = true,
                            isOutboundChild = false,
                            currentUrl = slot.launchUrl.orEmpty(),
                            appName = slot.fallbackAppName,
                            appLogoUrl = null,
                            signedInAsName = null,
                            openTabCount = slot.openTabCount,
                            onOpenSwitcher = slot.onOpenSwitcher,
                            onBack = slot.onClose,
                            onClosePage = slot.onClose,
                            onReload = {},
                            onShare = {},
                            onCopyLink = {},
                            onOpenInBrowser = null,
                        )
                    }
                3 ->
                    RaftInAppBrowserPageHost(
                        pagerId = "pager-close-3",
                        initialUrl = tab3a.launchUrl,
                        initialAppEntryToken = tab3a.appEntryToken,
                        initialTabId = tab3a.tabId,
                        isOutboundChild = false,
                        inColumn = false,
                        topSafeArea = 0.dp,
                        coordinator = coordinator3,
                        floatingWindowCoordinator = floating3,
                        onClosePage = { closeCount3 += 1 },
                        evictKeepAlive = {},
                    ) { slot ->
                        RaftAppBrowserTopBar(
                            isRaftApp = true,
                            isOutboundChild = false,
                            currentUrl = slot.launchUrl.orEmpty(),
                            appName = slot.fallbackAppName,
                            appLogoUrl = null,
                            signedInAsName = null,
                            openTabCount = slot.openTabCount,
                            onOpenSwitcher = slot.onOpenSwitcher,
                            onBack = slot.onClose,
                            onClosePage = slot.onClose,
                            onReload = {},
                            onShare = {},
                            onCopyLink = {},
                            onOpenInBrowser = null,
                        )
                    }
                4 ->
                    RaftInAppBrowserPageHost(
                        pagerId = "pager-close-4",
                        initialUrl = tab4.launchUrl,
                        initialAppEntryToken = tab4.appEntryToken,
                        initialTabId = tab4.tabId,
                        isOutboundChild = false,
                        inColumn = false,
                        topSafeArea = 0.dp,
                        coordinator = coordinator4,
                        floatingWindowCoordinator = floating4,
                        onClosePage = { closeCount4 += 1 },
                        evictKeepAlive = {},
                    ) { slot ->
                        capturedOnSuspend4 = slot.onSuspend
                        Box(modifier = slot.modifier)
                    }
            }
        }

        // 1) Explicit onClose: tapping ← removes tab, recomposes with activeTab == null, and calls closePage ONCE.
        waitForIdle()
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()
        waitForIdle()
        assertEquals(1, closeCount1)
        assertTrue(coordinator1.state.value.tabs.isEmpty())
        // Duplicate async onClose invocation must remain a no-op.
        runOnIdle { capturedOnClose1?.invoke() }
        waitForIdle()
        assertEquals(1, closeCount1)

        // 2) Switcher onCloseTab: closing current of 2 tabs switches cleanly (0 closes); closing last tab closes ONCE.
        runOnIdle { scenario = 2 }
        waitForIdle()
        onNodeWithTag(RAFT_APP_BROWSER_SWITCHER_BUTTON_TAG).performClick()
        waitForIdle()
        onNodeWithTag(raftAppBrowserSwitcherCloseTag(tab2a.tabId)).performClick()
        waitForIdle()
        assertEquals(0, closeCount2)
        assertEquals(listOf(tab2b.tabId), coordinator2.state.value.tabs.map { it.tabId })
        onNodeWithTag(raftAppBrowserSwitcherCloseTag(tab2b.tabId)).performClick()
        waitForIdle()
        assertEquals(1, closeCount2)
        assertTrue(coordinator2.state.value.tabs.isEmpty())

        // 3) Switcher onCloseAll: clears all tabs and calls closePage ONCE.
        runOnIdle { scenario = 3 }
        waitForIdle()
        onNodeWithTag(RAFT_APP_BROWSER_SWITCHER_BUTTON_TAG).performClick()
        waitForIdle()
        onNodeWithTag(RAFT_APP_BROWSER_SWITCHER_CLOSE_ALL_TAG).performClick()
        waitForIdle()
        assertEquals(1, closeCount3)
        assertTrue(coordinator3.state.value.tabs.isEmpty())

        // 4) Explicit onSuspend (Float window) + external removal while still mounted -> closePage called ONCE.
        runOnIdle { scenario = 4 }
        waitForIdle()
        runOnIdle { assertNotNull(capturedOnSuspend4).invoke() }
        waitForIdle()
        assertEquals(1, closeCount4)
        runOnIdle { coordinator4.closeAll() }
        waitForIdle()
        assertEquals(1, closeCount4)
    }

    @Test
    fun inAppBrowserExternalTabRemovalAutoClosesPageOnce() = runRobolectricComposeUiTest {
        val logoutCoordinator = RaftMobileWebPanelCoordinator(releaseEntryToken = { _, _ -> }, evictKeepAlive = {})
        val logoutFloating = RaftFloatingWindowCoordinator(webPanelCoordinator = logoutCoordinator, evictArtifactKeepAlive = { _, _ -> })
        val logoutTab = openTestBrowserTab(logoutCoordinator, 1, accountId = "acct-1", serverId = "srv-1")
        var logoutCloseCount = 0

        val droppedCoordinator = RaftMobileWebPanelCoordinator(releaseEntryToken = { _, _ -> }, evictKeepAlive = {})
        val droppedFloating = RaftFloatingWindowCoordinator(webPanelCoordinator = droppedCoordinator, evictArtifactKeepAlive = { _, _ -> })
        val droppedTab = openTestBrowserTab(droppedCoordinator, 2, accountId = "acct-1", serverId = "srv-1")
        var droppedCloseCount = 0

        var scenario by mutableStateOf(1)

        setContent {
            when (scenario) {
                1 ->
                    RaftInAppBrowserPageHost(
                        pagerId = "pager-ext-logout",
                        initialUrl = logoutTab.launchUrl,
                        initialAppEntryToken = logoutTab.appEntryToken,
                        initialTabId = logoutTab.tabId,
                        isOutboundChild = false,
                        inColumn = false,
                        topSafeArea = 0.dp,
                        coordinator = logoutCoordinator,
                        floatingWindowCoordinator = logoutFloating,
                        onClosePage = { logoutCloseCount += 1 },
                        evictKeepAlive = {},
                    ) { slot ->
                        Box(modifier = slot.modifier)
                    }
                2 ->
                    RaftInAppBrowserPageHost(
                        pagerId = "pager-ext-drop",
                        initialUrl = droppedTab.launchUrl,
                        initialAppEntryToken = droppedTab.appEntryToken,
                        initialTabId = droppedTab.tabId,
                        isOutboundChild = false,
                        inColumn = false,
                        topSafeArea = 0.dp,
                        coordinator = droppedCoordinator,
                        floatingWindowCoordinator = droppedFloating,
                        onClosePage = { droppedCloseCount += 1 },
                        evictKeepAlive = {},
                    ) { slot ->
                        Box(modifier = slot.modifier)
                    }
            }
        }

        // External removal via logout/server switch while explicitlyClosed == false closes page once.
        waitForIdle()
        assertEquals(0, logoutCloseCount)
        runOnIdle {
            logoutCoordinator.onSessionContextChanged(accountId = null, serverId = null, environmentKey = null)
        }
        waitForIdle()
        assertEquals(1, logoutCloseCount)

        // External removal via dropped rail app while explicitlyClosed == false closes page once.
        runOnIdle { scenario = 2 }
        waitForIdle()
        assertEquals(0, droppedCloseCount)
        runOnIdle {
            droppedCoordinator.closeByDroppedRailApp(origin = droppedTab.scopeOrigin, appName = droppedTab.appName)
        }
        waitForIdle()
        assertEquals(1, droppedCloseCount)
    }

    @Test
    fun inAppBrowserRootBackAndBeforeUnloadLeaveClosePageExactlyOnce() = runRobolectricComposeUiTest {
        val guardedCoordinator = RaftMobileWebPanelCoordinator(releaseEntryToken = { _, _ -> }, evictKeepAlive = {})
        val guardedFloating = RaftFloatingWindowCoordinator(webPanelCoordinator = guardedCoordinator, evictArtifactKeepAlive = { _, _ -> })
        val guardedTab = openTestBrowserTab(guardedCoordinator, 1)
        var guardedCloseCount = 0
        var guardedCheckCount = 0

        val unguardedCoordinator = RaftMobileWebPanelCoordinator(releaseEntryToken = { _, _ -> }, evictKeepAlive = {})
        val unguardedFloating = RaftFloatingWindowCoordinator(webPanelCoordinator = unguardedCoordinator, evictArtifactKeepAlive = { _, _ -> })
        val unguardedTab = openTestBrowserTab(unguardedCoordinator, 2)
        var unguardedCloseCount = 0
        var unguardedCheckCount = 0

        var scenario by mutableStateOf(1)
        var backDispatcher: OnBackPressedDispatcher? = null

        setContent {
            backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
            key(scenario) {
                val activeCoord = if (scenario == 1) guardedCoordinator else unguardedCoordinator
                val activeFloating = if (scenario == 1) guardedFloating else unguardedFloating
                val activeTab = if (scenario == 1) guardedTab else unguardedTab
                val canCheckGuard = scenario == 1

                RaftInAppBrowserPageHost(
                    pagerId = "pager-back-guard-$scenario",
                    initialUrl = activeTab.launchUrl,
                    initialAppEntryToken = activeTab.appEntryToken,
                    initialTabId = activeTab.tabId,
                    isOutboundChild = false,
                    inColumn = false,
                    topSafeArea = 0.dp,
                    coordinator = activeCoord,
                    floatingWindowCoordinator = activeFloating,
                    onClosePage = {
                        if (scenario == 1) guardedCloseCount += 1 else unguardedCloseCount += 1
                    },
                    evictKeepAlive = {},
                ) { slot ->
                    val scope = rememberCoroutineScope()
                    val latestOnClose by rememberUpdatedState(slot.onClose)
                    val beforeUnload =
                        remember(slot.sessionKey, scope) {
                            RaftMobileWebPanelBeforeUnloadCoordinator(
                                scope = scope,
                                timeoutMs = WEB_BEFORE_UNLOAD_TIMEOUT_MS,
                                dispatchCheck = { check ->
                                    if (scenario == 1) guardedCheckCount += 1 else unguardedCheckCount += 1
                                    check.settle(true)
                                    true
                                },
                                onCloseConfirmed = { latestOnClose() },
                            )
                        }
                    fun requestGuardedClose() {
                        if (slot.closing) return
                        beforeUnload.requestClose(canCheck = canCheckGuard)
                    }
                    fun handleNavigateBack() {
                        if (beforeUnload.isBusyOrPrompting) return
                        when (resolveRaftAppBrowserBackAction(canGoBack = false, isOutboundChild = slot.isOutboundChild)) {
                            RaftAppBrowserBackAction.WebGoBack -> Unit
                            RaftAppBrowserBackAction.PopOutboundChild,
                            RaftAppBrowserBackAction.CloseAppPage -> requestGuardedClose()
                        }
                    }
                    RaftBackHandler(
                        enabled = !slot.inColumn,
                        label = "test_in_app_browser_back_$scenario",
                        blocksBackSwipe = false,
                        onBack = { handleNavigateBack() },
                    )
                    RaftAppBrowserTopBar(
                        isRaftApp = true,
                        isOutboundChild = false,
                        currentUrl = slot.launchUrl.orEmpty(),
                        appName = slot.fallbackAppName,
                        appLogoUrl = null,
                        signedInAsName = null,
                        canGoBack = false,
                        onBack = ::handleNavigateBack,
                        onClosePage = ::requestGuardedClose,
                        onReload = {},
                        onShare = {},
                        onCopyLink = {},
                        onOpenInBrowser = null,
                    )
                    if (beforeUnload.isConfirmingLeave) {
                        RaftWebLeavePageDialog(
                            onStay = { beforeUnload.stay() },
                            onLeave = { beforeUnload.confirmLeave() },
                        )
                    }
                }
            }
        }

        // 1) Root page (canGoBack == false) with active beforeunload guard:
        //    tapping ← prompts Leave/Stay; Stay keeps page open and closePageCount == 0.
        waitForIdle()
        onNodeWithTag(RAFT_APP_BROWSER_BACK_NAV_TAG).performClick()
        waitForIdle()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertIsDisplayed()
        assertEquals(0, guardedCloseCount)
        assertEquals(1, guardedCheckCount)
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_STAY_TAG).performClick()
        waitForIdle()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()
        assertEquals(0, guardedCloseCount)

        // 2) Android system Back at root with active beforeunload guard also prompts Leave/Stay;
        //    confirming Leave removes tab and calls closePage strictly ONCE (no double pop).
        runOnIdle { assertNotNull(backDispatcher).onBackPressed() }
        waitForIdle()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertIsDisplayed()
        assertEquals(0, guardedCloseCount)
        assertEquals(2, guardedCheckCount)
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_LEAVE_TAG).performClick()
        waitForIdle()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()
        assertEquals(1, guardedCloseCount)
        assertTrue(guardedCoordinator.state.value.tabs.isEmpty())

        // 3) Root page (canGoBack == false) with inactive beforeunload guard (canCheck == false):
        //    Android system Back skips beforeunload JS check and closes immediately ONCE.
        runOnIdle { scenario = 2 }
        waitForIdle()
        runOnIdle { assertNotNull(backDispatcher).onBackPressed() }
        waitForIdle()
        onNodeWithTag(RAFT_WEB_LEAVE_PAGE_DIALOG_TAG).assertDoesNotExist()
        assertEquals(0, unguardedCheckCount)
        assertEquals(1, unguardedCloseCount)
        assertTrue(unguardedCoordinator.state.value.tabs.isEmpty())
    }
}
