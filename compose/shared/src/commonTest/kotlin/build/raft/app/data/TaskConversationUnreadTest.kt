package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.TaskId
import build.raft.app.model.showsConversationUnread
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Tasks board's unread pixel (botiverse/slock #17919, staging 962f06a3):
 * `GET /api/tasks/server` with `limit` (routes/tasks.ts, routes/tasksBoardUnread.ts
 * `withBoardUnread`) adds `conversationUnreadCount` to each row whose task conversation the reader
 * actively follows (0 = read) and leaves it out otherwise; `POST /channels/:id/read` clears it.
 * The rows below are `detail=summary` rows as `toServerTaskSummary` writes them
 * (tasks.serverPagination.api.test.ts `expectedKeys`), the field placed as
 * tasks.serverConversationUnread.api.test.ts reads it.
 */
class TaskConversationUnreadTest {
    @Test
    fun boardPageRowsSayTheReadersUnreadAndTheDotShowsOnlyForNewOnes() {
        val tasks = parseSharedServerTasksPagePayload(boardPage)!!.tasks.associateBy { it.id.value }
        val unread = tasks.getValue(UnreadId)
        val read = tasks.getValue(ReadId)
        val notFollowed = tasks.getValue(NotFollowedId)

        assertEquals(2, unread.conversationUnreadCount)
        assertEquals(0, read.conversationUnreadCount)
        assertNull(notFollowed.conversationUnreadCount)
        assertTrue(listOf(unread, read, notFollowed).all { it.conversationUnreadReported })

        assertTrue(unread.showsConversationUnread)
        assertFalse(read.showsConversationUnread)
        assertFalse(notFollowed.showsConversationUnread)
        // Unfollowed here since the page was read: no dot.
        assertFalse(unread.copy(conversationFollowed = false).showsConversationUnread)
    }

    @Test
    fun theCountOutlivesASocketCopyAndGoesWhenTheConversationIsRead() = runTest {
        val store = SharedTasksDataStore()
        val page = parseSharedServerTasksPagePayload(boardPage)!!.tasks
        store.loadSnapshot("server-1", SharedTasksScope.Server, forceRefresh = true) {
            DataResult.Content(TaskSnapshot(tasks = page, summaryCounts = emptyMap()))
        }
        fun shown() = store.projection("server-1", SharedTasksScope.Server).tasks.single { it.id.value == UnreadId }

        // A `task:updated` copy (newer revision, no per-reader field) keeps the page's count.
        val frame = page.single { it.id.value == UnreadId }.copy(revision = 5, title = "Ship the board!", conversationUnreadCount = null, conversationUnreadReported = false)
        store.upsertTask("server-1", frame)
        assertEquals("Ship the board!", shown().title)
        assertEquals(2, shown().conversationUnreadCount)

        // The reader reads the conversation (a summary row names no conversation: Activity's row for
        // it names the task): the dot goes at once.
        assertFalse(store.markTaskConversationRead("server-1", ChannelId(UnreadConversationId)))
        assertTrue(store.markTaskConversationRead("server-1", ChannelId(UnreadConversationId), TaskId(UnreadId)))
        assertEquals(0, shown().conversationUnreadCount)
        assertFalse(shown().showsConversationUnread)

        // A later page without the field (the reader no longer follows it) clears what was known.
        store.upsertTask("server-1", frame.copy(conversationUnreadCount = 3, conversationUnreadReported = true))
        assertEquals(3, shown().conversationUnreadCount)
        store.upsertTask("server-1", frame.copy(conversationUnreadCount = null, conversationUnreadReported = true))
        assertNull(shown().conversationUnreadCount)
    }

    @Test
    fun markTaskConversationReadSetsUnreadReportedAndPropagatesThroughPartialServerProjection() = runTest {
        val store = SharedTasksDataStore()
        val page = parseSharedServerTasksPagePayload(boardPage)!!.tasks
        // Mirror SharedTasksQueryStore.onPageRows: upserts rows while server snapshot status is Partial.
        store.upsertTasksForCurrentServer("server-1", page)
        assertTrue(store.markTaskConversationRead("server-1", ChannelId(UnreadConversationId), TaskId(UnreadId)))

        val updated = store.projection("server-1", SharedTasksScope.Server).tasks.single { it.id.value == UnreadId }
        assertEquals(0, updated.conversationUnreadCount)
        assertTrue(updated.conversationUnreadReported)
        assertFalse(updated.showsConversationUnread)
    }

