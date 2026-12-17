package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.shell.RaftAppShellTopBarState
import build.raft.app.shell.RaftServerMenuAnchor
import build.raft.app.shell.RaftServerMenuSideColumnWidth
import build.raft.app.shell.RaftServerMenuTopBarWidth
import build.raft.app.shell.RaftSideColumnPosture
import build.raft.app.shell.RaftSideColumnScaffold
import build.raft.app.shell.raftServerMenuAnchorWidth
import build.raft.designsystem.components.RaftMobileNavServerPopover
import build.raft.designsystem.components.RaftMobileNavServerPopoverState
import build.raft.designsystem.components.RaftSideActionColumnSide
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The side-column posture reaches a page after its first composition (iPhone Duo). The scaffold
 * must keep the page's composition when it arrives or changes: a remount disposed the thread
 * page's composer image session and retired the just-picked image. See AGENTS.md "Compose UI tests".
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaftSideColumnScaffoldUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun postureChangesKeepThePageComposed() =
        runRobolectricComposeUiTest {
            var posture by mutableStateOf(RaftSideColumnPosture.None)
            var disposals = 0
            setContent {
                RaftSideColumnScaffold(posture) {
                    DisposableEffect(Unit) { onDispose { disposals++ } }
                    Box(Modifier.testTag(PAGE))
                }
            }
            onNodeWithTag(PAGE).assertExists()
            runOnIdle { posture = RaftSideColumnPosture(sideColumn = true) }
            onNodeWithTag(PAGE).assertExists()
            runOnIdle { posture = RaftSideColumnPosture.None }
            onNodeWithTag(PAGE).assertExists()
            runOnIdle { assertEquals(0, disposals, "the page was disposed when the posture changed") }
        }

    @Test
    @Config(sdk = [34], qualifiers = "w900dp-h678dp-mdpi")
    fun sideColumnPopoversStay8DpFromRightVerticalStripWithoutDoubleCounting() =
        runRobolectricComposeUiTest {
            val posture =
                RaftSideColumnPosture(
                    sideColumn = true,
                    stripEdge = RaftSideActionColumnSide.Right,
                    stripWidth = 84.dp,
                )
            setContent {
                RaftDesignSystemTheme {
                    RaftSideColumnScaffold(posture) {
                        val serverState = remember { RaftMobileNavServerPopoverState().apply { show() } }
                        RaftMobileNavServerPopover(
                            state = serverState,
                            alignment = AbsoluteAlignment.BottomRight,
                        ) {
                            Box(
                                Modifier
                                    .widthIn(max = RaftServerMenuSideColumnWidth)
                                    .fillMaxWidth()
                                    .height(200.dp)
                                    .testTag(SERVER_POPOVER)
                            )
                        }
                        val topBarState = remember { RaftAppShellTopBarState().apply { bellOpen.value = true } }
                        RaftAppTopBarNotificationOverlay(
                            state = topBarState,
                            topInset = 12.dp,
                            besideSideColumn = true,
                        )
                    }
                }
            }
            val serverBounds = onNodeWithTag(SERVER_POPOVER).getUnclippedBoundsInRoot()
            assertTrue(
                abs(serverBounds.right.value - 808f) <= 1f,
                "expected server popover right edge at 808dp (900 - 84 - 8), got ${serverBounds.right}"
            )
            assertTrue(
                abs((serverBounds.right - serverBounds.left).value - 360f) <= 1f,
                "expected SideColumn server popover width 360dp, got ${serverBounds.right - serverBounds.left}"
            )
            val bellBounds = onNodeWithTag(RAFT_APP_TOP_BAR_NOTIFICATION_POPOVER_TAG).getUnclippedBoundsInRoot()
            assertTrue(
                abs(bellBounds.right.value - 808f) <= 1f,
                "expected notification popover right edge at 808dp (900 - 84 - 8), got ${bellBounds.right}"
            )
        }

    @Test
    @Config(sdk = [34], qualifiers = "w900dp-h678dp-mdpi")
    fun sideColumnPopoversStay8DpFromLeftVerticalStripWithoutDoubleCounting() =
        runRobolectricComposeUiTest {
            val posture =
                RaftSideColumnPosture(
                    sideColumn = true,
                    stripEdge = RaftSideActionColumnSide.Left,
                    stripWidth = 84.dp,
                )
            setContent {
                RaftDesignSystemTheme {
                    RaftSideColumnScaffold(posture) {
                        val serverState = remember { RaftMobileNavServerPopoverState().apply { show() } }
                        RaftMobileNavServerPopover(
                            state = serverState,
                            alignment = AbsoluteAlignment.BottomLeft,
                        ) {
                            Box(
                                Modifier
                                    .widthIn(max = RaftServerMenuSideColumnWidth)
                                    .fillMaxWidth()
                                    .height(200.dp)
                                    .testTag(SERVER_POPOVER)
                            )
                        }
                        val topBarState = remember { RaftAppShellTopBarState().apply { bellOpen.value = true } }
                        RaftAppTopBarNotificationOverlay(
                            state = topBarState,
                            topInset = 12.dp,
                            besideSideColumn = true,
                        )
                    }
                }
            }
            val serverBounds = onNodeWithTag(SERVER_POPOVER).getUnclippedBoundsInRoot()
            assertTrue(
                abs(serverBounds.left.value - 92f) <= 1f,
                "expected server popover left edge at 92dp (84 + 8), got ${serverBounds.left}"
            )
            val bellBounds = onNodeWithTag(RAFT_APP_TOP_BAR_NOTIFICATION_POPOVER_TAG).getUnclippedBoundsInRoot()
            assertTrue(
                abs(bellBounds.left.value - 92f) <= 1f,
                "expected notification popover left edge at 92dp (84 + 8), got ${bellBounds.left}"
            )
        }

    @Test
    @Config(sdk = [34], qualifiers = "w900dp-h678dp-mdpi")
    fun sideColumnServerPopoverNeverShrinksBelowTopBarMinWidth() =
        runRobolectricComposeUiTest {
            val posture =
                RaftSideColumnPosture(
                    sideColumn = true,
                    stripEdge = RaftSideActionColumnSide.Right,
                    stripWidth = 84.dp,
                )
            setContent {
                RaftDesignSystemTheme {
                    RaftSideColumnScaffold(posture) {
                        val serverState = remember { RaftMobileNavServerPopoverState().apply { show() } }
                        RaftMobileNavServerPopover(
                            state = serverState,
                            alignment = AbsoluteAlignment.BottomRight,
                        ) {
                            Box(
                                Modifier
                                    .raftServerMenuAnchorWidth(RaftServerMenuAnchor.SideColumn)
                                    .testTag(SERVER_POPOVER)
                            ) {
                                Box(Modifier.width(40.dp).height(40.dp))
                            }
                        }
                    }
                }
            }
            val serverBounds = onNodeWithTag(SERVER_POPOVER).getUnclippedBoundsInRoot()
            val width = serverBounds.right - serverBounds.left
            assertTrue(
                abs(width.value - RaftServerMenuTopBarWidth.value) <= 1f,
                "expected SideColumn server popover to hold min width ${RaftServerMenuTopBarWidth}, got $width",
            )
        }

    private companion object {
        const val PAGE = "page"
        const val SERVER_POPOVER = "server-popover"
    }
}
