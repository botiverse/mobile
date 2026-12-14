package build.raft.app

import build.raft.app.data.ProcessRaftHostNetworkState
import build.raft.app.data.RaftHeaderSyncStatus
import build.raft.app.data.realtime.ProcessRaftSocketDowntime
import build.raft.app.data.resolveRaftHeaderSyncStatus
import build.raft.app.shell.raftHeaderSyncStatusShowDelayMillis
import build.raft.designsystem.components.RaftHeaderStatusTitleDefaults
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RaftHeaderSyncStatusTest {
    @BeforeTest
    fun setUp() {
        ProcessRaftHostNetworkState.resetForTests()
        ProcessRaftSocketDowntime.resetForTests()
    }

    @AfterTest
    fun tearDown() {
        ProcessRaftHostNetworkState.resetForTests()
        ProcessRaftSocketDowntime.resetForTests()
    }

    @Test
    fun resolverFollowsTelegramStatusPriorityLadder() {
        assertEquals(
            RaftHeaderSyncStatus.WaitingForNetwork,
            resolveRaftHeaderSyncStatus(
                hostOnline = false,
                socketConnecting = true,
                updating = true,
                pullRefreshing = true,
            ),
        )
        assertEquals(
            RaftHeaderSyncStatus.Connecting,
            resolveRaftHeaderSyncStatus(
                hostOnline = true,
                socketConnecting = true,
                updating = true,
                pullRefreshing = true,
            ),
        )
        assertEquals(
            RaftHeaderSyncStatus.Updating,
            resolveRaftHeaderSyncStatus(
                hostOnline = true,
                socketConnecting = false,
                updating = true,
                pullRefreshing = false,
            ),
        )
        assertNull(
            resolveRaftHeaderSyncStatus(
                hostOnline = true,
                socketConnecting = false,
                updating = true,
                pullRefreshing = true,
            ),
        )
        assertNull(
            resolveRaftHeaderSyncStatus(
                hostOnline = true,
                socketConnecting = false,
                updating = false,
                pullRefreshing = false,
            ),
        )
    }

    @Test
    fun showDelayUsesConnectingThresholdForNetworkAndSocketAndDefaultForUpdating() {
        assertEquals(
            RaftHeaderStatusTitleDefaults.ConnectingShowDelayMillis,
            raftHeaderSyncStatusShowDelayMillis(RaftHeaderSyncStatus.WaitingForNetwork),
        )
        assertEquals(
            RaftHeaderStatusTitleDefaults.ConnectingShowDelayMillis,
            raftHeaderSyncStatusShowDelayMillis(RaftHeaderSyncStatus.Connecting),
        )
        assertEquals(
            RaftHeaderStatusTitleDefaults.ShowDelayMillis,
            raftHeaderSyncStatusShowDelayMillis(RaftHeaderSyncStatus.Updating),
        )
        assertEquals(
            RaftHeaderStatusTitleDefaults.ShowDelayMillis,
            raftHeaderSyncStatusShowDelayMillis(null),
        )
    }

    @Test
    fun processHostNetworkAndSocketDowntimeFlowsReflectTransitions() {
        assertTrue(ProcessRaftHostNetworkState.online.value)
        ProcessRaftHostNetworkState.update(false)
        assertFalse(ProcessRaftHostNetworkState.online.value)
        ProcessRaftHostNetworkState.update(true)
        assertTrue(ProcessRaftHostNetworkState.online.value)

        assertEquals(emptySet(), ProcessRaftSocketDowntime.disconnectedServerIds.value)
        ProcessRaftSocketDowntime.noteNotConnected("srv-a")
        assertEquals(setOf("srv-a"), ProcessRaftSocketDowntime.disconnectedServerIds.value)
        ProcessRaftSocketDowntime.noteNotConnected("srv-b")
        assertEquals(setOf("srv-a", "srv-b"), ProcessRaftSocketDowntime.disconnectedServerIds.value)
        ProcessRaftSocketDowntime.noteConnected("srv-a")
        assertEquals(setOf("srv-b"), ProcessRaftSocketDowntime.disconnectedServerIds.value)
        ProcessRaftSocketDowntime.clearServer("srv-b")
        assertEquals(emptySet(), ProcessRaftSocketDowntime.disconnectedServerIds.value)
    }
}
