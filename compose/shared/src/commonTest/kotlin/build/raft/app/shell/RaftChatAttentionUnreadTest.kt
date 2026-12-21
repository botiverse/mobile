package build.raft.app.shell

import build.raft.app.data.AgentLoungeSummary
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeFollowedThreadUnread
import build.raft.app.data.HomeRowRestoredHint
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.HomeStandaloneLoungeRow
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.model.ChannelActivityNotificationPreference
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Presence
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.settings.AppShellRailComputersKey
import build.raft.app.settings.AppShellRailSearchKey
import build.raft.app.settings.appShellPhoneBottomTabs
import build.raft.app.settings.appShellRailEffectiveInlinePageId
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Mirrors web `packages/web/tests/chatAttentionUnread.test.ts` and `LeftRail.tsx` / `MainLayout.tsx`
 * (`botiverse/slock` @ `d9045a0a8abc38662a198e265e663fa10eccb9a1`) for the wide rail's Chat dot.
 */
class RaftChatAttentionUnreadTest {
    @Test
    fun joinedPublicPrivateJointChannelsAndUnmutedDmsLightChat() {
        assertTrue(
            snapshot(
                channels = listOf(channel(id = "pub", channelType = "channel", joined = true, unreadCount = 1)),
            ).hasChatAttentionUnread()
        )
        assertTrue(
            snapshot(
                channels = listOf(channel(id = "pub-omitted-type", channelType = null, joined = true, unreadCount = 2)),
            ).hasChatAttentionUnread()
        )
        assertTrue(
            snapshot(
                channels = listOf(channel(id = "priv", channelType = "private", joined = true, unreadCount = 2)),
            ).hasChatAttentionUnread()
        )
        assertTrue(
            snapshot(
                channels = listOf(channel(id = "priv-joined-false", channelType = "private", joined = false, unreadCount = 1)),
            ).hasChatAttentionUnread()
        )
        assertTrue(
            snapshot(
                channels = listOf(channel(id = "joint-kind", channelType = "joint", kind = ConversationKind.Joint, joined = true, unreadCount = 1)),
            ).hasChatAttentionUnread()
        )
        assertTrue(
            snapshot(
                channels = listOf(channel(id = "joint-kind-only", channelType = null, kind = ConversationKind.Joint, joined = false, unreadCount = 1)),
            ).hasChatAttentionUnread()
        )
        assertTrue(
            snapshot(
                directMessages = listOf(dm(id = "dm-1", unreadCount = 1)),
            ).hasChatAttentionUnread()
        )
    }

    @Test
    fun unjoinedPublicChannelNeverLightsChatEvenWhenMentioned() {
        val snap =
            snapshot(
                channels =
                    listOf(
                        channel(
                            id = "public-discovery",
                            channelType = "channel",
                            joined = false,
                            unreadCount = 3,
                            mentionCount = 1,
                        ),
                        channel(
                            id = "public-discovery-omitted-type",
                            channelType = null,
                            joined = false,
                            unreadCount = 2,
                        ),
                    ),
            )
        assertFalse(snap.hasChatAttentionUnread())
    }

    @Test
    fun unjoinedPublicUnreadCannotMaskEligibleChatAttention() {
        val snap =
            snapshot(
                channels =
                    listOf(
                        channel(id = "public-discovery", channelType = "channel", joined = false, unreadCount = 4),
                        channel(id = "joined-public", channelType = "channel", joined = true, unreadCount = 1),
                    ),
            )
        assertTrue(snap.hasChatAttentionUnread())
    }

    @Test
    fun mutedChannelPlainUnreadStaysQuietAndDoesNotLightChat() {
        val snap =
            snapshot(
                channels =
                    listOf(
                        channel(id = "muted-public", channelType = "channel", joined = true, activityMuted = true, unreadCount = 3),
                        channel(id = "muted-private", channelType = "private", joined = true, activityMuted = true, unreadCount = 2),
                        channel(id = "muted-joint", channelType = "joint", kind = ConversationKind.Joint, joined = true, activityMuted = true, unreadCount = 4),
                    ),
            )
        assertFalse(snap.hasChatAttentionUnread())
    }

