package build.raft.app

import build.raft.app.data.DataResult
import build.raft.app.data.SharedTaskFactFoldOutcome
import build.raft.app.data.SharedTasksDataStore
import build.raft.app.data.SharedTasksScope
import build.raft.app.data.TaskSnapshot
import build.raft.app.data.parseSharedServerTasksPayload
import build.raft.app.data.realtime.RealtimeEventMapper
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberKind
import build.raft.app.model.MessageId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.model.TaskUpdated
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.ThreadMessageSourceTaskItem
import build.raft.app.thread.emptyThreadLinkedTasksProjection
import build.raft.app.thread.sourceTaskById
import build.raft.app.thread.sourceTasksFor
import build.raft.app.thread.threadSourceTaskLists
import build.raft.app.thread.toThreadMessageSourceTaskItem
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Task v2: the tasks listed under their source message (slock staging 2618da4f
 * `packages/web/src/components/message/ChatPanel.tsx` `tasksByMessageId` / `taskListsByMessageId`,
 * `ThreadPanel.tsx` `parentSourceTasks`, `components/task/TaskChipList.tsx`), with task DTOs shaped
 * as `packages/server/src/services/taskService.ts` projects them (`sourceMessageId` falls back to
 * the pre-v2 host message server-side) and `task:updated` as `services/taskRealtimeEvents.ts`
 * emits it (`{ channelId, task }`, the full task DTO).
 */
class ThreadMessageSourceTasksTest {
    @Test
    fun tasksHangUnderTheirSourceMessageAsWebDoes() {
        val tasks =
            listOf(
                // Two v2 tasks from one message, out of number order.
                parsed(taskJson(id = "t-12", number = 12, source = "msg-a")),
                parsed(taskJson(id = "t-11", number = 11, source = "msg-a")),
                // A pre-v2 task: hosted by its message (the server's sourceMessageId is that host).
                parsed(taskJson(id = "t-5", number = 5, source = "msg-b", host = "msg-b", anchored = false, conversation = null)),
                // A v2 task with no source message (made in the channel's task list): explicit null.
                parsed(taskJson(id = "t-9", number = 9, source = null)),
                // A pre-v2 task hosted by msg-a, beside its v2 tasks.
                parsed(taskJson(id = "t-3", number = 3, source = "msg-a", host = "msg-a", anchored = false, conversation = null)),
                // A legacy task (no host, no conversation) the server still names a source for.
                parsed(taskJson(id = "t-2", number = 2, source = "msg-c", anchored = false, conversation = null, legacy = true)),
                // An older DTO without the field: falls back to its host message.
                parsed(taskJson(id = "t-7", number = 7, source = null, host = "msg-d", anchored = false, conversation = null, reportSource = false)),
            )
        assertEquals(
            mapOf("msg-a" to listOf(3, 11, 12), "msg-b" to listOf(5), "msg-c" to listOf(2), "msg-d" to listOf(7)),
            tasks.threadSourceTaskLists().mapValues { (_, list) -> list.map { it.taskNumber } },
        )

        // The row lookup finds a listed task by id, and a message lists what the map holds.
        val projection = emptyThreadLinkedTasksProjection().copy(sourceTaskLists = tasks.threadSourceTaskLists())
        assertEquals("t-5", projection.sourceTaskById("t-5")?.id?.value)
        assertNull(projection.sourceTaskById("t-9"))
        assertEquals(listOf("t-3", "t-11", "t-12"), projection.sourceTasksFor(message("msg-a")).map { it.taskId })
        assertTrue(projection.sourceTasksFor(message("msg-z")).isEmpty())
    }

    @Test
    fun aRowShowsNumberTitleRepliesAssigneeAndStatus() {
        // (task JSON, viewer, expected row)
        data class Case(val name: String, val json: String, val viewer: String?, val expected: ThreadMessageSourceTaskItem)
        val cases =
            listOf(
                Case(
                    "agent assignee, own conversation with replies",
                    taskJson(id = "t-11", number = 11, source = "msg-a", replies = 8, claimedType = "agent", claimedId = "agent-1", claimedName = "Codex-Android-DevOPS", status = "in_review"),
                    viewer = "user-1",
                    ThreadMessageSourceTaskItem(
                        taskId = "t-11",
                        taskNumber = 11,
                        title = "Task 11",
                        status = TaskStatus.InReview,
                        replyCount = 8,
                        assigneeId = "agent-1",
                        assigneeKind = MemberKind.Agent,
                        assigneeName = "Codex-Android-DevOPS",
                        assigneeIsViewer = false,
                        messageId = null,
                        conversationChannelId = "conv-t-11",
                        channelId = "channel-1",
                    ),
                ),
                Case(
                    "the reader is the assignee",
                    taskJson(id = "t-12", number = 12, source = "msg-a", claimedType = "user", claimedId = "user-1", claimedName = "artin"),
                    viewer = "user-1",
                    ThreadMessageSourceTaskItem(
                        taskId = "t-12",
                        taskNumber = 12,
                        title = "Task 12",
                        status = TaskStatus.InProgress,
                        replyCount = 0,
                        assigneeId = "user-1",
                        assigneeKind = MemberKind.Human,
                        assigneeName = "artin",
                        assigneeIsViewer = true,
                        messageId = null,
                        conversationChannelId = "conv-t-12",
                        channelId = "channel-1",
                    ),
                ),
                Case(
                    "unassigned pre-v2 task: no own conversation, so no count",
                    taskJson(id = "t-5", number = 5, source = "msg-b", host = "msg-b", anchored = false, conversation = null, replies = 3, status = "todo"),
                    viewer = "user-1",
                    ThreadMessageSourceTaskItem(
                        taskId = "t-5",
                        taskNumber = 5,
                        title = "Task 5",
                        status = TaskStatus.Todo,
                        replyCount = 0,
                        assigneeId = null,
                        assigneeKind = null,
                        assigneeName = null,
                        assigneeIsViewer = false,
                        messageId = "msg-b",
                        conversationChannelId = null,
                        channelId = "channel-1",
                    ),
                ),
                Case(
                    "v2 task with omitted reply count marks row unknown for lazy fetch",
                    taskJson(id = "t-13", number = 13, source = "msg-a", replies = null, status = "todo"),
                    viewer = "user-1",
                    ThreadMessageSourceTaskItem(
                        taskId = "t-13",
                        taskNumber = 13,
                        title = "Task 13",
                        status = TaskStatus.Todo,
                        replyCount = 0,
                        assigneeId = null,
                        assigneeKind = null,
                        assigneeName = null,
                        assigneeIsViewer = false,
                        messageId = null,
                        conversationChannelId = "conv-t-13",
                        channelId = "channel-1",
                        replyCountUnknown = true,
                    ),
                ),
            )
        cases.forEach { case ->
            assertEquals(case.expected, parsed(case.json).toThreadMessageSourceTaskItem(case.viewer), case.name)
        }
    }

