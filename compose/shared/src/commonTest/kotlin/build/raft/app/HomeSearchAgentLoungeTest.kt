package build.raft.app

import build.raft.app.data.AgentLoungeOpenResult
import build.raft.app.data.DataResult
import build.raft.app.data.HomeChannelRow
import build.raft.app.data.RaftAgentLounge
import build.raft.app.data.ScreenError
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import build.raft.app.model.ThreadId
import build.raft.app.settings.HomeSearchEntityDestination
import build.raft.app.settings.SearchEntityResult
import build.raft.app.settings.SearchEntityType
import build.raft.app.settings.appBotLookupMemberId
import build.raft.app.settings.destinationOrNull
import build.raft.app.settings.homeSearchInlineConversationOrNull
import build.raft.app.settings.searchEntityPinTarget
import build.raft.app.settings.searchPersonalizationEntityKeyOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest

/**
 * Unit tests for Agent Lounge discovery and on-demand open in Search / ⌘K overlay
 * (`#wg-mobile-sync:#434`, `botiverse/slock#18125`).
 */
class HomeSearchAgentLoungeTest {
    private val serverId = "server-1"

    private fun testLoungeTitle(name: String?): String =
        name?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it's Lounge" } ?: "Lounge"

    private fun agentRow(id: String, name: String, rowServerId: String = serverId): SearchEntityResult =
        SearchEntityResult(
            key = "sender:$rowServerId:Agent:$id",
            type = SearchEntityType.Agent,
            title = name,
            subtitle = "@${name.lowercase()}",
            threadId = null,
            memberIdentity = MemberDetailIdentity(MemberId(id), MemberKind.Agent, ServerId(rowServerId)),
            conversationIdentity = null,
            showPresence = true,
        )

    private fun humanRow(id: String, name: String): SearchEntityResult =
        SearchEntityResult(
            key = "sender:$serverId:Human:$id",
            type = SearchEntityType.Human,
            title = name,
            subtitle = name.lowercase(),
            threadId = null,
            memberIdentity = MemberDetailIdentity(MemberId(id), MemberKind.Human, ServerId(serverId)),
            conversationIdentity = null,
        )

    @Test
    fun withHomeSearchAgentLoungesAppendsLoungeAfterEligibleAgentsAndUpdatesTotal() {
        val base =
            HomeSearchEntityGroups(
                groups =
                    listOf(
                        HomeSearchEntityGroupView(
                            id = HomeSearchEntityGroupId.People,
                            results =
                                listOf(
                                    agentRow("a-nova", "Nova"),
                                    agentRow("a-held", "Held"),
                                    agentRow("a-helper", "Helper"),
                                    agentRow("a-deleted", "Deleted"),
                                    humanRow("u-ada", "Ada"),
                                ),
                            total = 5,
                            fromServer = true,
                        )
                    )
            )
        val members =
            listOf(
                MemberProfile(id = MemberId("a-nova"), displayName = "Nova Live", handle = "nova", kind = MemberKind.Agent),
                MemberProfile(id = MemberId("a-held"), displayName = "Held", handle = "held", kind = MemberKind.Agent),
                MemberProfile(
                    id = MemberId("a-helper"),
                    displayName = "Helper",
                    handle = "helper",
                    kind = MemberKind.Agent,
                    assistantOwnerUserId = "u-1",
                ),
                MemberProfile(
                    id = MemberId("a-deleted"),
                    displayName = "Deleted",
                    handle = "deleted",
                    kind = MemberKind.Agent,
                    agentDeletedAt = "2026-12-01T00:00:00Z",
                ),
            )
        val heldLounge =
            RaftAgentLounge(
                channelId = ChannelId("l-held"),
                agentId = "a-held",
                agentName = "Held",
            )

        val off =
            base.withHomeSearchAgentLounges(
                enabled = false,
                serverId = serverId,
                visibleToEveryoneLabel = "Visible to everyone",
                members = members,
                knownLounges = listOf(heldLounge),
                formatLoungeTitle = ::testLoungeTitle,
            )
        assertEquals(5, off.group(HomeSearchEntityGroupId.People)?.total)
        assertEquals(5, off.results.size)

        val on =
            base.withHomeSearchAgentLounges(
                enabled = true,
                serverId = serverId,
                visibleToEveryoneLabel = "Visible to everyone",
                members = members,
                deletedAgentIds = setOf("a-gone"),
                knownLounges = listOf(heldLounge),
                formatLoungeTitle = ::testLoungeTitle,
            )
        val goneOnly =
            HomeSearchEntityGroups(
                groups =
                    listOf(
                        HomeSearchEntityGroupView(
                            id = HomeSearchEntityGroupId.People,
                            results = listOf(agentRow("a-gone", "Gone")),
                            total = 1,
                            fromServer = true,
                        )
                    )
            ).withHomeSearchAgentLounges(
                enabled = true,
                serverId = serverId,
                visibleToEveryoneLabel = "Visible to everyone",
                deletedAgentIds = setOf("a-gone"),
                formatLoungeTitle = ::testLoungeTitle,
            )
        assertEquals(listOf("sender:server-1:Agent:a-gone"), goneOnly.results.map { it.key })
        val people = assertNotNull(on.group(HomeSearchEntityGroupId.People))
        assertEquals(7, people.total)
        assertEquals(
            listOf(
                "sender:server-1:Agent:a-nova",
                "lounge:a-nova",
                "sender:server-1:Agent:a-held",
                "lounge:a-held",
                "sender:server-1:Agent:a-helper",
                "sender:server-1:Agent:a-deleted",
                "sender:server-1:Human:u-ada",
            ),
            people.results.map { it.key },
        )

        val unheldRow = people.results[1]
        assertEquals(SearchEntityType.AgentLounge, unheldRow.type)
        assertEquals("Nova Live's Lounge", unheldRow.title)
        assertEquals("Visible to everyone", unheldRow.subtitle)
        assertEquals(IntRange.EMPTY, unheldRow.subtitleDataRange)
        assertNull(unheldRow.threadId)
        assertNull(unheldRow.homeSearchEntityBadge())
        assertNull(unheldRow.appBotLookupMemberId())
        assertNull(searchEntityPinTarget(unheldRow))
        assertNull(unheldRow.searchPersonalizationEntityKeyOrNull())
        val unheldDest = assertIs<HomeSearchEntityDestination.AgentLounge>(unheldRow.destinationOrNull())
        assertEquals(ServerId(serverId), unheldDest.serverId)
        assertEquals("a-nova", unheldDest.agentId)
        assertEquals("Nova Live", unheldDest.agentName)
        assertNull(unheldDest.conversationIdentity)

        val heldRow = people.results[3]
        assertEquals("l-held", heldRow.threadId)
        assertNotNull(heldRow.searchPersonalizationEntityKeyOrNull())
        assertEquals(ChannelId("l-held"), heldRow.homeSearchInlineConversationOrNull()?.channelId)
    }