    @Test
    fun mutedChannelLightsChatOnlyWhenBothMentionedAndUnread() {
        assertTrue(
            snapshot(
                channels =
                    listOf(
                        channel(
                            id = "muted-public",
                            channelType = "channel",
                            joined = true,
                            activityMuted = true,
                            unreadCount = 1,
                            mentionCount = 1,
                        ),
                    ),
            ).hasChatAttentionUnread()
        )
        assertTrue(
            snapshot(
                channels =
                    listOf(
                        channel(
                            id = "muted-private",
                            channelType = "private",
                            joined = true,
                            activityMuted = true,
                            unreadCount = 2,
                            mentionCount = 1,
                        ),
                    ),
            ).hasChatAttentionUnread()
        )
        assertTrue(
            snapshot(
                channels =
                    listOf(
                        channel(
                            id = "muted-joint",
                            channelType = "joint",
                            kind = ConversationKind.Joint,
                            joined = true,
                            activityMuted = true,
                            unreadCount = 2,
                            mentionCount = 1,
                        ),
                    ),
            ).hasChatAttentionUnread()
        )
        // A stale mention flag with nothing unread does not light Chat.
        assertFalse(
            snapshot(
                channels =
                    listOf(
                        channel(
                            id = "muted-stale-mention",
                            channelType = "channel",
                            joined = true,
                            activityMuted = true,
                            unreadCount = 0,
                            mentionCount = 1,
                        ),
                    ),
            ).hasChatAttentionUnread()
        )
    }

    @Test
    fun mutedDmNeverLightsChatEvenWhenMentioned() {
        val snap =
            snapshot(
                directMessages =
                    listOf(
                        dm(id = "muted-dm", activityMuted = true, unreadCount = 4, mentionCount = 2),
                    ),
            )
        assertFalse(snap.hasChatAttentionUnread())
    }

    @Test
    fun unmutedUnreadStillLightsChatNextToQuietMutedChannel() {
        assertTrue(
            snapshot(
                channels =
                    listOf(
                        channel(id = "muted-public", channelType = "channel", joined = true, activityMuted = true, unreadCount = 5),
                        channel(id = "joined-public", channelType = "channel", joined = true, activityMuted = false, unreadCount = 1),
                    ),
            ).hasChatAttentionUnread()
        )
        assertTrue(
            snapshot(
                channels =
                    listOf(
                        channel(id = "muted-public", channelType = "channel", joined = true, activityMuted = true, unreadCount = 5),
                    ),
                directMessages = listOf(dm(id = "dm-1", activityMuted = false, unreadCount = 1)),
            ).hasChatAttentionUnread()
        )
    }

    @Test
    fun agentLoungesDoNotLightChat() {
        val snap =
            snapshot(
                channels =
                    listOf(
                        channel(
                            id = "lounge-in-channels",
                            channelType = "channel",
                            joined = true,
                            unreadCount = 3,
                            loungeAgentId = "agent-1",
                        ),
                    ),
                directMessages =
                    listOf(
                        dm(
                            id = "agent-dm",
                            unreadCount = 0,
                            lounge = AgentLoungeSummary(channelId = ChannelId("lounge-1"), joined = true, unreadCount = 5),
                        ),
                    ),
                standaloneLounges =
                    listOf(
                        HomeStandaloneLoungeRow(
                            agentId = "agent-2",
                            agentName = "Agent 2",
                            lounge = AgentLoungeSummary(channelId = ChannelId("lounge-2"), joined = true, unreadCount = 2),
                        ),
                    ),
            )
        assertFalse(snap.hasChatAttentionUnread())
    }

    @Test
    fun archivedRowsFollowedThreadUnreadMarkedUnreadAndDurableCacheHintsDoNotLightChat() {
        assertFalse(
            snapshot(
                channels =
                    listOf(
                        channel(id = "archived-pub", channelType = "channel", joined = true, unreadCount = 3, archived = true),
                    ),
                directMessages =
                    listOf(
                        dm(id = "archived-dm", unreadCount = 2, archived = true),
                    ),
            ).hasChatAttentionUnread()
        )
        // Web LeftRail reads only unreadCounts + mentionFlags (not followedThreadUnread or markedUnreadStore).
        val threadAndMarkedOnly =
            snapshot(
                channels = listOf(channel(id = "design", channelType = "channel", joined = true, unreadCount = 0)),
                followedThreadUnread =
                    mapOf(
                        "thread-1" to
                            HomeFollowedThreadUnread(
                                parentChannelId = ChannelId("design"),
                                unreadCount = 2,
                                hasMention = true,
                            ),
                    ),
                markedUnreadIds = setOf("design"),
            )
        assertFalse(threadAndMarkedOnly.hasChatAttentionUnread())

        // Durable identity cache strips counts/activityMuted on snapshot rows and keeps display-only hints.
        val durableCacheState =
            SharedHomeState(
                content =
                    SharedHomeContentState.Content(
                        snapshot = snapshot(serverId = "server-a", channels = listOf(channel(id = "general", unreadCount = 0))),
                        session = sampleSession(),
                        isDurableIdentityCache = true,
                        restoredRowHints = mapOf("general" to HomeRowRestoredHint(unreadCount = 4)),
                    ),
            )
        assertFalse(durableCacheState.hasChatAttentionUnreadFor("server-a"))
    }

