package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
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
import build.raft.designsystem.theme.RaftTheme
import build.raft.designsystem.components.RaftMenuSurface
import kotlin.test.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * An agent's Lounge switcher open in Scout's Lounge with 1 unread in Private chat, light and
 * dark: the header button (face, corner mark, chevron) wears the pink count on the face's corner,
 * and the menu's Private chat row ends in the same pink unread count ([RaftUnreadCount], raft-ui
 * `SidebarItemCount`), never a white/outlined one (#wg-mobile-sync:#413). The Lounge row is
 * checked, then a separator and View profile. The open menu is the real rows on the real surface,
 * drawn in the page under the button (in the app it is its own popup window, which the capture
 * can't see). Verify / record as [RaftRobolectricScreenshot].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h320dp-xxhdpi")
class AgentLoungeConversationMenuScreenshotTest {
    @get:org.junit.Rule
    val activities = RobolectricComposeActivityRule()

    @Test fun light() = capture("agent.lounge.switch-menu.private-unread", RaftAppAppearance.Light)

    @Test fun dark() = capture("agent.lounge.switch-menu.private-unread.dark", RaftAppAppearance.Dark)

    private fun capture(name: String, appearance: RaftAppAppearance) =
        RaftRobolectricScreenshot.capture(name, appearance, reportDir = "build/reports/home-screenshots", activities = activities) {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            val switch =
                remember {
                    AgentLoungeConversationSwitch(
                        activeSide = AgentLoungeConversationSide.Lounge,
                        privateUnread = AgentLoungeSwitchUnread(count = 1),
                        onSelectLounge = {},
                        onSelectPrivate = {},
                    )
                }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                // Cropped 320dp strip of a standard 390dp phone (not a short phone screen).
                RaftDesignSystemTheme(forceDark = false, shortHead = false) {
                    Box(Modifier.fillMaxSize().background(RaftColor.Canvas)) {
                        AgentConversationAvatarMenuButton(
                            agentId = "agent-scout",
                            agentName = "Scout",
                            avatarWireValue = null,
                            cacheServerId = null,
                            switch = switch,
                            // The thread head's avatar (ThreadHeaderDmAvatarSize).
                            avatarSize = RaftTheme.controls.headAvatar.edge,
                            onViewProfile = {},
                            modifier = Modifier.padding(start = 12.dp, top = 12.dp),
                        )
                        // RaftDropdownMenu's place: under the button, 6dp below it.
                        RaftMenuSurface(Modifier.offset(x = 12.dp, y = 58.dp), width = 320.dp) {
                            AgentConversationAvatarMenuRows(
                                agentName = "Scout",
                                switch = switch,
                                onViewProfile = {},
                                onDismiss = {},
                            )
                        }
                    }
                }
            }
        }
}
