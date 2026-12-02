package build.raft.app.data

import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ServerSummary
import build.raft.app.model.ThreadId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest

/**
 * Pickers tell an agent's DM and its Lounge apart (Jasper design, approved 2026-12-02): with the
 * Lounge available, agent DMs carry their side and the Lounge is its own row right after its DM;
 * with it off (flag off, or a Guest) every row is as before.
 */
class ForwardAgentLoungeTargetsTest {
    private val serverId = ServerId("server-1")

    private val tennyDm =
        HomeDirectMessageRow(
            threadId = ThreadId("dm-tenny"),
            channelId = ChannelId("dm-tenny"),
            name = "Tenny",
            directMessagePeerType = "agent",
            presenceMemberId = MemberId("agent-tenny"),
            lounge = AgentLoungeSummary(channelId = ChannelId("lounge-tenny"), joined = true, listed = true),
        )
    private val kirbyDm =
        HomeDirectMessageRow(
            threadId = ThreadId("dm-kirby"),
            channelId = ChannelId("dm-kirby"),
            name = "Kirby",
            directMessagePeerType = "agent",
            presenceMemberId = MemberId("agent-kirby"),
            // Kirby's Lounge exists but this person never went there: only search offers it.
            lounge = AgentLoungeSummary(channelId = ChannelId("lounge-kirby"), listed = false),
        )
    private val adaDm =
        HomeDirectMessageRow(
            threadId = ThreadId("dm-ada"),
            channelId = ChannelId("dm-ada"),
            name = "Ada",
            directMessagePeerType = "human",
            presenceMemberId = MemberId("user-ada"),
        )
    private val general =
        HomeChannelRow(threadId = ThreadId("ch-general"), channelId = ChannelId("ch-general"), channelType = "channel", name = "general")

    @Test
    fun loungeOffKeepsEveryRowAsBefore() = runTest {
        for ((flag, role) in listOf(false to "member", true to "guest")) {
            val rows = directory(repository(flag = flag, role = role))
            assertEquals(listOf("dm-tenny", "dm-kirby", "dm-ada", "ch-general"), rows.map { it.id }, "flag=$flag role=$role")
            assertEquals(listOf(null, null, null, null), rows.map { it.agentSide }, "flag=$flag role=$role")
        }
    }

    @Test
    fun recentListPutsAListedLoungeRightAfterItsAgentsDmAndMarksEveryAgentDm() = runTest {
        val rows = directory(repository(flag = true, role = "member"))

        assertEquals(listOf("dm-tenny", "lounge-tenny", "dm-kirby", "dm-ada", "ch-general"), rows.map { it.id })
        assertEquals(
            listOf(
                ForwardAgentConversationSide.Private,
                ForwardAgentConversationSide.Lounge,
                ForwardAgentConversationSide.Private,
                null,
                null,
            ),
            rows.map { it.agentSide },
        )
        val lounge = rows[1]
        // Named by its agent (the picker says "{Name}'s Lounge"); forwarded to as the channel it is.
        assertEquals("Tenny", lounge.title)
        assertEquals("agent-tenny", lounge.loungeAgentId)
        assertEquals(ChannelId("lounge-tenny"), lounge.channelId)
        assertEquals(ForwardMessageTargetRequiredAction.None, lounge.requiredAction)
        // DM and Lounge are separate selections.
        assertEquals(rows.size, rows.map { "${it.kind}:${it.id}" }.toSet().size)
    }

    @Test
    fun searchOffersTheMatchedAgentsLoungeNextToItsDmEvenWhenNotListed() {
        val dm =
            ForwardMessageTarget(
                serverId = serverId,
                kind = ForwardMessageTargetKind.RecentDirectMessage,
                id = "dm-kirby",
                title = "Kirby",
                channelId = ChannelId("dm-kirby"),
                memberId = MemberId("agent-kirby"),
                peerKind = "agent",
            )
        val candidates = forwardLoungeCandidates(listOf(tennyDm, kirbyDm), known = emptyList())

        val search = listOf(dm).withAgentLoungeTargets(enabled = true, serverId = serverId, candidates = candidates, query = "kir")
        assertEquals(listOf("dm-kirby", "lounge-kirby"), search.map { it.id })

        val recent = listOf(dm).withAgentLoungeTargets(enabled = true, serverId = serverId, candidates = candidates, query = "")
        // Not listed: not in the empty-query list; Tenny's listed Lounge (no DM row here) follows the list.
        assertEquals(listOf("dm-kirby", "lounge-tenny"), recent.map { it.id })
    }