    @Test
    fun railEffectiveInlinePagePrecedenceKeepsMainAndFooterAligned() {
        // Active App overlay takes precedence over any underlying inline page or Search.
        assertEquals("", appShellRailEffectiveInlinePageId(AppShellRailComputersKey, mobileAppTabOverlayVisible = true))
        assertEquals("", appShellRailEffectiveInlinePageId(AppShellRailSearchKey, mobileAppTabOverlayVisible = true))
        assertEquals(AppShellRailSearchKey, appShellRailEffectiveInlinePageId(AppShellRailSearchKey, mobileAppTabOverlayVisible = false))
        assertEquals("computers", appShellRailEffectiveInlinePageId(AppShellRailComputersKey, mobileAppTabOverlayVisible = false))
        assertNull(appShellRailEffectiveInlinePageId(null, mobileAppTabOverlayVisible = false))

        // Full Search or active App overlay clears both main Chat selection and footer Settings selection.
        for (inlineId in listOf("", AppShellRailSearchKey)) {
            val main = appShellRailTabs("home", labelFor = { it }, chatUnread = true, inlinePageRailId = inlineId)
            val chat = main.first { it.key == "home" }
            assertFalse(chat.selected)
            assertTrue(chat.attentionDot)

            val footer =
                appShellRailFooterTabs(
                    selectedTab = "",
                    labelFor = { it },
                    helpOpen = false,
                    moreAttention = setOf(RaftMoreAttention.FeedbackReplies),
                )
            val settings = footer.first { it.key == "settings" }
            assertFalse(settings.selected)
            assertTrue(settings.attentionDot)
        }
    }

    @Test
    fun sharedHomeStateGuardsServerIdAndNonContentStates() {
        val unreadSnapshot =
            snapshot(
                serverId = "server-a",
                channels = listOf(channel(id = "research", channelType = "channel", joined = true, unreadCount = 3)),
            )
        val state = SharedHomeState(content = SharedHomeContentState.Content(unreadSnapshot, sampleSession()))

        assertTrue(state.hasChatAttentionUnreadFor("server-a"))
        assertFalse(state.hasChatAttentionUnreadFor("server-b"))
        assertFalse(state.hasChatAttentionUnreadFor(null))
        assertFalse(state.hasChatAttentionUnreadFor("   "))
        assertFalse(SharedHomeState(content = SharedHomeContentState.Loading()).hasChatAttentionUnreadFor("server-a"))
        assertFalse(SharedHomeState(content = SharedHomeContentState.Empty(sampleSession())).hasChatAttentionUnreadFor("server-a"))
        assertFalse(SharedHomeState(content = SharedHomeContentState.Error("network")).hasChatAttentionUnreadFor("server-a"))
    }

    @Test
    fun distinctUntilChangedEmitsOnlyOnUnreadBooleanEdges() = runTest {
        val session = sampleSession()
        fun stateWithCount(count: Int) =
            SharedHomeState(
                content =
                    SharedHomeContentState.Content(
                        snapshot(
                            serverId = "server-a",
                            channels = listOf(channel(id = "research", channelType = "channel", joined = true, unreadCount = count)),
                        ),
                        session,
                    ),
            )

        val homeStates = MutableStateFlow(stateWithCount(0))
        val emissions = mutableListOf<Boolean>()
        val job =
            launch(UnconfinedTestDispatcher(testScheduler)) {
                homeStates
                    .map { it.hasChatAttentionUnreadFor("server-a") }
                    .distinctUntilChanged()
                    .take(3)
                    .toList(emissions)
            }

        homeStates.value = stateWithCount(1)
        homeStates.value = stateWithCount(2)
        homeStates.value = stateWithCount(3)
        homeStates.value = stateWithCount(0)
        job.join()

        // 0 -> 1 emits true; 1 -> 2 -> 3 emit nothing; 3 -> 0 emits false.
        assertEquals(listOf(false, true, false), emissions)
    }

