package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.toMessageMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Regression guard for Hands 2bd26f6d (introduced by #6553):
 * [SharedThreadState.toRenderSlice] strips `payload.messages` and `payload.originMessage` via
 * `withoutThreadTimelineContent()`, leaving them exclusively on `renderSlice.timelineSlice`.
 * Action-card collector activation and handled-by thread lookups must read `timelineSlice`, never
 * the stripped `renderedThread`.
 */
class ThreadRouteActionCardsTimelineSliceTest {
    private fun questionCardMetadata(): Map<String, String> =
        ThreadActionCard(
            type = "question:ask",
            state = "prepared",
        ).toMessageMetadata()

    private fun message(
        id: String,
        metadata: Map<String, String> = emptyMap(),
        threadChannelId: String? = null,
    ): RaftThreadMessageItem =
        RaftThreadMessageItem(
            id = id,
            authorId = "agent-1",
            authorName = "Agent",
            authorKind = "agent",
            timestampLabel = "2026-12-07T14:20:00.000Z",
            body = "Please answer",
            metadata = metadata,
            threadChannelId = threadChannelId,
        )

    @Test
    fun toRenderSliceStripsPayloadMessagesButTimelineSliceActivatesActionCardsInReplyThread() {
        val questionMessage = message(id = "e7ab19c3", metadata = questionCardMetadata())
        val payload =
            RaftThreadScreenPayload(
                instanceId = "reply-thread-1",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                streamChannelId = "thread-channel-1",
                parentChannelId = "channel-1",
                parentMessageId = "root-1",
                originMessage = message(id = "root-1"),
                messages = listOf(questionMessage),
            )
        val renderSlice =
            SharedThreadState(payload = payload)
                .withSynchronizedTimelineSlice()
                .toRenderSlice()

        // Confirm the invariant that caused the 1.37.0 bug: payload is stripped on renderSlice.
        assertTrue(renderSlice.payload.messages.isEmpty())
        assertNull(renderSlice.payload.originMessage)

        // Action-card activation must read renderSlice.timelineSlice and return true.
        assertTrue(threadTimelineHasActionCardMessages(renderSlice.timelineSlice))
    }

    @Test
    fun timelineSliceActivatesActionCardsWhenOnlyOriginMessageCarriesCard() {
        val originCard = message(id = "root-card", metadata = questionCardMetadata(), threadChannelId = "thread-ch-9")
        val payload =
            RaftThreadScreenPayload(
                instanceId = "reply-thread-2",
                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                streamChannelId = "thread-ch-9",
                parentChannelId = "channel-1",
                parentMessageId = "root-card",
                originMessage = originCard,
                messages = listOf(message(id = "reply-1")),
            )
        val renderSlice =
            SharedThreadState(payload = payload)
                .withSynchronizedTimelineSlice()
                .toRenderSlice()

        assertTrue(threadTimelineHasActionCardMessages(renderSlice.timelineSlice))
        assertEquals(
            "thread-ch-9",
            resolveActionCardKnownThreadChannelId(
                cardMessageId = "root-card",
                replyMetadataByParentId = renderSlice.replyMetadataByParentId,
                timelineSlice = renderSlice.timelineSlice,
            ),
        )
    }

    @Test
    fun plainTimelineWithoutActionCardsStaysInactiveAndResolvesMessageThreadChannelIdFromSlice() {
        val plain = message(id = "m-1", threadChannelId = "thread-ch-1")
        val payload =
            RaftThreadScreenPayload(
                instanceId = "channel-1",
                surfaceKind = RaftThreadSurfaceKind.Channel,
                streamChannelId = "channel-1",
                messages = listOf(plain),
            )
        val renderSlice =
            SharedThreadState(payload = payload)
                .withSynchronizedTimelineSlice()
                .toRenderSlice()

        assertFalse(threadTimelineHasActionCardMessages(renderSlice.timelineSlice))
        assertEquals(
            "thread-ch-1",
            resolveActionCardKnownThreadChannelId(
                cardMessageId = "m-1",
                replyMetadataByParentId = renderSlice.replyMetadataByParentId,
                timelineSlice = renderSlice.timelineSlice,
            ),
        )
    }
}
