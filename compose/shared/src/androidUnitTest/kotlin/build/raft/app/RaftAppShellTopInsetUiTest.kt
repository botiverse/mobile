package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.shell.RaftAppShellSurface
import build.raft.app.shell.RaftAppShellTopBar
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.shell.RaftNavigationRailTabBar
import build.raft.app.shell.rememberRaftAppShellScope
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Verifies [rememberRaftAppShellScope] clears [RaftAppShellScope.topSafeArea] when hosted inside
 * [RaftAppShellSurface] under a wide top bar (so inline Saved, Drafts, and Search panes do not pad
 * the status bar a second time, `#proj-mobile:#754`), while keeping the window status-bar inset
 * when hosted without a top bar (phone standalone pages and iPhone Duo inner screen).
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1024dp-h768dp-xxhdpi")
class RaftAppShellTopInsetUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun wideShellContentClearsTopSafeAreaForInlineSecondaryPanes() = runRobolectricComposeUiTest {
        var outerTopInset: Dp? = null
        var innerTopInset: Dp? = null
        setContent {
            MinBuildGateTestPage("wide-shell-top-inset-consumed") {
                val outerScope = rememberRaftAppShellScope()
                outerTopInset = outerScope.topInset(true)
                val server = RaftServerSwitcherItem(id = "raft", name = "Raft", slug = "raft")
                RaftAppShellSurface(
                    shellScope = outerScope,
                    bottomTabs = emptyList(),
                    onBottomTabSelected = {},
                    showBottomTabs = false,
                    leadingNavigation = {
                        RaftNavigationRailTabBar(
                            items =
                                listOf(
                                    RaftBottomTabItemPayload("home", "Home", RaftLucideIconName.MessageSquare, selected = true),
                                ),
                            onSelect = {},
                            modifier = Modifier.fillMaxHeight(),
                        )
                    },
                    topNavigation = {
                        RaftAppShellTopBar(
                            currentServer = server,
                            servers = listOf(server),
                            serverMenuOpen = false,
                            onWorkspaceClick = {},
                            onServerPick = {},
                            searchLabel = "Search",
                            onSearchClick = {},
                            windowWidth = 1024.dp,
                            topSafeArea = outerScope.topSafeArea,
                        )
                    },
                ) {
                    val inlineScope = rememberRaftAppShellScope()
                    innerTopInset = inlineScope.topInset(true)
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        waitForIdle()
        assertEquals(24.dp, outerTopInset)
        assertEquals(0.dp, innerTopInset)
    }

    @Test
    fun shellContentWithoutTopBarPreservesTopSafeArea() = runRobolectricComposeUiTest {
        var innerTopInset: Dp? = null
        setContent {
            MinBuildGateTestPage("shell-no-top-bar-keeps-inset") {
                val outerScope = rememberRaftAppShellScope()
                RaftAppShellSurface(
                    shellScope = outerScope,
                    bottomTabs = emptyList(),
                    onBottomTabSelected = {},
                    showBottomTabs = false,
                    topNavigation = null,
                ) {
                    val inlineScope = rememberRaftAppShellScope()
                    innerTopInset = inlineScope.topInset(true)
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        waitForIdle()
        assertEquals(24.dp, innerTopInset)
    }
}
