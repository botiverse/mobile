package build.raft.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import build.raft.app.activity.ActivityToAnswerList
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.LocalRaftRealtimePullToRefreshOff
import build.raft.app.components.RaftStorePullToRefreshBox
import build.raft.app.components.rememberRaftRealtimePagePullToRefreshEnabled
import build.raft.app.data.SharedToAnswerState
import build.raft.app.data.ToAnswerStatus
import build.raft.app.thread.RaftThreadFileItem
import build.raft.app.thread.RaftThreadFilesPayload
import build.raft.app.thread.ThreadFilesContent
import build.raft.designsystem.theme.RaftAppearance
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * #proj-mobile:#501 (`mobile_realtime_pull_refresh_off_v0`): with the flag on, a pull on a page
 * realtime keeps current (Activity › To answer) refreshes nothing, while a page without realtime
 * (a channel's Files) still refreshes; with the flag off both pull as before. A realtime page's
 * list still scrolls both ways under the disabled box.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h800dp")
class RaftRealtimePullToRefreshUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private fun ComposeUiTest.show(flagOn: Boolean, content: @Composable () -> Unit) {
        build.raft.app.data.RaftAndroidSqlDatabaseContext.init(RuntimeEnvironment.getApplication())
        setContent {
            val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject()) } }
            CompositionLocalProvider(
                LocalActivity provides RaftPageActivity(pager),
                LocalRaftRealtimePullToRefreshOff provides flagOn,
            ) {
                RaftTheme(
                    appearance = RaftAppearance.Light,
                    scale = RaftScale.Compact,
                    pointerInput = RaftPointerInput.Touch,
                ) {
                    content()
                }
            }
        }
        mainClock.advanceTimeBy(1_000)
    }

    private fun ComposeUiTest.pullDown() {
        onRoot().performTouchInput {
            swipe(start = Offset(centerX, height * 0.15f), end = Offset(centerX, height * 0.85f), durationMillis = 600)
        }
        mainClock.advanceTimeBy(2_000)
    }

    @Composable
    private fun ToAnswerPage(onPull: () -> Unit) {
        ActivityToAnswerList(
            state = SharedToAnswerState(serverId = "srv-1", items = emptyList(), count = 0, status = ToAnswerStatus.Loaded),
            pullRefreshing = false,
            timeContext = null,
            onOpenItem = {},
            onRetry = {},
            onPullRefresh = onPull,
            modifier = Modifier.fillMaxSize(),
        )
    }

    @Composable
    private fun FilesPage(onPull: () -> Unit) {
        ThreadFilesContent(
            payload =
                RaftThreadFilesPayload(
                    instanceId = "files-pull",
                    status = "content",
                    items =
                        listOf(
                            RaftThreadFileItem(
                                attachmentId = "file-1",
                                messageId = "msg-1",
                                name = "notes.pdf",
                                sizeLabel = "4 KB",
                                createdAtLabel = "Jun 25, 18:17",
                                mimeType = "application/pdf",
                            )
                        ),
                ),
            onEvent = { action, _ -> if (action == "pullRefresh") onPull() },
        )
    }

    @Test
    fun flagOnRealtimePagePullDoesNotRefresh() = runRobolectricComposeUiTest {
        var pulls = 0
        show(flagOn = true) { ToAnswerPage { pulls += 1 } }
        pullDown()
        assertEquals(0, pulls, "To answer (realtime) does not pull to refresh with the flag on")
    }

    @Test
    fun flagOnPageWithoutRealtimeStillRefreshes() = runRobolectricComposeUiTest {
        var pulls = 0
        show(flagOn = true) { FilesPage { pulls += 1 } }
        pullDown()
        assertEquals(1, pulls, "Files (no realtime) keeps pull-to-refresh with the flag on")
    }

    @Test
    fun flagOffBothPagesRefreshAsBefore() = runRobolectricComposeUiTest {
        var realtimePulls = 0
        var filesPulls = 0
        var showFiles by mutableStateOf(false)
        show(flagOn = false) {
            if (showFiles) FilesPage { filesPulls += 1 } else ToAnswerPage { realtimePulls += 1 }
        }
        pullDown()
        assertEquals(1, realtimePulls, "To answer pulls to refresh with the flag off")
        showFiles = true
        mainClock.advanceTimeBy(1_000)
        pullDown()
        assertEquals(1, filesPulls, "Files pulls to refresh with the flag off")
    }

    @Test
    fun flagOnRealtimeListStillScrollsBothWays() = runRobolectricComposeUiTest {
        var pulls = 0
        lateinit var list: LazyListState
        show(flagOn = true) {
            list = rememberLazyListState()
            RaftStorePullToRefreshBox(
                refreshing = false,
                onRefresh = { pulls += 1 },
                modifier = Modifier.fillMaxSize(),
                enabled = rememberRaftRealtimePagePullToRefreshEnabled(),
            ) {
                LazyColumn(Modifier.fillMaxSize().testTag("realtime-list"), state = list) {
                    items((0 until 40).toList()) { index ->
                        Box(Modifier.fillMaxWidth().height(56.dp)) { BasicText("Row $index") }
                    }
                }
            }
        }
        onRoot().performTouchInput {
            swipe(start = Offset(centerX, height * 0.85f), end = Offset(centerX, height * 0.15f), durationMillis = 600)
        }
        mainClock.advanceTimeBy(2_000)
        assertTrue(list.firstVisibleItemIndex > 0, "the list scrolls down under the disabled box")
        repeat(4) { pullDown() }
        assertEquals(0, list.firstVisibleItemIndex, "and back up to the top")
        assertEquals(0, list.firstVisibleItemScrollOffset)
        assertEquals(0, pulls, "pulling past the top refreshes nothing")
    }
}
