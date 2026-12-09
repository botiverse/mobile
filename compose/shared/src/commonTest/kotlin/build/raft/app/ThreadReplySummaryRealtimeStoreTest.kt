package build.raft.app

import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.ThreadReplyUpdated
import build.raft.app.model.ThreadUpdated
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.RaftInMemoryThreadReplyWindowStorage
import build.raft.app.network.sync.RaftThreadReplyWindowCache
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.network.sync.ThreadRepliesSyncWindowEnvelope
import build.raft.app.network.sync.ThreadRepliesSyncWindowProducer
import build.raft.app.network.sync.initialThreadRepliesReadModel
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.foldProcessWideThreadReplyUpdatedIntoReplyCache
import build.raft.app.thread.foldProcessWideThreadUpdatedIntoReplyCaches
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * dm:@artin:#209: the stored reply summary of a parent follows realtime, whichever page is open: a new
 * reply (`thread:updated`) and an edited reply (`thread:reply_updated`) land on the parent's stored
 * row, so its conversation read from disk later shows them without asking the server.
 */
class ThreadReplySummaryRealtimeStoreTest {
    private val page = ThreadRepliesPageIdentity("server-1", "u-a", "channel", "channel-1")

    @Test
    fun realtimeRepliesAndEditsUpdateTheStoredSummaryOfAnOldParent() = runTest {
        val storage = RaftInMemoryThreadReplyWindowStorage()
        // A busy channel: parent-1 is the oldest of 100 parents whose summaries were stored.
        RaftThreadReplyWindowCache(storage, this).record(
            (1..100).map { index ->
                ThreadRepliesAcceptedProjection(
                    identity = ThreadRepliesScopeIdentity(page, "parent-$index", "thread-$index"),
                    model =
                        initialThreadRepliesReadModel(
                            replies = if (index == 1) listOf(reply(1), reply(2)) else listOf(reply(1)),
                            replyCount = if (index == 1) 2 else 1,
                            limit = InlineThreadReplyPreviewLimit,
                        ),
                    revision = 1L,
                )
            },
        )
        advanceUntilIdle()

        // The next process, on another page: a reply lands on parent-1's thread, then one is edited.
        val process = RaftThreadReplyWindowCache(storage, this)
        assertTrue(
            foldProcessWideThreadUpdatedIntoReplyCaches(
                event =
                    ThreadUpdated(
                        parentMessageId = MessageId("parent-1"),
                        threadChannelId = ChannelId("thread-1"),
                        replyCount = 3,
                        lastReplyAt = reply(3).createdAt,
                        participantIds = emptyList(),
                        latestReply = reply(3),
                        syncCoreReplyWindow =
                            ThreadRepliesSyncWindowEnvelope(
                                producer = ThreadRepliesSyncWindowProducer,
                                rootKind = "message",
                                rootServerId = "server-1",
                                rootMessageId = "parent-1",
                                relationKind = "replies",
                                parentScopeServerId = "server-1",
                                parentScopeKind = "channel",
                                parentScopeId = "channel-1",
                                backing = "sync-scope",
                                windowKind = "sync-scope-window",
                            ),
                    ),
                serverId = "server-1",
                principalId = "u-a",
                environmentId = "env-1",
                ownerScopeId = null,
                payloadCache = SharedThreadPayloadStore(),
                replyWindowCache = process,
            ),
        )
        assertTrue(
            foldProcessWideThreadReplyUpdatedIntoReplyCache(
                event =
                    ThreadReplyUpdated(
                        parentMessageId = MessageId("parent-1"),
                        parentChannelId = ChannelId("channel-1"),
                        parentChannelType = "channel",
                        threadChannelId = ChannelId("thread-1"),
                        messageId = MessageId("reply-2"),
                        seq = 2L,
                        content = "reply 2 (edited)",
                        updatedAt = "2026-12-09T10:00:00Z",
                    ),
                serverId = "server-1",
                principalId = "u-a",
                replyWindowCache = process,
            ),
        )
        advanceUntilIdle()

        val stored = RaftThreadReplyWindowCache(storage, this).loadParents(page, listOf("parent-1")).getValue("parent-1")
        assertEquals(listOf("reply-1", "reply-2", "reply-3"), stored.model.replies.map { it.messageId })
        assertEquals(listOf("reply 1", "reply 2 (edited)", "reply 3"), stored.model.replies.map { it.content })
        assertEquals(3, stored.model.replyCount)
    }

    private fun reply(index: Int): ReplyPreview =
        ReplyPreview(
            messageId = "reply-$index",
            seq = index.toLong(),
            content = "reply $index",
            senderId = "u-$index",
            senderType = "user",
            senderName = "User $index",
            senderAvatarUrl = "https://cdn.example.test/u-$index.png",
            createdAt = "2026-12-09T08:0$index:00Z",
        )
}
