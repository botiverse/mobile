package build.raft.app.data

import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.ServerId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest

/**
 * Pure access, read-log decoding, and repository tests for agent state-history reads
 * (`slock#18335`, `slock#18339`).
 */
class AgentStateHistoryTest {
    private val serverId = ServerId("server-1")

    @Test
    fun canSeeServerStateReadsAllowsOnlyOwnersAndAdmins() {
        assertTrue(canSeeServerStateReads("owner"))
        assertTrue(canSeeServerStateReads("OWNER"))
        assertTrue(canSeeServerStateReads("admin"))
        assertTrue(canSeeServerStateReads(" admin "))
        assertFalse(canSeeServerStateReads("member"))
        assertFalse(canSeeServerStateReads("guest"))
        assertFalse(canSeeServerStateReads(""))
        assertFalse(canSeeServerStateReads(null))
    }

    @Test
    fun appendStateReadsDeduplicatesByIdWhilePreservingOrder() {
        val r1 = sampleRead("r-1")
        val r2 = sampleRead("r-2")
        val r3 = sampleRead("r-3")
        val merged = appendStateReads(listOf(r1, r2), listOf(r2, r3))
        assertEquals(listOf("r-1", "r-2", "r-3"), merged.map { it.id })
    }

    @Test
    fun stateHistoryLoadFailureMaps403ToForbiddenAndOthersToFailed() {
        assertEquals(StateHistoryLoadStatus.Forbidden, stateHistoryLoadFailure(403))
        assertEquals(StateHistoryLoadStatus.Failed, stateHistoryLoadFailure(500))
        assertEquals(StateHistoryLoadStatus.Failed, stateHistoryLoadFailure(404))
        assertEquals(StateHistoryLoadStatus.Failed, stateHistoryLoadFailure(0))
    }

    @Test
    fun memberProfileToStateHistoryAgentMapsAgentsOnly() {
        val human =
            MemberProfile(
                id = MemberId("u-1"),
                displayName = "Lee",
                handle = "lee",
                kind = MemberKind.Human,
            )
        assertNull(human.toStateHistoryAgent())

        val agent =
            MemberProfile(
                id = MemberId("a-1"),
                displayName = "Kirby",
                handle = "kirby",
                kind = MemberKind.Agent,
            )
        val mapped = assertNotNull(agent.toStateHistoryAgent())
        assertEquals("a-1", mapped.id)
        assertEquals("kirby", mapped.name)
        assertEquals("Kirby", mapped.displayName)
        assertEquals("Kirby", mapped.label)

        val noDisplay =
            MemberProfile(
                id = MemberId("a-2"),
                displayName = "",
                handle = "warden",
                kind = MemberKind.Agent,
            )
        assertEquals("warden", assertNotNull(noDisplay.toStateHistoryAgent()).label)
    }

    @Test
    fun parseAgentStateReadLogListDecodesPagesAndRejectsMalformedPayloads() {
        val raw =
            """
            {
              "reads": [
                {
                  "id": "r-1",
                  "reader": { "id": "warden", "name": "Warden" },
                  "target": { "id": "kirby", "name": "Kirby" },
                  "from": "2026-12-04T00:00:00.000Z",
                  "to": "2026-12-04T12:00:00.000Z",
                  "eventCount": 4,
                  "readAt": "2026-12-04T12:05:00.000Z"
                }
              ],
              "nextBefore": { "readAt": "2026-12-04T12:05:00.000Z", "id": "r-1" }
            }
            """.trimIndent()
        val page = assertNotNull(parseAgentStateReadLogList(raw))
        assertEquals(1, page.reads.size)
        val entry = page.reads.single()
        assertEquals("r-1", entry.id)
        assertEquals("warden", entry.reader.id)
        assertEquals("Warden", entry.reader.name)
        assertEquals("kirby", entry.target.id)
        assertEquals("Kirby", entry.target.name)
        assertEquals(4, entry.eventCount)
        assertEquals(AgentStateReadLogCursor(readAt = "2026-12-04T12:05:00.000Z", id = "r-1"), page.nextBefore)

        val noCursor = assertNotNull(parseAgentStateReadLogList("""{"reads":[],"nextBefore":null}"""))
        assertTrue(noCursor.reads.isEmpty())
        assertNull(noCursor.nextBefore)

        assertNull(parseAgentStateReadLogList("<html>proxy error</html>"))
        assertNull(parseAgentStateReadLogList("""{"other":[]}"""))
        assertNull(parseAgentStateReadLogList("""{"reads":[{"id":"r-1","eventCount":-1}]}"""))
    }

