package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.SyncCorePrefetchKind
import build.raft.app.model.ChannelId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskStatus
import build.raft.app.model.TaskSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** #proj-mobile:#604: which rows of an open channel's viewport become P1 prefetch targets. */
class ThreadSyncCorePrefetchViewportTest {
    private val channel =
        RaftThreadScreenPayload(
            surfaceKind = RaftThreadSurfaceKind.Channel,
            sourceThreadId = "channel-1",
            streamChannelId = "channel-1",
        )

    private fun row(
        id: String,
        threadChannelId: String? = null,
        replyCount: Int = 0,
        unreadReplyCount: Int = 0,
    ) = RaftThreadMessageItem(
        id = id,
        authorId = "u1",
        authorName = "Artin",
        threadChannelId = threadChannelId,
        replyCount = replyCount,
        unreadReplyCount = unreadReplyCount,
    )

    private fun task(
        id: String,
        conversation: String?,
        status: TaskStatus = TaskStatus.InProgress,
        legacy: Boolean = false,
    ) = TaskSummary(
        id = TaskId(id),
        title = "Task $id",
        status = status,
        updatedAtLabel = "now",
        conversationChannelId = conversation?.let(::ChannelId),
        isLegacy = legacy,
    )

    @Test
    fun replyThreadsWithRepliesAndOpenTaskConversationsOfVisibleRowsAreTargets() {
        val messages =
            listOf(
                row("m0", threadChannelId = "thread-0", replyCount = 3),
                row("m1", threadChannelId = "thread-1", replyCount = 2, unreadReplyCount = 1),
                row("m2", threadChannelId = "thread-2", replyCount = 0),
                row("m3"),
                row("m4"),
                row("m5", threadChannelId = "thread-5", replyCount = 4),
            )
        val linked =
            ThreadLinkedTasksProjection(
                authoritative = true,
                lookup = mapOf("m3" to task("t3", conversation = "task-conv-3")),
                sourceTaskLists =
                    mapOf(
                        "m4" to
                            listOf(
                                task("t4", conversation = "task-conv-4"),
                                task("t4-done", conversation = "task-conv-4d", status = TaskStatus.Done),
                                task("t4-pending", conversation = null),
                                task("t4-legacy", conversation = "task-conv-4l", legacy = true),
                            )
                    ),
            )

        val targets =
            threadSyncCorePrefetchTargets(
                serverId = "server-1",
                thread = channel,
                visibleMessageIds = listOf("m1", "m2", "m3", "m4"),
                messages = messages,
                linkedTasks = linked,
            )

        assertEquals(listOf("thread-1", "task-conv-3", "task-conv-4"), targets.map { it.channelId })
        val reply = targets.first()
        assertEquals(SyncCorePrefetchKind.ReplyThread, reply.kind)
        assertEquals("channel-1", reply.parentChannelId)
        assertEquals("m1", reply.parentMessageId)
        assertEquals(true, reply.unread)
        assertEquals(2, reply.replyCount)
        assertEquals(listOf(SyncCorePrefetchKind.TaskConversation, SyncCorePrefetchKind.TaskConversation), targets.drop(1).map { it.kind })
        assertEquals(listOf(1, 0, 1), targets.map { it.distanceFromCenter })
    }

