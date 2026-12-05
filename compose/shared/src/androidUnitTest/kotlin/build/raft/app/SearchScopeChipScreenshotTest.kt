package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.SharedHomeSearchPanelState
import build.raft.app.settings.SearchChannelFilterItem
import build.raft.app.settings.SharedHomeSearchFilters
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A conversation's own search (opened from a channel's or a DM's header): its filter strip names
 * the scope where the Channel chip sits. artin (#proj-mobile:#563): it was a 22dp badge among
 * the 32dp chips. It is the Channel chip applied (`info-soft`, the conversation's icon, an ×),
 * 32dp like the rest, and pressing it is Search everywhere (Jasper's raft-design rule: every item
 * in a filter strip is a control of the strip's height). A channel and a DM, at a 412dp phone,
 * English and Chinese. Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SearchScopeChipScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    @Test @Config(sdk = [34], qualifiers = "w412dp-h160dp-xxhdpi")
    fun scopeChipEnglish() = capture("search.scope-chip.en")

    @Test @Config(sdk = [34], qualifiers = "zh-rCN-w412dp-h160dp-xxhdpi")
    fun scopeChipChinese() = capture("search.scope-chip.zh")

    private fun capture(name: String) {
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager =
                remember {
                    object : Pager() {}.apply {
                        pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
                    }
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftTheme(appearance = RaftAppearance.Light) {
                    Column(Modifier.fillMaxSize().background(RaftTheme.colors.layerCanvas)) {
                        ScopedFilterRow(stageChannel)
                        ScopedFilterRow(dmScope)
                    }
                }
            }
        }
    }
}

private val stageChannel = SearchChannelFilterItem(id = "c-stage", label = "wg-stage", icon = RaftLucideIconName.Hash)

private val dmScope = SearchChannelFilterItem(id = "c-dm", label = "@Remy", icon = RaftLucideIconName.Bot)

@Composable
private fun ScopedFilterRow(scope: SearchChannelFilterItem) {
    SharedHomeSearchFilters(
        state = SharedHomeSearchPanelState(serverId = "server-1", selectedChannelId = scope.id),
        channelFilters = listOf(stageChannel, dmScope),
        senderAnchorChanged = {},
        channelAnchorChanged = {},
        timeAnchorChanged = {},
        sortAnchorChanged = {},
        onOpenFilter = { _, _ -> },
        onIntent = {},
        scope = scope,
    )
}
