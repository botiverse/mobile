package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.RaftListPaneKind
import build.raft.app.shell.RaftAdaptiveListDetailSplit
import build.raft.app.shell.RaftAppShellTopBar
import build.raft.app.shell.RaftBottomTabItemPayload
import build.raft.app.shell.RaftListPaneWidths
import build.raft.app.shell.RaftNavigationRailTabBar
import build.raft.app.shell.RaftRailSidebarToggle
import build.raft.designsystem.components.RaftSidebarItem
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * #proj-mobile:#630, the wide shell on Activity with its list collapsed (the rail's toggle showing
 * PanelLeftOpen, Expand Sidebar): a conversation opened from the list fills the row beside the
 * rail ([itemOpenLight]); clicking Activity on the rail again lands on its list (RaftRailPlaces,
 * web "a list page lands clean even when it is the page you are on"), which shows beside the empty
 * detail while nothing is open, the collapse still remembered ([listBackLight]). Fixed fixture
 * rows; verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-mdpi")
class ActivityCollapsedBackScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun itemOpenLight() = capture("shell.activity-collapsed.item-open", hasSelection = true)

    @Test
    fun listBackLight() = capture("shell.activity-collapsed.list-back", hasSelection = false)

    private fun capture(name: String, hasSelection: Boolean) =
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                val servers = listOf(RaftServerSwitcherItem(id = "s1", name = "Botiverse", slug = "botiverse", activityUnreadCount = 0L))
                RaftDesignSystemTheme {
                    Column(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite)) {
                        RaftAppShellTopBar(
                            currentServer = servers.first(),
                            servers = servers,
                            serverMenuOpen = false,
                            onWorkspaceClick = {},
                            onServerPick = {},
                            searchLabel = "Search",
                            onSearchClick = {},
                            windowWidth = 1280.dp,
                        )
                        Row(Modifier.weight(1f)) {
                            RaftNavigationRailTabBar(
                                items =
                                    listOf(
                                        RaftBottomTabItemPayload("home", "Home", RaftLucideIconName.House),
                                        RaftBottomTabItemPayload("activity", "Activity", RaftLucideIconName.Activity, selected = true),
                                        RaftBottomTabItemPayload("tasks", "Tasks", RaftLucideIconName.SquareCheckBig),
                                        RaftBottomTabItemPayload("members", "Members", RaftLucideIconName.Users),
                                    ),
                                onSelect = {},
                                modifier = Modifier.fillMaxHeight(),
                                bottomItems =
                                    listOf(
                                        RaftBottomTabItemPayload("help", "Help", RaftLucideIconName.CircleQuestionMark),
                                        RaftBottomTabItemPayload("settings", "Settings", RaftLucideIconName.Settings),
                                    ),
                                sidebarToggle = RaftRailSidebarToggle(hidden = true, onHiddenChange = {}, shortcutLabel = "Ctrl+\\"),
                            )
                            Box(Modifier.weight(1f).fillMaxHeight()) {
                                RaftAdaptiveListDetailSplit(
                                    kind = RaftListPaneKind.List,
                                    widths = remember { RaftListPaneWidths(store = null) },
                                    dualPane = true,
                                    active = true,
                                    hasSelection = hasSelection,
                                    detailBottomInset = 0.dp,
                                    listPane = { FixtureActivityList() },
                                    detailPane = { modifier ->
                                        if (hasSelection) FixtureConversation(modifier) else FixtureEmptyDetail(modifier)
                                    },
                                    collapsed = true,
                                    onCollapsedChange = {},
                                )
                            }
                        }
                    }
                }
            }
        }

    @Composable
    private fun FixtureActivityList() {
        Column(Modifier.fillMaxSize().background(RaftColor.SurfaceWhite).padding(horizontal = 8.dp, vertical = 4.dp)) {
            listOf("proj-runtime", "triage", "design", "general").forEach { channel ->
                RaftSidebarItem(title = "# $channel", selected = false, onClick = {})
            }
        }
    }

    @Composable
    private fun FixtureConversation(modifier: Modifier) {
        Column(modifier.background(RaftColor.SurfaceWhite)) {
            RaftText(
                "# proj-runtime",
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                style = RaftTheme.typography.headline,
            )
            Box(Modifier.weight(1f).padding(16.dp), contentAlignment = Alignment.BottomStart) {
                RaftText("Ada: opened from Activity, the list collapsed beside it")
            }
        }
    }

    @Composable
    private fun FixtureEmptyDetail(modifier: Modifier) {
        Box(modifier.background(RaftColor.SurfaceWhite), contentAlignment = Alignment.Center) {
            RaftText("Select a conversation")
        }
    }
}
