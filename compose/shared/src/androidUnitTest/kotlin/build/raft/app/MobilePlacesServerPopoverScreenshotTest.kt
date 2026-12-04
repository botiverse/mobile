package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftRailPlace
import build.raft.app.data.RaftRailPlaceApp
import build.raft.app.resources.*
import build.raft.app.settings.appShellPhoneBottomTabs
import build.raft.app.shell.AppShellPhoneDefaultPlaceTabs
import build.raft.app.shell.RaftAppServerMenuOverlay
import build.raft.app.shell.RaftAppServerTab
import build.raft.app.shell.RaftServerMenuAnchor
import build.raft.app.shell.RaftServerMenuEntry
import build.raft.app.shell.RaftServerMenuMobilePlacesConfig
import build.raft.app.shell.RaftServerMenuModel
import build.raft.app.shell.RaftSharedBottomTabBarBand
import build.raft.app.shell.appShellDynamicPhoneTabKeys
import build.raft.designsystem.components.RaftMobileNavServerPopoverState
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Small-phone (360x640dp, zh-CN) captures of the phone Server Switcher popover with 20 installed
 * third-party Apps enabled:
 * - `server_popover_2_servers_small_phone`: 2 servers take exactly 2 full unclipped rows, action
 *   rows stay intact, and the places grid stays capped at 1 row of 4 built-ins.
 * - `server_popover_8_servers_small_phone`: 8 servers scroll internally at 4.5 rows (half-row
 *   scroll cue on row 5) without squeezing actions/places or overlapping the status bar.
 *
 * Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "zh-rCN-w360dp-h640dp-xxhdpi")
class MobilePlacesServerPopoverScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun twoServersTwentyAppsSmallPhone() =
        capture(
            name = "server_popover_2_servers_small_phone",
            servers = twoServersFixture,
        )

    @Test
    fun eightServersTwentyAppsSmallPhone() =
        capture(
            name = "server_popover_8_servers_small_phone",
            servers = eightServersFixture,
        )

    private fun capture(
        name: String,
        servers: List<RaftServerSwitcherItem>,
    ) = RaftRobolectricScreenshot.capture(
        name = name,
        appearance = RaftAppAppearance.Light,
        reportDir = "build/reports/home-screenshots",
        activities = activities,
    ) {
        val pager =
            remember {
                object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
            }
        val state = remember { RaftMobileNavServerPopoverState().apply { show() } }
        val places = remember { popoverPlacesWithTwentyAppsFixture }
        val tabKeys =
            remember(places) {
                appShellDynamicPhoneTabKeys(
                    enabled = true,
                    mobilePlaces = places,
                    artifactsEnabled = true,
                    isGuest = false,
                    maxPlaceTabs = AppShellPhoneDefaultPlaceTabs,
                    appsEnabled = true,
                )
            }
        val menuModel =
            remember(servers) {
                RaftServerMenuModel(
                    servers = servers,
                    currentServer = servers.first(),
                    attentionEntries = setOf(RaftServerMenuEntry.Computers),
                    otherServersUnread = servers.drop(1).any { (it.activityUnreadCount ?: 0L) > 0L },
                )
            }
        val bottomTabs =
            appShellPhoneBottomTabs(
                selectedTab = "home",
                homeLabel = stringResource(Res.string.tab_home),
                activityLabel = stringResource(Res.string.tab_activity),
                searchLabel = stringResource(Res.string.home_nav_search),
                tasksLabel = stringResource(Res.string.tab_tasks),
                moreLabel = menuModel.currentServer.name,
                orderedTabKeys = tabKeys,
                artifactsLabel = stringResource(Res.string.artifacts_dashboard_title),
                membersLabel = stringResource(Res.string.tab_members),
                computersLabel = stringResource(Res.string.settings_computers_title),
                appsLabel = stringResource(Res.string.tab_apps),
                serverTab = menuModel,
            )

        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
            RaftDesignSystemTheme {
                Column(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                    Box(Modifier.weight(1f).fillMaxWidth()) {
                        // Status bar stand-in at top so clearance above the popover is visible.
                        Row(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .height(StatusBarStandInHeight)
                                    .background(RaftTheme.colors.layerFrame)
                                    .padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RaftText(
                                text = "9:41",
                                style = RaftTheme.typography.footnote,
                                color = RaftTheme.colors.foregroundMuted,
                            )
                            RaftText(
                                text = "5G  100%",
                                style = RaftTheme.typography.footnote,
                                color = RaftTheme.colors.foregroundMuted,
                            )
                        }
                        RaftAppServerMenuOverlay(
                            model = menuModel,
                            state = state,
                            anchor = RaftServerMenuAnchor.BottomBar,
                            onPick = {},
                            prefersChineseCommunity = false,
                            onCreateServerClick = {},
                            onInviteHumanClick = {},
                            topInset = StatusBarStandInHeight,
                            screenHeight = 640.dp,
                            entries = emptyList(),
                            mobilePlacesConfig =
                                RaftServerMenuMobilePlacesConfig(
                                    mobilePlaces = places,
                                    artifactsEnabled = true,
                                    isGuest = false,
                                    appsEnabled = true,
                                    resolveAppIconUrl = { it },
                                    tabBarPlaceCount = AppShellPhoneDefaultPlaceTabs,
                                    phoneTabKeys = tabKeys,
                                    onSaveOrder = {},
                                    onResetToDefault = {},
                                ),
                        )
                    }
                    RaftSharedBottomTabBarBand(
                        items = bottomTabs,
                        onSelect = {},
                        modifier = Modifier.fillMaxWidth(),
                        bottomSafeArea = 0.dp,
                        serverTab = { modifier ->
                            RaftAppServerTab(
                                model = menuModel,
                                state = state,
                                onPick = {},
                                modifier = modifier,
                            )
                        },
                    )
                }
            }
        }
    }
}

