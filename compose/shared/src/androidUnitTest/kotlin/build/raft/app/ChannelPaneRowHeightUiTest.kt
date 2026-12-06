package build.raft.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import build.raft.app.compat.json.JSONObject
import build.raft.app.compat.pager.LocalActivity
import build.raft.app.compat.pager.PageData
import build.raft.app.compat.pager.Pager
import build.raft.app.compat.pager.RaftPageActivity
import build.raft.app.components.RaftDesignSystemTheme
import build.raft.app.data.InboxFilter
import build.raft.designsystem.components.LocalRaftSpinnerStillStep
import build.raft.designsystem.text.RaftText
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The strips under a conversation's head (web `PaneRow phone="line"`, botiverse/slock #18359,
 * #triage:#779): one 40dp line on a phone; on a wide window the head height every pane shares
 * (48 by touch), seam included, so beside another pane's head their seams join. The screenshot
 * puts the announcement and conversion strips beside a pane head of that height.
 */
@OptIn(ExperimentalTestApi::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w1024dp-h600dp-xxhdpi")
class ChannelPaneRowHeightUiTest {
    @get:Rule
    val activities = RobolectricComposeActivityRule()

    private val running =
        ChannelConversionStripModel(
            showsStrip = true,
            stepIndex = 1,
            percent = 45,
            paused = false,
            statusNotice = null,
            failed = false,
            error = null,
            errorTraceId = null,
            offersCancel = true,
            offersRetry = false,
            busy = null,
        )

    @Composable
    private fun Host(content: @Composable () -> Unit) {
        val pager = remember { object : Pager() {}.apply { pageData = PageData(JSONObject().apply { put("slockVisualZeroSafeArea", true) }) } }
        CompositionLocalProvider(LocalActivity provides RaftPageActivity(pager), LocalRaftSpinnerStillStep provides 0) {
            RaftDesignSystemTheme { content() }
        }
    }

    @Composable
    private fun Strips(onHead: (Dp) -> Unit = {}) {
        onHead(RaftTheme.controls.headHeight)
        Column(Modifier.fillMaxWidth()) {
            ChannelAnnouncementStrip(channelAnnouncementFixture, "Bugen", onOpen = {}, onCopyLink = {}, onOpenSettings = {})
            ChannelConversionStatus(running, channelName = "lobby", onRetry = {}, onCancel = {}, onCheckStatus = {}, stepsInPopover = true)
        }
    }

    private fun heights(): Triple<Float, Float, Float> {
        var head = 0.dp
        var announcement = 0f
        var conversion = 0f
        runRobolectricComposeUiTest {
            setContent { Host { Strips { head = it } } }
            announcement = onNodeWithTag(ChannelAnnouncementTestTags.Strip, useUnmergedTree = true).getBoundsInRoot().let { (it.bottom - it.top).value }
            conversion = onNodeWithTag(ChannelConversionTestTags.Strip, useUnmergedTree = true).getBoundsInRoot().let { (it.bottom - it.top).value }
        }
        return Triple(head.value, announcement, conversion)
    }

    @Test
    fun wideStripsTakeThePaneHeadHeight() {
        val (head, announcement, conversion) = heights()
        assertEquals(48f, head, "a wide window by touch has the 48dp head")
        assertEquals(head, announcement, 0.5f, "announcement strip, seam included, is the pane head's height")
        assertEquals(head, conversion, 0.5f, "conversion strip, seam included, is the pane head's height")
    }

    @Test
    @Config(qualifiers = "w390dp-h800dp-xxhdpi")
    fun phoneStripsStayOneLine() {
        val (_, announcement, conversion) = heights()
        assertEquals(40f, announcement, 0.5f)
        assertEquals(40f, conversion, 0.5f)
    }

    /**
     * Activity's filter bar on the wide layout (web ActivityFilterRow, botiverse/slock #18377,
     * #triage:#781): the list sits beside the conversation it opens, so the bar is the pane head
     * height, seam included, as the strips under that conversation's head.
     */
    @Test
    fun wideActivityFilterBarTakesThePaneHeadHeight() {
        var head = 0.dp
        var bar = 0f
        runRobolectricComposeUiTest {
            setContent { Host { head = RaftTheme.controls.headHeight; ActivityFilterBar() } }
            bar = onNodeWithTag("inbox-toolbar", useUnmergedTree = true).getBoundsInRoot().let { (it.bottom - it.top).value }
        }
        assertEquals(48f, head.value, "a wide window by touch has the 48dp head")
        assertEquals(head.value, bar, 0.5f, "Activity's filter bar, seam included, is the pane head's height")
    }

    @Composable
    private fun ActivityFilterBar() =
        SharedActivityFilterBar(selectedFilter = InboxFilter.All, totalUnreadCount = 3, onFilterSelected = {}, onMarkAllRead = {})

    /** Activity's list beside a conversation: its filter bar's seam joins the conversation's strips. */
    @Test
    fun wideActivityBesideConversation() =
        RaftRobolectricScreenshot.capture("activity.filter.pane-row.wide", RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            Host {
                val colors = RaftTheme.colors
                Row(Modifier.fillMaxWidth().background(colors.layerCanvas)) {
                    Box(Modifier.width(380.dp)) { ActivityFilterBar() }
                    Box(Modifier.width(1.dp).height(160.dp).background(colors.lineSeam))
                    Box(Modifier.weight(1f)) { Strips() }
                }
            }
        }

    /** Beside a pane head (an Artifact's version row), the strips' seams join it. */
    @Test
    fun wideBesidePaneHead() =
        RaftRobolectricScreenshot.capture("channel.pane-row.wide", RaftAppAppearance.Light, reportDir = "build/reports/home-screenshots", activities = activities) {
            Host {
                val colors = RaftTheme.colors
                Row(Modifier.fillMaxWidth().background(colors.layerCanvas)) {
                    Box(Modifier.width(560.dp)) { Strips() }
                    Column(Modifier.weight(1f)) {
                        // A pane head: `controls.headHeight`, seam included, as every pane's head.
                        listOf("Version 3", "Files").forEach { label ->
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(RaftTheme.controls.headHeight)
                                    .background(colors.layerCanvas)
                                    .drawBehind {
                                        val y = size.height - 0.5.dp.toPx()
                                        drawLine(colors.lineSeam, Offset(0f, y), Offset(size.width, y), strokeWidth = 1.dp.toPx())
                                    }
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.CenterStart,
                            ) { RaftText(label) }
                        }
                    }
                }
            }
        }
}
