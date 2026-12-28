package build.raft.app

import build.raft.app.data.AgentWorkerMessageTarget
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.LinkOpenMode
import build.raft.app.data.RaftDraftChannelPlace
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedConversationIdentityProvider
import build.raft.app.data.toSharedConversationDirectoryState
import build.raft.app.members.MembersChannelPlaceProbe
import build.raft.app.members.MembersDirectMessageEligibility
import build.raft.app.members.buildMembersDirectMessageThreadLaunchPayload
import build.raft.app.members.membersDirectMessageEligibility
import build.raft.app.members.openMembersReminderForceExternalFallback
import build.raft.app.members.resolveMembersMessageThreadLaunchPayload
import build.raft.app.members.toMembersReminderThreadLaunchPayload
import build.raft.app.members.toMembersThreadWebLinkTarget
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.RaftTimeContext
import build.raft.app.model.RaftTimeFormat12Hour
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.shell.RAFT_SHELL_INSTANCE_ID
import build.raft.app.shell.RAFT_SHELL_SERVER_ID
import build.raft.app.shell.RaftLinkNavigator
import build.raft.app.shell.RaftLinkOpenTarget
import build.raft.app.shell.RaftLinkRejectReason
import build.raft.app.thread.RaftThreadWebLinkTarget
import build.raft.app.thread.toRaftThreadWebLinkTarget
import build.raft.app.thread.toThreadPageData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class MembersDirectMessageLaunchTest {
    @Test
    fun humanSelfProfileKeepsMessageActionAvailable() {
        val member =
            MemberProfile(
                id = MemberId("user-self"),
                displayName = "Artin",
                handle = "artin",
                kind = MemberKind.Human,
                membershipStatus = "active",
                serverId = ServerId("server-1")
            )

        assertEquals(
            MembersDirectMessageEligibility.Self,
            membersDirectMessageEligibility(
                member = member,
                currentUserId = "user-self",
                currentServerId = "server-1"
            )
        )
    }

    @Test
    fun remoteOrRemovedHumanProfileDoesNotExposeMessageAction() {
        val member =
            MemberProfile(
                id = MemberId("user-partner"),
                displayName = "Partner",
                handle = "partner",
                kind = MemberKind.Human,
                membershipStatus = "active",
                serverId = ServerId("server-partner")
            )

        assertEquals(
            MembersDirectMessageEligibility.Unavailable,
            membersDirectMessageEligibility(
                member = member,
                currentUserId = "user-self",
                currentServerId = "server-1"
            )
        )
        assertEquals(
            MembersDirectMessageEligibility.Unavailable,
            membersDirectMessageEligibility(
                member = member.copy(
                    serverId = ServerId("server-1"),
                    membershipStatus = "removed"
                ),
                currentUserId = "user-self",
                currentServerId = "server-1"
            )
        )
    }

    @Test
    fun agentDetailMessageActionBuildsDirectMessageLaunchPayload() {
        val timeContext = RaftTimeContext(
            localOffsetMinutes = 480,
            todayEpochDay = 20_275L,
            nowEpochMillis = 1_756_963_200_000L,
            timeFormat = RaftTimeFormat12Hour
        )

        val payload =
            buildMembersDirectMessageThreadLaunchPayload(
                member =
                    MemberProfile(
                        id = MemberId("agent-product-ux"),
                        displayName = "Product UX Designer",
                        handle = "product-ux",
                        kind = MemberKind.Agent,
                        serverId = ServerId("server-1")
                    ),
                conversation = HomeDirectMessageRow(
                    threadId = ThreadId("dm-agent-product-ux-artin"),
                    channelId = ChannelId("dm-agent-product-ux-artin"),
                    name = "Product UX Designer"
                ),
                timeContext = timeContext
            )

        assertNotNull(payload)
        assertEquals("members-message-agent-product-ux-dm-agent-product-ux-artin", payload.instanceId)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, payload.surfaceKind)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, payload.channelKind)
        assertEquals("dm-agent-product-ux-artin", payload.threadId)
        assertEquals("dm-agent-product-ux-artin", payload.sourceThreadId)
        assertEquals("dm-agent-product-ux-artin", payload.streamChannelId)
        assertEquals(MemberId("agent-product-ux"), payload.dmPeerIdentity?.memberId)
        assertEquals(MemberKind.Agent, payload.dmPeerIdentity?.kind)
        assertEquals(ServerId("server-1"), payload.dmPeerIdentity?.sourceServerId)
        assertNull(payload.parentChannelId)
        assertNull(payload.parentMessageId)
        assertEquals(480, payload.localOffsetMinutes)
        assertEquals(20_275L, payload.todayEpochDay)
        assertEquals(1_756_963_200_000L, payload.nowEpochMillis)
        assertEquals(RaftTimeFormat12Hour, payload.timeFormat)

        val pageData = payload.toThreadPageData()
        assertEquals("", pageData.optString(RAFT_SHELL_INSTANCE_ID))
        assertEquals("", pageData.optString(RAFT_SHELL_SERVER_ID))
        assertEquals("", pageData.optString("dmPeerName"))
        assertEquals("", pageData.optString("dmPeerAvatar"))
    }

    @Test
    fun unrecognizedHttpReminderFallbackStaysExternalWhenInAppBrowserIsPreferred() {
        val url = "https://custom.raft.example/s/workspace/channel/channel-1?msg=message-1"
        var inAppOpenCount = 0
        var externallyOpenedUrl: String? = null
        var rejectedReason: RaftLinkRejectReason? = null
        val navigator =
            RaftLinkNavigator(
                modeProvider = { LinkOpenMode.InAppBrowser },
                openInAppBrowser = {
                    inAppOpenCount += 1
                    true
                },
                openExternalBrowser = { externallyOpenedUrl = it },
                onRejected = { rejectedReason = it },
            )

        assertNull(url.toRaftThreadWebLinkTarget())
        val decision = navigator.openMembersReminderForceExternalFallback(url)

        assertEquals(RaftLinkOpenTarget.ExternalBrowser, decision.target)
        assertEquals(url, externallyOpenedUrl)
        assertEquals(0, inAppOpenCount)
        assertNull(rejectedReason)
    }

    @Test
    fun membersReminderThreadPermalinkBuildsChannelReplyLaunchPayload() {
        val payload =
            requireNotNull(
                RaftThreadWebLinkTarget(
                    channelId = "channel-general",
                    messageId = "reply-message",
                    routeKind = RaftThreadSurfaceKind.Channel,
                    threadParentMessageId = "parent-message"
                ).toMembersReminderThreadLaunchPayload(
                    messageId = "reply-message",
                    server = ServerSummary(ServerId("server-1"), "Raft"),
                    conversationIdentityProvider = null,
                    conversationDirectory =
                        listOf(
                            SharedConversationDirectoryProjection(
                                serverId = "server-1",
                                canonicalChannelId = "channel-general",
                                aliases = setOf("channel-general"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = RaftThreadSurfaceKind.Channel,
                                channelKind = RaftThreadSurfaceKind.Channel,
                                title = "general"
                            )
                        ).toSharedConversationDirectoryState(),
                    timeContext =
                        RaftTimeContext(
                            localOffsetMinutes = 480,
                            todayEpochDay = 20_275L,
                            nowEpochMillis = 1_756_963_200_000L,
                            timeFormat = RaftTimeFormat12Hour
                        )
                )
            )

        assertEquals("members-reminder-channel-general-reply-message", payload.instanceId)
        assertEquals(RaftThreadSurfaceKind.ReplyThread, payload.surfaceKind)
        assertEquals(RaftThreadSurfaceKind.Channel, payload.channelKind)
        assertEquals("channel-general", payload.parentChannelId)
        assertEquals("parent-message", payload.parentMessageId)
        assertEquals(RaftThreadSurfaceKind.Channel, payload.parentSurfaceKind)
        assertEquals(RaftThreadSurfaceKind.Channel, payload.parentChannelKind)
        assertEquals("parent-message", payload.originParentMessageId)
        assertEquals("reply-message", payload.focusedMessageId)
        assertEquals(480, payload.localOffsetMinutes)
        assertEquals(20_275L, payload.todayEpochDay)
        assertEquals(1_756_963_200_000L, payload.nowEpochMillis)
        assertEquals(RaftTimeFormat12Hour, payload.timeFormat)
    }

    @Test
    fun membersReminderDmThreadPermalinkPreservesDirectMessageParentKind() {
        val payload =
            requireNotNull(
                RaftThreadWebLinkTarget(
                    channelId = "dm-agent-artin",
                    messageId = "dm-reply",
                    routeKind = RaftThreadSurfaceKind.DirectMessage,
                    threadParentMessageId = "dm-parent-message"
                ).toMembersReminderThreadLaunchPayload(
                    messageId = "dm-reply",
                    server = ServerSummary(ServerId("server-1"), "Raft"),
                    conversationIdentityProvider = null,
                    timeContext = RaftTimeContext(localOffsetMinutes = 0)
                )
            )

        assertEquals(RaftThreadSurfaceKind.ReplyThread, payload.surfaceKind)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, payload.channelKind)
        assertEquals("dm-agent-artin", payload.parentChannelId)
        assertEquals("dm-parent-message", payload.parentMessageId)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, payload.parentSurfaceKind)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, payload.parentChannelKind)
        assertEquals("dm-parent-message", payload.originParentMessageId)
        assertEquals("dm-reply", payload.focusedMessageId)
    }

    @Test
    fun membersReminderLaunchResolvesDirectoryReplyThreadWithParentProjection() {
        val provider =
            fakeConversationIdentityProvider(
                listOf(
                    SharedConversationDirectoryProjection(
                        serverId = "server-1",
                        canonicalChannelId = "dm-agent-1",
                        aliases = setOf("dm-agent-1"),
                        conversationKind = ConversationKind.DirectMessage,
                        surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                        channelKind = RaftThreadSurfaceKind.DirectMessage,
                        title = "Agent",
                    ),
                    SharedConversationDirectoryProjection(
                        serverId = "server-1",
                        canonicalChannelId = "thread-dm-1",
                        aliases = setOf("thread-dm-1"),
                        conversationKind = ConversationKind.Thread,
                        surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                        channelKind = RaftThreadSurfaceKind.ReplyThread,
                        title = "Agent",
                        parentChannelId = "dm-agent-1",
                        parentMessageId = "dm-root-1",
                    ),
                )
            )
        val payload =
            requireNotNull(
                RaftThreadWebLinkTarget(
                    channelId = "thread-dm-1",
                    messageId = "dm-reply-2",
                ).toMembersReminderThreadLaunchPayload(
                    messageId = "dm-reply-2",
                    server = ServerSummary(ServerId("server-1"), "Raft"),
                    conversationIdentityProvider = provider,
                    timeContext = RaftTimeContext(localOffsetMinutes = 0),
                )
            )

        assertEquals(RaftThreadSurfaceKind.ReplyThread, payload.surfaceKind)
        assertEquals("thread-dm-1", payload.streamChannelId)
        assertEquals("dm-agent-1", payload.parentChannelId)
        assertEquals("dm-root-1", payload.parentMessageId)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, payload.parentSurfaceKind)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, payload.parentChannelKind)
        assertEquals("dm-reply-2", payload.focusedMessageId)
    }

    @Test
    fun membersMessageResolverProbesSubConversationsAndPreservesWorkerThreadTargets() = runTest {
        val server = ServerSummary(ServerId("server-1"), "Raft")
        val timeContext = RaftTimeContext(localOffsetMinutes = 0)
        val topLevelProvider =
            fakeConversationIdentityProvider(
                listOf(
                    SharedConversationDirectoryProjection(
                        serverId = "server-1",
                        canonicalChannelId = "chan-general",
                        aliases = setOf("chan-general"),
                        conversationKind = ConversationKind.Channel,
                        surfaceKind = RaftThreadSurfaceKind.Channel,
                        channelKind = RaftThreadSurfaceKind.Channel,
                        title = "general",
                    )
                )
            )

        // Top-level channel in directory opens synchronously without probing GET /channels/:id.
        var probeCount = 0
        val topLevelPayload =
            requireNotNull(
                resolveMembersMessageThreadLaunchPayload(
                    target = RaftThreadWebLinkTarget(channelId = "chan-general", messageId = "msg-1"),
                    messageId = "msg-1",
                    timeContext = timeContext,
                    server = server,
                    conversationIdentityProvider = topLevelProvider,
                    loadChannelPlace = { _, _ ->
                        probeCount += 1
                        MembersChannelPlaceProbe.Unavailable
                    },
                )
            )
        assertEquals(0, probeCount)
        assertEquals(RaftThreadSurfaceKind.Channel, topLevelPayload.surfaceKind)
        assertEquals("chan-general", topLevelPayload.sourceThreadId)

        // Unknown thread channel id probes GET /channels/:id + parent and opens as ReplyThread.
        val places =
            mapOf(
                "thread-off-activity" to RaftDraftChannelPlace(
                    id = "thread-off-activity",
                    type = "thread",
                    parentChannelId = "dm-owner",
                    parentMessageId = "root-msg",
                ),
                "dm-owner" to RaftDraftChannelPlace(id = "dm-owner", type = "dm"),
                "task-conv-42" to RaftDraftChannelPlace(
                    id = "task-conv-42",
                    type = "task",
                    parentChannelId = "chan-general",
                    taskId = "task-42",
                ),
                "thread-orphan" to RaftDraftChannelPlace(id = "thread-orphan", type = "thread"),
                "nested-thread-parent" to RaftDraftChannelPlace(id = "nested-thread-parent", type = "thread"),
            )
        val probeFor: suspend (String, String) -> MembersChannelPlaceProbe = { _, cid ->
            places[cid]?.let(MembersChannelPlaceProbe::Found) ?: MembersChannelPlaceProbe.Unavailable
        }
        val threadPayload =
            requireNotNull(
                resolveMembersMessageThreadLaunchPayload(
                    target = RaftThreadWebLinkTarget(channelId = "thread-off-activity", messageId = "reply-9"),
                    messageId = "reply-9",
                    timeContext = timeContext,
                    server = server,
                    conversationIdentityProvider = null,
                    loadChannelPlace = probeFor,
                )
            )
        assertEquals(RaftThreadSurfaceKind.ReplyThread, threadPayload.surfaceKind)
        assertEquals("thread-off-activity", threadPayload.streamChannelId)
        assertEquals("dm-owner", threadPayload.parentChannelId)
        assertEquals("root-msg", threadPayload.parentMessageId)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, threadPayload.parentSurfaceKind)
        assertEquals("reply-9", threadPayload.focusedMessageId)

        // Unknown task conversation id opens as ConversationKind.Task (channelKind = "task").
        val taskPayload =
            requireNotNull(
                resolveMembersMessageThreadLaunchPayload(
                    target = RaftThreadWebLinkTarget(channelId = "task-conv-42", messageId = "task-msg-3"),
                    messageId = "task-msg-3",
                    timeContext = timeContext,
                    server = server,
                    conversationIdentityProvider = null,
                    loadChannelPlace = probeFor,
                )
            )
        assertEquals(RaftThreadSurfaceKind.Channel, taskPayload.surfaceKind)
        assertEquals(RaftTaskConversationChannelKind, taskPayload.channelKind)
        assertEquals("task-conv-42", taskPayload.sourceThreadId)
        assertEquals("task-msg-3", taskPayload.focusedMessageId)

        // Worker timeline reply target preserves thread identity and resolves DM parent kind.
        val workerTarget =
            AgentWorkerMessageTarget(
                channelId = "thread-off-activity",
                messageId = "reply-9",
                threadParentChannelId = "dm-owner",
                threadParentMessageId = "root-msg",
                threadChannelId = "thread-off-activity",
            ).toMembersThreadWebLinkTarget()
        val workerPayload =
            requireNotNull(
                resolveMembersMessageThreadLaunchPayload(
                    target = workerTarget,
                    messageId = "reply-9",
                    timeContext = timeContext,
                    server = server,
                    conversationIdentityProvider = null,
                    resolveParentKindFromPlace = true,
                    loadChannelPlace = probeFor,
                )
            )
        assertEquals(RaftThreadSurfaceKind.ReplyThread, workerPayload.surfaceKind)
        assertEquals("thread-off-activity", workerPayload.streamChannelId)
        assertEquals("dm-owner", workerPayload.parentChannelId)
        assertEquals("root-msg", workerPayload.parentMessageId)
        assertEquals(RaftThreadSurfaceKind.DirectMessage, workerPayload.parentSurfaceKind)

        // Transient parent lookup failure on a worker reply leaves parentSurfaceKind null instead
        // of fabricating immutable "channel" on a DM reply.
        val workerUnavailableParent =
            requireNotNull(
                resolveMembersMessageThreadLaunchPayload(
                    target = workerTarget,
                    messageId = "reply-9",
                    timeContext = timeContext,
                    server = server,
                    conversationIdentityProvider = null,
                    resolveParentKindFromPlace = true,
                    loadChannelPlace = { _, _ -> MembersChannelPlaceProbe.Unavailable },
                )
            )
        assertEquals(RaftThreadSurfaceKind.ReplyThread, workerUnavailableParent.surfaceKind)
        assertEquals("thread-off-activity", workerUnavailableParent.streamChannelId)
        assertEquals("dm-owner", workerUnavailableParent.parentChannelId)
        assertNull(workerUnavailableParent.parentSurfaceKind)
        assertNull(workerUnavailableParent.parentChannelKind)

        // 403/404 or non-top-level parent place fails closed instead of fabricating a channel route.
        assertNull(
            resolveMembersMessageThreadLaunchPayload(
                target = workerTarget,
                messageId = "reply-9",
                timeContext = timeContext,
                server = server,
                conversationIdentityProvider = null,
                resolveParentKindFromPlace = true,
                loadChannelPlace = { _, _ -> MembersChannelPlaceProbe.NotFound },
            )
        )
        assertNull(
            resolveMembersMessageThreadLaunchPayload(
                target = workerTarget.copy(channelId = "nested-thread-parent"),
                messageId = "reply-9",
                timeContext = timeContext,
                server = server,
                conversationIdentityProvider = null,
                resolveParentKindFromPlace = true,
                loadChannelPlace = probeFor,
            )
        )
        assertNull(
            resolveMembersMessageThreadLaunchPayload(
                target = RaftThreadWebLinkTarget(channelId = "missing-channel", messageId = "msg-404"),
                messageId = "msg-404",
                timeContext = timeContext,
                server = server,
                conversationIdentityProvider = null,
                loadChannelPlace = { _, _ -> MembersChannelPlaceProbe.NotFound },
            )
        )

        // Alias-hijack regression: when top-level DM `dm-owner` is absent from canonical entries
        // and only a child ReplyThread carrying `dm-owner` in `aliases` exists in the directory,
        // opening a message in `dm-owner` probes GET /channels/dm-owner and opens DM (not the thread).
        val aliasOnlyThreadProvider =
            fakeConversationIdentityProvider(
                listOf(
                    SharedConversationDirectoryProjection(
                        serverId = "server-1",
                        canonicalChannelId = "thread-off-activity",
                        aliases = setOf("thread-off-activity", "dm-owner", "root-msg"),
                        conversationKind = ConversationKind.Thread,
                        surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                        channelKind = RaftThreadSurfaceKind.ReplyThread,
                        title = "Owner",
                        parentChannelId = "dm-owner",
                        parentMessageId = "root-msg",
                    )
                )
            )
        val dmMessagePayload =
            requireNotNull(
                resolveMembersMessageThreadLaunchPayload(
                    target = RaftThreadWebLinkTarget(channelId = "dm-owner", messageId = "dm-root-msg"),
                    messageId = "dm-root-msg",
                    timeContext = timeContext,
                    server = server,
                    conversationIdentityProvider = aliasOnlyThreadProvider,
                    loadChannelPlace = probeFor,
                )
            )
        assertEquals(RaftThreadSurfaceKind.DirectMessage, dmMessagePayload.surfaceKind)
        assertEquals("dm-owner", dmMessagePayload.sourceThreadId)
        assertNull(dmMessagePayload.parentChannelId)
        assertNull(dmMessagePayload.parentMessageId)

        // Orphan thread missing parent ids fails closed instead of opening a bare channel.
        assertNull(
            resolveMembersMessageThreadLaunchPayload(
                target = RaftThreadWebLinkTarget(channelId = "thread-orphan", messageId = "reply-orphan"),
                messageId = "reply-orphan",
                timeContext = timeContext,
                server = server,
                conversationIdentityProvider = null,
                loadChannelPlace = probeFor,
            )
        )
    }

    private fun fakeConversationIdentityProvider(
        projections: List<SharedConversationDirectoryProjection>,
    ): SharedConversationIdentityProvider {
        val state = projections.toSharedConversationDirectoryState()
        return object : SharedConversationIdentityProvider {
            override fun observeServer(serverId: ServerId): Flow<SharedConversationDirectoryState> = flowOf(state)
            override fun projectionFlow(
                serverId: ServerId,
                ids: Collection<String>,
            ): Flow<Map<String, SharedConversationDirectoryProjection>> = flowOf(emptyMap())
            override fun resolveProjection(
                serverId: ServerId,
                id: String,
            ): SharedConversationDirectoryProjection? = state.resolve(id)
        }
    }
}