    @Test
    fun repositoryListReadsHandlesSuccessPaginationForbiddenFailureAndCancellation() = runTest {
        val calls = mutableListOf<Triple<String?, AgentStateReadLogCursor?, Int>>()
        val trace500 = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
        val traceHtml = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb"
        val responses =
            ArrayDeque(
                listOf(
                    HomeNetworkResponse(
                        code = 200,
                        bodyText =
                            """{"reads":[{"id":"r-1","reader":{"id":"w","name":"Warden"},"target":{"id":"k","name":"Kirby"},"from":"2026-12-04T00:00:00.000Z","to":"2026-12-04T01:00:00.000Z","eventCount":1,"readAt":"2026-12-04T01:05:00.000Z"}],"nextBefore":{"readAt":"2026-12-04T01:05:00.000Z","id":"r-1"}}""",
                    ),
                    HomeNetworkResponse(code = 403, bodyText = """{"error":"Forbidden"}"""),
                    HomeNetworkResponse(
                        code = 500,
                        bodyText = """{"error":"Server error"}""",
                        responseHeaders = mapOf("X-Trace-Id" to listOf(trace500)),
                    ),
                    HomeNetworkResponse(
                        code = 200,
                        bodyText = "<html>not json</html>",
                        responseHeaders = mapOf("X-Trace-Id" to listOf(traceHtml)),
                    ),
                ),
            )
        val api =
            object : RaftAgentStateHistoryApi {
                override suspend fun listReads(
                    serverId: ServerId,
                    agentId: String?,
                    before: AgentStateReadLogCursor?,
                    limit: Int,
                ): HomeNetworkResponse {
                    calls += Triple(agentId, before, limit)
                    return responses.removeFirst()
                }
            }
        val repo = AgentStateHistoryRepository(api)

        val ready = assertIs<AgentStateHistoryListResult.Ready<AgentStateReadLogPage>>(repo.listReads(serverId))
        assertEquals(1, ready.data.reads.size)
        assertEquals(AgentStateReadLogCursor("2026-12-04T01:05:00.000Z", "r-1"), ready.data.nextBefore)
        assertEquals(Triple(null, null, AGENT_STATE_HISTORY_READS_PAGE_SIZE), calls.single())

        assertIs<AgentStateHistoryListResult.Forbidden>(repo.listReads(serverId))

        val failed500 = assertIs<AgentStateHistoryListResult.Failed>(repo.listReads(serverId))
        assertEquals(trace500, failed500.traceId)

        val failedHtml = assertIs<AgentStateHistoryListResult.Failed>(repo.listReads(serverId))
        assertEquals(traceHtml, failedHtml.traceId)

        val cancellingRepo =
            AgentStateHistoryRepository(
                object : RaftAgentStateHistoryApi {
                    override suspend fun listReads(
                        serverId: ServerId,
                        agentId: String?,
                        before: AgentStateReadLogCursor?,
                        limit: Int,
                    ): HomeNetworkResponse = throw CancellationException("cancelled")
                },
            )
        var caughtCancellation = false
        try {
            cancellingRepo.listReads(serverId)
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue(caughtCancellation)
    }

    private fun sampleRead(id: String) =
        AgentStateReadLogEntry(
            id = id,
            reader = AgentStateReadAgentRef("warden", "Warden"),
            target = AgentStateReadAgentRef("kirby", "Kirby"),
            from = "2026-12-04T00:00:00.000Z",
            to = "2026-12-04T01:00:00.000Z",
            eventCount = 2,
            readAt = "2026-12-04T01:05:00.000Z",
        )
}
