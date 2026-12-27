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
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.LocalRaftRealtimePullToRefreshOff
import build.raft.app.components.RaftStorePullToRefreshBox
import build.raft.app.components.enabled
import build.raft.app.components.rememberRaftRealtimePagePullToRefreshMode
import build.raft.app.components.silent
import build.raft.app.data.SharedToAnswerState
import build.raft.app.data.ToAnswerStatus
import build.raft.app.thread.RaftThreadFileItem
import build.raft.app.thread.RaftThreadFilesPayload
import build.raft.app.thread.ThreadFilesContent
import build.raft.designsystem.components.RaftPullToRefresh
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
 * #proj-mobile:#501, #512 (`mobile_realtime_pull_refresh_off_v0`): with the flag on, pulling a page
 * realtime keeps current (Activity › To answer) triggers no visible pull refresh (`onPullRefresh`)
 * and instead runs `onSilentRefresh` on release, while a page without realtime (a channel's Files)
 * still runs standard pull-to-refresh; with the flag off both run standard pull-to-refresh as
 * before. A realtime page's list still scrolls both ways under silent mode.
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
    private fun ToAnswerPage(
        onPull: () -> Unit,
        onSilentPull: () -> Unit = {},
    ) {
        ActivityToAnswerList(
            state = SharedToAnswerState(serverId = "srv-1", items = emptyList(), count = 0, status = ToAnswerStatus.Loaded),
            pullRefreshing = false,
            timeContext = null,
            onOpenItem = {},
            onRetry = {},
            onPullRefresh = onPull,
            onSilentRefresh = onSilentPull,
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
    fun flagOnRealtimePagePullTriggersSilentRefreshWithoutStandardPull() = runRobolectricComposeUiTest {
        var pulls = 0
        var silentPulls = 0
        show(flagOn = true) { ToAnswerPage(onPull = { pulls += 1 }, onSilentPull = { silentPulls += 1 }) }
        pullDown()
        assertEquals(0, pulls, "To answer (realtime) does not trigger standard pull-to-refresh with the flag on")
        assertEquals(1, silentPulls, "To answer (realtime) triggers silent background sync on release with the flag on")
    }

    @Test
    fun flagOnRealtimePageDragDownThenBackUpCancelsSilentRefresh() = runRobolectricComposeUiTest {
        var pulls = 0
        var silentPulls = 0
        show(flagOn = true) { ToAnswerPage(onPull = { pulls += 1 }, onSilentPull = { silentPulls += 1 }) }
        onRoot().performTouchInput {
            down(Offset(centerX, height * 0.15f))
            moveTo(Offset(centerX, height * 0.85f), delayMillis = 300)
            moveTo(Offset(centerX, height * 0.15f), delayMillis = 300)
            up()
        }
        mainClock.advanceTimeBy(2_000)
        assertEquals(0, pulls)
        assertEquals(0, silentPulls, "dragging back up before release must cancel silent pull sync")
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
        var realtimeSilentPulls = 0
        var filesPulls = 0
        var showFiles by mutableStateOf(false)
        show(flagOn = false) {
            if (showFiles) {
                FilesPage { filesPulls += 1 }
            } else {
                ToAnswerPage(onPull = { realtimePulls += 1 }, onSilentPull = { realtimeSilentPulls += 1 })
            }
        }
        pullDown()
        assertEquals(1, realtimePulls, "To answer pulls to refresh with the flag off")
        assertEquals(0, realtimeSilentPulls, "To answer does not use silent pull with the flag off")
        showFiles = true
        mainClock.advanceTimeBy(1_000)
        pullDown()
        assertEquals(1, filesPulls, "Files pulls to refresh with the flag off")
    }

    @Test
    fun flagOnRealtimeListStillScrollsBothWays() = runRobolectricComposeUiTest {
        var pulls = 0
        var silentPulls = 0
        lateinit var list: LazyListState
        show(flagOn = true) {
            list = rememberLazyListState()
            val pullMode = rememberRaftRealtimePagePullToRefreshMode()
            RaftStorePullToRefreshBox(
                refreshing = false,
                onRefresh = { pulls += 1 },
                modifier = Modifier.fillMaxSize(),
                enabled = pullMode.enabled,
                silent = pullMode.silent,
                onSilentRefresh = { silentPulls += 1 },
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
        assertTrue(list.firstVisibleItemIndex > 0, "the list scrolls down under silent pull mode")
        repeat(4) { pullDown() }
        assertEquals(0, list.firstVisibleItemIndex, "and back up to the top")
        assertEquals(0, list.firstVisibleItemScrollOffset)
        assertEquals(0, pulls, "pulling past the top never triggers standard pull-to-refresh")
        assertTrue(silentPulls > 0, "pulling past the top triggers silent background sync")
    }

    @Test
    fun flagOnAndroidSilentShortPullReportsBelowThresholdIgnored() = runRobolectricComposeUiTest {
        var pulls = 0
        var silentPulls = 0
        val ignored = mutableListOf<String>()
        show(flagOn = true) {
            val list = rememberLazyListState()
            val pullMode = rememberRaftRealtimePagePullToRefreshMode()
            RaftPullToRefresh(
                isRefreshing = false,
                onRefresh = { pulls += 1 },
                modifier = Modifier.fillMaxSize(),
                enabled = pullMode.enabled,
                silent = pullMode.silent,
                onSilentRefresh = { silentPulls += 1 },
                onPullIgnored = { reason -> ignored += reason },
            ) {
                LazyColumn(Modifier.fillMaxSize().testTag("silent-ignored-list"), state = list) {
                    items((0 until 20).toList()) { index ->
                        Box(Modifier.fillMaxWidth().height(56.dp)) { BasicText("Row $index") }
                    }
                }
            }
        }
        // Short pull (~100 dp): past the 25% min-ignored floor (40 dp) but under the 160 dp trigger.
        onRoot().performTouchInput {
            val shortDelta = 100.dp.toPx()
            swipe(
                start = Offset(centerX, height * 0.15f),
                end = Offset(centerX, height * 0.15f + shortDelta),
                durationMillis = 400,
            )
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals(0, pulls)
        assertEquals(0, silentPulls)
        assertEquals(listOf("below_threshold"), ignored)

        // Full pull past threshold while at top triggers silent refresh and does not report ignored.
        pullDown()
        assertEquals(0, pulls)
        assertEquals(1, silentPulls)
        assertEquals(listOf("below_threshold"), ignored)

        // Dragging down then all the way back up cancels the pull cleanly without logging ignored.
        onRoot().performTouchInput {
            down(Offset(centerX, height * 0.15f))
            moveTo(Offset(centerX, height * 0.85f), delayMillis = 300)
            moveTo(Offset(centerX, height * 0.15f), delayMillis = 300)
            up()
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals(0, pulls)
        assertEquals(1, silentPulls)
        assertEquals(listOf("below_threshold"), ignored)
    }

    @Test
    fun flagOnAndroidSilentDisabledPastThresholdReportsDisabledIgnored() = runRobolectricComposeUiTest {
        var pulls = 0
        var silentPulls = 0
        val ignored = mutableListOf<String>()
        show(flagOn = true) {
            val list = rememberLazyListState()
            RaftPullToRefresh(
                isRefreshing = false,
                onRefresh = { pulls += 1 },
                modifier = Modifier.fillMaxSize(),
                enabled = false,
                silent = true,
                onSilentRefresh = { silentPulls += 1 },
                onPullIgnored = { reason -> ignored += reason },
            ) {
                LazyColumn(Modifier.fillMaxSize().testTag("silent-disabled-list"), state = list) {
                    items((0 until 20).toList()) { index ->
                        Box(Modifier.fillMaxWidth().height(56.dp)) { BasicText("Row $index") }
                    }
                }
            }
        }
        // Short pull while disabled does not report disabled or below_threshold.
        onRoot().performTouchInput {
            val shortDelta = 100.dp.toPx()
            swipe(
                start = Offset(centerX, height * 0.15f),
                end = Offset(centerX, height * 0.15f + shortDelta),
                durationMillis = 400,
            )
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals(0, pulls)
        assertEquals(0, silentPulls)
        assertEquals(emptyList(), ignored)

        // Full pull past threshold while disabled reports disabled and starts nothing.
        pullDown()
        assertEquals(0, pulls)
        assertEquals(0, silentPulls)
        assertEquals(listOf("disabled"), ignored)
    }

    @Test
    fun androidMouseWheelScrollAtTopNeverTriggersStandardOrSilentPullToRefresh() = runRobolectricComposeUiTest {
        var standardPulls = 0
        var silentPulls = 0
        val ignored = mutableListOf<String>()
        var silent by mutableStateOf(false)
        lateinit var list: LazyListState
        show(flagOn = false) {
            list = rememberLazyListState()
            RaftPullToRefresh(
                isRefreshing = false,
                onRefresh = { standardPulls += 1 },
                modifier = Modifier.fillMaxSize(),
                enabled = true,
                silent = silent,
                onSilentRefresh = { silentPulls += 1 },
                onPullIgnored = { reason -> ignored += reason },
            ) {
                LazyColumn(Modifier.fillMaxSize().testTag("wheel-pull-list"), state = list) {
                    items((0 until 20).toList()) { index ->
                        Box(Modifier.fillMaxWidth().height(56.dp)) { BasicText("Row $index") }
                    }
                }
            }
        }
        // Standard Material pull-to-refresh: scroll down off top first (so canScrollBackward is
        // true and nested scroll runs), then overshoot past top with a mouse wheel scroll. Without
        // pointerScrollGate, Material pullToRefresh accumulates the wheel overscroll so a
        // subsequent short touch pull (below the 80 dp threshold) falsely triggers onRefresh.
        onRoot().performMouseInput {
            moveTo(center)
            scroll(3f)
        }
        mainClock.advanceTimeBy(500)
        assertTrue(
            list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0,
            "wheel scroll(3f) must scroll off the top so canScrollBackward is true",
        )
        onRoot().performMouseInput {
            moveTo(center)
            scroll(-15f)
        }
        mainClock.advanceTimeBy(500)
        assertEquals(0, list.firstVisibleItemIndex, "wheel scroll(-15f) must overshoot back to top")
        assertEquals(0, list.firstVisibleItemScrollOffset, "wheel scroll(-15f) must overshoot back to offset 0")
        onRoot().performTouchInput {
            val shortDelta = 60.dp.toPx()
            swipe(
                start = Offset(centerX, height * 0.15f),
                end = Offset(centerX, height * 0.15f + shortDelta),
                durationMillis = 300,
            )
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals(0, standardPulls, "mouse wheel overshoot plus a sub-threshold touch pull must not trigger Material pull-to-refresh")

        // Full touch pull right after wheel scroll still works normally.
        pullDown()
        assertEquals(1, standardPulls, "touch pull-to-refresh must still work after mouse wheel scroll")

        // Silent Material mode: same off-top -> wheel-overshoot sequence must not trigger silent
        // sync or ignored callbacks, and a subsequent touch pull still works.
        silent = true
        mainClock.advanceTimeBy(500)
        onRoot().performMouseInput {
            moveTo(center)
            scroll(3f)
        }
        mainClock.advanceTimeBy(500)
        assertTrue(
            list.firstVisibleItemIndex > 0 || list.firstVisibleItemScrollOffset > 0,
            "silent mode wheel scroll(3f) must scroll off top",
        )
        onRoot().performMouseInput {
            moveTo(center)
            scroll(-15f)
        }
        mainClock.advanceTimeBy(1_000)
        assertEquals(0, list.firstVisibleItemIndex)
        assertEquals(0, list.firstVisibleItemScrollOffset)
        assertEquals(0, silentPulls, "mouse wheel overshoot at top must not trigger silent pull sync")
        assertEquals(emptyList(), ignored, "mouse wheel overshoot at top must not emit pull-ignored telemetry")

        // Touch pull in silent mode still works after wheel scroll.
        pullDown()
        assertEquals(1, silentPulls, "touch silent pull must still work after mouse wheel scroll")
    }
}
