package build.raft.app

import build.raft.app.data.AppLocale
import build.raft.app.resources.StringDesc
import build.raft.app.data.stringDescLocaleType
import build.raft.app.nav.LocalRaftPaneContext
import build.raft.app.nav.RaftPaneContext
import build.raft.app.nav.RaftPanePlacement
import androidx.compose.runtime.CompositionLocalProvider
import build.raft.designsystem.theme.RaftAppearance
import kotlin.test.Test
import org.junit.After
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The grouped Computers list (List view, grouped by name prefix), dark, zh-CN, with five usage
 * runtimes across the fleet and four computers needing an update (artin, dm #213).
 * No runtime header at any width: every block names its own cells (only its runtimes).
 * `settings.computers.grouped_list.compact.zh`: a 390dp phone. The cells wrap three a line; the
 * counts row's "4 台需要处理" is the Needs attention link, no "4 台 Computer 需要处理" line repeating
 * it; the first group title right under the toolbar.
 * `settings.computers.grouped_list.expanded.zh`: a 1000dp window (the wide head): each block's
 * named cells in one row, and web's summary line under the toolbar.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ComputersRackGroupedListScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val previousLocale = StringDesc.localeType
    private val previousAppearance = RaftAppThemeState.appearance

    @After
    fun restore() {
        StringDesc.localeType = previousLocale
        RaftAppThemeState.apply(previousAppearance)
    }

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w390dp-h1100dp-xxhdpi")
    fun compactDarkChinese() = capture("settings.computers.grouped_list.compact.zh", wide = false)

    @Test
    @Config(sdk = [34], qualifiers = "zh-rCN-w1000dp-h900dp-mdpi")
    fun expandedDarkChinese() = capture("settings.computers.grouped_list.expanded.zh", wide = true)

    private fun capture(name: String, wide: Boolean) {
        StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
        RaftRobolectricScreenshot.capture(name, RaftAppAppearance.Dark, reportDir = "build/reports/home-screenshots", activities = activities) {
            val paneContext =
                if (wide) {
                    RaftPaneContext(
                        placement = RaftPanePlacement.DetailSubStack,
                        depth = 1,
                        topBarCleared = true,
                    )
                } else {
                    RaftPaneContext.Default
                }
            CompositionLocalProvider(LocalRaftPaneContext provides paneContext) {
                ComputersRackGroupedListFixture.Content(RaftAppearance.Dark, summaryInHeader = wide)
            }
        }
    }
}
