package build.raft.app

import build.raft.app.data.ChannelLoungeAgent
import build.raft.app.model.ChannelActivityNotificationPreference
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.InboxFilter
import build.raft.app.data.InboxItem
import build.raft.app.data.InboxSnapshot
import build.raft.app.data.SharedActivityState
import build.raft.app.data.SharedConversationDirectoryProjection
import build.raft.app.data.SharedConversationDirectoryState
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.SharedMembersLoadStatus
import build.raft.app.data.SharedServerChannelMembersScope
import build.raft.app.data.SharedServerChannelMembersSlice
import build.raft.app.data.SharedServerMembersEntry
import build.raft.app.data.SharedServerMembersState
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.MemberServerRef
import build.raft.app.model.MessageId
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.thread.RaftThreadMemberItem
import build.raft.app.thread.RaftThreadMessageItem
import build.raft.app.thread.buildThreadComposerLocalChannelSuggestions
import build.raft.app.thread.buildThreadComposerLocalMemberSuggestions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LocalCacheFrameZeroTest {
    @Test
    fun activitySnapshotDisplaysOnFrameZeroWhileHomeContextIsPendingAndAppliesDecorationsWithoutReordering() {
        val channelItem =
            InboxItem(
                key = "channel:mobile",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("mobile"),
                channelName = "#mobile",
                channelKind = ConversationKind.Channel,
                unreadCount = 3,
                lastMessageId = MessageId("msg-1"),
                lastMessagePreview = "Frame-0 cached snapshot",
                lastMessageSenderName = "Lagoon",
                lastMessageSenderId = "agent-lagoon",
                lastMessageSenderKind = MemberKind.Agent,
            )
        val dmItem =
            InboxItem(
                key = "dm:fable",
                kind = InboxItemKind.DirectMessage,
                channelId = ChannelId("dm-fable"),
                channelName = "Fable",
                channelKind = ConversationKind.DirectMessage,
                unreadCount = 1,
                lastMessageId = MessageId("msg-2"),
                lastMessagePreview = "Ready on frame 0",
                lastMessageSenderName = "Fable",
                lastMessageSenderId = "agent-fable",
                lastMessageSenderKind = MemberKind.Agent,
                lastMessageSenderAvatarWireValue = "pixel:robot",
                participantIds = listOf(MemberId("user-1"), MemberId("agent-fable")),
            )
        val loungeItem =
            InboxItem(
                key = "channel:lounge-lagoon",
                kind = InboxItemKind.Channel,
                channelId = ChannelId("lounge-lagoon"),
                channelName = "_lounge-agent-lagoon",
                channelKind = ConversationKind.Channel,
                unreadCount = 2,
                lastMessageId = MessageId("msg-3"),
                lastMessagePreview = "Lounge frame 0 preview",
                lastMessageSenderName = "Lagoon",
                lastMessageSenderId = "agent-lagoon",
                lastMessageSenderKind = MemberKind.Agent,
                loungeAgent = ChannelLoungeAgent(id = "agent-lagoon", name = "Lagoon", displayName = "Lagoon"),
            )
        val snapshot =
            InboxSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                items = listOf(channelItem, dmItem, loungeItem),
                totalCount = 3,
                totalUnreadCount = 6,
            )
        val state =
            SharedActivityState(
                selectedFilter = InboxFilter.All,
                snapshot = snapshot,
                loaded = true,
                refreshing = true,
                headerRefreshAllowed = true,
            )

        assertTrue(activityHasDisplayedSnapshotContent(state, conversationListPending = true))
        assertFalse(
            activityRefreshPresentation(
                headerRefreshing = state.headerRefreshing,
                pullRefreshing = state.pullRefreshing,
                hasDisplayedContent = activityHasDisplayedSnapshotContent(state, conversationListPending = true),
            ).headerRefreshing
        )

        val entriesBeforeHome = activityConversationListEntries(snapshot.items)
        val frameZeroContext =
            ActivityConversationListContext(currentMemberId = "user-1")
                .withLiveAgentNames(mapOf("agent-lagoon" to "Lagoon"))
                .withLiveAgentAvatars(mapOf("agent-lagoon" to "pixel:whale"))
        val frameZeroChannelRow = channelItem.activityConversationRowModel(frameZeroContext, InboxFilter.All)
        val frameZeroDmRow = dmItem.activityConversationRowModel(frameZeroContext, InboxFilter.All)
        val frameZeroLoungeRow = loungeItem.activityConversationRowModel(frameZeroContext, InboxFilter.All)
        assertFalse(frameZeroChannelRow.muted)
        assertTrue(frameZeroChannelRow.showUnreadCount)
        assertEquals("mobile", frameZeroChannelRow.title?.text)
        // DM row already has peer identity, avatar, agent badge, and peer-sender suppression on frame 0 before Home loads.
        assertEquals("Fable", frameZeroDmRow.title?.text)
        assertEquals("agent-fable", frameZeroDmRow.dmPeer?.peerId)
        assertEquals(true, frameZeroDmRow.dmPeer?.peerIsAgent)
        assertEquals("pixel:robot", frameZeroDmRow.dmPeer?.avatarWireValue)
        assertEquals(null, frameZeroDmRow.sender)
        // Lounge row already renders "Lagoon's Lounge" (not #_lounge-...) and the agent's avatar on frame 0.
        assertEquals("Lagoon", frameZeroLoungeRow.lounge?.agentName)
        assertEquals("pixel:whale", frameZeroLoungeRow.lounge?.avatarWireValue)

        val homeContext =
            HomeSnapshot(
                server = ServerSummary(ServerId("server-1"), "Raft"),
                currentMember = MemberProfile(id = MemberId("user-1"), displayName = "User", handle = "user", kind = MemberKind.Human),
                channels =
                    listOf(
                        HomeChannelRow(
                            threadId = ThreadId("mobile"),
                            channelId = ChannelId("mobile"),
                            name = "mobile",
                            activityNotificationPreference = ChannelActivityNotificationPreference(activityMuted = true),
                        )
                    ),
                directMessages =
                    listOf(
                        HomeDirectMessageRow(
                            threadId = ThreadId("dm-fable"),
                            channelId = ChannelId("dm-fable"),
                            name = "Fable Agent",
                            directMessagePeerType = "agent",
                            directMessagePeerAvatarWireValue = "pixel:robot",
                            presenceMemberId = MemberId("agent-fable"),
                        )
                    ),
                unreadTotal = 1,
            ).toActivityConversationListContext("server-1")

        val entriesAfterHome = activityConversationListEntries(snapshot.items)
        assertEquals(entriesBeforeHome.map { it.key }, entriesAfterHome.map { it.key })

        val enrichedChannelRow = channelItem.activityConversationRowModel(homeContext, InboxFilter.All)
        val enrichedDmRow = dmItem.activityConversationRowModel(homeContext, InboxFilter.All)
        assertTrue(enrichedChannelRow.muted)
        assertFalse(enrichedChannelRow.showUnreadCount)
        assertEquals(3, enrichedChannelRow.mutedUnreadCount)
        assertEquals("agent-fable", enrichedDmRow.dmPeer?.peerId)
        assertEquals("pixel:robot", enrichedDmRow.dmPeer?.avatarWireValue)
    }

    @Test
    fun composerLocalChannelSuggestionsCombineHomeAndDirectoryChannelsForActiveServerOnly() {
        val session =
            StoredAuthSession(
                user = StoredAuthUser(id = "user-1", email = "user@raft.test", displayName = "User"),
                accessToken = "access",
                refreshToken = "refresh",
                selectedServerId = "server-1",
            )
        val homeState =
            SharedHomeState(
                content =
                    SharedHomeContentState.Content(
                        snapshot =
                            HomeSnapshot(
                                server = ServerSummary(ServerId("server-1"), "Raft"),
                                currentMember = MemberProfile(id = MemberId("user-1"), displayName = "User", handle = "user", kind = MemberKind.Human),
                                channels =
                                    listOf(
                                        HomeChannelRow(
                                            threadId = ThreadId("c-general"),
                                            channelId = ChannelId("c-general"),
                                            name = "#general",
                                            subtitle = "Company-wide announcements",
                                        ),
                                        HomeChannelRow(
                                            threadId = ThreadId("c-legacy"),
                                            channelId = ChannelId("c-legacy"),
                                            name = "legacy",
                                            archived = true,
                                        ),
                                    ),
                                directMessages = emptyList(),
                                unreadTotal = 0,
                            ),
                        session = session,
                    )
            )
        val directoryState =
            SharedConversationDirectoryState(
                projectionsByCanonicalId =
                    mapOf(
                        "c-mobile" to
                            SharedConversationDirectoryProjection(
                                serverId = "server-1",
                                canonicalChannelId = "c-mobile",
                                aliases = setOf("c-mobile"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = RaftThreadSurfaceKind.Channel,
                                channelKind = "private",
                                title = "proj-mobile",
                                subtitle = "Mobile engineering",
                            ),
                        "c-joint" to
                            SharedConversationDirectoryProjection(
                                serverId = "server-1",
                                canonicalChannelId = "c-joint",
                                aliases = setOf("c-joint"),
                                conversationKind = ConversationKind.Joint,
                                surfaceKind = RaftThreadSurfaceKind.Channel,
                                channelKind = "joint",
                                title = "partner-sync",
                            ),
                        "dm-1" to
                            SharedConversationDirectoryProjection(
                                serverId = "server-1",
                                canonicalChannelId = "dm-1",
                                aliases = setOf("dm-1"),
                                conversationKind = ConversationKind.DirectMessage,
                                surfaceKind = RaftThreadSurfaceKind.DirectMessage,
                                channelKind = "dm",
                                title = "Alice",
                            ),
                        "thread-1" to
                            SharedConversationDirectoryProjection(
                                serverId = "server-1",
                                canonicalChannelId = "thread-1",
                                aliases = setOf("thread-1"),
                                conversationKind = ConversationKind.Thread,
                                surfaceKind = RaftThreadSurfaceKind.ReplyThread,
                                channelKind = "thread",
                                parentChannelId = "c-general",
                                title = "Thread reply",
                            ),
                        "other-server-chan" to
                            SharedConversationDirectoryProjection(
                                serverId = "server-2",
                                canonicalChannelId = "other-server-chan",
                                aliases = setOf("other-server-chan"),
                                conversationKind = ConversationKind.Channel,
                                surfaceKind = RaftThreadSurfaceKind.Channel,
                                channelKind = "channel",
                                title = "other-server",
                            ),
                    )
            )

        val channels = buildThreadComposerLocalChannelSuggestions("server-1", homeState, directoryState)

        assertEquals(listOf("general", "legacy", "proj-mobile", "partner-sync"), channels.map { it.name })
        assertEquals("private", channels.first { it.name == "proj-mobile" }.channelType)
        assertEquals("joint", channels.first { it.name == "partner-sync" }.channelType)
        assertTrue(channels.first { it.name == "legacy" }.archived)
    }

    @Test
    fun composerLocalMemberSuggestionsCombineServerRosterChannelMembersAndVisibleMessageAuthorsWithScopeIsolation() {
        val serverMembersState =
            SharedServerMembersState(
                entriesByServerId =
                    mapOf(
                        "server-1" to
                            SharedServerMembersEntry(
                                serverId = "server-1",
                                server = ServerSummary(ServerId("server-1"), "Raft", role = "member"),
                                members =
                                    listOf(
                                        MemberProfile(
                                            id = MemberId("u-alice"),
                                            displayName = "Alice Chen",
                                            handle = "alice",
                                            kind = MemberKind.Human,
                                        ),
                                        MemberProfile(
                                            id = MemberId("u-outsider"),
                                            displayName = "Outsider Dan",
                                            handle = "dan",
                                            kind = MemberKind.Human,
                                        ),
                                        MemberProfile(
                                            id = MemberId("a-deleted"),
                                            displayName = "Deleted Bot",
                                            handle = "deleted-bot",
                                            kind = MemberKind.Agent,
                                            agentDeletedAt = "2026-10-01T00:00:00Z",
                                        ),
                                    ),
                            )
                    ),
                channelMemberSlices =
                    mapOf(
                        SharedServerChannelMembersScope(
                            environmentId = "prod",
                            accountId = "u-me",
                            serverId = "server-1",
                            channelId = "c-mobile",
                        ) to
                            SharedServerChannelMembersSlice(
                                serverId = "server-1",
                                channelId = "c-mobile",
                                members =
                                    listOf(
                                        MemberProfile(
                                            id = MemberId("a-lagoon"),
                                            displayName = "Lagoon",
                                            handle = "Lagoon",
                                            kind = MemberKind.Agent,
                                            description = "Mobile DRI",
                                        )
                                    ),
                            )
                    ),
            )
        val payloadMembers =
            listOf(
                RaftThreadMemberItem(
                    id = "u-bob",
                    displayName = "Bob Smith",
                    handle = "bob",
                    kind = "human",
                )
            )
        val messages =
            listOf(
                RaftThreadMessageItem(
                    id = "m-1",
                    authorId = "u-carol",
                    authorName = "Carol Wu",
                    authorHandle = "carol",
                    authorKind = "human",
                    body = "Checking frame-0 mentions",
                ),
                RaftThreadMessageItem(
                    id = "m-sys",
                    authorId = "system",
                    authorName = "System",
                    authorHandle = "system",
                    authorKind = "system",
                    messageType = "System",
                    body = "joined",
                ),
            )

        val publicSuggestions =
            buildThreadComposerLocalMemberSuggestions(
                serverId = "server-1",
                mentionChannelId = "c-mobile",
                memberScopedMentions = false,
                payloadMembers = payloadMembers,
                threadMessages = messages,
                prioritizeThreadParticipants = true,
                serverMembersState = serverMembersState,
            )
        assertEquals(
            listOf("carol", "bob", "Lagoon", "alice", "dan"),
            publicSuggestions.map { it.handle },
        )
        assertTrue(publicSuggestions.first { it.handle == "carol" }.inThread)
        assertTrue(publicSuggestions.first { it.handle == "bob" }.inMentionChannel)
        assertTrue(publicSuggestions.first { it.handle == "Lagoon" }.inMentionChannel)
        assertFalse(publicSuggestions.first { it.handle == "dan" }.inMentionChannel)
        assertTrue(publicSuggestions.none { it.handle == "deleted-bot" || it.handle == "system" })

        // Private/member-scoped channel excludes server-wide directory outsiders while keeping conversation members + authors.
        val privateSuggestions =
            buildThreadComposerLocalMemberSuggestions(
                serverId = "server-1",
                mentionChannelId = "c-mobile",
                memberScopedMentions = true,
                payloadMembers = payloadMembers,
                threadMessages = messages,
                prioritizeThreadParticipants = false,
                serverMembersState = serverMembersState,
            )
        assertEquals(setOf("bob", "Lagoon", "carol"), privateSuggestions.map { it.handle }.toSet())
        assertTrue(privateSuggestions.none { it.handle == "dan" || it.handle == "alice" })

        // Joint channel: an unrostered message author (not in payloadMembers, channel slice, or local directory)
        // may belong to the other server and must not be synthesized with a guessed isLocalServer = true.
        val jointSuggestions =
            buildThreadComposerLocalMemberSuggestions(
                serverId = "server-1",
                mentionChannelId = "c-mobile",
                memberScopedMentions = false,
                payloadMembers = payloadMembers,
                threadMessages = messages,
                prioritizeThreadParticipants = false,
                serverMembersState = serverMembersState,
                knownServers =
                    listOf(
                        MemberServerRef(id = ServerId("server-1"), name = "Raft"),
                        MemberServerRef(id = ServerId("server-2"), name = "Partner"),
                    ),
            )
        assertTrue(jointSuggestions.none { it.handle == "carol" })
        assertTrue(jointSuggestions.any { it.handle == "bob" })
    }

    @Test
    fun composerSuggestionPanelShowsItemsWhenLocalCandidatesMatchAndLoadingOnlyWhenZeroLocalMatchInFlight() {
        val memberTrigger = RaftComposerSuggestionTrigger.MemberTrigger(query = "la", triggerStart = 0)
        val channelTrigger = RaftComposerSuggestionTrigger.ChannelTrigger(query = "mob", triggerStart = 0)

        assertEquals(
            ThreadComposerSuggestionPanelState.MemberItems,
            threadComposerSuggestionPanelState(
                focused = true,
                trigger = memberTrigger,
                memberCount = 1,
                memberStatus = SharedMembersLoadStatus.InFlight,
                channelCount = 0,
                channelStatus = SharedMembersLoadStatus.Idle,
            ),
        )
        assertEquals(
            ThreadComposerSuggestionPanelState.MemberLoading,
            threadComposerSuggestionPanelState(
                focused = true,
                trigger = memberTrigger,
                memberCount = 0,
                memberStatus = SharedMembersLoadStatus.InFlight,
                channelCount = 0,
                channelStatus = SharedMembersLoadStatus.Idle,
            ),
        )
        assertEquals(
            ThreadComposerSuggestionPanelState.ChannelItems,
            threadComposerSuggestionPanelState(
                focused = true,
                trigger = channelTrigger,
                memberCount = 0,
                memberStatus = SharedMembersLoadStatus.Idle,
                channelCount = 2,
                channelStatus = SharedMembersLoadStatus.InFlight,
            ),
        )
        assertEquals(
            ThreadComposerSuggestionPanelState.ChannelLoading,
            threadComposerSuggestionPanelState(
                focused = true,
                trigger = channelTrigger,
                memberCount = 0,
                memberStatus = SharedMembersLoadStatus.Idle,
                channelCount = 0,
                channelStatus = SharedMembersLoadStatus.InFlight,
            ),
        )
    }
}
