package build.raft.app

import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.SearchFrequentEntityRank
import build.raft.app.data.SearchPersonalizationEntityKey
import build.raft.app.data.SearchPersonalizationEntityKind
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.data.authSessionFixture
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import build.raft.app.settings.homeSearchEntityResults
import build.raft.app.settings.homeSearchFrequentEntityResults
import build.raft.app.thread.key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Search tab's local candidates (Home channels/DMs) belong to the server Search is scoped to. */
class HomeSearchServerScopeTest {
    private val botiverseHome = homeState(serverId = "server-a", channelId = "channel-a", channelName = "proj-deploy")

    @Test
    fun previousServerHomeSnapshotContributesNoSearchRowsAfterTheSwitch() {
        val scoped = botiverseHome.scopedToSearchServer("server-b")

        assertTrue(scoped.content is SharedHomeContentState.Loading)
        assertEquals(emptyList(), entityKeys(scoped, "deploy"))
        assertEquals(emptyList(), frequentKeys(scoped, "channel-a"))
    }

    /** tygg / artin 11-06: a channel just created is in the live Home, not this page's own snapshot. */
    @Test
    fun liveHomeOnSearchsServerWinsOverThePagesOwnSnapshot() {
        val own = homeState(serverId = "server-a", channelId = "channel-old", channelName = "old")
        val live = homeState(serverId = "server-a", channelId = "channel-new", channelName = "new")
        assertSame(live, homeSearchCandidateState(live, own, "server-a"))
    }

    @Test
    fun unknownSearchServerShowsNoCandidates() {
        assertEquals(emptyList(), entityKeys(botiverseHome.scopedToSearchServer(null), "deploy"))
    }

    @Test
    fun searchSkipsDuplicateFallbackHomeLoadWhenSharedHomeAlreadyCoversScope() {
        val emptyOwn = SharedHomeState()
        assertFalse(
            homeSearchNeedsFallbackHomeLoad(
                hasSharedHomeStore = true,
                liveHome = botiverseHome,
                ownHome = emptyOwn,
                searchScopeServerId = "server-a",
            )
        )
        assertFalse(
            homeSearchNeedsFallbackHomeLoad(
                hasSharedHomeStore = true,
                liveHome = botiverseHome,
                ownHome = emptyOwn,
                searchScopeServerId = null,
            )
        )
        assertFalse(
            homeSearchNeedsFallbackHomeLoad(
                hasSharedHomeStore = true,
                liveHome = SharedHomeState(content = SharedHomeContentState.Loading()),
                ownHome = emptyOwn,
                searchScopeServerId = "server-a",
            )
        )
    }

    @Test
    fun searchStartsFallbackHomeOnlyWhenSharedHomeMissingMismatchedOrFailed() {
        val emptyOwn = SharedHomeState()
        // No shared store -> must start fallback until ownHome loads that server.
        assertTrue(
            homeSearchNeedsFallbackHomeLoad(
                hasSharedHomeStore = false,
                liveHome = SharedHomeState(),
                ownHome = emptyOwn,
                searchScopeServerId = "server-a",
            )
        )
        assertFalse(
            homeSearchNeedsFallbackHomeLoad(
                hasSharedHomeStore = false,
                liveHome = SharedHomeState(),
                ownHome = botiverseHome,
                searchScopeServerId = "server-a",
            )
        )
        // Shared store is on another server -> fallback needed until ownHome matches server-b.
        assertTrue(
            homeSearchNeedsFallbackHomeLoad(
                hasSharedHomeStore = true,
                liveHome = botiverseHome,
                ownHome = emptyOwn,
                searchScopeServerId = "server-b",
            )
        )
        assertFalse(
            homeSearchNeedsFallbackHomeLoad(
                hasSharedHomeStore = true,
                liveHome = botiverseHome,
                ownHome = homeState(serverId = "server-b", channelId = "c-b", channelName = "b"),
                searchScopeServerId = "server-b",
            )
        )
        // Shared store failed -> fallback needed.
        assertTrue(
            homeSearchNeedsFallbackHomeLoad(
                hasSharedHomeStore = true,
                liveHome = SharedHomeState(content = SharedHomeContentState.Error(code = "network_error")),
                ownHome = emptyOwn,
                searchScopeServerId = "server-a",
            )
        )
    }

    private fun entityKeys(state: SharedHomeState, query: String): List<String> =
        homeSearchEntityResults(
            query = query,
            homeState = state,
            senderFilters = emptyList(),
            channelLabel = "Channel",
            dmLabel = "DM",
            agentLabel = "Agent",
            personLabel = "Person",
            membersLabel = "Members",
        ).map { it.key }

    private fun frequentKeys(state: SharedHomeState, channelId: String): List<String> =
        homeSearchFrequentEntityResults(
            homeState = state,
            senderFilters = emptyList(),
            ranks =
                mapOf(
                    SearchPersonalizationEntityKey(SearchPersonalizationEntityKind.Channel, channelId) to
                        SearchFrequentEntityRank(score = 1.0, lastOpenedAtMillis = 1L)
                ),
            channelLabel = "Channel",
            dmLabel = "DM",
            agentLabel = "Agent",
            personLabel = "Person",
            membersLabel = "Members",
        ).map { it.key }

    private fun homeState(serverId: String, channelId: String, channelName: String): SharedHomeState =
        SharedHomeState(
            content =
                SharedHomeContentState.Content(
                    snapshot =
                        HomeSnapshot(
                            server = ServerSummary(ServerId(serverId), "Botiverse"),
                            currentMember =
                                MemberProfile(
                                    id = MemberId("user-1"),
                                    displayName = "Current User",
                                    handle = "current",
                                    kind = MemberKind.Human
                                ),
                            channels =
                                listOf(
                                    HomeChannelRow(
                                        threadId = ThreadId(channelId),
                                        channelId = ChannelId(channelId),
                                        name = channelName
                                    )
                                ),
                            directMessages = emptyList(),
                            unreadTotal = 0
                        ),
                    session = authSessionFixture(selectedServerId = serverId)
                )
        )
}
