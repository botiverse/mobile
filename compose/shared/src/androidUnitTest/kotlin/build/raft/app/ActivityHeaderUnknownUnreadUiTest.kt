package build.raft.app

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.RaftAndroidSqlDatabaseContext
import build.raft.app.data.SharedActivityState
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * botiverse/slock #19798 (#wg-mobile-sync:#599): the Activity header says nothing, rather than
 * "0 unread", until a list has been read or restored, and does not move when the count arrives.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class ActivityHeaderUnknownUnreadUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private fun ComposeUiTest.checkUnknownThenKnown(scale: RaftScale, mainTab: Boolean, toAnswerEnabled: Boolean) {
        RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        var count by mutableStateOf<Int?>(null)
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager)) {
                RaftTheme(appearance = RaftAppearance.Light, scale = scale, pointerInput = RaftPointerInput.Touch) {
                    SharedActivityHeader(
                        totalUnreadCount = count,
                        onClose = if (mainTab) null else ({}),
                        topSafeAreaPadding = 0.dp,
                        refreshing = false,
                        mainTab = mainTab,
                        toAnswerEnabled = toAnswerEnabled,
                        toAnswerCount = 2,
                        onSelectUnreadFilter = {},
                        onSelectToAnswerFilter = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithText("unread", substring = true, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("to answer", substring = true, useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText(RaftHeaderBlankSubtitle, substring = true, useUnmergedTree = true).assertDoesNotExist()
        val titleBefore = onNodeWithText("Activity", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val headBefore = onNodeWithTag("inbox-header", useUnmergedTree = true).getUnclippedBoundsInRoot()

        runOnIdle { count = 0 }
        waitForIdle()

        onNodeWithText("0 unread", useUnmergedTree = true).assertExists()
        assertEquals(titleBefore, onNodeWithText("Activity", useUnmergedTree = true).getUnclippedBoundsInRoot())
        assertEquals(headBefore, onNodeWithTag("inbox-header", useUnmergedTree = true).getUnclippedBoundsInRoot())
    }

    @Test
    fun phoneTabHeadKeepsItsLineEmptyUntilTheCountIsKnown() =
        runRobolectricComposeUiTest { checkUnknownThenKnown(RaftScale.Compact, mainTab = true, toAnswerEnabled = false) }

    @Test
    fun phoneTabHeadWithCountButtonsShowsNoneUntilTheCountIsKnown() =
        runRobolectricComposeUiTest { checkUnknownThenKnown(RaftScale.Compact, mainTab = true, toAnswerEnabled = true) }

    @Test
    fun wideColumnHeadShowsNoCountUntilItIsKnown() =
        runRobolectricComposeUiTest { checkUnknownThenKnown(RaftScale.Wide, mainTab = true, toAnswerEnabled = false) }

    @Test
    fun pushedHeadShowsNoCountUntilItIsKnown() =
        runRobolectricComposeUiTest { checkUnknownThenKnown(RaftScale.Compact, mainTab = false, toAnswerEnabled = false) }

    @Test
    fun theLastKnownCountStaysWhileAnotherFilterLoadsButNotOnAnotherServer() =
        runRobolectricComposeUiTest {
            var serverId by mutableStateOf("server-1")
            var state by mutableStateOf(SharedActivityState(errorCode = "server_unavailable"))
            var shown: Int? = -1
            setContent { shown = rememberActivityHeaderUnreadCount(state, serverId) }
            waitForIdle()
            assertEquals(null, shown, "the first load failed")

            runOnIdle {
                state =
                    SharedActivityState(
                        snapshot =
                            InboxSnapshot(
                                server = ServerSummary(id = ServerId("server-1"), name = "Raft", slug = "raft"),
                                items = emptyList(),
                                totalUnreadCount = 3,
                            )
                    )
            }
            waitForIdle()
            assertEquals(3, shown)

            runOnIdle { state = SharedActivityState(selectedFilter = InboxFilter.Unread, loading = true) }
            waitForIdle()
            assertEquals(3, shown)

            runOnIdle { serverId = "server-2" }
            waitForIdle()
            assertEquals(null, shown)
        }
}