    @Test
    fun bumpTaskConversationReplyCountIncrementsUnreadForFollowedTasksOnly() = runTest {
        val store = SharedTasksDataStore()
        val page = parseSharedServerTasksPagePayload(boardPage)!!.tasks
        store.upsertTasksForCurrentServer("server-1", page)

        // Followed task with 0 unread gets unread bumped to 1 on another participant's reply.
        assertTrue(
            store.bumpTaskConversationReplyCount(
                serverId = "server-1",
                taskId = TaskId(ReadId),
                messageId = MessageId("msg-reply-1"),
                incrementUnread = true,
            )
        )
        val readRow = store.projection("server-1", SharedTasksScope.Server).tasks.single { it.id.value == ReadId }
        assertEquals(5, readRow.conversationReplyCount)
        assertEquals(1, readRow.conversationUnreadCount)
        assertTrue(readRow.showsConversationUnread)

        // Own reply (`incrementUnread = false`) bumps reply count without bumping unread.
        assertTrue(
            store.bumpTaskConversationReplyCount(
                serverId = "server-1",
                taskId = TaskId(ReadId),
                messageId = MessageId("msg-reply-2"),
                incrementUnread = false,
            )
        )
        val afterOwn = store.projection("server-1", SharedTasksScope.Server).tasks.single { it.id.value == ReadId }
        assertEquals(6, afterOwn.conversationReplyCount)
        assertEquals(1, afterOwn.conversationUnreadCount)

        // Unfollowed task (`conversationUnreadCount == null`) never turns on unread dot.
        assertTrue(
            store.bumpTaskConversationReplyCount(
                serverId = "server-1",
                taskId = TaskId(NotFollowedId),
                messageId = MessageId("msg-reply-3"),
                incrementUnread = true,
            )
        )
        val notFollowedRow = store.projection("server-1", SharedTasksScope.Server).tasks.single { it.id.value == NotFollowedId }
        assertEquals(5, notFollowedRow.conversationReplyCount)
        assertNull(notFollowedRow.conversationUnreadCount)
        assertFalse(notFollowedRow.showsConversationUnread)
    }

    @Test
    fun updateTaskConversationUnreadTurnsUnreadOnRemotely() = runTest {
        val store = SharedTasksDataStore()
        val page = parseSharedServerTasksPagePayload(boardPage)!!.tasks
        store.upsertTasksForCurrentServer("server-1", page)

        assertTrue(
            store.updateTaskConversationUnread(
                serverId = "server-1",
                conversationChannelId = ChannelId(UnreadConversationId),
                taskId = TaskId(ReadId),
                unreadCount = 1,
            )
        )
        val updated = store.projection("server-1", SharedTasksScope.Server).tasks.single { it.id.value == ReadId }
        assertEquals(1, updated.conversationUnreadCount)
        assertTrue(updated.showsConversationUnread)
    }

    private companion object {
        const val UnreadId = "6f0c3a52-8d1e-4f7a-9b2c-3d4e5f607182"
        const val ReadId = "7a1d4b63-9e2f-4a8b-8c3d-4e5f60718293"
        const val NotFollowedId = "8b2e5c74-af30-4b9c-9d4e-5f60718293a4"
        const val UnreadConversationId = "c0a1b2c3-d4e5-4f60-8172-8394a5b6c7d8"

        fun row(id: String, number: Int, unread: String): String =
            """
            {"id":"$id","readOnlyReason":null,"messageId":null,
             "channelId":"1b2c3d4e-5f60-4718-8293-a4b5c6d7e8f9","channelName":"alpha","channelType":"channel",
             "taskNumber":$number,"title":"Ship the board","revision":4,"status":"in_progress",
             "createdByType":"user","createdById":"2f1e3d4c-5b6a-4798-8a9b-0c1d2e3f4a5b","createdByName":"Ada",
             "claimedByType":"agent","claimedById":"9a8b7c6d-5e4f-4321-8765-0fedcba98765","claimedByName":"Bot",
             "claimedAt":"2026-11-01T09:00:00.000Z","completedAt":null,
             "createdAt":"2026-10-30T08:00:00.000Z","updatedAt":"2026-11-01T09:00:00.000Z",
             "lastActivityAt":"2026-11-02T10:30:00.000Z","activityAt":"2026-11-02T10:30:00.000Z",
             "isLegacy":false,"source":"tasks","hasDescription":true,"descriptionBytes":42,
             "sourceMessageId":null,"sourceRecorded":false,"sourceSenderType":null,"sourceSenderId":null,
             "conversationReplyCount":4$unread}
            """.trimIndent()

        val boardPage =
            """
            {"tasks":[
            ${row(UnreadId, 12, ",\"conversationUnreadCount\":2")},
            ${row(ReadId, 13, ",\"conversationUnreadCount\":0")},
            ${row(NotFollowedId, 14, "")}
            ],"next_cursor":null}
            """.trimIndent()
    }
}
