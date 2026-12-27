package build.raft.app.nav

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedDispatcher
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import build.raft.app.AUTH_ABOUT_PAGE
import build.raft.app.RAFT_FILE_PREVIEW_PAGE
import build.raft.app.RaftBackHandler
import build.raft.app.RobolectricComposeActivityRule
import build.raft.app.cmp.host.BridgeWireHostCapabilities
import build.raft.app.cmp.host.HostBridgeTransport
import build.raft.app.cmp.host.LocalRaftHost
import build.raft.app.cmp.host.RaftCmpHost
import build.raft.app.cmp.host.RaftCmpNavigator
import build.raft.app.compat.ui.LocalRaftPageActive
import build.raft.app.compat.ui.LocalRaftPageShown
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.runRobolectricComposeUiTest
import build.raft.app.settings.RAFT_APP_SHELL_PAGE
import build.raft.app.settings.SETTINGS_ACCOUNT_PAGE
import build.raft.app.shell.LocalRaftNativeNavBar
import build.raft.app.shell.LocalRaftNativeNavBarScript
import build.raft.app.shell.RaftNativeNavBarBridge
import build.raft.designsystem.components.LocalRaftToastAvoidanceActive
import build.raft.designsystem.components.raftClickable
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Robolectric Compose UI verification for PR 6 (#proj-mobile:#774):
 * - Wide [RaftMobilePageStackDisplay] and [RaftPageStackDisplay] render [RAFT_FILE_PREVIEW_PAGE]
 *   (`DialogLightbox`) through [RaftOverlaySceneStrategy] over the live underlying workspace
 *   without collapsing or unmounting it, pause underlying `LocalRaftPageActive` /
 *   `LocalRaftToastAvoidanceActive`, clear semantics on the scrim-covered workspace, and restore
 *   active state & preserved workspace state cleanly when dismissed by Back, Close (`×`), or scrim.
 * - Narrow screens keep standard full-window presentation without the lightbox scrim.
 * - Pushing a non-`DialogLightbox` page above an open Lightbox switches cleanly to full-window and
 *   restores the Lightbox on pop.
 * - Embedded iPad wide panes on [RaftPaneNavDisplay] isolate [LocalRaftNativeNavBar] and
 *   [LocalRaftNativeNavBarScript] so pane headers never overwrite the outer shell's `UINavigationBar`.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
class RaftOverlaySceneLightboxUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private class WorkspaceProbe {
        var created = 0
        var disposed = 0
        var size = IntSize.Zero
        var active = false
        var shown = false
        var toastAvoid = false
        var lifecycle: Lifecycle.State? = null
        var backs = 0
        var clicks = 0
    }

    private class LightboxProbe {
        var active = false
        var toastAvoid = false
        var context: RaftPaneContext? = null
        var inPageBackEnabled by mutableStateOf(false)
        var inPageBacks = 0
    }

    @Composable
    private fun WorkspaceFixture(
        probe: WorkspaceProbe,
        tag: String = "workspace",
    ) {
        val token = remember { ++probe.created }
        var localClicks by remember { mutableIntStateOf(0) }
        DisposableEffect(Unit) { onDispose { probe.disposed++ } }
        val active = LocalRaftPageActive.current
        val shown = LocalRaftPageShown.current
        val toastAvoid = LocalRaftToastAvoidanceActive.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value
        SideEffect {
            probe.active = active
            probe.shown = shown
            probe.toastAvoid = toastAvoid
            probe.lifecycle = lifecycle
            probe.clicks = localClicks
        }
        RaftBackHandler(enabled = true, label = "fixture_workspace_back") { probe.backs++ }
        Column(
            Modifier
                .fillMaxSize()
                .onSizeChanged { probe.size = it }
                .testTag(tag),
        ) {
            BasicText(
                text = "token:$token clicks:$localClicks",
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("workspace-bump")
                        .raftClickable(onClick = { localClicks++ }),
            )
            BasicText("state:$token:$localClicks", Modifier.testTag("workspace-state:$token:$localClicks"))
        }
    }

    @Composable
    private fun LightboxFixture(probe: LightboxProbe) {
        val active = LocalRaftPageActive.current
        val toastAvoid = LocalRaftToastAvoidanceActive.current
        val context = raftEffectivePaneContext()
        SideEffect {
            probe.active = active
            probe.toastAvoid = toastAvoid
            probe.context = context
        }
        RaftBackHandler(enabled = probe.inPageBackEnabled, label = "fixture_lightbox_edit_step") {
            probe.inPageBacks++
            probe.inPageBackEnabled = false
        }
        Column(Modifier.fillMaxSize().testTag("lightbox-page")) {
            BasicText("File preview")
            context.resolveCloseAction()?.let { close ->
                BasicText(
                    text = "Close",
                    modifier = Modifier.testTag("lightbox-close").raftClickable(onClick = close),
                )
            }
        }
    }

    @Test
    fun wideMobileStackOverlaysFilePreviewOverLiveWorkspaceAndRestoresOnBack() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val workspace = WorkspaceProbe()
            val lightbox = LightboxProbe()
            var dispatcher: OnBackPressedDispatcher? = null

            setContent {
                dispatcher = LocalContext.current.componentActivity().onBackPressedDispatcher
                RaftDesignSystemTheme {
                    RaftMobilePageStackDisplay(stack, isWide = true) { page ->
                        when (page.args.pageName) {
                            RAFT_APP_SHELL_PAGE -> WorkspaceFixture(workspace)
                            RAFT_FILE_PREVIEW_PAGE -> LightboxFixture(lightbox)
                            else -> Box(Modifier.fillMaxSize().testTag(page.args.pageName))
                        }
                    }
                }
            }
            waitForIdle()

            // Bump workspace state before opening the lightbox.
            onNodeWithTag("workspace-bump").performClick()
            waitForIdle()
            assertEquals(1, workspace.created)
            assertEquals(1, workspace.clicks)
            assertTrue(workspace.active)
            assertTrue(workspace.toastAvoid)
            assertTrue(workspace.size.width > 0 && workspace.size.height > 0)

            // Push compose_file_preview -> renders in RaftOverlayScene over the live workspace.
            runOnIdle { stack.open(RAFT_FILE_PREVIEW_PAGE, JsonObject(emptyMap()), from = stack.pages.last()) }
            waitForIdle()

            onNodeWithTag(RAFT_OVERLAY_SCRIM_TEST_TAG).assertIsDisplayed()
            onNodeWithTag(RAFT_OVERLAY_CARD_TEST_TAG).assertIsDisplayed()
            onNodeWithTag("lightbox-page").assertIsDisplayed()
            onNodeWithTag("lightbox-close").assertIsDisplayed()

            // Underlying workspace stays mounted & laid out (not collapsed or unmounted), paused,
            // with toast avoidance off and scrim-covered semantics cleared.
            assertEquals(1, workspace.created)
            assertEquals(0, workspace.disposed)
            assertTrue(workspace.size.width > 0 && workspace.size.height > 0, "workspace must keep non-zero size under scrim")
            assertFalse(workspace.active, "underlying workspace must have LocalRaftPageActive = false")
            assertFalse(workspace.toastAvoid, "underlying workspace must have LocalRaftToastAvoidanceActive = false")
            assertTrue(workspace.shown, "underlying workspace must remain shown behind translucent scrim")
            assertEquals(Lifecycle.State.STARTED, workspace.lifecycle)
            onNodeWithTag("workspace-bump").assertDoesNotExist()

            // Lightbox receives DialogLightbox pane context, active = true, toastAvoid = true.
            assertTrue(lightbox.active)
            assertTrue(lightbox.toastAvoid)
            assertEquals(RaftPanePlacement.DialogLightbox, lightbox.context?.placement)
            assertEquals(1, lightbox.context?.depth)
            assertEquals(true, lightbox.context?.topBarCleared)

            // In-page BackHandler inside Lightbox (e.g. image editor) runs first; workspace Back never fires.
            runOnIdle { lightbox.inPageBackEnabled = true }
            waitForIdle()
            runOnIdle { dispatcher!!.onBackPressed() }
            waitForIdle()
            assertEquals(1, lightbox.inPageBacks)
            assertEquals(0, workspace.backs)
            assertEquals(2, stack.pages.size, "in-page step handled Back #1 without closing Lightbox")

            // Back #2 pops ONLY the Lightbox entry and immediately restores the workspace.
            runOnIdle { dispatcher!!.onBackPressed() }
            waitForIdle()
            assertEquals(1, stack.pages.size)
            assertEquals(0, workspace.backs, "underlying workspace Back handler must not fire while closing Lightbox")
            onNodeWithTag(RAFT_OVERLAY_SCRIM_TEST_TAG).assertDoesNotExist()
            onNodeWithTag("workspace-state:1:1").assertIsDisplayed()
            assertEquals(1, workspace.created)
            assertEquals(0, workspace.disposed)
            assertTrue(workspace.active)
            assertTrue(workspace.toastAvoid)

            // Reopen and verify Close (×) button and Scrim click both pop ONLY the Lightbox cleanly.
            runOnIdle { stack.open(RAFT_FILE_PREVIEW_PAGE, JsonObject(emptyMap()), from = stack.pages.last()) }
            waitForIdle()
            onNodeWithTag("lightbox-close").performClick()
            waitForIdle()
            assertEquals(1, stack.pages.size)
            assertTrue(workspace.active)

            runOnIdle { stack.open(RAFT_FILE_PREVIEW_PAGE, JsonObject(emptyMap()), from = stack.pages.last()) }
            waitForIdle()
            // Tapping inside the centered card does not dismiss; tapping the exposed outer scrim margin does.
            onNodeWithTag(RAFT_OVERLAY_CARD_TEST_TAG).performClick()
            waitForIdle()
            assertEquals(2, stack.pages.size)
            onNodeWithTag(RAFT_OVERLAY_SCRIM_TEST_TAG).performTouchInput { click(Offset(4f, 4f)) }
            waitForIdle()
            assertEquals(1, stack.pages.size)
            assertTrue(workspace.active)
            assertEquals(1, workspace.clicks, "workspace state preserved across repeated Lightbox open/dismiss")
        }

    @Test
    fun wideDesktopPageStackOverlaysFilePreviewOverLiveWorkspaceAndRestoresOnClose() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val workspace = WorkspaceProbe()
            val lightbox = LightboxProbe()

            setContent {
                RaftDesignSystemTheme {
                    RaftPageStackDisplay(stack, isWide = true) { page ->
                        when (page.args.pageName) {
                            RAFT_APP_SHELL_PAGE -> WorkspaceFixture(workspace)
                            RAFT_FILE_PREVIEW_PAGE -> LightboxFixture(lightbox)
                            else -> Box(Modifier.fillMaxSize().testTag(page.args.pageName))
                        }
                    }
                }
            }
            waitForIdle()

            onNodeWithTag("workspace-bump").performClick()
            waitForIdle()
            assertEquals(1, workspace.clicks)

            runOnIdle { stack.open(RAFT_FILE_PREVIEW_PAGE, JsonObject(emptyMap()), from = stack.pages.last()) }
            waitForIdle()

            onNodeWithTag(RAFT_OVERLAY_SCRIM_TEST_TAG).assertIsDisplayed()
            onNodeWithTag("lightbox-page").assertIsDisplayed()
            onNodeWithTag("workspace-bump").assertDoesNotExist()
            assertEquals(1, workspace.created)
            assertEquals(0, workspace.disposed)
            assertTrue(workspace.size.width > 0 && workspace.size.height > 0)
            assertFalse(workspace.active)
            assertFalse(workspace.toastAvoid)
            assertTrue(workspace.shown)
            assertTrue(lightbox.active)
            assertEquals(RaftPanePlacement.DialogLightbox, lightbox.context?.placement)

            onNodeWithTag("lightbox-close").performClick()
            waitForIdle()

            assertEquals(1, stack.pages.size)
            onNodeWithTag(RAFT_OVERLAY_SCRIM_TEST_TAG).assertDoesNotExist()
            onNodeWithTag("workspace-state:1:1").assertIsDisplayed()
            assertTrue(workspace.active)
            assertTrue(workspace.toastAvoid)
            assertEquals(1, workspace.created)
            assertEquals(0, workspace.disposed)
        }

    @Test
    fun narrowScreenUsesFullWindowSceneWithoutLightboxScrim() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val workspace = WorkspaceProbe()
            val lightbox = LightboxProbe()

            setContent {
                RaftDesignSystemTheme {
                    RaftMobilePageStackDisplay(stack, isWide = false) { page ->
                        when (page.args.pageName) {
                            RAFT_APP_SHELL_PAGE -> WorkspaceFixture(workspace)
                            RAFT_FILE_PREVIEW_PAGE -> LightboxFixture(lightbox)
                            else -> Box(Modifier.fillMaxSize().testTag(page.args.pageName))
                        }
                    }
                }
            }
            waitForIdle()

            runOnIdle { stack.open(RAFT_FILE_PREVIEW_PAGE, JsonObject(emptyMap()), from = stack.pages.last()) }
            waitForIdle()

            onNodeWithTag("lightbox-page").assertIsDisplayed()
            onNodeWithTag(RAFT_OVERLAY_SCRIM_TEST_TAG).assertDoesNotExist()
            onNodeWithTag(RAFT_OVERLAY_CARD_TEST_TAG).assertDoesNotExist()
            assertEquals(RaftPanePlacement.FullWindow, lightbox.context?.placement)
            assertFalse(workspace.active)
        }

    @Test
    fun pushingFullWindowPageOverLightboxSwitchesCleanlyAndRestoresLightboxOnPop() =
        runRobolectricComposeUiTest {
            val stack = RaftPageStack()
            val workspace = WorkspaceProbe()
            val lightbox = LightboxProbe()

            setContent {
                RaftDesignSystemTheme {
                    RaftMobilePageStackDisplay(stack, isWide = true) { page ->
                        when (page.args.pageName) {
                            RAFT_APP_SHELL_PAGE -> WorkspaceFixture(workspace)
                            RAFT_FILE_PREVIEW_PAGE -> LightboxFixture(lightbox)
                            else -> Box(Modifier.fillMaxSize().testTag("full:${page.args.pageName}"))
                        }
                    }
                }
            }
            waitForIdle()

            // Open Lightbox over workspace.
            runOnIdle { stack.open(RAFT_FILE_PREVIEW_PAGE, JsonObject(emptyMap()), from = stack.pages.last()) }
            waitForIdle()
            onNodeWithTag(RAFT_OVERLAY_SCRIM_TEST_TAG).assertIsDisplayed()
            assertTrue(lightbox.active)

            // Push a non-DialogLightbox page above the Lightbox -> full-window scene takes over cleanly.
            runOnIdle { stack.open(AUTH_ABOUT_PAGE, JsonObject(emptyMap()), from = stack.pages.last()) }
            waitForIdle()
            onNodeWithTag("full:$AUTH_ABOUT_PAGE").assertIsDisplayed()
            onNodeWithTag(RAFT_OVERLAY_SCRIM_TEST_TAG).assertDoesNotExist()
            assertFalse(lightbox.active)
            assertFalse(workspace.active)

            // Pop full-window page -> Lightbox overlay cleanly returns over the live workspace.
            runOnIdle { stack.back() }
            waitForIdle()
            onNodeWithTag(RAFT_OVERLAY_SCRIM_TEST_TAG).assertIsDisplayed()
            onNodeWithTag("lightbox-page").assertIsDisplayed()
            assertTrue(lightbox.active)
            assertFalse(workspace.active)

            // Pop Lightbox -> workspace returns active and intact.
            runOnIdle { stack.back() }
            waitForIdle()
            onNodeWithTag("workspace-bump").assertIsDisplayed()
            assertTrue(workspace.active)
            assertEquals(1, workspace.created)
            assertEquals(0, workspace.disposed)
        }

    @Test
    fun widePaneNavDisplayIsolatesIosNativeNavBarFromEnclosingShell() =
        runRobolectricComposeUiTest {
            val outerBridge = RaftNativeNavBarBridge().apply { hostDrawsBar = true }
            val subStack =
                RaftPaneSubStack(placement = RaftPanePlacement.DetailSubStack).apply {
                    setRoot(SETTINGS_ACCOUNT_PAGE)
                }
            val transport = HostBridgeTransport { _, _, _ -> }
            val navigator =
                object : RaftCmpNavigator {
                    override fun openPage(pageName: String, pageData: JsonObject) = Unit
                    override fun closePage() = Unit
                }
            val host = RaftCmpHost(BridgeWireHostCapabilities(transport), navigator, bridgeTransport = transport)
            var observedNavBar: RaftNativeNavBarBridge? = outerBridge
            var observedNavBarScript: RaftNativeNavBarBridge? = outerBridge

            setContent {
                RaftDesignSystemTheme {
                    CompositionLocalProvider(
                        LocalRaftHost provides host,
                        LocalRaftNativeNavBar provides outerBridge,
                        LocalRaftNativeNavBarScript provides outerBridge,
                    ) {
                        RaftPaneNavDisplay(stack = subStack, modifier = Modifier.fillMaxSize()) {
                            val bar = LocalRaftNativeNavBar.current
                            val script = LocalRaftNativeNavBarScript.current
                            SideEffect {
                                observedNavBar = bar
                                observedNavBarScript = script
                            }
                            Box(Modifier.fillMaxSize().testTag("pane-entry"))
                        }
                    }
                }
            }
            waitForIdle()

            onNodeWithTag("pane-entry").assertExists()
            assertNull(observedNavBar, "embedded wide pane must not inherit enclosing shell's LocalRaftNativeNavBar")
            assertNull(observedNavBarScript, "embedded wide pane must not inherit enclosing shell's LocalRaftNativeNavBarScript")
        }

    private fun Context.componentActivity(): ComponentActivity {
        var context: Context = this
        while (context !is ComponentActivity) context = (context as ContextWrapper).baseContext
        return context
    }
}
