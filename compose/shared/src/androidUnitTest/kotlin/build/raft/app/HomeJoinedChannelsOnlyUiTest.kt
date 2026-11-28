package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.RaftDisplayPreferenceRuntime
import build.raft.app.data.SettingsServerSidebarCustomSection
import build.raft.app.data.SettingsServerSidebarSectionPlacement
import build.raft.app.data.SharedPreferenceStore
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Web parity (`sidebarChannelVisibility.ts` / `SidebarSectionContextMenu.tsx`):
 * "Joined channels only" filters unjoined regular channels and unjoined Slack channels while
 * keeping joined channels, external-member channels, Pinned, and custom sections intact,
 * switches per server through [RaftDisplayPreferenceRuntime], and shows the matching Channels
 * empty state when no regular channels remain.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class HomeJoinedChannelsOnlyUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private fun testPager(): Pager =
        object : Pager() {}.apply {
            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
        }

    @Test
    fun joinedChannelsOnlyFiltersSidebarAndTogglesFromChannelsSectionMenuPerServer() =
        runRobolectricComposeUiTest {
            val backing = mutableMapOf<String, String?>()
            val prefs =
                object : SharedPreferenceStore {
                    override fun getString(key: String): String? = backing[key]
                    override fun putString(key: String, value: String?) {
                        backing[key] = value
                    }
                }
            RaftDisplayPreferenceRuntime.resetForTest(prefs)
            try {
                var serverId by mutableStateOf("srv-1")
                val channels =
                    listOf(
                        RaftHomeConversationItem(id = "c-joined", name = "general", kind = "channel", joined = true),
                        RaftHomeConversationItem(id = "c-unjoined", name = "random", kind = "channel", joined = false),
                        RaftHomeConversationItem(id = "c-pinned-unjoined", name = "pinned-browse", kind = "channel", joined = false),
                        RaftHomeConversationItem(id = "c-custom-unjoined", name = "custom-browse", kind = "channel", joined = false),
                        RaftHomeConversationItem(id = "ext-joint", name = "partner-joint", kind = "joint", joined = false),
                        RaftHomeConversationItem(id = "ext-slack", name = "slack-unjoined", kind = "channel", joined = false, bridgeProvider = "slack"),
                    )
                val customSections = listOf(SettingsServerSidebarCustomSection(id = "sec-1", name = "Team"))
                val sectionPlacements =
                    listOf(SettingsServerSidebarSectionPlacement(kind = "channel", id = "c-custom-unjoined", sectionId = "sec-1", position = 0))

                setContent {
                    val pager = remember { testPager() }
                    val joinedOnly = RaftDisplayPreferenceRuntime.observeJoinedChannelsOnly(serverId)
                    CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                        RaftStructuralHomeShell(
                            currentServerId = serverId,
                            currentServerName = "Test Server",
                            channels = channels,
                            pinnedChannelIds = listOf("c-pinned-unjoined"),
                            customSections = customSections,
                            sectionPlacements = sectionPlacements,
                            joinedChannelsOnly = joinedOnly,
                            onJoinedChannelsOnlyChange = { next ->
                                RaftDisplayPreferenceRuntime.setJoinedChannelsOnly(serverId, next)
                            },
                            showBottomBar = false,
                            searchAndActivityOnShellNav = true,
                            applyTopSafeArea = false,
                        )
                    }
                }

                waitForIdle()
                onNodeWithText("general", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("random", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("pinned-browse", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("custom-browse", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("partner-joint", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("slack-unjoined", useUnmergedTree = true).assertIsDisplayed()

                // Long-press the Channels header to open the section menu and toggle "Joined channels only".
                onNodeWithText("Channels", useUnmergedTree = true).performTouchInput { longClick() }
                waitForIdle()
                onNodeWithText("Joined channels only", useUnmergedTree = true).assertIsDisplayed().performClick()
                waitForIdle()

                assertTrue(RaftDisplayPreferenceRuntime.joinedChannelsOnly("srv-1"))
                assertFalse(RaftDisplayPreferenceRuntime.joinedChannelsOnly("srv-2"))
                onNodeWithText("general", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("random", useUnmergedTree = true).assertDoesNotExist()
                onNodeWithText("pinned-browse", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("custom-browse", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("partner-joint", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("slack-unjoined", useUnmergedTree = true).assertDoesNotExist()

                // Switching to another server restores its independent (default false) preference.
                runOnIdle { serverId = "srv-2" }
                waitForIdle()
                onNodeWithText("random", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithText("slack-unjoined", useUnmergedTree = true).assertIsDisplayed()

                // Switching back to srv-1 re-applies its persisted filter.
                runOnIdle { serverId = "srv-1" }
                waitForIdle()
                onNodeWithText("random", useUnmergedTree = true).assertDoesNotExist()
                onNodeWithText("slack-unjoined", useUnmergedTree = true).assertDoesNotExist()
            } finally {
                RaftDisplayPreferenceRuntime.resetForTest(null)
            }
        }

    @Test
    fun channelsEmptyHintSwitchesBetweenNoChannelsYetAndNoJoinedChannelsAndHidesWhileLoadingOrError() =
        runRobolectricComposeUiTest {
            var joinedOnly by mutableStateOf(false)
            var loading by mutableStateOf(false)
            var inlineError by mutableStateOf<RaftHomeInlineError?>(null)
            var channels by mutableStateOf<List<RaftHomeConversationItem>>(emptyList())

            setContent {
                val pager = remember { testPager() }
                CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                    RaftStructuralHomeShell(
                        currentServerId = "srv-empty",
                        currentServerName = "Empty Server",
                        channels = channels,
                        joinedChannelsOnly = joinedOnly,
                        showLoadingSkeletons = loading,
                        inlineError = inlineError,
                        showBottomBar = false,
                        searchAndActivityOnShellNav = true,
                        applyTopSafeArea = false,
                    )
                }
            }

            waitForIdle()
            onNodeWithText("No channels yet", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("No joined channels", useUnmergedTree = true).assertDoesNotExist()

            runOnIdle {
                channels = listOf(RaftHomeConversationItem(id = "c-unjoined", name = "random", kind = "channel", joined = false))
                joinedOnly = true
            }
            waitForIdle()
            onNodeWithText("No joined channels", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("No channels yet", useUnmergedTree = true).assertDoesNotExist()

            runOnIdle { loading = true }
            waitForIdle()
            onNodeWithText("No joined channels", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("No channels yet", useUnmergedTree = true).assertDoesNotExist()

            runOnIdle {
                loading = false
                inlineError = RaftHomeInlineError(title = "Could not refresh Home", detail = "Offline", code = "home_network")
            }
            waitForIdle()
            onNodeWithText("No joined channels", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("No channels yet", useUnmergedTree = true).assertDoesNotExist()
        }
}
