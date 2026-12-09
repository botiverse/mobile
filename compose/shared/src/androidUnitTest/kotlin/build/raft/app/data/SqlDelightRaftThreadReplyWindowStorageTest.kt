package build.raft.app.data

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.network.sync.initialThreadRepliesReadModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * dm:@artin:#209: reply summaries round-trip through SQLite (`threadReplySummaryEntity`, schema v13),
 * one row per parent, across processes over the same database file.
 */
class SqlDelightRaftThreadReplyWindowStorageTest {
    private val page = ThreadRepliesPageIdentity("server-1", "u-a", "channel", "channel-1")

    @Test
    fun aSummaryRoundTripsThroughSqliteWithItsParticipantsAndLatestReplies() = withDatabase { database, scope ->
        val writer = RaftThreadReplyWindowCache(SqlDelightRaftThreadReplyWindowStorage(database, now = { 10L }), scope)
        writer.record(listOf(projection("parent-1", "thread-1", replyCount = 7, replies = (5..7).map(::reply))))
        writer.loadParents(page, listOf("parent-1"))

        // Another process over the same file.
        val reader = RaftThreadReplyWindowCache(SqlDelightRaftThreadReplyWindowStorage(database, now = { 20L }), scope)
        val stored = reader.loadParents(page, listOf("parent-1", "parent-unknown"))

        assertEquals(setOf("parent-1"), stored.keys)
        val window = stored.getValue("parent-1")
        assertEquals("thread-1", window.threadChannelId)
        assertEquals(7, window.model.replyCount)
        assertEquals((5..7).map(::reply), window.model.replies)
        assertEquals(
            1L,
            database.queries.selectThreadReplySummariesForParents("server-1", "u-a", "channel", "channel-1", listOf("parent-1"))
                .executeAsList()
                .size
                .toLong(),
        )
    }

    @Test
    fun theConversationKeepsAsManySummariesAsItKeepsMessagesAndDropsTheOldestBeyond() = withDatabase { database, _ ->
        var clock = 0L
        val storage = SqlDelightRaftThreadReplyWindowStorage(database, now = { ++clock })
        (1..5).forEach { index ->
            storage.write(page, listOf(row("parent-$index")), deletes = emptyList(), maxParentsPerPage = 3)
        }

        assertEquals(
            listOf("parent-5", "parent-4", "parent-3"),
            storage.readRecent(page, limit = 10).map { it.parentMessageId },
        )
        assertTrue(storage.readParents(page, listOf("parent-1", "parent-2")).isEmpty())
        assertEquals(RaftThreadReplyWindowCache.DefaultMaxParentsPerPage, 500)
    }

    @Test
    fun legacySnapshotsAreTakenOnceAndServerLossDropsOnlyThatServer() = withDatabase { database, _ ->
        val storage = SqlDelightRaftThreadReplyWindowStorage(database, now = { 1L })
        database.queries.upsertSnapshot(RaftThreadReplyWindowSnapshotScope, page.key, "{\"parents\":[]}", 1L)
        assertEquals(mapOf(page.key to "{\"parents\":[]}"), storage.takeLegacyPages())
        assertTrue(storage.takeLegacyPages().isEmpty())

        val otherServer = page.copy(serverId = "server-2")
        storage.write(page, listOf(row("parent-1")), deletes = emptyList(), maxParentsPerPage = 500)
        storage.write(otherServer, listOf(row("parent-1")), deletes = emptyList(), maxParentsPerPage = 500)
        storage.dropServer("server-1", "u-a")

        assertNull(storage.readParents(page, listOf("parent-1")).singleOrNull())
        assertEquals(listOf("parent-1"), storage.readParents(otherServer, listOf("parent-1")).map { it.parentMessageId })
    }

    private fun row(parentMessageId: String) =
        build.raft.app.network.sync.RaftStoredThreadReplyWindowRow(parentMessageId, "thread-$parentMessageId", 1, "{}")

    private fun projection(
        parentMessageId: String,
        threadChannelId: String,
        replyCount: Int,
        replies: List<ReplyPreview>,
    ): ThreadRepliesAcceptedProjection =
        ThreadRepliesAcceptedProjection(
            identity = ThreadRepliesScopeIdentity(page, parentMessageId, threadChannelId),
            model = initialThreadRepliesReadModel(replies, replyCount, InlineThreadReplyPreviewLimit),
            revision = 1L,
        )

    private fun reply(index: Int): ReplyPreview =
        ReplyPreview(
            messageId = "reply-$index",
            seq = index.toLong(),
            content = "reply $index",
            senderId = "u-$index",
            senderType = "agent",
            senderName = "Agent $index",
            senderAvatarUrl = "https://cdn.example.test/u-$index.png",
            createdAt = "2026-12-09T08:0$index:00Z",
            senderDisplayName = "Agent $index",
            attachmentCount = 2,
            bodyRevision = "1",
        )

    private fun withDatabase(block: suspend (RaftSqlDatabase, CoroutineScope) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            RaftSqlDatabase.Schema.create(driver).value
            runBlocking { block(RaftSqlDatabase(driver), scope) }
        } finally {
            scope.cancel()
            driver.close()
        }
    }
}