    @Test
    fun aLoungeThePersonMayNotPostInIsNeverOffered() {
        val archived =
            RaftAgentLounge(
                channelId = ChannelId("lounge-tenny"),
                agentId = "agent-tenny",
                agentName = "Tenny",
                listed = true,
                archived = true,
            )
        val candidates = forwardLoungeCandidates(listOf(tennyDm), known = listOf(archived))
        val rows =
            recentForwardMessageTargets(serverId, listOf(tennyDm), emptyList(), limit = 10)
                .withAgentLoungeTargets(enabled = true, serverId = serverId, candidates = candidates, query = "")
        assertEquals(listOf("dm-tenny"), rows.map { it.id })
        assertEquals(ForwardAgentConversationSide.Private, rows.single().agentSide)
    }

    @Test
    fun serverSearchGetsTheLoungeTheServerNeverListsAfterTheAgentDm() = runTest {
        val repository =
            repository(
                flag = true,
                role = "member",
                snapshot = null,
                known =
                    listOf(
                        RaftAgentLounge(
                            channelId = ChannelId("lounge-tenny"),
                            agentId = "agent-tenny",
                            agentName = "Tenny",
                            listed = false,
                        )
                    ),
                searchBody =
                    """
                        {"targets":[
                          {"type":"dm","id":"agent-tenny","title":"@Tenny","channelId":"dm-tenny","dmExists":true,"canForwardNow":true,"peerKind":"agent"},
                          {"type":"dm","id":"user-ten","title":"@Tenley","channelId":"dm-tenley","dmExists":true,"canForwardNow":true,"peerKind":"human"}
                        ]}
                    """.trimIndent(),
            )

        val result = assertIs<DataResult.Content<List<ForwardMessageTarget>>>(repository.searchTargets(serverId, "ten", 20))

        assertEquals(listOf("dm-tenny", "lounge-tenny", "dm-tenley"), result.data.map { it.id })
        assertEquals(
            listOf(ForwardAgentConversationSide.Private, ForwardAgentConversationSide.Lounge, null),
            result.data.map { it.agentSide },
        )
        assertNull(result.data[2].agentSide)
    }

    private suspend fun directory(repository: RealForwardMessageTargetRepository): List<ForwardMessageTarget> =
        assertIs<DataResult.Content<ForwardMessageTargetDirectoryPage>>(
            repository.directoryTargets(serverId, sessionId = "s", pageSize = 30)
        ).data.items

    private fun repository(
        flag: Boolean,
        role: String,
        snapshot: HomeSnapshot? = homeSnapshot(),
        known: List<RaftAgentLounge> = emptyList(),
        searchBody: String = """{"targets":[]}""",
    ): RealForwardMessageTargetRepository {
        val store =
            InMemoryRaftAuthSessionStore(
                StoredAuthSession(
                    user = StoredAuthUser(id = "user-1", email = "user@example.com"),
                    accessToken = "access",
                    refreshToken = "refresh",
                    selectedServerId = serverId.value,
                    servers = listOf(StoredAuthServer(id = serverId.value, name = "HQ", role = role)),
                )
            )
        val network = SearchOnlyNetworkClient(searchBody)
        return RealForwardMessageTargetRepository(
            sessionStore = store,
            networkClient = network,
            channelRepository = RealChannelRepository(store, network),
            memberRepository = RealMemberRepository(store, network),
            cachedHomeSnapshotProvider = { snapshot },
            agentLoungeFlagEnabled = { flag },
            knownLounges = { known },
        )
    }

    private fun homeSnapshot(): HomeSnapshot =
        HomeSnapshot(
            server = ServerSummary(id = serverId, name = "HQ"),
            currentMember = MemberProfile(id = MemberId("user-1"), displayName = "Me", handle = "me", kind = MemberKind.Human),
            channels = listOf(general),
            directMessages = listOf(tennyDm, kirbyDm, adaDm),
            unreadTotal = 0,
        )

    private class SearchOnlyNetworkClient(private val searchBody: String) : RaftNetworkClient {
        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?,
        ): HomeNetworkResponse =
            if (path == ForwardTargetSearchPath) {
                HomeNetworkResponse(code = 200, bodyText = searchBody)
            } else {
                HomeNetworkResponse(code = 404, bodyText = "{}")
            }
    }
}