    @Test
    fun taskUpdatedFramesMoveTheRowsStatusAndAssigneeLive() = runTest {
        val store = SharedTasksDataStore()
        val scope = SharedTasksScope.Channel(ChannelId("channel-1"))
        store.loadSnapshot("server-1", scope, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = listOf(parsed(taskJson(id = "t-11", number = 11, source = "msg-a"))), summaryCounts = emptyMap()))
        }
        fun row() =
            store.projection("server-1", scope).tasks.threadSourceTaskLists()["msg-a"]
                ?.single()?.toThreadMessageSourceTaskItem(viewerUserId = "user-1")
        assertEquals(TaskStatus.InProgress to null, row()?.let { it.status to it.assigneeName })

        val mapper = RealtimeEventMapper()
        fun frame(json: String) = assertIs<TaskUpdated>(mapper.map(RealtimeSocketEvents.TaskUpdated, """{"channelId":"channel-1","task":$json}""")).task
        // Claimed and sent to review (the server's full DTO, which names the source message).
        val claimed = frame(taskJson(id = "t-11", number = 11, source = "msg-a", status = "in_review", claimedType = "agent", claimedId = "agent-1", claimedName = "Codex-Android-DevOPS", revision = 4))
        assertEquals(MessageId("msg-a"), claimed.sourceMessageId)
        assertEquals(SharedTaskFactFoldOutcome.Accepted, store.upsertTaskForCurrentServer("server-1", claimed))
        assertEquals(TaskStatus.InReview to "Codex-Android-DevOPS", row()?.let { it.status to it.assigneeName })

        // A copy without the field (an older frame) keeps the task under its message.
        val done = frame(taskJson(id = "t-11", number = 11, source = null, status = "done", revision = 5, reportSource = false))
        assertEquals(SharedTaskFactFoldOutcome.Accepted, store.upsertTaskForCurrentServer("server-1", done))
        assertEquals(TaskStatus.Done to null, row()?.let { it.status to it.assigneeName })
    }

    private fun parsed(json: String): TaskSummary =
        parseSharedServerTasksPayload("""{"tasks":[$json]}""")?.tasks?.single() ?: error("task dropped: $json")

    private fun taskJson(
        id: String,
        number: Int,
        source: String?,
        host: String? = null,
        anchored: Boolean = true,
        conversation: String? = "conv-$id",
        replies: Int? = 0,
        status: String = "in_progress",
        claimedType: String? = null,
        claimedId: String? = null,
        claimedName: String? = null,
        revision: Long = 3,
        legacy: Boolean = false,
        reportSource: Boolean = true,
        channelType: String = "channel",
    ): String =
        """
        {"id":"$id","messageId":"${host ?: id}","hostMessageId":${host.json()},${if (reportSource) "\"sourceMessageId\":${source.json()}," else ""}
         ${if (replies != null) "\"conversationReplyCount\":$replies," else ""}"conversationChannelId":${conversation.json()},"conversationAnchored":$anchored,
         "channelId":"channel-1","channelName":"general","channelType":"$channelType","taskNumber":$number,
         "title":"Task $number","description":null,"status":"$status",
         "createdByType":"user","createdById":"user-1","createdByName":"artin","createdByHandle":"artin",
         "createdByMembershipStatus":"active","claimedByType":${claimedType.json()},"claimedById":${claimedId.json()},
         "claimedByName":${claimedName.json()},"claimedAt":null,"completedAt":null,
         "createdAt":"2026-10-28T09:00:00.000Z","updatedAt":"2026-10-28T09:30:00.000Z","revision":$revision,"isLegacy":$legacy}
        """.trimIndent()

    private fun message(id: String) = RaftThreadMessageItem(id = id, authorId = "user-1", authorName = "artin")

    private fun String?.json(): String = this?.let { "\"$it\"" } ?: "null"
}
