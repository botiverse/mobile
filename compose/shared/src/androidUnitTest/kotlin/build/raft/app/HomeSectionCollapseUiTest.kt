package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.InMemoryRaftKeyValueStore
import build.raft.app.data.KeyValueRaftHomeSectionCollapseStore
import build.raft.app.data.SettingsServerSidebarCustomSection
import build.raft.app.data.SettingsServerSidebarSectionPlacement
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Web parity (`sidebarCollapsedSections.ts`): a Home section stays collapsed when the app is
 * opened again, per signed-in user on this device.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h900dp")
class HomeSectionCollapseUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private fun testPager(): Pager =
        object : Pager() {}.apply {
            pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) })
        }

    @Test
    fun collapsedSectionsStayCollapsedWhenTheAppIsOpenedAgain() =
        runRobolectricComposeUiTest {
            val backing = InMemoryRaftKeyValueStore()
            var userId by mutableStateOf("user-1")
            var appOpen by mutableStateOf(1)
            setContent {
                // A new key drops everything the screen held in memory, as reopening the app does.
                key(appOpen, userId) {
                    val pager = remember { testPager() }
                    CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                        RaftStructuralHomeShell(
                            currentServerId = "srv-1",
                            currentServerName = "Test Server",
                            channels =
                                listOf(
                                    RaftHomeConversationItem(id = "c-1", name = "general", kind = "channel", joined = true),
                                    RaftHomeConversationItem(id = "c-2", name = "pinned-one", kind = "channel", joined = true),
                                    RaftHomeConversationItem(id = "c-3", name = "team-room", kind = "channel", joined = true),
                                ),
                            pinnedChannelIds = listOf("c-2"),
                            customSections = listOf(SettingsServerSidebarCustomSection(id = "sec-1", name = "Team")),
                            sectionPlacements =
                                listOf(SettingsServerSidebarSectionPlacement(kind = "channel", id = "c-3", sectionId = "sec-1", position = 0)),
                            sectionCollapseStore = remember { KeyValueRaftHomeSectionCollapseStore(backing, userId) },
                            showBottomBar = false,
                            searchAndActivityOnShellNav = true,
                            applyTopSafeArea = false,
                        )
                    }
                }
            }
            waitForIdle()
            listOf("general", "pinned-one", "team-room").forEach {
                onNodeWithText(it, useUnmergedTree = true).assertIsDisplayed()
            }

            onNodeWithText("Channels", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("Team", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText("general", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("team-room", useUnmergedTree = true).assertDoesNotExist()
            // The keys are web's.
            assertEquals("true", backing.getString("slock:sidebarCollapsed:user-1:channels"))
            assertEquals("true", backing.getString("slock:sidebarCollapsed:user-1:custom:sec-1"))

            runOnIdle { appOpen += 1 }
            waitForIdle()
            onNodeWithText("general", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("team-room", useUnmergedTree = true).assertDoesNotExist()
            onNodeWithText("pinned-one", useUnmergedTree = true).assertIsDisplayed()

            // Opening a section again is remembered too.
            onNodeWithText("Channels", useUnmergedTree = true).performClick()
            waitForIdle()
            runOnIdle { appOpen += 1 }
            waitForIdle()
            onNodeWithText("general", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithText("team-room", useUnmergedTree = true).assertDoesNotExist()

            // Another account on this device has its own choices.
            runOnIdle { userId = "user-2" }
            waitForIdle()
            onNodeWithText("team-room", useUnmergedTree = true).assertIsDisplayed()
        }
}
