package build.raft.app.data

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.model.ChannelCapabilities
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MemberServerRef
import build.raft.app.model.MessageId
import build.raft.app.model.RaftBridgeSyncProblem
import build.raft.app.model.RaftBridgeSyncReason
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadConversation
import build.raft.app.model.ThreadId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SharedConversationDirectoryStoreTest {
    @Test
    fun homeSnapshotResolvesConversationByDirectoryAliases() {
        val snapshot =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "Slock"),
                currentMember =
                    MemberProfile(
                        id = MemberId("user-1"),
                        displayName = "Artin",
                        handle = "artin",
                        kind = MemberKind.Human
                    ),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("channel-1"),
                            channelId = ChannelId("channel-1"),
                            kind = ConversationKind.Channel,
                            name = "general"
                        ),
                        HomeChannelRow(
                            threadId = ThreadId("reply-thread-1"),
                            channelId = ChannelId("reply-thread-1"),
                            kind = ConversationKind.Thread,
                            name = "Parent discussion",
                            thread =
                                ThreadConversation(
                                    parentChannelId = ChannelId("channel-1"),
                                    parentMessageId = MessageId("parent-msg-1"),
                                    streamChannelId = ChannelId("reply-stream-1")
                                )
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0
            )

        assertEquals(
            "reply-thread-1",
            snapshot.resolveHomeConversationSummary(listOf("parent-msg-1"))?.threadId?.value
        )
        assertEquals(
            "reply-thread-1",
            snapshot.resolveHomeConversationSummary(listOf("reply-stream-1"))?.threadId?.value
        )
        assertEquals(
            "channel-1",
            snapshot.resolveHomeConversationSummary(listOf("channel-1"))?.threadId?.value
        )
    }

    @Test
    fun inboxDirectoryDoesNotSynthesizeAgentSenderAvatarFallback() {
        val projection =
            InboxItem(
                key = "thread-1",
                kind = InboxItemKind.Thread,
                channelId = ChannelId("thread-stream-1"),
                channelName = "Thread",
                threadChannelId = ChannelId("thread-stream-1"),
                parentChannelId = ChannelId("channel-1"),
                parentMessageId = MessageId("parent-1"),
                latestActivityMessageId = MessageId("message-1"),
                latestActivitySenderName = "Leila",
                latestActivitySenderId = "agent-1",
                latestActivitySenderKind = MemberKind.Agent,
                latestActivitySenderAvatarWireValue = null
            ).toSharedConversationDirectoryProjection(ServerId("server-1"))

        assertEquals("agent-1", projection?.senderMemberId)
        assertNull(projection?.senderAvatarWireValue)
    }

    @Test
    fun mergedDirectoryPrefersReplyThreadCanonicalOverHomeDmAliasInEitherOrder() {
        val homeState =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                currentMember =
                    MemberProfile(
                        id = MemberId("user-1"),
                        displayName = "Artin",
                        handle = "artin",
                        kind = MemberKind.Human
                    ),
                channels = emptyList(),
                directMessages =
                    listOf(
                        HomeDirectMessageRow(
                            threadId = ThreadId("reply-stream"),
                            channelId = ChannelId("dm-parent"),
                            kind = ConversationKind.DirectMessage,
                            name = "Cindy"
                        )
                    ),
                unreadTotal = 0
            ).toSharedConversationDirectoryState()
        val activityState =
            InboxSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                items =
                    listOf(
                        InboxItem(
                            key = "thread:reply-stream",
                            kind = InboxItemKind.Thread,
                            channelId = ChannelId("reply-stream"),
                            channelName = "Cindy",
                            threadChannelId = ChannelId("reply-stream"),
                            parentChannelId = ChannelId("parent-channel"),
                            parentChannelName = "home-fixes",
                            parentChannelKind = ConversationKind.Channel,
                            parentMessageId = MessageId("parent-message"),
                            parentMessagePreview = "Original thread question",
                            latestActivityMessageId = MessageId("reply-1")
                        )
                    )
            ).toSharedConversationDirectoryState()

        listOf(
            listOf(homeState, activityState),
            listOf(activityState, homeState)
        ).forEach { states ->
            val resolved = assertNotNull(states.mergedSharedConversationDirectoryState().resolve("reply-stream"))

            assertEquals("reply-stream", resolved.canonicalChannelId)
            assertEquals(ConversationKind.Thread, resolved.conversationKind)
            assertEquals(RaftThreadSurfaceKind.ReplyThread, resolved.surfaceKind)
            assertEquals("parent-channel", resolved.parentChannelId)
            assertEquals("parent-message", resolved.parentMessageId)
        }
    }

    @Test
    fun mergedDirectoryResolvesReplyThreadCanonicalBeforeDmProjectionAliasInEitherOrder() {
        val dmAliasProjection =
            listOf(
                SharedConversationDirectoryProjection(
                    serverId = "server-1",
                    canonicalChannelId = "dm-parent",
                    aliases = setOf("dm-parent", "reply-stream"),
                    conversationKind = ConversationKind.DirectMessage,
                    surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                    channelKind = "dm",
                    title = "Cindy"
                )
            ).toSharedConversationDirectoryState()
        val replyThreadProjection =
            listOf(
                SharedConversationDirectoryProjection(
                    serverId = "server-1",
                    canonicalChannelId = "reply-stream",
                    aliases = setOf("reply-stream", "parent-channel", "parent-message"),
                    conversationKind = ConversationKind.Thread,
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    channelKind = "thread",
                    title = "home-fixes",
                    subtitle = "Original thread question",
                    parentChannelId = "parent-channel",
                    parentMessageId = "parent-message"
                )
            ).toSharedConversationDirectoryState()

        listOf(
            listOf(dmAliasProjection, replyThreadProjection),
            listOf(replyThreadProjection, dmAliasProjection)
        ).forEach { states ->
            val resolved = assertNotNull(states.mergedSharedConversationDirectoryState().resolve("reply-stream"))

            assertEquals("reply-stream", resolved.canonicalChannelId)
            assertEquals(ConversationKind.Thread, resolved.conversationKind)
            assertEquals(RaftThreadSurfaceKind.ReplyThread, resolved.surfaceKind)
            assertEquals("parent-channel", resolved.parentChannelId)
            assertEquals("parent-message", resolved.parentMessageId)
        }
    }

    @Test
    fun directoryResolveUsesExactCanonicalBeforeAlias() {
        val directory =
            listOf(
                SharedConversationDirectoryProjection(
                    serverId = "server-1",
                    canonicalChannelId = "parent-channel",
                    aliases = setOf("parent-channel", "reply-stream"),
                    conversationKind = ConversationKind.Channel,
                    surfaceKind = RaftThreadSurfaceKind.Channel,
                    channelKind = "channel",
                    title = "home-fixes"
                ),
                SharedConversationDirectoryProjection(
                    serverId = "server-1",
                    canonicalChannelId = "reply-stream",
                    aliases = setOf("reply-stream", "parent-channel", "parent-message"),
                    conversationKind = ConversationKind.Thread,
                    surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                    channelKind = "thread",
                    title = "home-fixes",
                    subtitle = "Original thread question",
                    parentChannelId = "parent-channel",
                    parentMessageId = "parent-message"
                )
            ).toSharedConversationDirectoryState()

        val parent = assertNotNull(directory.resolve("parent-channel"))
        val thread = assertNotNull(directory.resolve("reply-stream"))

        assertEquals("parent-channel", parent.canonicalChannelId)
        assertEquals(ConversationKind.Channel, parent.conversationKind)
        assertEquals(RaftThreadSurfaceKind.Channel, parent.surfaceKind)
        assertEquals("reply-stream", thread.canonicalChannelId)
        assertEquals(ConversationKind.Thread, thread.conversationKind)
        assertEquals(RaftThreadSurfaceKind.ReplyThread, thread.surfaceKind)
    }

    @Test
    fun parentProjectionDoesNotClaimReplyThreadStreamAlias() {
        val directory =
            InboxSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                items =
                    listOf(
                        InboxItem(
                            key = "thread:reply-stream",
                            kind = InboxItemKind.Thread,
                            channelId = ChannelId("reply-stream"),
                            channelName = "home-fixes",
                            threadChannelId = ChannelId("reply-stream"),
                            parentChannelId = ChannelId("parent-channel"),
                            parentChannelName = "home-fixes",
                            parentChannelKind = ConversationKind.Channel,
                            parentMessageId = MessageId("parent-message"),
                            parentMessagePreview = "Original thread question",
                            latestActivityMessageId = MessageId("reply-1")
                        )
                    )
            ).toSharedConversationDirectoryState()

        val parent = assertNotNull(directory.resolve("parent-channel"))
        val thread = assertNotNull(directory.resolve("reply-stream"))

        assertEquals(ConversationKind.Channel, parent.conversationKind)
        assertEquals("parent-channel", parent.canonicalChannelId)
        assertEquals(ConversationKind.Thread, thread.conversationKind)
        assertEquals("reply-stream", thread.canonicalChannelId)
        assertNull(directory.duplicateAliases["reply-stream"])
    }

    @Test
    fun mergedDirectoryPreservesJointServersAcrossHomeAndInboxOverlap() {
        val peer = MemberServerRef(id = "server-peer", name = "Peer Labs", slug = "peer-labs", avatarUrl = "/peer-logo.webp")
        val homeState =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                currentMember =
                    MemberProfile(
                        id = MemberId("user-1"),
                        displayName = "Artin",
                        handle = "artin",
                        kind = MemberKind.Human
                    ),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("joint-1"),
                            channelId = ChannelId("joint-1"),
                            kind = ConversationKind.Joint,
                            name = "partner-sync",
                            jointServers = listOf(peer)
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0
            ).toSharedConversationDirectoryState()
        val inboxState =
            InboxSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                items =
                    listOf(
                        InboxItem(
                            key = "channel:joint-1",
                            kind = InboxItemKind.Channel,
                            channelId = ChannelId("joint-1"),
                            channelName = "partner-sync",
                            latestActivityMessageId = MessageId("msg-1")
                        )
                    )
            ).toSharedConversationDirectoryState()

        val homeThenInbox = listOf(homeState, inboxState).mergedSharedConversationDirectoryState()
        val inboxThenHome = listOf(inboxState, homeState).mergedSharedConversationDirectoryState()
        assertEquals(listOf(peer), homeThenInbox.resolve("joint-1")?.jointServers)
        assertEquals(listOf(peer), inboxThenHome.resolve("joint-1")?.jointServers)
    }

    @Test
    fun mergedDirectoryPreservesChannelCapabilitiesAndJointRoleAcrossInboxOverlapAndPrefersNewerCapabilities() {
        val initialCaps = ChannelCapabilities(federateChannels = true, editChannelMetadata = false)
        val updatedCaps = ChannelCapabilities(federateChannels = false, editChannelMetadata = true)
        val homeState =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                currentMember =
                    MemberProfile(
                        id = MemberId("user-1"),
                        displayName = "Artin",
                        handle = "artin",
                        kind = MemberKind.Human
                    ),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("joint-1"),
                            channelId = ChannelId("joint-1"),
                            kind = ConversationKind.Joint,
                            name = "partner-sync",
                            jointRole = "participant",
                            channelCapabilities = initialCaps
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0
            ).toSharedConversationDirectoryState()
        val inboxState =
            InboxSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                items =
                    listOf(
                        InboxItem(
                            key = "channel:joint-1",
                            kind = InboxItemKind.Channel,
                            channelId = ChannelId("joint-1"),
                            channelName = "partner-sync",
                            latestActivityMessageId = MessageId("msg-1")
                        )
                    )
            ).toSharedConversationDirectoryState()
        val refreshedHomeState =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                currentMember =
                    MemberProfile(
                        id = MemberId("user-1"),
                        displayName = "Artin",
                        handle = "artin",
                        kind = MemberKind.Human
                    ),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("joint-1"),
                            channelId = ChannelId("joint-1"),
                            kind = ConversationKind.Joint,
                            name = "partner-sync",
                            jointRole = "participant",
                            channelCapabilities = updatedCaps
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0
            ).toSharedConversationDirectoryState()

        val homeThenInbox = listOf(homeState, inboxState).mergedSharedConversationDirectoryState()
        assertEquals(initialCaps, homeThenInbox.resolve("joint-1")?.channelCapabilities)
        assertEquals("participant", homeThenInbox.resolve("joint-1")?.jointRole)

        val homeThenRefreshed = listOf(homeState, refreshedHomeState).mergedSharedConversationDirectoryState()
        assertEquals(updatedCaps, homeThenRefreshed.resolve("joint-1")?.channelCapabilities)
    }

    @Test
    fun mergedDirectoryPreservesJointIdentityAndMetadataAcrossActivityPrivateChannelOverlap() {
        val peer = MemberServerRef(id = "server-peer", name = "Musee", slug = "musee", avatarUrl = "/musee.webp")
        val caps = ChannelCapabilities(federateChannels = true, editChannelMetadata = true)
        val homeState =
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
                            jointServers = listOf(peer),
                            jointBillingLocked = true,
                            jointOverLimitGraceEndsAt = "2027-01-15T00:00:00Z",
                            externalFreezeAt = "2027-02-01T00:00:00Z",
                            channelCapabilities = caps,
                            bridgeProvider = "slack",
                            bridgeSyncProblem = RaftBridgeSyncProblem.Paused,
                            bridgeSyncReason = RaftBridgeSyncReason.FeishuManagerPaused,
                            hasExternalRelation = true,
                            hasAnnouncement = true,
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0,
            ).toSharedConversationDirectoryState()
        val activityReplyState =
            InboxSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                items =
                    listOf(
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
                    ),
            ).toSharedConversationDirectoryState()
        val activityChannelState =
            InboxSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                items =
                    listOf(
                        InboxItem(
                            key = "channel:ef5d13fb",
                            kind = InboxItemKind.Channel,
                            channelId = ChannelId("ef5d13fb"),
                            channelName = "musee-x-raft",
                            channelKind = ConversationKind.Channel,
                            channelType = "private",
                            latestActivityMessageId = MessageId("msg-1"),
                        )
                    ),
            ).toSharedConversationDirectoryState()

        listOf(
            listOf(homeState, activityReplyState),
            listOf(activityReplyState, homeState),
            listOf(homeState, activityChannelState),
            listOf(activityChannelState, homeState),
        ).forEach { states ->
            val resolved = assertNotNull(states.mergedSharedConversationDirectoryState().resolve("ef5d13fb"))
            assertEquals(ConversationKind.Joint, resolved.conversationKind)
            assertEquals(RaftThreadSurfaceKind.Channel, resolved.surfaceKind)
            assertEquals("joint", resolved.channelKind)
            assertEquals("jc-ef5d13fb", resolved.jointChannelId)
            assertEquals("host", resolved.jointRole)
            assertEquals(listOf(peer), resolved.jointServers)
            assertEquals(true, resolved.jointBillingLocked)
            assertEquals("2027-01-15T00:00:00Z", resolved.jointOverLimitGraceEndsAt)
            assertEquals("2027-02-01T00:00:00Z", resolved.externalFreezeAt)
            assertEquals(caps, resolved.channelCapabilities)
            assertEquals("slack", resolved.bridgeProvider)
            assertEquals(RaftBridgeSyncProblem.Paused, resolved.bridgeSyncProblem)
            assertEquals(RaftBridgeSyncReason.FeishuManagerPaused, resolved.bridgeSyncReason)
            assertEquals(true, resolved.hasExternalRelation)
            assertEquals(true, resolved.hasAnnouncement)
        }

        // A refreshed canonical/Home Joint projection carrying jointChannelId can still clear transient flags.
        val refreshedHomeState =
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
                            jointServers = listOf(peer),
                            jointBillingLocked = false,
                            jointOverLimitGraceEndsAt = null,
                            externalFreezeAt = null,
                            hasAnnouncement = false,
                        )
                    ),
                directMessages = emptyList(),
                unreadTotal = 0,
            ).toSharedConversationDirectoryState()
        val refreshed = assertNotNull(listOf(homeState, refreshedHomeState).mergedSharedConversationDirectoryState().resolve("ef5d13fb"))
        assertEquals(ConversationKind.Joint, refreshed.conversationKind)
        assertEquals("joint", refreshed.channelKind)
        assertEquals(false, refreshed.jointBillingLocked)
        assertNull(refreshed.jointOverLimitGraceEndsAt)
        assertNull(refreshed.externalFreezeAt)
        assertEquals(false, refreshed.hasAnnouncement)
    }
}