    @Test
    fun openHomeSearchEntityWithAgentLoungeResolvesAndOpensOrToastsOnFailure() = runTest {
        val loungeRow =
            SearchEntityResult(
                key = "lounge:a-nova",
                type = SearchEntityType.AgentLounge,
                title = "Nova's Lounge",
                subtitle = "Visible to everyone",
                subtitleDataRange = IntRange.EMPTY,
                threadId = null,
                memberIdentity = MemberDetailIdentity(MemberId("a-nova"), MemberKind.Agent, ServerId(serverId)),
                conversationIdentity = null,
                loungeAgentName = "Nova",
            )
        val openedEntities = mutableListOf<SearchEntityResult>()
        val (outcome, opened, resolved) =
            openHomeSearchEntityWithAgentLounge(
                entity = loungeRow,
                openLounge = { _, agentId, _ ->
                    DataResult.Content(
                        AgentLoungeOpenResult(
                            channel =
                                HomeChannelRow(
                                    threadId = ThreadId("ch-lounge-nova"),
                                    channelId = ChannelId("ch-lounge-nova"),
                                    channelType = "channel",
                                    name = "_lounge-nova-0001",
                                    loungeAgentId = agentId,
                                ),
                            joined = true,
                            canPost = true,
                        )
                    )
                },
                open = { entity ->
                    openedEntities += entity
                    true
                },
            )
        assertEquals(HomeSearchAgentLoungeOpenOutcome.Opened, outcome)
        assertTrue(opened)
        assertEquals(1, openedEntities.size)
        assertEquals(ChannelId("ch-lounge-nova"), resolved.homeSearchInlineConversationOrNull()?.channelId)
        assertNotNull(resolved.searchPersonalizationEntityKeyOrNull())

        var failedTraceId: String? = null
        val (failOutcome, failOpened, _) =
            openHomeSearchEntityWithAgentLounge(
                entity = loungeRow,
                openLounge = { _, _, _ ->
                    DataResult.Error(ScreenError(code = "agent_lounge_not_found", retryable = false, traceId = "tr-404"))
                },
                open = {
                    error("must not navigate when openLounge fails")
                },
                onError = { traceId -> failedTraceId = traceId },
            )
        assertEquals(HomeSearchAgentLoungeOpenOutcome.Failed, failOutcome)
        assertTrue(!failOpened)
        assertEquals("tr-404", failedTraceId)
    }

    @Test
    fun openHomeSearchEntityWithAgentLoungeSuppressesConcurrentDuplicateTaps() = runTest {
        val loungeRow =
            SearchEntityResult(
                key = "lounge:a-single",
                type = SearchEntityType.AgentLounge,
                title = "Single's Lounge",
                subtitle = "Visible to everyone",
                subtitleDataRange = IntRange.EMPTY,
                threadId = null,
                memberIdentity = MemberDetailIdentity(MemberId("a-single"), MemberKind.Agent, ServerId(serverId)),
                conversationIdentity = null,
                loungeAgentName = "Single",
            )
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var openCalls = 0
        val first =
            async {
                openHomeSearchEntityWithAgentLounge(
                    entity = loungeRow,
                    openLounge = { _, agentId, _ ->
                        openCalls += 1
                        started.complete(Unit)
                        release.await()
                        DataResult.Content(
                            AgentLoungeOpenResult(
                                channel =
                                    HomeChannelRow(
                                        threadId = ThreadId("ch-lounge-single"),
                                        channelId = ChannelId("ch-lounge-single"),
                                        channelType = "channel",
                                        name = "_lounge-single-0001",
                                        loungeAgentId = agentId,
                                    ),
                                joined = true,
                                canPost = true,
                            )
                        )
                    },
                    open = { true },
                )
            }
        started.await()
        val (secondOutcome, secondOpened, _) =
            openHomeSearchEntityWithAgentLounge(
                entity = loungeRow,
                openLounge = { _, _, _ -> error("concurrent duplicate tap must not call openLounge") },
                open = { error("concurrent duplicate tap must not navigate") },
            )
        assertEquals(HomeSearchAgentLoungeOpenOutcome.AlreadyOpening, secondOutcome)
        assertTrue(!secondOpened)
        release.complete(Unit)
        val (firstOutcome, firstOpened, _) = first.await()
        assertEquals(HomeSearchAgentLoungeOpenOutcome.Opened, firstOutcome)
        assertTrue(firstOpened)
        assertEquals(1, openCalls)
    }
}
