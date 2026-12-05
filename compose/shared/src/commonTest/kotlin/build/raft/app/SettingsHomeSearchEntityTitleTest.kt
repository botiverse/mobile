package build.raft.app

import build.raft.app.data.HomeChannelRow
import build.raft.app.data.HomeDirectMessageRow
import build.raft.app.data.HomeSnapshot
import build.raft.app.data.SharedHomeContentState
import build.raft.app.data.SharedHomeState
import build.raft.app.model.ChannelId
import build.raft.app.model.ConversationKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.data.StoredAuthSession
import build.raft.app.data.StoredAuthUser
import build.raft.app.model.ThreadId
import build.raft.app.settings.SearchEntityType
import build.raft.app.settings.homeSearchChannelFilters
import build.raft.app.settings.homeSearchEntityCandidates
import build.raft.app.settings.SearchScopeKind
import build.raft.app.settings.homeSearchScopePlace
import build.raft.app.thread.icon
import build.raft.app.thread.key
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * Task #246: when the leading avatar/icon already expresses the channel type,
 * the displayed entity name must keep only the name itself — no concatenated
 * "#" prefix (double-hash). Canonical target/routing values are unaffected.
 */
class SettingsHomeSearchEntityTitleTest {
    @Test
    fun channelEntityRowTitleKeepsNameWithoutHashPrefix() {
        val candidates = homeSearchEntityCandidates(homeState(), emptyList(), "Channels", "DMs", "Agents", "People", "Members")

        val channel = candidates.single { it.result.key.startsWith("conversation:") && it.result.type == SearchEntityType.Channel }
        assertEquals("all-staff-plus", channel.result.title)
        assertFalse(channel.result.title.startsWith("#"))

        val dm = candidates.single { it.result.type == SearchEntityType.DirectMessage }
        assertEquals("alex (bot)", dm.result.title)
    }

    @Test
    fun directMessageSearchScopeNamesThePeer() {
        // A DM's own search (its header's Search) is scoped by the DM's channel id; the chip and the
        // "In …" row name the peer as web MessageSearchPage `scopeConversation` does: "@person".
        val scope = homeSearchChannelFilters(homeState()).single { it.id == "channel-2" }

        assertEquals("@alex (bot)", scope.label)
        assertEquals(RaftLucideIconName.Bot, scope.icon)
    }

    @Test
    fun searchScopeChipDrawsThePlacesOwnIconAndBareName() {
        // slock #18340: the scope chip draws the place's icon (a private channel's lock, @ for a DM)
        // and its bare name; the channel picker's list keeps its own items.
        val state = homeState(channelType = "private")
        val channel = homeSearchScopePlace(state, "channel-1")!!
        assertEquals(SearchScopeKind.Channel, channel.kind)
        assertEquals("all-staff-plus", channel.name)
        assertEquals("#all-staff-plus", channel.conversationLabel)
        assertEquals(RaftLucideIconName.Private, channel.icon)
        assertEquals(RaftLucideIconName.Hash, homeSearchScopePlace(homeState(), "channel-1")!!.icon)

        val dm = homeSearchScopePlace(state, "channel-2")!!
        assertEquals(SearchScopeKind.DirectMessage, dm.kind)
        assertEquals("alex (bot)", dm.name)
        assertEquals("@alex (bot)", dm.conversationLabel)
        assertEquals(RaftLucideIconName.AtSign, dm.icon)
        assertEquals(RaftLucideIconName.Bot, homeSearchChannelFilters(state).single { it.id == "channel-2" }.icon)
    }

    private fun homeState(channelType: String? = null): SharedHomeState =
        SharedHomeState(
            content =
                SharedHomeContentState.Content(
                    snapshot =
                        HomeSnapshot(
                            server = ServerSummary(ServerId("server-1"), "Slock Community"),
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
                                        threadId = ThreadId("thread-1"),
                                        channelId = ChannelId("channel-1"),
                                        name = "all-staff-plus",
                                        subtitle = "staff+ level",
                                        channelType = channelType
                                    )
                                ),
                            directMessages =
                                listOf(
                                    HomeDirectMessageRow(
                                        threadId = ThreadId("thread-2"),
                                        channelId = ChannelId("channel-2"),
                                        name = "alex (bot)",
                                        kind = ConversationKind.DirectMessage,
                                        directMessagePeerType = "agent"
                                    )
                                ),
                            unreadTotal = 0
                        ),
                    session = testSession()
                )
        )

    private fun testSession(): StoredAuthSession =
        StoredAuthSession(
            user = StoredAuthUser(id = "user-1", email = "user@example.test"),
            accessToken = "token",
            refreshToken = "refresh",
            selectedServerId = "server-1"
        )
}
