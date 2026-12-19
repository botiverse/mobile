package build.raft.app.tasks

import build.raft.app.model.TaskId
import build.raft.app.taskReplyCountRequestsByChannel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TaskReplyCountRequestsByChannelTest {
    @Test
    fun groupsOneListsUnknownCountsByChannelInOrder() {
        val requests =
            taskReplyCountRequestsByChannel(
                listOf(
                    "ch-1" to "t-1",
                    "ch-2" to "t-9",
                    " ch-1 " to "t-2",
                    "ch-1" to "t-1",
                ),
            )
        assertEquals(listOf("ch-1", "ch-2"), requests.keys.toList())
        assertEquals(listOf(TaskId("t-1"), TaskId("t-2")), requests["ch-1"])
        assertEquals(listOf(TaskId("t-9")), requests["ch-2"])
    }

    @Test
    fun dropsRowsWithoutAChannelOrTask() {
        assertTrue(taskReplyCountRequestsByChannel(listOf(null to "t-1", "" to "t-2", "ch-1" to " ")).isEmpty())
    }
}