private val StatusBarStandInHeight = 24.dp

private val twoServersFixture =
    listOf(
        RaftServerSwitcherItem(id = "s1", name = "Botiverse", slug = "botiverse", activityUnreadCount = 0L),
        RaftServerSwitcherItem(id = "s2", name = "Open Agent Runtime", slug = "oar", activityUnreadCount = 3L),
    )

private val eightServersFixture =
    listOf(
        RaftServerSwitcherItem(id = "s1", name = "Botiverse", slug = "botiverse", activityUnreadCount = 0L),
        RaftServerSwitcherItem(id = "s2", name = "Open Agent Runtime", slug = "oar", activityUnreadCount = 3L),
        RaftServerSwitcherItem(id = "s3", name = "Raft Community", slug = "community", activityUnreadCount = 12L),
        RaftServerSwitcherItem(id = "s4", name = "Acme Labs", slug = "acme", activityUnreadCount = 0L),
        RaftServerSwitcherItem(id = "s5", name = "Design Ops", slug = "design-ops", activityUnreadCount = 1L),
        RaftServerSwitcherItem(id = "s6", name = "Mobile Eng", slug = "mobile-eng", activityUnreadCount = 0L),
        RaftServerSwitcherItem(id = "s7", name = "Infra Core", slug = "infra-core", activityUnreadCount = 4L),
        RaftServerSwitcherItem(id = "s8", name = "QA Lab", slug = "qa-lab", activityUnreadCount = 0L),
    )

private val popoverPlacesWithTwentyAppsFixture: List<RaftRailPlace> =
    listOf(
        RaftRailPlace.builtIn("chat"),
        RaftRailPlace.builtIn("activity"),
        RaftRailPlace.builtIn("artifacts"),
        RaftRailPlace.builtIn("search"),
        RaftRailPlace.builtIn("tasks"),
        RaftRailPlace.builtIn("members"),
        RaftRailPlace.builtIn("computers"),
        RaftRailPlace.builtIn("apps"),
    ) +
        (1..20).map { index ->
            val suffix = index.toString().padStart(12, '0')
            RaftRailPlace.app(
                RaftRailPlaceApp(
                    clientId = "00000000-0000-4000-8000-$suffix",
                    name = "App $index",
                    iconUrl = null,
                    homepageUrl = "https://app$index.example.test",
                ),
            )
        }
