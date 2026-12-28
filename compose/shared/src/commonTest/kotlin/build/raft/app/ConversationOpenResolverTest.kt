package build.raft.app

import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.mergedSharedConversationDirectoryState
import build.raft.app.data.toSharedConversationDirectoryState
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ConversationOpenResolverTest {
    @Test
    fun activityReplyThreadWithPrivateParentUpgradesToJointFromDirectoryWithOrWithoutThreadProjection() {
        val homeDirectory =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                currentMember =
                    MemberProfile(
                        id = MemberId("user-1"),
                        displayName = "Artin",
                        handle = "artin",
                        kind = MemberKind.Human,
                    ),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ef5d13fb"),
                            channelId = ChannelId("ef5d13fb"),
                            channelType = "private",
                            kind = ConversationKind.Joint,
                            name = "musee-x-raft",
                            jointChannelId = "jc-ef5d13fb",
                            jointRole = "host",
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0,
            ).toSharedConversationDirectoryState()
        val activityItem =
            InboxItem(
                key = "thread:reply-1",
                kind = InboxItemKind.Thread,
                channelId = ChannelId("reply-1"),
                channelName = "musee-x-raft",
                threadChannelId = ChannelId("reply-1"),
                parentChannelId = ChannelId("ef5d13fb"),
                parentChannelName = "musee-x-raft",
                parentChannelKind = ConversationKind.Channel,
                parentChannelType = "private",
                parentMessageId = MessageId("parent-msg-1"),
                unreadCount = 1,
                firstUnreadMessageId = MessageId("reply-msg-1"),
                latestActivityMessageId = MessageId("reply-msg-1"),
            )
        val activityDirectory =
            InboxSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                items = listOf(activityItem),
            ).toSharedConversationDirectoryState()

        // 1. Thread projection absent from directory (Home-only directory): upgrades parent to Joint from Frame 0.
        // 2. Merged Home + Activity directory (thread projection present alongside parent): stays Joint from Frame 0.
        listOf(
            homeDirectory,
            listOf(homeDirectory, activityDirectory).mergedSharedConversationDirectoryState(),
            listOf(activityDirectory, homeDirectory).mergedSharedConversationDirectoryState(),
        ).forEach { directory ->
            val resolved =
                assertNotNull(
                    resolveOpenRequest(
                        serverId = "server-1",
                        sourceMessageIdentity = activityItem.toConversationOpenSourceMessageIdentity(),
                        conversationDirectory = directory,
                    ) as? ConversationOpenResolution.Resolved
                ).request

            assertEquals(ConversationKind.Thread, resolved.conversationIdentity.kind)
            assertEquals("ef5d13fb", resolved.conversationIdentity.thread?.parentChannelId?.value)
            assertEquals("parent-msg-1", resolved.conversationIdentity.thread?.parentMessageId?.value)
            assertEquals(RaftThreadSurfaceKind.Channel, resolved.conversationIdentity.thread?.parentSurfaceKind)
            assertEquals("joint", resolved.conversationIdentity.thread?.parentChannelKind)
            assertEquals("jc-ef5d13fb", resolved.conversationIdentity.jointChannelId)
            assertEquals(
                ConversationKind.Joint,
                resolved.conversationIdentity.resolveThreadRouteIdentity().parentConversationKind,
            )
        }
    }

    @Test
    fun activityDirectChannelOpenWithPrivateTypeResolvesJointFromMergedDirectory() {
        val homeDirectory =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                currentMember =
                    MemberProfile(
                        id = MemberId("user-1"),
                        displayName = "Artin",
                        handle = "artin",
                        kind = MemberKind.Human,
                    ),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("ef5d13fb"),
                            channelId = ChannelId("ef5d13fb"),
                            channelType = "private",
                            kind = ConversationKind.Joint,
                            name = "musee-x-raft",
                            jointChannelId = "jc-ef5d13fb",
                            jointRole = "host",
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0,
            ).toSharedConversationDirectoryState()
        val activityItem =
            InboxItem(
                key = "channel:ef5d13fb",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("ef5d13fb"),
                channelName = "musee-x-raft",
                channelKind = ConversationKind.Channel,
                channelType = "private",
                unreadCount = 1,
                firstUnreadMessageId = MessageId("msg-1"),
                latestActivityMessageId = MessageId("msg-1"),
            )
        val activityDirectory =
            InboxSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                items = listOf(activityItem),
            ).toSharedConversationDirectoryState()

        listOf(
            homeDirectory,
            listOf(homeDirectory, activityDirectory).mergedSharedConversationDirectoryState(),
            listOf(activityDirectory, homeDirectory).mergedSharedConversationDirectoryState(),
        ).forEach { directory ->
            val resolved =
                assertNotNull(
                    resolveOpenRequest(
                        serverId = "server-1",
                        sourceMessageIdentity = activityItem.toConversationOpenSourceMessageIdentity(),
                        conversationDirectory = directory,
                    ) as? ConversationOpenResolution.Resolved
                ).request

            assertEquals(ConversationKind.Joint, resolved.conversationIdentity.kind)
            assertEquals("ef5d13fb", resolved.conversationIdentity.channelId?.value)
            assertEquals("joint", resolved.conversationIdentity.channelType)
            assertEquals("jc-ef5d13fb", resolved.conversationIdentity.jointChannelId)
            assertEquals("joint", resolved.conversationIdentity.resolveThreadRouteIdentity().routeKind)
        }
    }

    @Test
    fun activityReplyThreadDoesNotUpgradeDmParentOrCrossServerJointProjection() {
        val otherServerJointDirectory =
            listOf(
                SharedConversationDirectoryProjection(
                    serverId = "server-other",
                    canonicalChannelId = "ef5d13fb",
                    aliases = setOf("ef5d13fb"),
                    conversationKind = ConversationKind.Joint,
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = "joint",
                    title = "musee-x-raft",
                    jointChannelId = "jc-other",
                )
            ).toSharedConversationDirectoryState()
        val crossServerReply =
            InboxItem(
                key = "thread:reply-1",
                kind = InboxItemKind.Thread,
                channelId = ChannelId("reply-1"),
                channelName = "musee-x-raft",
                threadChannelId = ChannelId("reply-1"),
                parentChannelId = ChannelId("ef5d13fb"),
                parentChannelName = "musee-x-raft",
                parentChannelKind = ConversationKind.Channel,
                parentChannelType = "private",
                parentMessageId = MessageId("parent-msg-1"),
                latestActivityMessageId = MessageId("reply-msg-1"),
            )
        val crossServerResolved =
            assertNotNull(
                resolveOpenRequest(
                    serverId = "server-1",
                    sourceMessageIdentity = crossServerReply.toConversationOpenSourceMessageIdentity(),
                    conversationDirectory = otherServerJointDirectory,
                ) as? ConversationOpenResolution.Resolved
            ).request
        assertEquals(
            ConversationKind.Channel,
            crossServerResolved.conversationIdentity.resolveThreadRouteIdentity().parentConversationKind,
        )
        assertNull(crossServerResolved.conversationIdentity.jointChannelId)

        val sameServerJointDirectory =
            listOf(
                SharedConversationDirectoryProjection(
                    serverId = "server-1",
                    canonicalChannelId = "dm-1",
                    aliases = setOf("dm-1"),
                    conversationKind = ConversationKind.Joint,
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = "joint",
                    title = "unexpected-joint",
                    jointChannelId = "jc-dm",
                )
            ).toSharedConversationDirectoryState()
        val dmReply =
            InboxItem(
                key = "thread:dm-reply-1",
                kind = InboxItemKind.Thread,
                channelId = ChannelId("dm-reply-1"),
                channelName = "Cindy",
                threadChannelId = ChannelId("dm-reply-1"),
                parentChannelId = ChannelId("dm-1"),
                parentChannelName = "Cindy",
                parentChannelKind = ConversationKind.DirectMessage,
                parentChannelType = "dm",
                parentMessageId = MessageId("dm-parent-msg-1"),
                latestActivityMessageId = MessageId("dm-reply-msg-1"),
            )
        val dmResolved =
            assertNotNull(
                resolveOpenRequest(
                    serverId = "server-1",
                    sourceMessageIdentity = dmReply.toConversationOpenSourceMessageIdentity(),
                    conversationDirectory = sameServerJointDirectory,
                ) as? ConversationOpenResolution.Resolved
            ).request
        assertEquals(
            ConversationKind.DirectMessage,
            dmResolved.conversationIdentity.resolveThreadRouteIdentity().parentConversationKind,
        )
        assertEquals(RaftThreadSurfaceKind.DirectMessage, dmResolved.conversationIdentity.thread?.parentSurfaceKind)
        assertNull(dmResolved.conversationIdentity.jointChannelId)
    }
}
