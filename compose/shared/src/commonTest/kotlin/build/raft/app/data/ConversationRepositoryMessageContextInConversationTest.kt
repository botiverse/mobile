package build.raft.app.data

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MessageId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * artin 11-12: an Activity tap opens its conversation at the tapped message, and that focused open
 * read `messages/context` and only then `channels/{id}`: two round trips in a row before the page
 * could settle. The page already names its conversation, so
 * [RealConversationRepository.getMessageContextInConversation] reads the header detail beside the context.
 */
class ConversationRepositoryMessageContextInConversationTest {
    @Test
    fun contextInAnotherConversationDropsTheEarlyDetailAndReadsItsOwn() = runTest {
        val earlyDetailStarted = CompletableDeferred<Unit>()
        val network =
            FakeConversationNetworkClient(
                responses =
                    mapOf(
                        "GET messages/context/message-1" to contextJson(channelId = "channel-2"),
                        "GET channels/channel-1" to """{"id":"channel-1","name":"stale","type":"channel"}""",
                        "GET channels/channel-2" to """{"id":"channel-2","name":"moved","type":"channel"}""",
                    ),
                requestStarted = mapOf("GET channels/channel-1" to earlyDetailStarted),
                requestRelease =
                    mapOf(
                        // The context answers once the early detail is in flight ...
                        "GET messages/context/message-1" to earlyDetailStarted,
                        // ... which never answers: the load completes only if it is cancelled, not awaited.
                        "GET channels/channel-1" to CompletableDeferred(),
                    ),
            )
        val repository = RealConversationRepository(conversationRepositoryTestSessionStore(), network)

        val result =
            repository.getMessageContextInConversation(
                messageId = MessageId("message-1"),
                channelId = null,
                expectedConversationId = ChannelId("channel-1"),
            )

        val snapshot = assertIs<DataResult.Content<ThreadSnapshot>>(result).data
        assertEquals("moved", snapshot.conversation.name)
        assertEquals(
            listOf("messages/context/message-1", "channels/channel-1", "channels/channel-2"),
            network.requests.map { it.path },
        )
    }

    @Test
    fun canonicalThreadContextPreservesThreadKindAndUnknownMembershipWithSyntheticThreadDetail() = runTest {
        val network =
            FakeConversationNetworkClient(
                responses =
                    mapOf(
                        // Partial canonicalTarget (`kind="thread"` without parent ids) keeps
                        // snapshot.conversation.channelId == "thread-1", exercising the
                        // `detail != null && threadDetail == true` branch on `GET channels/thread-1`.
                        "GET messages/context/reply-1" to partialThreadContextJson(
                            threadChannelId = "thread-1",
                            replyMessageId = "reply-1",
                        ),
                        "GET channels/thread-1" to """{"id":"thread-1","name":"thread-1","type":"thread","joined":false}""",
                    ),
            )
        val repository = RealConversationRepository(conversationRepositoryTestSessionStore(), network)

        val result =
            repository.getMessageContextInConversation(
                messageId = MessageId("reply-1"),
                channelId = null,
                expectedConversationId = ChannelId("thread-1"),
            )

        val snapshot = assertIs<DataResult.Content<ThreadSnapshot>>(result).data
        assertNotNull(snapshot.canonicalConversationDetail)
        assertEquals(
            listOf("messages/context/reply-1", "channels/thread-1"),
            network.requests.map { it.path },
        )
        assertEquals(ConversationKind.Thread, snapshot.conversation.kind)
        assertEquals(RaftThreadSurfaceKind.ReplyThread, snapshot.conversation.channelType)
        assertFalse(snapshot.conversation.membershipKnown)
    }

    @Test
    fun canonicalThreadContextPreservesThreadKindAndUnknownMembershipWhenChannelDetailUnavailable() = runTest {
        val network =
            FakeConversationNetworkClient(
                responses =
                    mapOf(
                        "GET messages/context/reply-2" to threadContextJson(
                            threadChannelId = "thread-2",
                            parentChannelId = "channel-1",
                            parentMessageId = "parent-1",
                            replyMessageId = "reply-2",
                        ),
                    ),
            )
        val repository = RealConversationRepository(conversationRepositoryTestSessionStore(), network)

        val result =
            repository.getMessageContextInConversation(
                messageId = MessageId("reply-2"),
                channelId = null,
                expectedConversationId = ChannelId("thread-2"),
            )

        val snapshot = assertIs<DataResult.Content<ThreadSnapshot>>(result).data
        assertNull(snapshot.canonicalConversationDetail)
        assertEquals(ConversationKind.Thread, snapshot.conversation.kind)
        assertEquals(RaftThreadSurfaceKind.ReplyThread, snapshot.conversation.channelType)
        assertFalse(snapshot.conversation.membershipKnown)
    }

    private fun partialThreadContextJson(
        threadChannelId: String,
        replyMessageId: String,
    ): String =
        """{"channelId":"$threadChannelId","targetMessageId":"$replyMessageId",""" +
            """"canonicalTarget":{"kind":"thread"},""" +
            """"messages":[{"id":"$replyMessageId","seq":1,"channelId":"$threadChannelId","senderType":"user",""" +
            """"senderId":"user-1","senderName":"Artin","messageType":"chat","content":"reply",""" +
            """"createdAt":"2026-05-22T10:00:00.000Z"}]}"""

    private fun contextJson(channelId: String): String =
        """{"channelId":"$channelId","targetMessageId":"message-1","messages":[""" +
            """{"id":"message-1","seq":1,"channelId":"$channelId","senderType":"user","senderId":"user-1",""" +
            """"senderName":"Artin","messageType":"chat","content":"hello","createdAt":"2026-05-22T10:00:00.000Z"}]}"""

    private fun threadContextJson(
        threadChannelId: String,
        parentChannelId: String,
        parentMessageId: String,
        replyMessageId: String,
    ): String =
        """{"channelId":"$threadChannelId","targetMessageId":"$replyMessageId",""" +
            """"canonicalTarget":{"kind":"thread","channelId":"$parentChannelId","messageId":"$replyMessageId",""" +
            """"threadParentMessageId":"$parentMessageId","threadChannelId":"$threadChannelId"},""" +
            """"messages":[{"id":"$replyMessageId","seq":1,"channelId":"$threadChannelId","senderType":"user",""" +
            """"senderId":"user-1","senderName":"Artin","messageType":"chat","content":"reply",""" +
            """"createdAt":"2026-05-22T10:00:00.000Z"}]}"""
}
