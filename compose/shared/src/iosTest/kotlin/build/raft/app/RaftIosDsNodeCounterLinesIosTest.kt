package build.raft.app

import build.raft.designsystem.components.RaftModifierCounters
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The iOS `SlockPerf` DS node counter lines (#proj-mobile:#548) are the ones Android's
 * `RaftPerformanceDiagnostics` logs, and none while the counters are off.
 */
class RaftIosDsNodeCounterLinesIosTest {
    @AfterTest
    fun tearDown() {
        RaftModifierCounters.enabled = false
        RaftModifierCounters.reset()
    }

    @Test
    fun linesAreTheSummaryForTheRouteLeftThenOnePerComponent() {
        assertEquals(
            listOf(
                "ds_nodes route=compose_thread ds_node_updates_count=2 ds_node_creates_count=7",
                "ds_node component=raftClickable creates=5 updates=2",
                "ds_node component=raftSafeArea creates=2 updates=0",
            ),
            raftDsNodeCounterLines(
                route = "compose_thread",
                summaryLine = "ds_node_updates_count=2 ds_node_creates_count=7",
                componentLines =
                    listOf(
                        "component=raftClickable creates=5 updates=2",
                        "component=raftSafeArea creates=2 updates=0",
                    ),
            ),
        )
    }

    @Test
    fun noLinesWhileTheCountersAreOff() {
        RaftModifierCounters.enabled = false
        assertTrue(RaftIosHostHooks.dsNodeCounterLines(route = "compose_thread").isEmpty())
    }

    @Test
    fun enablingLogsTheSummaryEvenBeforeAnyNodeWork() {
        RaftModifierCounters.reset()
        RaftIosHostHooks.enableDsNodeCounters()
        assertTrue(RaftModifierCounters.enabled)
        assertEquals(
            listOf("ds_nodes route=unknown ds_node_updates_count=0 ds_node_creates_count=0"),
            RaftIosHostHooks.dsNodeCounterLines(route = "unknown"),
        )
    }
}
