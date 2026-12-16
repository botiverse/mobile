package build.raft.app.network.sync

import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ThreadRepliesSyncDomainTest {
    private val page =
        ThreadRepliesPageIdentity(
            serverId = "server-1",
            principalId = "principal-1",
            parentScopeKind = "channel",
            parentScopeId = "channel-1",
        )
    private val scope =
        ThreadRepliesScopeIdentity(
            page = page,
            parentMessageId = "parent-1",
            threadChannelId = "thread-1",
        )

    @Test
    fun authoritativeRebaselineMayLowerAcceptedCountWithoutParkedCreate() {
        val host = ThreadRepliesSyncHost()
        assertEquals(true, host.beginAuthoritativeRebaseline(page, 1))
        accepted(host, 1, replies = 1L..3L, count = 5)

        assertEquals(true, host.beginAuthoritativeRebaseline(page, 2))
        val lowered = accepted(host, 2, replies = 2L..4L, count = 4)

        assertEquals(4, lowered.model.replyCount)
        assertEquals(listOf("reply-2", "reply-3", "reply-4"), lowered.model.replies.map { it.messageId })
    }

    @Test
    fun parkedNewCreateReplaysAfterSnapshotWithoutRollback() {
        val host = ThreadRepliesSyncHost()
        assertEquals(true, host.beginAuthoritativeRebaseline(page, 1))
        accepted(host, 1, replies = 1L..3L, count = 3)

        assertEquals(true, host.beginAuthoritativeRebaseline(page, 2))
        val live = assertNotNull(host.ingestFrame(page, frame(seq = 5, count = 5)))
        assertEquals(listOf("reply-2", "reply-3", "reply-5"), live.model.replies.map { it.messageId })
        val merged = accepted(host, 2, replies = 2L..4L, count = 4)

        assertEquals(5, merged.model.replyCount)
        assertEquals(listOf("reply-3", "reply-4", "reply-5"), merged.model.replies.map { it.messageId })
    }

    @Test
    fun parkedDuplicateDoesNotInflateSnapshotButNewCreateDoes() {
        val host = ThreadRepliesSyncHost()
        assertEquals(true, host.beginAuthoritativeRebaseline(page, 1))
        assertNotNull(host.ingestFrame(page, frame(seq = 4, count = 4)))
        val duplicate = accepted(host, 1, replies = 2L..4L, count = 4)
        assertEquals(4, duplicate.model.replyCount)
        assertEquals(listOf("reply-2", "reply-3", "reply-4"), duplicate.model.replies.map { it.messageId })

        assertEquals(true, host.beginAuthoritativeRebaseline(page, 2))
        assertNotNull(host.ingestFrame(page, frame(seq = 5, count = 5)))
        val advanced = accepted(host, 2, replies = 2L..4L, count = 4)
        assertEquals(5, advanced.model.replyCount)
        assertEquals(listOf("reply-3", "reply-4", "reply-5"), advanced.model.replies.map { it.messageId })
    }

    @Test
    fun invalidEnvelopeFailsClosed() {
        val host = ThreadRepliesSyncHost()
        assertNull(host.ingestFrame(page, frame(seq = 4, count = 4, producer = "other")))
    }

    @Test
    fun staleGenerationCannotSwapAcceptedProjection() {
        val host = ThreadRepliesSyncHost()
        assertEquals(true, host.beginAuthoritativeRebaseline(page, 2))
        assertNull(
            host.ingestAuthoritativeSnapshots(
                page = page,
                generation = 1,
                snapshots = listOf(snapshot(1L..3L, 3)),
            )
        )
    }

    @Test
    fun replyUpdateRewritesAnAcceptedReplyAndSurvivesTheNextCreate() {
        // Task #73: `thread:reply_updated` (a Slack edit) rewrites the inline row, as web
        // `consumeThreadReplyUpdateWithSyncCore`; a later create must not bring the old text back.
        val host = ThreadRepliesSyncHost()
        assertEquals(true, host.beginAuthoritativeRebaseline(page, 1))
        accepted(host, 1, replies = 1L..3L, count = 3)

        val edited = assertNotNull(host.ingestReplyUpdate(page, replyUpdate(seq = 2, content = "edited")))
        assertEquals(listOf("reply 1", "edited", "reply 3"), edited.model.replies.map { it.content })
        assertEquals(3, edited.model.replyCount)

        val next = assertNotNull(host.ingestFrame(page, frame(seq = 4, count = 4)))
        assertEquals(listOf("edited", "reply 3", "reply 4"), next.model.replies.map { it.content })
    }

    @Test
    fun seedAndReadAcceptedWindowsReturnsExistingProjectionsWhenSeededCountIsZero() {
        val host = ThreadRepliesSyncHost()
        val cachedWindow =
            RaftCachedThreadReplyWindow(
                threadChannelId = "thread-1",
                model =
                    initialThreadRepliesReadModel(
                        replies = listOf(reply(1), reply(2)),
                        replyCount = 2,
                        limit = InlineThreadReplyPreviewLimit,
                    ),
            )

        // First seed creates the owner.
        val first = host.seedAndReadAcceptedWindows(page, mapOf("parent-1" to cachedWindow), listOf("parent-1"))
        assertEquals(1, first.seededCount)
        assertEquals(listOf("reply-1", "reply-2"), first.projections.getValue("parent-1").model.replies.map { it.messageId })
        assertTrue(first.projections.getValue("parent-1").fromLocalCache)

        // Re-reading on a mid-channel jump seeds 0 new owners, yet still projects the accepted window.
        val second = host.seedAndReadAcceptedWindows(page, mapOf("parent-1" to cachedWindow), listOf("parent-1"))
        assertEquals(0, second.seededCount)
        assertEquals(listOf("reply-1", "reply-2"), second.projections.getValue("parent-1").model.replies.map { it.messageId })
        assertEquals(2, second.projections.getValue("parent-1").model.replyCount)
        assertTrue(second.projections.getValue("parent-1").fromLocalCache)

        // Authoritative rebaseline (including a deletion lowering count from 5 -> 4) must NEVER be
        // overwritten by a stale disk window when seedAndReadAcceptedWindows runs again.
        assertEquals(true, host.beginAuthoritativeRebaseline(page, 1))
        accepted(host, 1, replies = 1L..3L, count = 5)
        assertEquals(true, host.beginAuthoritativeRebaseline(page, 2))
        accepted(host, 2, replies = 2L..4L, count = 4)
        val staleDiskWindow =
            RaftCachedThreadReplyWindow(
                threadChannelId = "thread-1",
                model =
                    initialThreadRepliesReadModel(
                        replies = listOf(reply(1), reply(2), reply(3)),
                        replyCount = 5,
                        limit = InlineThreadReplyPreviewLimit,
                    ),
            )
        val afterAuthoritative =
            host.seedAndReadAcceptedWindows(page, mapOf("parent-1" to staleDiskWindow), listOf("parent-1"))
        assertEquals(0, afterAuthoritative.seededCount)
        val authoritativeProjection = afterAuthoritative.projections.getValue("parent-1")
        assertFalse(authoritativeProjection.fromLocalCache)
        assertEquals(4, authoritativeProjection.model.replyCount)
        assertEquals(listOf("reply-2", "reply-3", "reply-4"), authoritativeProjection.model.replies.map { it.messageId })

        // Live realtime frame on top of the authoritative owner is preserved as well.
        assertNotNull(host.ingestFrame(page, frame(seq = 6, count = 6)))
        val afterLive =
            host.seedAndReadAcceptedWindows(page, mapOf("parent-1" to staleDiskWindow), listOf("parent-1"))
        assertEquals(0, afterLive.seededCount)
        val liveProjection = afterLive.projections.getValue("parent-1")
        assertFalse(liveProjection.fromLocalCache)
        assertEquals(6, liveProjection.model.replyCount)
        assertEquals(listOf("reply-3", "reply-4", "reply-6"), liveProjection.model.replies.map { it.messageId })
    }

    @Test
    fun seedAndReadAcceptedWindowsAdvancesCacheSeededOwnerMonotonicallyAndRecoversLiveOnlyOwner() {
        val host = ThreadRepliesSyncHost()
        val olderDisk =
            RaftCachedThreadReplyWindow(
                threadChannelId = "thread-1",
                model =
                    initialThreadRepliesReadModel(
                        replies = listOf(reply(1), reply(2)),
                        replyCount = 2,
                        limit = InlineThreadReplyPreviewLimit,
                    ),
            )
        val seeded = host.seedAndReadAcceptedWindows(page, mapOf("parent-1" to olderDisk), listOf("parent-1"))
        assertEquals(1, seeded.seededCount)

        // Disk cache advanced off-page (e.g. foldLiveReply) while owner was still cache-seeded:
        // monotonic merge advances the cache-seeded owner without losing existing replies.
        val fresherDisk =
            RaftCachedThreadReplyWindow(
                threadChannelId = "thread-1",
                model =
                    initialThreadRepliesReadModel(
                        replies = listOf(reply(3)),
                        replyCount = 3,
                        limit = InlineThreadReplyPreviewLimit,
                    ),
            )
        val advanced = host.seedAndReadAcceptedWindows(page, mapOf("parent-1" to fresherDisk), listOf("parent-1"))
        assertEquals(0, advanced.seededCount)
        val mergedProjection = advanced.projections.getValue("parent-1")
        assertTrue(mergedProjection.fromLocalCache)
        assertEquals(3, mergedProjection.model.replyCount)
        assertEquals(listOf("reply-1", "reply-2", "reply-3"), mergedProjection.model.replies.map { it.messageId })

        // A live-only owner absent from disk windows is still recovered when requested in parentMessageIds.
        val liveOnlyFrame =
            frame(seq = 1, count = 1).copy(
                parentMessageId = MessageId("parent-2"),
                threadChannelId = ChannelId("thread-2"),
                syncCoreReplyWindow =
                    frame(seq = 1, count = 1).syncCoreReplyWindow!!.copy(
                        rootMessageId = "parent-2",
                    ),
            )
        assertNotNull(host.ingestFrame(page, liveOnlyFrame))
        val recovered =
            host.seedAndReadAcceptedWindows(
                page = page,
                windows = emptyMap(),
                parentMessageIds = listOf("parent-2"),
            )
        assertEquals(0, recovered.seededCount)
        val liveOnlyProjection = recovered.projections.getValue("parent-2")
        assertFalse(liveOnlyProjection.fromLocalCache)
        assertEquals("thread-2", liveOnlyProjection.identity.threadChannelId)
        assertEquals(listOf("reply-1"), liveOnlyProjection.model.replies.map { it.messageId })
    }

    @Test
    fun seedAndReadAcceptedWindowsMergesFullerDiskWindowWithoutDroppingOlderThanSeamReplies() {
        val host = ThreadRepliesSyncHost()
        val sparse =
            RaftCachedThreadReplyWindow(
                threadChannelId = "thread-1",
                model =
                    initialThreadRepliesReadModel(
                        replies = listOf(reply(5)),
                        replyCount = 5,
                        limit = InlineThreadReplyPreviewLimit,
                    ),
            )
        assertEquals(1, host.seedAndReadAcceptedWindows(page, mapOf("parent-1" to sparse), listOf("parent-1")).seededCount)

        // Equal replyCount/snapshotSeq but fuller disk window [3, 4, 5]: must backfill older replies without dropping them.
        val fullerSameCount =
            RaftCachedThreadReplyWindow(
                threadChannelId = "thread-1",
                model =
                    initialThreadRepliesReadModel(
                        replies = listOf(reply(3), reply(4), reply(5)),
                        replyCount = 5,
                        limit = InlineThreadReplyPreviewLimit,
                    ),
            )
        val widened = host.seedAndReadAcceptedWindows(page, mapOf("parent-1" to fullerSameCount), listOf("parent-1"))
        assertEquals(0, widened.seededCount)
        assertEquals(listOf("reply-3", "reply-4", "reply-5"), widened.projections.getValue("parent-1").model.replies.map { it.messageId })
        assertEquals(5, widened.projections.getValue("parent-1").model.replyCount)

        // Sparse owner [5] merging a fuller+newer disk window [4, 5, 6] must keep reply-4 (not drop seq <= 5).
        val host2 = ThreadRepliesSyncHost()
        assertEquals(1, host2.seedAndReadAcceptedWindows(page, mapOf("parent-1" to sparse), listOf("parent-1")).seededCount)
        val fullerNewer =
            RaftCachedThreadReplyWindow(
                threadChannelId = "thread-1",
                model =
                    initialThreadRepliesReadModel(
                        replies = listOf(reply(4), reply(5), reply(6)),
                        replyCount = 6,
                        limit = InlineThreadReplyPreviewLimit,
                    ),
            )
        val advanced = host2.seedAndReadAcceptedWindows(page, mapOf("parent-1" to fullerNewer), listOf("parent-1"))
        assertEquals(0, advanced.seededCount)
        assertEquals(listOf("reply-4", "reply-5", "reply-6"), advanced.projections.getValue("parent-1").model.replies.map { it.messageId })
        assertEquals(6, advanced.projections.getValue("parent-1").model.replyCount)

        // System-only incoming disk window onto a cache-seeded owner must not throw or corrupt existing replies.
        val systemOnly =
            RaftCachedThreadReplyWindow(
                threadChannelId = "thread-1",
                model =
                    ThreadRepliesReadModel(
                        replies = listOf(reply(7, senderType = "system")),
                        replyCount = 7,
                        snapshotSeq = 7L,
                    ),
            )
        val afterSystem = host2.seedAndReadAcceptedWindows(page, mapOf("parent-1" to systemOnly), listOf("parent-1"))
        assertEquals(listOf("reply-4", "reply-5", "reply-6"), afterSystem.projections.getValue("parent-1").model.replies.map { it.messageId })
    }

    private fun accepted(
        host: ThreadRepliesSyncHost,
        generation: Long,
        replies: LongRange,
        count: Int,
    ): ThreadRepliesAcceptedProjection =
        assertNotNull(
            host.ingestAuthoritativeSnapshots(
                page = page,
                generation = generation,
                snapshots = listOf(snapshot(replies, count)),
            )
        ).getValue("parent-1")

    private fun snapshot(replies: LongRange, count: Int): ThreadRepliesAuthoritativeSnapshot =
        ThreadRepliesAuthoritativeSnapshot(
            identity = scope,
            replies = replies.map { reply(it) },
            replyCount = count,
        )

    private fun frame(
        seq: Long,
        count: Int,
        senderType: String = "user",
        producer: String = ThreadRepliesSyncWindowProducer,
    ): ThreadUpdated =
        ThreadUpdated(
            parentMessageId = MessageId("parent-1"),
            threadChannelId = ChannelId("thread-1"),
            replyCount = count,
            lastReplyAt = null,
            participantIds = emptyList<MemberId>(),
            latestReply = reply(seq, senderType),
            syncCoreReplyWindow =
                ThreadRepliesSyncWindowEnvelope(
                    producer = producer,
                    rootKind = "message",
                    rootServerId = "server-1",
                    rootMessageId = "parent-1",
                    relationKind = "replies",
                    parentScopeServerId = "server-1",
                    parentScopeKind = "channel",
                    parentScopeId = "channel-1",
                    backing = "sync-scope",
                    windowKind = "sync-scope-window",
                    scopeCursor = null,
                    epoch = null,
                ),
        )

    private fun replyUpdate(
        seq: Long,
        content: String,
        updatedAt: String = "2026-07-25T00:05:00Z",
    ): ThreadReplyUpdated =
        ThreadReplyUpdated(
            parentMessageId = MessageId("parent-1"),
            parentChannelId = ChannelId("channel-1"),
            parentChannelType = "channel",
            threadChannelId = ChannelId("thread-1"),
            messageId = MessageId("reply-$seq"),
            seq = seq,
            content = content,
            updatedAt = updatedAt,
        )

    private fun reply(seq: Long, senderType: String = "user"): ReplyPreview =
        ReplyPreview(
            messageId = "reply-$seq",
            seq = seq,
            content = "reply $seq",
            senderId = "sender-$seq",
            senderType = senderType,
            senderName = "sender-$seq",
            createdAt = "2026-07-25T00:00:00Z",
        )
}
