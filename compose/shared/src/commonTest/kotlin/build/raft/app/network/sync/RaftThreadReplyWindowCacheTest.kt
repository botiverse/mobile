package build.raft.app.network.sync

import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Hands dd79da45 / dm:@artin:#209: the reply summaries (reply-preview windows) of thread parents are
 * stored per parent, scoped to the replies page (server + principal + parent scope), and readable by
 * the next (cold-started) process for any parent the conversation stored, not only its newest ones.
 */
class RaftThreadReplyWindowCacheTest {
    @Test
    fun recordedWindowsSurviveAColdStart() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val firstProcess = RaftThreadReplyWindowCache(storage, this)
        firstProcess.record(listOf(projection("parent-1", "thread-1", replies = 2, replyCount = 5)))
        advanceUntilIdle()

        val coldProcess = RaftThreadReplyWindowCache(storage, this)
        val windows = coldProcess.load(page())

        assertEquals(setOf("parent-1"), windows.keys)
        assertEquals("thread-1", windows.getValue("parent-1").threadChannelId)
        assertEquals(5, windows.getValue("parent-1").model.replyCount)
        assertEquals(listOf("reply-1", "reply-2"), windows.getValue("parent-1").model.replies.map { it.messageId })
        assertTrue(coldProcess.load(page(principalId = "someone-else")).isEmpty(), "pages are principal scoped")
        assertTrue(coldProcess.load(page(parentScopeId = "channel-2")).isEmpty())
    }

    @Test
    fun aPartialInMemoryPageNeverClobbersOlderDiskEntries() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        RaftThreadReplyWindowCache(storage, this).apply {
            record(listOf(projection("parent-1", "thread-1", replies = 1, replyCount = 1)))
        }
        advanceUntilIdle()

        // A new process records another parent before ever loading the page.
        val secondProcess = RaftThreadReplyWindowCache(storage, this)
        secondProcess.record(listOf(projection("parent-2", "thread-2", replies = 1, replyCount = 1)))
        advanceUntilIdle()

        val windows = RaftThreadReplyWindowCache(storage, this).load(page())
        assertEquals(setOf("parent-1", "parent-2"), windows.keys)
    }

    /**
     * dm:@artin:#209: the windows used to be one value per conversation capped at its 64 most
     * recently written parents; a busy channel's older parents lost their summaries, and a page of
     * them read from disk showed only "N replies". Every stored parent keeps its summary now.
     */
    @Test
    fun everyParentOfABusyConversationKeepsItsSummaryForADiskPage() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val firstProcess = RaftThreadReplyWindowCache(storage, this)
        firstProcess.record((1..150).map { index -> projection("parent-$index", "thread-$index", replies = 1, replyCount = index) })
        advanceUntilIdle()

        val coldProcess = RaftThreadReplyWindowCache(storage, this)
        val oldest = coldProcess.loadParents(page(), listOf("parent-1", "parent-2", "parent-no-replies"))

        assertEquals(setOf("parent-1", "parent-2"), oldest.keys)
        assertEquals("thread-1", oldest.getValue("parent-1").threadChannelId)
        assertEquals(listOf("reply-1"), oldest.getValue("parent-1").model.replies.map { it.messageId })
        assertEquals(2, oldest.getValue("parent-2").model.replyCount)
        assertEquals(150, storage.values.size)
    }

    /**
     * A first load decodes only the most recently written windows by recency (the v12 cap), not every
     * stored row: the parents the frame shows are read by id, however old (Tenny review of #6654).
     */
    @Test
    fun aFirstLoadReadsFewRecentRowsAndTheShownParentsById() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        RaftThreadReplyWindowCache(storage, this)
            .record((1..150).map { index -> projection("parent-$index", "thread-$index", replies = 1, replyCount = index) })
        advanceUntilIdle()

        val windows = RaftThreadReplyWindowCache(storage, this).load(page(), listOf("parent-1"))

        assertEquals(RaftThreadReplyWindowCache.DefaultRecentReadLimit + 1, windows.size)
        assertTrue("parent-1" in windows, "a shown parent beyond the recent rows is read by id")
        assertTrue("parent-150" in windows)
        assertTrue("parent-2" !in windows, "older rows are not decoded on a first load")
        assertEquals(150, storage.values.size, "retention still keeps every stored parent")
    }

    /** A realtime reply on a parent this process never read lands on its stored summary, not beside it. */
    @Test
    fun aLiveReplyFoldsOntoTheStoredSummaryOfAParentNotReadYet() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        RaftThreadReplyWindowCache(storage, this).record(listOf(projection("parent-1", "thread-1", replies = 2, replyCount = 2)))
        advanceUntilIdle()

        val coldProcess = RaftThreadReplyWindowCache(storage, this)
        coldProcess.foldLiveReply(identity("parent-1", "thread-1"), reply(3), replyCount = 3)
        advanceUntilIdle()

        val stored = RaftThreadReplyWindowCache(storage, this).loadParents(page(), listOf("parent-1")).getValue("parent-1")
        assertEquals(listOf("reply-1", "reply-2", "reply-3"), stored.model.replies.map { it.messageId })
        assertEquals(3, stored.model.replyCount)
    }

    /** `thread:reply_updated`: an edited reply is rewritten in the stored summary that shows it. */
    @Test
    fun anEditedReplyIsRewrittenInItsStoredSummary() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        RaftThreadReplyWindowCache(storage, this).record(listOf(projection("parent-1", "thread-1", replies = 2, replyCount = 2)))
        advanceUntilIdle()

        val coldProcess = RaftThreadReplyWindowCache(storage, this)
        coldProcess.applyReplyUpdate(
            identity("parent-1", "thread-1"),
            messageId = "reply-2",
            seq = 2L,
            content = "reply 2 (edited)",
            updatedAt = "2026-10-20T09:00:00Z",
            attachmentCount = null,
        )
        // A reply the window does not hold changes nothing.
        coldProcess.applyReplyUpdate(
            identity("parent-1", "thread-1"),
            messageId = "reply-9",
            seq = 9L,
            content = "not shown",
            updatedAt = "2026-10-20T09:00:00Z",
            attachmentCount = null,
        )
        advanceUntilIdle()

        val stored = RaftThreadReplyWindowCache(storage, this).loadParents(page(), listOf("parent-1")).getValue("parent-1")
        assertEquals(listOf("reply 1", "reply 2 (edited)"), stored.model.replies.map { it.content })
    }

    /** A schema v12 install's per-conversation snapshot is imported into the per-parent rows once. */
    @Test
    fun legacyPerConversationSnapshotsAreImportedOnce() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        storage.legacy[page().key] =
            """{"parents":[{"parentMessageId":"parent-1","threadChannelId":"thread-1",""" +
            """"model":{"replies":[{"messageId":"reply-1","seq":1,"content":"reply 1","senderId":"u-1",""" +
            """"senderType":"user","senderName":"User 1","createdAt":"2026-10-20T08:01:00Z"}],""" +
            """"replyCount":4,"snapshotSeq":1}}]}"""

        val cache = RaftThreadReplyWindowCache(storage, this)
        val imported = cache.loadParents(page(), listOf("parent-1")).getValue("parent-1")

        assertEquals(4, imported.model.replyCount)
        assertEquals(listOf("reply-1"), imported.model.replies.map { it.messageId })
        assertTrue(storage.legacy.isEmpty(), "the snapshot is gone once imported")
        assertEquals(1, storage.values.size)
    }

    @Test
    fun clearAllWipesMemoryAndDisk() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        val cache = RaftThreadReplyWindowCache(storage, this)
        cache.record(listOf(projection("parent-1", "thread-1", 1, 1)))
        advanceUntilIdle()

        cache.clearAll()
        advanceUntilIdle()

        assertTrue(cache.load(page()).isEmpty())
        assertTrue(RaftThreadReplyWindowCache(storage, this).load(page()).isEmpty())
        assertTrue(storage.values.isEmpty(), storage.values.toString())
        assertNull(RaftThreadReplyWindowCache(storage, this).loadParents(page(), listOf("parent-1"))["parent-1"])
    }

    private fun page(
        principalId: String = "u-a",
        parentScopeId: String = "channel-1",
    ): ThreadRepliesPageIdentity =
        ThreadRepliesPageIdentity(
            serverId = "server-1",
            principalId = principalId,
            parentScopeKind = "channel",
            parentScopeId = parentScopeId,
        )

    private fun identity(parentMessageId: String, threadChannelId: String): ThreadRepliesScopeIdentity =
        ThreadRepliesScopeIdentity(page(), parentMessageId, threadChannelId)

    private fun projection(
        parentMessageId: String,
        threadChannelId: String,
        replies: Int,
        replyCount: Int,
    ): ThreadRepliesAcceptedProjection =
        ThreadRepliesAcceptedProjection(
            identity = identity(parentMessageId, threadChannelId),
            model = model(replies, replyCount),
            revision = 1L,
        )

    private fun reply(index: Int): ReplyPreview =
        ReplyPreview(
            messageId = "reply-$index",
            seq = index.toLong(),
            content = "reply $index",
            senderId = "u-$index",
            senderType = "user",
            senderName = "User $index",
            createdAt = "2026-10-20T08:0$index:00Z",
        )

    private fun model(replies: Int, replyCount: Int): ThreadRepliesReadModel =
        initialThreadRepliesReadModel(
            replies = (1..replies).map(::reply),
            replyCount = replyCount,
            limit = InlineThreadReplyPreviewLimit,
        )
}

