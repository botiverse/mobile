package build.raft.app

import androidx.compose.ui.unit.dp
import build.raft.designsystem.theme.RaftPointerInput
import build.raft.designsystem.theme.RaftScale
import build.raft.designsystem.theme.raftControlMetrics
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Activity filter bar is the web's ActivityFilterRow (`PaneRow phone="list"`, botiverse/slock
 * #18377): raft-design's list toolbar line on a phone, the pane head height on the wide layout, so
 * its seam joins the strips under the conversation beside it.
 */
class ActivityFilterBarHeightTest {
    @Test
    fun aPhoneTakesTheWebsLineOf48AndTheSeam() {
        for (pointer in RaftPointerInput.entries) {
            assertEquals(49.dp, activityFilterBarHeight(RaftScale.Compact, pointer), "a phone, $pointer")
        }
    }

    @Test
    fun theWideLayoutTakesThePaneHeadHeight() {
        for (pointer in RaftPointerInput.entries) {
            assertEquals(
                raftControlMetrics(RaftScale.Wide, pointer).headHeight,
                activityFilterBarHeight(RaftScale.Wide, pointer),
                "wide, $pointer: the head of the pane beside it",
            )
        }
        assertEquals(48.dp, activityFilterBarHeight(RaftScale.Wide, RaftPointerInput.Touch), "wide, with a finger")
        assertEquals(44.dp, activityFilterBarHeight(RaftScale.Wide, RaftPointerInput.Fine), "wide, under a mouse")
    }
}