    @Test
    fun aReplyThreadOrTaskConversationSurfaceHasNoTargets() {
        val messages = listOf(row("m1", threadChannelId = "thread-1", replyCount = 2))
        val empty = ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap())
        val replySurface = channel.copy(surfaceKind = RaftThreadSurfaceKind.ReplyThread)
        val taskSurface = channel.copy(channelKind = "task")
        listOf(replySurface, taskSurface).forEach { surface ->
            assertEquals(
                emptyList(),
                threadSyncCorePrefetchTargets("server-1", surface, listOf("m1"), messages, empty),
            )
        }
        assertEquals(emptyList(), threadSyncCorePrefetchTargets(null, channel, listOf("m1"), messages, empty))
    }

    @Test
    fun visibleMessageIdsSkipHeadersAndFooters() {
        val messages = listOf(row("m0"), row("m1"), row("m2"))
        assertEquals(
            listOf("m1", "m2"),
            threadVisibleMessageIds(visibleListItemIndexes = listOf(2, 3, 4), firstMessageListItemIndex = 1, messages = messages),
        )
        assertEquals(
            listOf("m0", "m1", "m2"),
            threadVisibleMessageIds(visibleListItemIndexes = listOf(0, 1, 2, 3, 4), firstMessageListItemIndex = 1, messages = messages),
        )
        assertEquals(listOf("a", "b"), decodeThreadSyncCorePrefetchViewport(encodeThreadSyncCorePrefetchViewport(listOf("a", "b"))))
        assertEquals(emptyList(), decodeThreadSyncCorePrefetchViewport(""))
    }

    @Test
    fun theFlagOffBuildsAndDispatchesNothing() {
        // Review of #6663: with the flag off every list change still built targets on main, woke the store and
        // resolved the owner. Now the report stops at a flag read.
        val messages = listOf(row("m1", threadChannelId = "thread-1", replyCount = 2))
        val empty = ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap())
        val asked = mutableListOf<String?>()
        val off =
            threadSyncCorePrefetchViewportIntent(
                serverId = "server-1",
                enabled = { server -> asked += server; false },
                thread = channel,
                visibleMessageIds = listOf("m1"),
                messages = messages,
                linkedTasks = empty,
            )
        assertNull(off)
        assertEquals(listOf<String?>("server-1"), asked)
        val on =
            threadSyncCorePrefetchViewportIntent(
                serverId = "server-1",
                enabled = { true },
                thread = channel,
                visibleMessageIds = listOf("m1"),
                messages = messages,
                linkedTasks = empty,
            )
        assertEquals(listOf("thread-1"), on?.targets?.map { it.channelId })
    }

    @Test
    fun aRowGainingItsFirstReplyChangesTheReportedKeyButTheSameRowsDoNot() {
        // Review 2 of #6663: only a changed visible-id list was reported, so a first reply (or a task linked)
        // on a row in view never became a target until the person scrolled.
        val before = listOf(row("m1"), row("m2"))
        val after = listOf(row("m1", threadChannelId = "thread-1", replyCount = 1), row("m2"))
        val keysBefore = threadVisibleSyncCorePrefetchRowKeys(listOf(0, 1), firstMessageListItemIndex = 0, messages = before)
        val keysAfter = threadVisibleSyncCorePrefetchRowKeys(listOf(0, 1), firstMessageListItemIndex = 0, messages = after)
        assertEquals(listOf("m1", "m2"), keysAfter.map { it.substringBefore('|') })
        assertEquals(false, keysBefore == keysAfter, "the first reply re-reports the viewport")
        val moreReplies = listOf(row("m1", threadChannelId = "thread-1", replyCount = 5), row("m2"))
        assertEquals(
            keysAfter,
            threadVisibleSyncCorePrefetchRowKeys(listOf(0, 1), firstMessageListItemIndex = 0, messages = moreReplies),
            "a reply count that stays above zero changes no target",
        )
    }

    @Test
    fun theFlagTurningOnIsHandledByTheRouteMemoryAndTheSameTargetsGoAgain() {
        val messages = listOf(row("m1", threadChannelId = "thread-1", replyCount = 2))
        val empty = ThreadLinkedTasksProjection(authoritative = true, lookup = emptyMap())
        val memory = ThreadSyncCorePrefetchViewportMemory()
        var enabled = false
        fun report() =
            threadSyncCorePrefetchViewportIntent(
                serverId = "server-1",
                enabled = { enabled },
                thread = channel,
                visibleMessageIds = listOf("m1"),
                messages = messages,
                linkedTasks = empty,
                memory = memory,
            )
        assertNull(report(), "flag off")
        assertEquals(listOf("m1"), memory.visibleMessageIds, "remembered for when the flag turns on")
        enabled = true
        assertEquals(listOf("thread-1"), report()?.targets?.map { it.channelId })
        // The queue drops an unchanged viewport itself; after it was cleared (owner change, flag off) only a
        // report of the same targets puts them back, so the page never suppresses one.
        assertEquals(listOf("thread-1"), report()?.targets?.map { it.channelId }, "the same targets are reported again")
    }
}
