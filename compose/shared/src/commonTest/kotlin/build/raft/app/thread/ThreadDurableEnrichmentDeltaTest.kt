package build.raft.app.thread

import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.initialThreadRepliesReadModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ThreadDurableEnrichmentDeltaTest {
    private fun row(id: String, replyCount: Int = 0, threadChannelId: String? = null) =
        RaftThreadMessageItem(
            id = id,
            authorId = "u-1",
            authorName = "User",
            authorKind = "user",
            timestampLabel = "2026-12-19T06:00:00Z",
            seq = 1L,
            body = "body $id",
            replyCount = replyCount,
            threadChannelId = threadChannelId,
        )

    private fun payload(vararg rows: RaftThreadMessageItem) =
        RaftThreadScreenPayload(sourceThreadId = "channel-1", status = "content", messages = rows.toList())

    private val preview =
        initialThreadRepliesReadModel(
            replies =
                listOf(
                    ReplyPreview(
                        messageId = "reply-1",
                        seq = 11L,
                        content = "reply",
                        senderId = "u-2",
                        senderType = "user",
                        senderName = "Other",
                        createdAt = "2026-12-19T06:01:00Z",
                    ),
                ),
            replyCount = 1,
            limit = InlineThreadReplyPreviewLimit,
        )

    @Test
    fun aCopyWithTheSameReplyFieldsChangesNothing() {
        val original = payload(row("a", replyCount = 1, threadChannelId = "t-a"), row("b"))
        // Hydration re-applies reply-count facts into a fresh copy of every row.
        val hydrated = original.copy(messages = original.messages.map { it.copy() })
        assertNull(hydrated.messagesWithChangedInlineRepliesFrom(original))
        assertNull(original.messagesWithChangedInlineRepliesFrom(original))
    }

    @Test
    fun keepsOnlyTheRowsWhoseReplyFieldsChanged() {
        val original = payload(row("a", replyCount = 1, threadChannelId = "t-a"), row("b"), row("c", replyCount = 2))
        val hydrated =
            original.copy(
                messages =
                    listOf(
                        original.messages[0].copy(inlineReplies = preview),
                        original.messages[1].copy(),
                        original.messages[2].copy(replyCount = 3, threadChannelId = "t-c"),
                    ),
            )
        val delta = hydrated.messagesWithChangedInlineRepliesFrom(original)
        assertEquals(listOf("a", "c"), delta?.messages?.map { it.id })
    }
}
