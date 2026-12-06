package build.raft.app

import build.raft.app.data.SharedTasksDataStoreStatus
import build.raft.app.data.SharedTasksProjectionSlice
import build.raft.app.markdown.threadInlineTagMatches
import build.raft.app.markdown.withRaftMarkdownOwnTaskStatus
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.ThreadLinkedTaskReferences
import build.raft.app.thread.isKnownThreadMarkdownTag
import build.raft.app.thread.markdownTaskContextChannelId
import build.raft.app.thread.shouldLoadMarkdownTaskContextTasks
import build.raft.app.thread.threadLinkedTasksByMessageLookup
import build.raft.app.thread.threadLinkedTasksProjection
import build.raft.app.thread.threadMarkdownTaskRefStatuses
import build.raft.app.thread.threadMarkdownTaskStatusesByNumber
import build.raft.app.thread.threadSourceTaskLists
import build.raft.app.thread.threadTaskTitlesByNumber
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ThreadMarkdownTaskStatusesTest {
    private fun task(number: Int, status: TaskStatus, channelId: String = "ch-here") =
        TaskSummary(
            id = TaskId("task-$number-$status-$channelId"),
            title = "t",
            status = status,
            taskNumber = number,
            updatedAtLabel = "now",
            channelId = ChannelId(channelId),
        )

    @Test
    fun channelBeatsServer() {
        val statuses =
            threadMarkdownTaskStatusesByNumber(
                channelTasks = listOf(task(1, TaskStatus.Done)),
                serverTasks = listOf(task(1, TaskStatus.Todo), task(2, TaskStatus.InReview)),
                loaded = true,
                currentChannelId = "ch-here",
            )
        assertEquals(mapOf(1 to TaskStatus.Done, 2 to TaskStatus.InReview), statuses)
    }

    @Test
    fun ownLinkedTaskBeatsChannelForThatMessageOnly() {
        val thread =
            threadMarkdownTaskStatusesByNumber(
                channelTasks = listOf(task(1, TaskStatus.Done), task(2, TaskStatus.Todo)),
                serverTasks = emptyList(),
                loaded = true,
            )
        val own = thread.withRaftMarkdownOwnTaskStatus(taskNumber = 1, taskStatus = TaskStatus.InProgress)
        assertEquals(mapOf(1 to TaskStatus.InProgress, 2 to TaskStatus.Todo), own)
        // The thread-wide map (other messages' bodies) is untouched.
        assertEquals(mapOf(1 to TaskStatus.Done, 2 to TaskStatus.Todo), thread)
        // A message's own task that the slices don't know yet is still added.
        assertEquals(TaskStatus.InReview, thread.withRaftMarkdownOwnTaskStatus(7, TaskStatus.InReview)?.get(7))
    }

    private fun conversationPayload(channelKind: String, channelId: String) =
        RaftThreadScreenPayload(
            status = "content",
            surfaceKind = RaftThreadSurfaceKind.Channel,
            channelKind = channelKind,
            sourceThreadId = channelId,
            streamChannelId = channelId,
        )

    /**
     * Web TaskConversationDialog passes `parentChannelId: task.channelId`, so a task conversation's
     * `#7` is task 7 of the task's host channel, not of the conversation's own channel (which has
     * no tasks: every `#N` was plain and every tap missed).
     */
    @Test
    fun taskConversationBareRefsNameTheHostChannelsTasks() {
        val conversation = conversationPayload(RaftTaskConversationChannelKind, "task-conv-1")
        // Until the header resolves the host channel there is no context, never the conversation.
        assertNull(conversation.markdownTaskContextChannelId(taskConversationHostChannelId = null))
        val context = assertNotNull(conversation.markdownTaskContextChannelId(taskConversationHostChannelId = "ch-host"))
        assertEquals("ch-host", context)

        val statuses =
            assertNotNull(
                threadMarkdownTaskStatusesByNumber(
                    channelTasks = listOf(task(7, TaskStatus.InReview, channelId = "ch-host")),
                    serverTasks = listOf(task(9, TaskStatus.Todo, channelId = "task-conv-1")),
                    loaded = true,
                    currentChannelId = context,
                )
            )
        assertEquals(mapOf(7 to TaskStatus.InReview), statuses)
        val bare = "#7".threadInlineTagMatches().single().tag
        assertTrue(bare.isKnownThreadMarkdownTag(emptySet(), emptySet(), emptySet(), knownTaskNumbers = statuses.keys))
        // The host channel's tasks load through the task conversation's own tasks store.
        assertFalse(shouldLoadMarkdownTaskContextTasks(conversation, ChannelId(context), taskChannelId = null))

        // A channel's own `#7` keeps reading the channel itself.
        assertEquals("ch-here", conversationPayload("channel", "ch-here").markdownTaskContextChannelId("ignored"))
    }

    @Test
    fun indexedServerProjectionMatchesListOverloadsAndReusesRefMapWhenUnchanged() {
        val t1 =
            TaskSummary(
                id = TaskId("t-1"),
                title = "Alpha",
                status = TaskStatus.InProgress,
                taskNumber = 1,
                updatedAtLabel = "now",
                channelId = ChannelId("ch-a"),
                channelName = "#Proj-Chat",
                channelType = "channel",
            )
        val t2 =
            TaskSummary(
                id = TaskId("t-2"),
                title = "Beta",
                status = TaskStatus.Done,
                taskNumber = 2,
                updatedAtLabel = "now",
                channelId = ChannelId("ch-b"),
                channelName = "general",
                channelType = "channel",
            )
        val dmTask =
            TaskSummary(
                id = TaskId("t-dm"),
                title = "DM task",
                status = TaskStatus.InReview,
                taskNumber = 5,
                updatedAtLabel = "now",
                channelId = ChannelId("dm-1"),
                channelName = "ignored-dm-name",
                channelType = "dm",
            )
        val unscoped =
            TaskSummary(
                id = TaskId("t-unscoped"),
                title = "Unscoped",
                status = TaskStatus.Todo,
                taskNumber = 9,
                updatedAtLabel = "now",
                messageId = MessageId("msg-unscoped"),
                channelId = null,
                channelName = null,
            )
        val serverSlice =
            SharedTasksProjectionSlice(
                status = SharedTasksDataStoreStatus.Loaded,
                isExactScopeLoaded = true,
                tasks = listOf(t1, t2, dmTask, unscoped),
            )
        val channelSlice =
            SharedTasksProjectionSlice(
                status = SharedTasksDataStoreStatus.Loaded,
                isExactScopeLoaded = false,
                tasks = listOf(t1),
            )

        assertEquals(
            threadMarkdownTaskStatusesByNumber(listOf(t1), serverSlice.tasks, loaded = true, currentChannelId = "ch-a"),
            threadMarkdownTaskStatusesByNumber(listOf(t1), serverSlice, loaded = true, currentChannelId = "ch-a"),
        )
        assertEquals(
            threadTaskTitlesByNumber(listOf(t1), serverSlice.tasks, currentChannelId = "ch-a"),
            threadTaskTitlesByNumber(listOf(t1), serverSlice, currentChannelId = "ch-a"),
        )

        val unchangedRefs = threadMarkdownTaskRefStatuses(listOf(t1), serverSlice)
        assertEquals(threadMarkdownTaskRefStatuses(listOf(t1), serverSlice.tasks), unchangedRefs)
        assertSame(serverSlice.projectionIndex.nonDmRefStatuses, unchangedRefs)

        val overridden = t1.copy(status = TaskStatus.Done)
        val overriddenRefs = threadMarkdownTaskRefStatuses(listOf(overridden), serverSlice)
        assertEquals(threadMarkdownTaskRefStatuses(listOf(overridden), serverSlice.tasks), overriddenRefs)
        assertNotSame(serverSlice.projectionIndex.nonDmRefStatuses, overriddenRefs)
        assertEquals(TaskStatus.Done, overriddenRefs["#proj-chat:#1"])
        assertEquals(TaskStatus.InProgress, serverSlice.projectionIndex.nonDmRefStatuses["#proj-chat:#1"])

        val dmRefs =
            threadMarkdownTaskRefStatuses(
                channelTasks = listOf(dmTask),
                serverProjectionSlice = serverSlice,
                currentDirectMessagePeerName = "@Artea",
            )
        assertEquals(
            threadMarkdownTaskRefStatuses(
                channelTasks = listOf(dmTask),
                serverTasks = serverSlice.tasks,
                currentDirectMessagePeerName = "@Artea",
            ),
            dmRefs,
        )
        assertEquals(TaskStatus.InReview, dmRefs["dm:@artea:#5"])

        val linked =
            threadLinkedTasksProjection(
                channelProjectionSlice = channelSlice,
                serverProjectionSlice = serverSlice,
                references =
                    ThreadLinkedTaskReferences(
                        messageIds = setOf("msg-unscoped"),
                        taskIds = emptySet(),
                        taskNumbers = emptySet(),
                    ),
            )
        assertEquals(unscoped, linked.lookup["msg-unscoped"])

        // Slice-indexed overloads (#wg-mobile-sync:#474) must match linear scans bit-for-bit.
        assertEquals(
            threadMarkdownTaskStatusesByNumber(listOf(t1), serverSlice.tasks, loaded = true, currentChannelId = "ch-a"),
            threadMarkdownTaskStatusesByNumber(channelSlice, serverSlice, loaded = true, currentChannelId = "ch-a"),
        )
        val overriddenSlice = channelSlice.copy(tasks = listOf(overridden))
        val sliceOverriddenRefs = threadMarkdownTaskRefStatuses(overriddenSlice, serverSlice)
        assertEquals(overriddenRefs, sliceOverriddenRefs)
        assertEquals(TaskStatus.Done, sliceOverriddenRefs["#proj-chat:#1"])
        assertEquals(TaskStatus.Todo, sliceOverriddenRefs["#proj-other:#2"])
        assertEquals(TaskStatus.InProgress, serverSlice.projectionIndex.nonDmRefStatuses["#proj-chat:#1"])

        val dmSlice = channelSlice.copy(tasks = listOf(dmTask))
        assertEquals(
            dmRefs,
            threadMarkdownTaskRefStatuses(
                channelProjectionSlice = dmSlice,
                serverProjectionSlice = serverSlice,
                currentDirectMessagePeerName = "@Artea",
            ),
        )
        val multiTasks =
            listOf(
                t1.copy(sourceMessageReported = true, sourceMessageId = MessageId("msg-root"), taskNumber = 3),
                t2.copy(
                    id = TaskId("t1-b"),
                    sourceMessageReported = true,
                    sourceMessageId = MessageId("msg-root"),
                    taskNumber = 1,
                    messageId = MessageId("msg-dup"),
                ),
                t2.copy(
                    id = TaskId("t1-c"),
                    sourceMessageReported = true,
                    sourceMessageId = MessageId("msg-root"),
                    taskNumber = 2,
                    messageId = MessageId("msg-dup"),
                ),
            )
        val multiSlice = SharedTasksProjectionSlice(status = SharedTasksDataStoreStatus.Loaded, tasks = multiTasks)
        assertEquals(multiTasks.threadSourceTaskLists(), multiSlice.threadLookup.sourceTaskListsByMessageId)
        val refs =
            ThreadLinkedTaskReferences(
                messageIds = setOf("msg-dup", "t1-b"),
                taskIds = setOf("t1"),
                taskNumbers = setOf(2, 3),
            )
        assertEquals(
            multiTasks.threadLinkedTasksByMessageLookup(refs),
            multiSlice.threadLinkedTasksProjection(refs).lookup,
        )
    }
}
