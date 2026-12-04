package build.raft.designsystem

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import build.raft.designsystem.components.RaftModifierCounters
import build.raft.designsystem.components.raftClickable
import build.raft.designsystem.components.raftCopyable
import build.raft.designsystem.components.raftScrollbar
import build.raft.designsystem.theme.RaftTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * `ds_list_scroll` (#proj-mobile:#548, from #547's perf plan): a LazyColumn of 200 DS rows, scrolled
 * through and back three times, then ticked with a state every row reads but no modifier takes.
 * The ticks must update no DS modifier node (each element compares equal for the same arguments),
 * and a row coming into view creates at most [NodesPerRow].
 */
@OptIn(ExperimentalTestApi::class)
class RaftDsListScrollGateTest {
    private companion object {
        const val Rows = 200

        /**
         * Counted elements in one scenario row: raftClickable on the row (focus ring + clickable),
         * raftCopyable on its id, raftClickable on its 32dp action (focus ring + clickable).
         */
        const val NodesPerRow = 5
    }

    private fun counts(): String =
        "${RaftModifierCounters.summaryLine()} [${RaftModifierCounters.componentLines().joinToString("; ")}]"

    @Test
    fun unchangedArgumentTicksUpdateNoDsNode() {
        RaftModifierCounters.reset()
        RaftModifierCounters.enabled = true
        try {
            runComposeUiTest {
                var tick by mutableIntStateOf(0)
                val clicked = mutableIntStateOf(-1)
                var binds = 0
                var rowRecompositions = 0
                setContent {
                    RaftTheme {
                        val state = rememberLazyListState()
                        LazyColumn(Modifier.testTag("list").size(360.dp, 640.dp).raftScrollbar(state), state = state) {
                            items(Rows, key = { it }) { i ->
                                DisposableEffect(i) {
                                    binds++
                                    onDispose {}
                                }
                                SideEffect { rowRecompositions++ }
                                Row(Modifier.fillMaxWidth().height(56.dp).raftClickable(onClick = { clicked.intValue = i })) {
                                    Text("Row $i · $tick")
                                    Text("id-$i", Modifier.raftCopyable("id-$i"))
                                    Box(Modifier.size(32.dp).raftClickable(onClick = { clicked.intValue = -i }, shape = CircleShape))
                                }
                            }
                        }
                    }
                }
                waitForIdle()
                val list = onNodeWithTag("list")
                repeat(3) {
                    for (index in 0 until Rows step 8) list.performScrollToIndex(index)
                    list.performScrollToIndex(Rows - 1)
                    for (index in Rows - 1 downTo 0 step 8) list.performScrollToIndex(index)
                    list.performScrollToIndex(0)
                }
                waitForIdle()
                // The theme and the list's scrollbar are created once; each bound row adds at most its own.
                assertTrue(binds > 0, "rows were bound")
                assertTrue(
                    RaftModifierCounters.createCount <= NodesPerRow * binds + 16,
                    "node creates per row bind over $NodesPerRow: $binds binds, ${counts()}",
                )

                RaftModifierCounters.reset()
                val before = rowRecompositions
                repeat(10) {
                    tick++
                    waitForIdle()
                }
                assertTrue(rowRecompositions > before, "the ticks recomposed the visible rows")
                assertEquals(0, RaftModifierCounters.updateCount, "unchanged-argument ticks updated DS nodes: ${counts()}")
                assertEquals(0, RaftModifierCounters.createCount, "unchanged-argument ticks created DS nodes: ${counts()}")
            }
        } finally {
            RaftModifierCounters.enabled = false
            RaftModifierCounters.reset()
        }
    }

    @Test
    fun countersAreOffByDefaultAndCountWhenOn() {
        RaftModifierCounters.reset()
        runComposeUiTest {
            var on by mutableIntStateOf(0)
            setContent {
                RaftTheme {
                    Box(Modifier.size(40.dp).raftClickable(onClick = {}, enabled = on % 2 == 0))
                }
            }
            waitForIdle()
            assertEquals(0, RaftModifierCounters.createCount, "off: nothing counted")
            RaftModifierCounters.enabled = true
            try {
                on++
                waitForIdle()
                assertTrue(RaftModifierCounters.updateCount > 0, "a changed argument updates: ${counts()}")
                assertEquals(
                    "ds_node_updates_count=${RaftModifierCounters.updateCount} ds_node_creates_count=0",
                    RaftModifierCounters.summaryLine(),
                )
            } finally {
                RaftModifierCounters.enabled = false
                RaftModifierCounters.reset()
            }
        }
    }
}
