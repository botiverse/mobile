package build.raft.designsystem

import build.raft.designsystem.components.RaftListRowPosition
import build.raft.designsystem.components.raftListRowPosition
import kotlin.test.Test
import kotlin.test.assertEquals

class RaftListRowGroupItemTest {
    @Test
    fun positionCoversSingleFirstMiddleAndLast() {
        assertEquals(RaftListRowPosition.Single, raftListRowPosition(0, 1))
        assertEquals(RaftListRowPosition.First, raftListRowPosition(0, 2))
        assertEquals(RaftListRowPosition.Last, raftListRowPosition(1, 2))
        assertEquals(RaftListRowPosition.First, raftListRowPosition(0, 3))
        assertEquals(RaftListRowPosition.Middle, raftListRowPosition(1, 3))
        assertEquals(RaftListRowPosition.Last, raftListRowPosition(2, 3))
        assertEquals(RaftListRowPosition.Middle, raftListRowPosition(1200, 2500))
        assertEquals(RaftListRowPosition.Last, raftListRowPosition(2499, 2500))
    }
}
