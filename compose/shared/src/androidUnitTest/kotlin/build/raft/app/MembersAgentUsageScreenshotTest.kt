package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import build.raft.app.data.AppLocale
import build.raft.app.data.stringDescLocaleType
import build.raft.app.resources.StringDesc
import build.raft.app.shell.LocalRaftAppShellTopBar
import build.raft.app.shell.RaftAppShellTopBarState
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Members › Agents › Usage in Chinese (dm:@artin:#214): a phone, light and dark (the Details /
 * Usage switch with the period, the summary card with its bars, the agents ranked by tokens with
 * their share and change, one on a Computer too old to report, the Sort menu's button), and a
 * 1024dp window under the shell's top bar with the web's table. The fixture's answer is
 * [MembersAgentUsageFixture]. CJK goldens are recorded in CI (`record_screenshots=true`).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h1100dp-xxhdpi")
class MembersAgentUsageScreenshotTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private var previousLocale = StringDesc.localeType

    @BeforeTest
    fun chinese() {
        previousLocale = StringDesc.localeType
        StringDesc.localeType = AppLocale.SimplifiedChinese.stringDescLocaleType
    }

    @AfterTest
    fun restore() {
        StringDesc.localeType = previousLocale
    }

    @Test
    fun phoneLight() = capture("members.agents-usage.zh", RaftAppAppearance.Light)

    @Test
    fun phoneDark() = capture("members.agents-usage.zh.dark", RaftAppAppearance.Dark)

    /** 320dp: the period drops under the heading and the legend's figures wrap (web light-320-usage). */
    @Test
    @Config(qualifiers = "w320dp-h1100dp-xxhdpi")
    fun narrowLight() = capture("members.agents-usage.zh.320", RaftAppAppearance.Light)

    @Test
    @Config(qualifiers = "w1024dp-h900dp-mdpi")
    fun wide() = capture("members.agents-usage.zh.wide", RaftAppAppearance.Light, underTopBar = true)

    private fun capture(name: String, appearance: RaftAppAppearance, underTopBar: Boolean = false) {
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val topBar = remember(underTopBar) { if (underTopBar) RaftAppShellTopBarState() else null }
            val api = remember { FakeMembersAgentUsageApi() }
            CompositionLocalProvider(LocalRaftAppShellTopBar provides topBar) {
                MembersAgentUsageFixture.Page(api = api)
            }
        }
    }
}
