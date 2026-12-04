package build.raft.app.data

import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentStateHistoryTest {

    private val serverId = ServerId("server-1")

    private fun agent(
        id: String,
        serverId: String? = "server-1",
        creatorType: String? = "user",
        creatorId: String? = "creator",
        deletedAt: String? = null,
        inMemberLists: Boolean? = null,
        assistantOwnerUserId: String? = null,
        managedByAppInstallId: String? = null,
    ) = StateHistoryAgent(
        id = id,
        name = id,
        displayName = id.replaceFirstChar { it.uppercase() },
        serverId = serverId,
        creatorType = creatorType,
        creatorId = creatorId,
        deletedAt = deletedAt,
        inMemberLists = inMemberLists,
        assistantOwnerUserId = assistantOwnerUserId,
        managedByAppInstallId = managedByAppInstallId,
    )

    private fun grant(id: String, reader: String, target: String) =
        AgentStateReadGrant(
            id = id,
            reader = AgentStateReadAgentRef(reader, reader),
            target = AgentStateReadAgentRef(target, target),
            grantedBy = AgentStateReadGrantedBy("admin", "Admin"),
            grantedAt = "2026-12-03T10:00:00.000Z",
        )

    private fun readEntry(id: String, reader: String = "a", target: String = "b") =
        AgentStateReadLogEntry(
            id = id,
            reader = AgentStateReadAgentRef(reader, reader),
            target = AgentStateReadAgentRef(target, target),
            from = "2026-12-02T10:00:00.000Z",
            to = "2026-12-03T10:00:00.000Z",
            eventCount = 3,
            readAt = "2026-12-03T10:00:00.000Z",
        )

    private class FakeStateHistoryApi : RaftAgentStateHistoryApi {
        var listGrantsHandler: suspend (ServerId, String?) -> HomeNetworkResponse = { _, _ ->
            HomeNetworkResponse(code = 200, bodyText = """{"grants":[]}""")
        }
        var createGrantHandler: suspend (ServerId, String) -> HomeNetworkResponse = { _, _ ->
            HomeNetworkResponse(code = 500, bodyText = null)
        }
        var revokeGrantHandler: suspend (ServerId, String) -> HomeNetworkResponse = { _, _ ->
            HomeNetworkResponse(code = 200, bodyText = """{"ok":true,"revoked":true}""")
        }
        var listReadsHandler: suspend (ServerId, String?, AgentStateReadLogCursor?, Int) -> HomeNetworkResponse = { _, _, _, _ ->
            HomeNetworkResponse(code = 200, bodyText = """{"reads":[],"nextBefore":null}""")
        }

        var lastListGrantsAgentId: String? = null
        var lastCreateBody: String? = null
        var lastReadsCursor: AgentStateReadLogCursor? = null
        var lastReadsLimit: Int? = null

        override suspend fun listGrants(serverId: ServerId, agentId: String?): HomeNetworkResponse {
            lastListGrantsAgentId = agentId
            return listGrantsHandler(serverId, agentId)
        }

        override suspend fun createGrant(serverId: ServerId, body: String): HomeNetworkResponse {
            lastCreateBody = body
            return createGrantHandler(serverId, body)
        }

        override suspend fun revokeGrant(serverId: ServerId, grantId: String): HomeNetworkResponse =
            revokeGrantHandler(serverId, grantId)

        override suspend fun listReads(
            serverId: ServerId,
            agentId: String?,
            before: AgentStateReadLogCursor?,
            limit: Int,
        ): HomeNetworkResponse {
            lastReadsCursor = before
            lastReadsLimit = limit
            return listReadsHandler(serverId, agentId, before, limit)
        }
    }

    @Test
    fun sectionAccessPerRoleAndAgentEligibility() {
        val target = agent("t", creatorId = "creator")

        assertEquals(
            StateHistorySectionAccess.Manage,
            stateHistorySectionAccess(role = "owner", userId = "other", agent = target, boundedProjection = false),
        )
        assertEquals(
            StateHistorySectionAccess.Manage,
            stateHistorySectionAccess(role = "admin", userId = "other", agent = target, boundedProjection = false),
        )
        assertEquals(
            StateHistorySectionAccess.Revoke,
            stateHistorySectionAccess(role = "member", userId = "creator", agent = target, boundedProjection = false),
        )
        assertEquals(
            StateHistorySectionAccess.Revoke,
            stateHistorySectionAccess(
                role = "member",
                userId = "creator",
                agent = agent("t2", creatorType = "human", creatorId = "creator"),
                boundedProjection = false,
            ),
        )
        assertNull(
            stateHistorySectionAccess(role = "member", userId = "other", agent = target, boundedProjection = false),
        )
        assertNull(
            stateHistorySectionAccess(
                role = "member",
                userId = "creator",
                agent = agent("t-agent", creatorType = "agent", creatorId = "creator"),
                boundedProjection = false,
            ),
        )
        assertNull(
            stateHistorySectionAccess(role = "guest", userId = "creator", agent = target, boundedProjection = false),
        )
        assertNull(
            stateHistorySectionAccess(role = null, userId = "creator", agent = target, boundedProjection = false),
        )
        assertNull(
            stateHistorySectionAccess(role = "owner", userId = "owner", agent = target, boundedProjection = true),
        )
        // Non-grantable agents are excluded even for owners.
        assertNull(
            stateHistorySectionAccess(
                role = "owner",
                userId = "owner",
                agent = agent("archived", deletedAt = "2026-12-01T00:00:00Z"),
                boundedProjection = false,
            ),
        )
        assertNull(
            stateHistorySectionAccess(
                role = "owner",
                userId = "owner",
                agent = agent("unlisted", inMemberLists = false),
                boundedProjection = false,
            ),
        )
        assertNull(
            stateHistorySectionAccess(
                role = "owner",
                userId = "owner",
                agent = agent("pa", assistantOwnerUserId = "owner"),
                boundedProjection = false,
            ),
        )
        assertNull(
            stateHistorySectionAccess(
                role = "owner",
                userId = "owner",
                agent = agent("app-bot", managedByAppInstallId = "install-1"),
                boundedProjection = false,
            ),
        )
    }

    @Test
    fun sectionShownRulesForManageRevokeForbiddenAndEmpty() {
        // 403 on either list always hides the section.
        assertFalse(
            stateHistorySectionShown(
                StateHistorySectionAccess.Manage,
                StateHistoryLoadStatus.Forbidden,
                StateHistoryLoadStatus.Ready,
                grantCount = 1,
                readCount = 1,
            ),
        )
        assertFalse(
            stateHistorySectionShown(
                StateHistorySectionAccess.Manage,
                StateHistoryLoadStatus.Ready,
                StateHistoryLoadStatus.Forbidden,
                grantCount = 1,
                readCount = 1,
            ),
        )
        assertFalse(
            stateHistorySectionShown(
                StateHistorySectionAccess.Revoke,
                StateHistoryLoadStatus.Forbidden,
                StateHistoryLoadStatus.Ready,
                grantCount = 1,
                readCount = 1,
            ),
        )

        // Owner/admin (Manage) sees the section while loading, empty, or failed.
        assertTrue(
            stateHistorySectionShown(
                StateHistorySectionAccess.Manage,
                StateHistoryLoadStatus.Loading,
                StateHistoryLoadStatus.Loading,
                grantCount = 0,
                readCount = 0,
            ),
        )
        assertTrue(
            stateHistorySectionShown(
                StateHistorySectionAccess.Manage,
                StateHistoryLoadStatus.Ready,
                StateHistoryLoadStatus.Ready,
                grantCount = 0,
                readCount = 0,
            ),
        )
        assertTrue(
            stateHistorySectionShown(
                StateHistorySectionAccess.Manage,
                StateHistoryLoadStatus.Failed,
                StateHistoryLoadStatus.Ready,
                grantCount = 0,
                readCount = 0,
            ),
        )

        // Creator (Revoke) sees nothing while either list loads or when both answer empty.
        assertFalse(
            stateHistorySectionShown(
                StateHistorySectionAccess.Revoke,
                StateHistoryLoadStatus.Loading,
                StateHistoryLoadStatus.Ready,
                grantCount = 0,
                readCount = 2,
            ),
        )
        assertFalse(
            stateHistorySectionShown(
                StateHistorySectionAccess.Revoke,
                StateHistoryLoadStatus.Ready,
                StateHistoryLoadStatus.Loading,
                grantCount = 1,
                readCount = 0,
            ),
        )
        assertFalse(
            stateHistorySectionShown(
                StateHistorySectionAccess.Revoke,
                StateHistoryLoadStatus.Ready,
                StateHistoryLoadStatus.Ready,
                grantCount = 0,
                readCount = 0,
            ),
        )
        assertTrue(
            stateHistorySectionShown(
                StateHistorySectionAccess.Revoke,
                StateHistoryLoadStatus.Ready,
                StateHistoryLoadStatus.Ready,
                grantCount = 1,
                readCount = 0,
            ),
        )
        assertTrue(
            stateHistorySectionShown(
                StateHistorySectionAccess.Revoke,
                StateHistoryLoadStatus.Ready,
                StateHistoryLoadStatus.Ready,
                grantCount = 0,
                readCount = 2,
            ),
        )
        assertTrue(
            stateHistorySectionShown(
                StateHistorySectionAccess.Revoke,
                StateHistoryLoadStatus.Failed,
                StateHistoryLoadStatus.Ready,
                grantCount = 0,
                readCount = 0,
            ),
        )
    }

    @Test
    fun serverAdminGrantsVisibilityAndCandidateFiltering() {
        assertTrue(canSeeServerStateHistoryGrants("owner"))
        assertTrue(canSeeServerStateHistoryGrants("admin"))
        assertFalse(canSeeServerStateHistoryGrants("member"))
        assertFalse(canSeeServerStateHistoryGrants("guest"))
        assertFalse(canSeeServerStateHistoryGrants(null))

        val roster =
            listOf(
                agent("alpha"),
                agent("beta"),
                agent("gamma"),
                agent("archived", deletedAt = "2026-12-01T00:00:00Z"),
                agent("unlisted", inMemberLists = false),
                agent("pa", assistantOwnerUserId = "u1"),
                agent("bot", managedByAppInstallId = "inst-1"),
                agent("other-server", serverId = "server-2"),
            )
        val existingGrants = listOf(grant("g1", reader = "beta", target = "alpha"))

        // Reader candidates for target=alpha exclude alpha (self), beta (already granted), and ineligible agents.
        assertEquals(
            listOf("gamma"),
            stateReaderCandidates(roster, serverId = "server-1", targetId = "alpha", grants = existingGrants).map { it.id },
        )
        // Target candidates with reader=alpha exclude alpha (self) and ineligible agents.
        assertEquals(
            listOf("beta", "gamma"),
            stateTargetCandidates(roster, serverId = "server-1", readerId = "alpha").map { it.id },
        )
        assertEquals(
            listOf("g1"),
            grantsOnTarget(
                listOf(grant("g1", "beta", "alpha"), grant("g2", "alpha", "gamma")),
                targetId = "alpha",
            ).map { it.id },
        )
        assertEquals(
            listOf("g1", "g2"),
            withStateReadGrant(
                withStateReadGrant(listOf(grant("g1", "beta", "alpha")), grant("g1", "beta", "alpha")),
                grant("g2", "gamma", "alpha"),
            ).map { it.id },
        )
        assertEquals(
            listOf("r1", "r2", "r3"),
            appendStateReads(listOf(readEntry("r1"), readEntry("r2")), listOf(readEntry("r2"), readEntry("r3"))).map { it.id },
        )
    }

    @Test
    fun refusalMappingAndMemberProfileAdapter() {
        assertEquals(StateHistoryLoadStatus.Forbidden, stateHistoryLoadFailure(403))
        assertEquals(StateHistoryLoadStatus.Failed, stateHistoryLoadFailure(500))
        assertEquals(
            StateHistoryGrantRefusalKind.NotGrantable,
            stateGrantRefusalKind(404, "state_history_grant_agent_not_found"),
        )
        assertEquals(
            StateHistoryGrantRefusalKind.SelfPair,
            stateGrantRefusalKind(400, "state_history_grant_self"),
        )
        assertEquals(
            StateHistoryGrantRefusalKind.Forbidden,
            stateGrantRefusalKind(403, "state_history_grant_forbidden"),
        )
        assertEquals(
            StateHistoryGrantRefusalKind.Forbidden,
            stateGrantRefusalKind(403, null),
        )
        assertNull(stateGrantRefusalKind(500, "unexpected"))

        val human = MemberProfile(id = MemberId("u1"), displayName = "Lee", handle = "lee", kind = MemberKind.Human)
        assertNull(human.toStateHistoryAgent("server-1"))
        val agentProfile =
            MemberProfile(
                id = MemberId("a1"),
                displayName = "Kirby",
                handle = "kirby",
                kind = MemberKind.Agent,
                agentCreatorUserId = "u1",
                serverId = serverId,
            )
        val mapped = assertNotNull(agentProfile.toStateHistoryAgent())
        assertEquals("a1", mapped.id)
        assertEquals("Kirby", mapped.label)
        assertEquals("user", mapped.creatorType)
        assertEquals("u1", mapped.creatorId)
    }

    @Test
    fun repositoryHandlesWireDecoding403AndMalformedPayloads() = runTest {
        val api = FakeStateHistoryApi()
        val repo = AgentStateHistoryRepository(api)

        // Valid grants list (including null grantedBy for former member)
        api.listGrantsHandler = { _, _ ->
            HomeNetworkResponse(
                code = 200,
                bodyText = """{
                    "grants": [
                        {
                            "id": "g-1",
                            "reader": {"id": "a-r", "name": "warden"},
                            "target": {"id": "a-t", "name": "kirby"},
                            "grantedBy": {"id": "u-1", "name": "Olive"},
                            "grantedAt": "2026-12-03T10:00:00.000Z"
                        },
                        {
                            "id": "g-2",
                            "reader": {"id": "a-r2", "name": "scout"},
                            "target": {"id": "a-t", "name": "kirby"},
                            "grantedBy": null,
                            "grantedAt": "2026-12-02T09:00:00.000Z"
                        }
                    ]
                }""",
            )
        }
        val grantsResult = assertIs<AgentStateHistoryListResult.Ready<List<AgentStateReadGrant>>>(
            repo.listGrants(serverId, agentId = "a-t"),
        )
        assertEquals("a-t", api.lastListGrantsAgentId)
        assertEquals(2, grantsResult.data.size)
        assertEquals("Olive", grantsResult.data[0].grantedBy?.name)
        assertNull(grantsResult.data[1].grantedBy)

        // 403 -> Forbidden
        api.listGrantsHandler = { _, _ -> HomeNetworkResponse(code = 403, bodyText = """{"code":"forbidden"}""") }
        assertIs<AgentStateHistoryListResult.Forbidden>(repo.listGrants(serverId))

        // Malformed HTML proxy page or missing grants list -> Failed (never throws)
        val trace1 = "11111111111111111111111111111111"
        val trace2 = "22222222222222222222222222222222"
        api.listGrantsHandler = { _, _ ->
            HomeNetworkResponse(
                code = 200,
                bodyText = "<html>Bad Gateway</html>",
                responseHeaders = mapOf("X-Trace-Id" to listOf(trace1)),
            )
        }
        val htmlFailure = assertIs<AgentStateHistoryListResult.Failed>(repo.listGrants(serverId))
        assertEquals(trace1, htmlFailure.traceId)

        api.listGrantsHandler = { _, _ ->
            HomeNetworkResponse(
                code = 200,
                bodyText = """{"ok":true}""",
                responseHeaders = mapOf("X-Trace-Id" to listOf(trace2)),
            )
        }
        val missingArrayFailure = assertIs<AgentStateHistoryListResult.Failed>(repo.listGrants(serverId))
        assertEquals(trace2, missingArrayFailure.traceId)

        // Valid reads list with pagination cursor
        api.listReadsHandler = { _, _, _, _ ->
            HomeNetworkResponse(
                code = 200,
                bodyText = """{
                    "reads": [
                        {
                            "id": "r-1",
                            "reader": {"id": "a-r", "name": "warden"},
                            "target": {"id": "a-t", "name": "kirby"},
                            "from": "2026-12-02T09:00:00.000Z",
                            "to": "2026-12-03T09:00:00.000Z",
                            "eventCount": 4,
                            "readAt": "2026-12-03T09:05:00.000Z"
                        }
                    ],
                    "nextBefore": {"readAt": "2026-12-03T09:05:00.000Z", "id": "r-1"}
                }""",
            )
        }
        val cursor = AgentStateReadLogCursor(readAt = "2026-12-04T00:00:00.000Z", id = "r-0")
        val readsResult = assertIs<AgentStateHistoryListResult.Ready<AgentStateReadLogPage>>(
            repo.listReads(serverId, agentId = "a-t", before = cursor, limit = 20),
        )
        assertEquals(cursor, api.lastReadsCursor)
        assertEquals(20, api.lastReadsLimit)
        assertEquals(1, readsResult.data.reads.size)
        assertEquals(4, readsResult.data.reads[0].eventCount)
        assertEquals("r-1", readsResult.data.nextBefore?.id)

        // Malformed reads list -> Failed
        api.listReadsHandler = { _, _, _, _ -> HomeNetworkResponse(code = 200, bodyText = """{}""") }
        assertIs<AgentStateHistoryListResult.Failed>(repo.listReads(serverId))

        // 403 on reads -> Forbidden
        api.listReadsHandler = { _, _, _, _ -> HomeNetworkResponse(code = 403, bodyText = """{"code":"state_history_reads_forbidden"}""") }
        assertIs<AgentStateHistoryListResult.Forbidden>(repo.listReads(serverId))
    }

    @Test
    fun repositoryHandlesCreateAndRevokeOutcomes() = runTest {
        val api = FakeStateHistoryApi()
        val repo = AgentStateHistoryRepository(api)

        // Create grant 201
        api.createGrantHandler = { _, _ ->
            HomeNetworkResponse(
                code = 201,
                bodyText = """{
                    "grant": {
                        "id": "g-new",
                        "reader": {"id": "a-r", "name": "warden"},
                        "target": {"id": "a-t", "name": "kirby"},
                        "grantedBy": {"id": "u-1", "name": "Olive"},
                        "grantedAt": "2026-12-03T10:00:00.000Z"
                    },
                    "created": true
                }""",
            )
        }
        val created = assertIs<AgentStateHistoryCreateResult.Created>(
            repo.createGrant(serverId, readerAgentId = "a-r", targetAgentId = "a-t"),
        )
        assertTrue(created.result.created)
        assertEquals("g-new", created.result.grant.id)
        assertTrue(api.lastCreateBody?.contains(""""readerAgentId":"a-r"""") == true)
        assertTrue(api.lastCreateBody?.contains(""""targetAgentId":"a-t"""") == true)

        // Create grant refusal 404 agent_not_found
        api.createGrantHandler = { _, _ ->
            HomeNetworkResponse(
                code = 404,
                bodyText = null,
                errorBodyText = """{"code":"state_history_grant_agent_not_found","error":"Not grantable"}""",
            )
        }
        val notGrantable = assertIs<AgentStateHistoryCreateResult.Failed>(
            repo.createGrant(serverId, "a-r", "a-t"),
        )
        assertEquals(StateHistoryGrantRefusalKind.NotGrantable, notGrantable.refusalKind)

        // Create grant refusal 400 self_pair
        api.createGrantHandler = { _, _ ->
            HomeNetworkResponse(
                code = 400,
                bodyText = null,
                errorBodyText = """{"code":"state_history_grant_self","error":"Pick two different agents"}""",
            )
        }
        val selfPair = assertIs<AgentStateHistoryCreateResult.Failed>(
            repo.createGrant(serverId, "a-r", "a-r"),
        )
        assertEquals(StateHistoryGrantRefusalKind.SelfPair, selfPair.refusalKind)

        // Revoke 200 revoked=true -> Revoked
        api.revokeGrantHandler = { _, _ -> HomeNetworkResponse(code = 200, bodyText = """{"ok":true,"revoked":true}""") }
        assertEquals(
            AgentStateReadGrantRevokeOutcome.Revoked,
            assertIs<AgentStateHistoryRevokeResult.Completed>(repo.revokeGrant(serverId, "g-1")).outcome,
        )

        // Revoke 200 revoked=false -> Gone
        api.revokeGrantHandler = { _, _ -> HomeNetworkResponse(code = 200, bodyText = """{"ok":true,"revoked":false}""") }
        assertEquals(
            AgentStateReadGrantRevokeOutcome.Gone,
            assertIs<AgentStateHistoryRevokeResult.Completed>(repo.revokeGrant(serverId, "g-1")).outcome,
        )

        // Revoke 404 state_history_grant_not_found -> Gone
        api.revokeGrantHandler = { _, _ ->
            HomeNetworkResponse(
                code = 404,
                bodyText = null,
                errorBodyText = """{"code":"state_history_grant_not_found","error":"No grant"}""",
            )
        }
        assertEquals(
            AgentStateReadGrantRevokeOutcome.Gone,
            assertIs<AgentStateHistoryRevokeResult.Completed>(repo.revokeGrant(serverId, "g-1")).outcome,
        )

        // Revoke 500 -> Failed
        val trace9 = "99999999999999999999999999999999"
        api.revokeGrantHandler = { _, _ ->
            HomeNetworkResponse(
                code = 500,
                bodyText = null,
                errorBodyText = """{"error":"Boom"}""",
                responseHeaders = mapOf("X-Trace-Id" to listOf(trace9)),
            )
        }
        val revokeErr = assertIs<AgentStateHistoryRevokeResult.Failed>(repo.revokeGrant(serverId, "g-1"))
        assertEquals("Boom", revokeErr.serverMessage)
        assertEquals(trace9, revokeErr.traceId)
    }
}