/** In-memory [RaftThreadReplyWindowStorage]: rows keyed by page key + parent, in write order. */
internal class RaftInMemoryThreadReplyWindowStorage : RaftThreadReplyWindowStorage {
    val values = LinkedHashMap<String, RaftStoredThreadReplyWindowRow>()

    /** Schema v12 per-page snapshots, by page key. */
    val legacy = LinkedHashMap<String, String>()

    private fun rowKey(page: ThreadRepliesPageIdentity, parentMessageId: String): String =
        page.key + RaftThreadReplyWindowCache.PageKeySeparator + parentMessageId

    private fun pageRows(page: ThreadRepliesPageIdentity): List<RaftStoredThreadReplyWindowRow> {
        val prefix = page.key + RaftThreadReplyWindowCache.PageKeySeparator
        return values.filterKeys { it.startsWith(prefix) }.values.toList()
    }

    override suspend fun readParents(
        page: ThreadRepliesPageIdentity,
        parentMessageIds: Collection<String>,
    ): List<RaftStoredThreadReplyWindowRow> = parentMessageIds.mapNotNull { values[rowKey(page, it)] }

    override suspend fun readRecent(page: ThreadRepliesPageIdentity, limit: Int): List<RaftStoredThreadReplyWindowRow> =
        pageRows(page).asReversed().take(limit)

    override suspend fun write(
        page: ThreadRepliesPageIdentity,
        upserts: List<RaftStoredThreadReplyWindowRow>,
        deletes: Collection<String>,
        maxParentsPerPage: Int,
        replaceExisting: Boolean,
    ) {
        deletes.forEach { values.remove(rowKey(page, it)) }
        upserts.forEach { row ->
            val key = rowKey(page, row.parentMessageId)
            if (!replaceExisting && key in values) return@forEach
            values.remove(key)
            values[key] = row
        }
        val rows = pageRows(page)
        rows.take((rows.size - maxParentsPerPage).coerceAtLeast(0)).forEach { values.remove(rowKey(page, it.parentMessageId)) }
    }

    override suspend fun clearAll() {
        values.clear()
        legacy.clear()
    }

    override suspend fun dropServer(serverId: String, principalId: String?) {
        val prefix = listOfNotNull(serverId, principalId).joinToString(RaftThreadReplyWindowCache.PageKeySeparator) +
            RaftThreadReplyWindowCache.PageKeySeparator
        values.keys.filter { it.startsWith(prefix) }.forEach { values.remove(it) }
    }

    override suspend fun takeLegacyPages(): Map<String, String> = LinkedHashMap(legacy).also { legacy.clear() }
}
