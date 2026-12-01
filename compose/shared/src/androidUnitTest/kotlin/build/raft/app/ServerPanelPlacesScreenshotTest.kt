package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.RaftMobileBuiltInPlaceIds
import build.raft.app.data.RaftRailPlace
import build.raft.app.shell.AppShellPhoneDefaultPlaceTabs
import build.raft.app.shell.RaftAppServerMenuOverlay
import build.raft.app.shell.RaftServerMenuAnchor
import build.raft.app.shell.RaftServerMenuEntry
import build.raft.app.shell.RaftServerMenuMobilePlacesConfig
import build.raft.app.shell.RaftServerMenuModel
import build.raft.app.shell.appShellDynamicPhoneTabKeys
import build.raft.app.shell.appShellMobileServerMenuEntries
import build.raft.designsystem.components.RaftMobileNavServerPopoverState
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The phone's server panel with per-server places (`tab_bar_places_v0`, raft-design v14): it starts
 * with the servers, then the action rows (switch or create server, Edit navigation bar, Settings)
 * and the places grid. A 390dp-wide phone; verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ServerPanelPlacesScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test
    fun phoneServerPanelPlaces() = capture("shell.server-panel.places", RaftAppAppearance.Light)

    @Test
    fun phoneServerPanelPlacesDark() = capture("shell.server-panel.places.dark", RaftAppAppearance.Dark)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) }
                }
            val state = remember { RaftMobileNavServerPopoverState().apply { show() } }
            val places = remember { RaftMobileBuiltInPlaceIds.map(RaftRailPlace::builtIn) }
            val entries =
                remember {
                    val tabKeys =
                        appShellDynamicPhoneTabKeys(
                            enabled = true,
                            mobilePlaces = places,
                            artifactsEnabled = true,
                            isGuest = false,
                            maxPlaceTabs = AppShellPhoneDefaultPlaceTabs,
                        )
                    appShellMobileServerMenuEntries(places, tabKeys, wide = false, guest = false, artifacts = true)
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftDesignSystemTheme {
                    Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                        RaftAppServerMenuOverlay(
                            model = serverPanelPlacesModel,
                            state = state,
                            anchor = RaftServerMenuAnchor.BottomBar,
                            onPick = {},
                            prefersChineseCommunity = false,
                            onCreateServerClick = {},
                            onInviteHumanClick = null,
                            screenHeight = 844.dp,
                            entries = entries,
                            mobilePlacesConfig =
                                RaftServerMenuMobilePlacesConfig(
                                    mobilePlaces = places,
                                    artifactsEnabled = true,
                                    isGuest = false,
                                    resolveAppIconUrl = { it },
                                    onSaveOrder = {},
                                    onResetToDefault = {},
                                ),
                        )
                    }
                }
            }
        }
}

private val serverPanelPlacesServers =
    listOf(
        RaftServerSwitcherItem(id = "s1", name = "Botiverse", slug = "botiverse", activityUnreadCount = 0L),
        RaftServerSwitcherItem(id = "s2", name = "Acme Labs", slug = "acme", activityUnreadCount = 3L),
    )

private val serverPanelPlacesModel =
    RaftServerMenuModel(
        servers = serverPanelPlacesServers,
        currentServer = serverPanelPlacesServers.first(),
        attentionEntries = setOf(RaftServerMenuEntry.Computers),
    )