    @Test
    fun wideRailShowsChatDotOnlyWhenUnselectedAndPhoneBarNeverShowsIt() {
        assertEquals(
            listOf("home"),
            appShellRailTabs("activity", labelFor = { it }, chatUnread = true)
                .filter { it.attentionDot }
                .map { it.key },
        )
        assertEquals(
            listOf("home"),
            appShellRailTabs("home", labelFor = { it }, chatUnread = true, inlinePageRailId = "computers")
                .filter { it.attentionDot }
                .map { it.key },
        )
        assertEquals(
            emptyList<String>(),
            appShellRailTabs("home", labelFor = { it }, chatUnread = true)
                .filter { it.attentionDot }
                .map { it.key },
        )
        assertEquals(
            emptyList<String>(),
            appShellRailTabs("activity", labelFor = { it }, chatUnread = false)
                .filter { it.attentionDot }
                .map { it.key },
        )

        // Web MobileNav has no dot on Home: PhoneBar suppresses ChatUnread even when chatUnread=true.
        val phoneFromNavItems =
            raftNavItems(
                presentation = RaftNavPresentation.PhoneBar,
                ids = listOf("home", "activity", "tasks"),
                selectedKey = "activity",
                labelFor = { it },
                badges = RaftNavBadgeInputs(chatUnread = true),
            ).associate { it.key to it.attentionDot }
        assertEquals(false, phoneFromNavItems["home"])

        val phoneBar =
            appShellPhoneBottomTabs(
                selectedTab = "activity",
                homeLabel = "Home",
                activityLabel = "Activity",
                searchLabel = "Search",
                tasksLabel = "Tasks",
                moreLabel = "More",
            ).associate { it.key to it.attentionDot }
        assertEquals(false, phoneBar["home"])
    }

    private fun sampleSession(): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "tester@example.com", displayName = "Tester"),
            accessToken = "token",
            refreshToken = "refresh",
            selectedServerId = "server-a",
        )

    private fun snapshot(
        serverId: String = "server-a",
        channels: List<HomeChannelRow> = emptyList(),
        directMessages: List<HomeDirectMessageRow> = emptyList(),
        standaloneLounges: List<HomeStandaloneLoungeRow> = emptyList(),
        followedThreadUnread: Map<String, HomeFollowedThreadUnread> = emptyMap(),
        markedUnreadIds: Set<String> = emptySet(),
    ): HomeSnapshot =
        HomeSnapshot(
            server = ServerSummary(ServerId(serverId), "Test Server"),
            currentMember =
                MemberProfile(
                    id = MemberId("user-1"),
                    displayName = "Tester",
                    handle = "tester",
                    kind = MemberKind.Human,
                    presence = Presence.Active,
                ),
            channels = channels,
            directMessages = directMessages,
            unreadTotal = 0,
            followedThreadUnread = followedThreadUnread,
            standaloneLounges = standaloneLounges,
            markedUnreadIds = markedUnreadIds,
        )

    private fun channel(
        id: String,
        channelType: String? = "channel",
        kind: ConversationKind = ConversationKind.Channel,
        joined: Boolean = true,
        activityMuted: Boolean = false,
        unreadCount: Int = 0,
        mentionCount: Int = 0,
        archived: Boolean = false,
        loungeAgentId: String? = null,
    ): HomeChannelRow =
        HomeChannelRow(
            threadId = ThreadId(id),
            channelId = ChannelId(id),
            channelType = channelType,
            kind = kind,
            name = id,
            joined = joined,
            archived = archived,
            unreadCount = unreadCount,
            mentionCount = mentionCount,
            activityNotificationPreference =
                ChannelActivityNotificationPreference(
                    activityMuted = activityMuted,
                    activityMuteSupported = true,
                ),
            loungeAgentId = loungeAgentId,
        )

    private fun dm(
        id: String,
        activityMuted: Boolean = false,
        unreadCount: Int = 0,
        mentionCount: Int = 0,
        archived: Boolean = false,
        lounge: AgentLoungeSummary? = null,
    ): HomeDirectMessageRow =
        HomeDirectMessageRow(
            threadId = ThreadId(id),
            channelId = ChannelId(id),
            channelType = "dm",
            name = id,
            archived = archived,
            unreadCount = unreadCount,
            mentionCount = mentionCount,
            activityNotificationPreference =
                ChannelActivityNotificationPreference(
                    activityMuted = activityMuted,
                    activityMuteSupported = true,
                ),
            lounge = lounge,
        )
}
