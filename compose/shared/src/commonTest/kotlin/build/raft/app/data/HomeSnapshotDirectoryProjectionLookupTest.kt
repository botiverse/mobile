package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadConversation
import build.raft.app.model.ThreadId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * #proj-mobile:#603 review: a pushed page reads its own Home row in its first composition without
 * building the directory of every channel and DM, and gets the same row the directory resolves.
 */
class HomeSnapshotDirectoryProjectionLookupTest {
    private val snapshot =
        HomeSnapshot(
            server = ServerSummary(ServerId("server-1"), "Server"),
            currentMember = MemberProfile(id = MemberId("user-1"), displayName = "Me", handle = "me", kind = MemberKind.Human),
            channels =
                listOf(
                    HomeChannelRow(threadId = ThreadId("thread-general"), channelId = ChannelId("general"), name = "general"),
                    HomeChannelRow(threadId = ThreadId("random"), channelId = ChannelId("random"), name = "random"),
                    // Two rows claim the same thread id: an ambiguous alias resolves to nothing.
                    HomeChannelRow(threadId = ThreadId("shared-thread"), channelId = ChannelId("ops"), name = "ops"),
                    HomeChannelRow(threadId = ThreadId("shared-thread"), channelId = ChannelId("ops-2"), name = "ops-2"),
                    HomeChannelRow(
                        threadId = ThreadId("reply-1"),
                        channelId = ChannelId("general"),
                        kind = ConversationKind.Thread,
                        thread =
                            ThreadConversation(
                                parentChannelId = ChannelId("general"),
                                parentMessageId = MessageId("m-1"),
                                streamChannelId = ChannelId("reply-stream-1"),
                            ),
                        name = "reply",
                    ),
                ),
            directMessages =
                listOf(
                    HomeDirectMessageRow(
                        threadId = ThreadId("dm-thread"),
                        channelId = ChannelId("dm-1"),
                        name = "Ada",
                        presenceMemberId = MemberId("ada"),
                    ),
                ),
            unreadTotal = 0,
        )

    @Test
    fun everyIdResolvesToTheRowTheWholeDirectoryResolves() {
        val directory = snapshot.toSharedConversationDirectoryState()
        val ids =
            listOf(
                "general", "thread-general", "random", "shared-thread", "ops", "ops-2", "reply-1", "reply-stream-1",
                "m-1", "dm-1", "dm-thread", "ada", "unknown", "",
            )
        for (id in ids) {
            assertEquals(directory.resolve(id), snapshot.resolveSharedConversationDirectoryProjection(listOf(id)), "id=$id")
        }
        assertNotNull(snapshot.resolveSharedConversationDirectoryProjection(listOf("dm-thread")))
        assertNull(snapshot.resolveSharedConversationDirectoryProjection(listOf("shared-thread")), "ambiguous alias")
    }

    @Test
    fun theFirstIdThatResolvesWins() {
        val directory = snapshot.toSharedConversationDirectoryState()
        val lookups = listOf(listOf("unknown", "random"), listOf("shared-thread", "dm-1"), listOf("general", "random"), emptyList())
        for (ids in lookups) {
            assertEquals(
                ids.firstNotNullOfOrNull(directory::resolve),
                snapshot.resolveSharedConversationDirectoryProjection(ids),
                "ids=$ids",
            )
        }
    }
}
