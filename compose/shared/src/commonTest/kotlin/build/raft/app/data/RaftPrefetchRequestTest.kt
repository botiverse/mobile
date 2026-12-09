package build.raft.app.data

import build.raft.app.network.MultipartFile
import build.raft.app.network.RaftHttpExecutor
import build.raft.app.network.RaftHttpExecutorResponse
import build.raft.app.network.RaftRequestPriority
import build.raft.app.network.RaftRequestScheduler
import build.raft.app.network.RaftWireTransferProgress
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #proj-mobile:#604 (Tenny's points 1–3): inside a Sync Core prefetch every request is a Background
 * read carrying `X-Raft-Prefetch: p1`; a write (markRead, createOrOpenThread, any POST) never leaves
 * the device; the worst answer and its `Retry-After` are recorded for the queue.
 */
class RaftPrefetchRequestTest {
    @Test
    fun aPrefetchReadIsBackgroundAndCarriesTheTierHeader() = runTest {
        val executor = RecordingExecutor()
        val client = client(executor)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)

        val response =
            withContext(request) {
                client.request(DataRequestPriority.Foreground, "messages/channel/thread-1", query = listOf("limit" to "50"))
            }

        assertEquals(200, response.code)
        assertEquals(1, executor.calls.size)
        val call = executor.calls.single()
        assertEquals("GET", call.method)
        assertEquals(RaftRequestPriority.Background, call.priority)
        assertEquals("p1", call.headers[RaftPrefetchHeader])
        assertEquals(1, request.sent)
        assertEquals(200, request.status)
        assertEquals(0, request.refusedWrites)
    }

    @Test
    fun aWriteInsideAPrefetchIsRefusedAndNeverSent() = runTest {
        val executor = RecordingExecutor()
        val client = client(executor)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)

        val responses =
            withContext(request) {
                listOf(
                    client.request(DataRequestPriority.Background, "channels/channel-1/read", method = "POST", bodyText = """{"seq":42}"""),
                    client.request(DataRequestPriority.Background, "channels/channel-1/threads", method = "POST", bodyText = "{}"),
                    client.request(DataRequestPriority.Background, "channels/channel-1/presence", method = "PUT", bodyText = "{}"),
                )
            }

        assertEquals(emptyList(), executor.calls, "no write reached the transport")
        responses.forEach { response ->
            assertEquals(RaftPrefetchWriteRefusedCode, response.code)
            assertEquals(RaftPrefetchWriteRefusedBody, response.errorBodyText)
        }
        assertEquals(3, request.refusedWrites)
        assertEquals(0, request.sent)
        assertNull(request.status, "a refused write is not a server failure (no backoff)")
    }

    @Test
    fun outsideAPrefetchNothingChanges() = runTest {
        val executor = RecordingExecutor()
        val client = client(executor)

        client.request(DataRequestPriority.Foreground, "messages/channel/thread-1")
        client.request(DataRequestPriority.Background, "channels/channel-1/read", method = "POST", bodyText = "{}")

        assertEquals(listOf("GET", "POST"), executor.calls.map { it.method })
        assertEquals(RaftRequestPriority.Foreground, executor.calls.first().priority)
        assertTrue(executor.calls.none { RaftPrefetchHeader in it.headers })
    }

    @Test
    fun a429AndItsRetryAfterAreRecorded() = runTest {
        val executor =
            RecordingExecutor(
                RaftHttpExecutorResponse(
                    code = 429,
                    bodyText = null,
                    errorBodyText = """{"code":"rate_limited"}""",
                    responseHeaders = mapOf("Retry-After" to listOf("12")),
                )
            )
        val client = client(executor)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)

        withContext(request) { client.request(DataRequestPriority.Background, "messages/channel/thread-1") }

        assertEquals(429, request.status)
        assertEquals(12_000L, request.retryAfterMillis)
    }

    @Test
    fun theWorstAnswerWins() {
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        request.noteAnswer(200, null)
        request.noteAnswer(503, null)
        request.noteAnswer(429, 7_000L)
        request.noteAnswer(200, null)
        assertEquals(4, request.sent)
        assertEquals(429, request.status)
        assertEquals(7_000L, request.retryAfterMillis)
    }

    @Test
    fun thePrefetchHeaderIsAnObservabilityHeader() {
        // Excluded from the in-flight GET join key: a prefetch read joins an identical open read.
        assertTrue(RaftPrefetchHeader in RaftFetchObservabilityHeaders)
    }

    private fun TestScope.client(executor: RaftHttpExecutor): SharedRaftNetworkClient =
        SharedRaftNetworkClient(
            sessionStore =
                InMemoryRaftAuthSessionStore(
                    StoredAuthSession(
                        user = StoredAuthUser(id = "user-1", email = "user@raft.build"),
                        accessToken = "access-token",
                        refreshToken = "refresh-token",
                        selectedServerId = "server-1",
                        servers = listOf(StoredAuthServer(id = "server-1", name = "Raft")),
                    )
                ),
            baseUrlProvider = { "https://api.raft.build/api" },
            requestScheduler = RaftRequestScheduler(nowMillis = { testScheduler.currentTime }),
            executor = executor,
            inFlightGets = RaftInFlightGetDedupe(nowMillis = { testScheduler.currentTime }),
        )

    private class Call(val priority: RaftRequestPriority, val url: String, val method: String, val headers: Map<String, String>)

    private class RecordingExecutor(
        private val answer: RaftHttpExecutorResponse = RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null),
    ) : RaftHttpExecutor {
        val calls = mutableListOf<Call>()

        override suspend fun execute(
            priority: RaftRequestPriority,
            url: String,
            method: String,
            headers: Map<String, String>,
            bodyText: String?,
            jsonBody: Boolean
        ): RaftHttpExecutorResponse {
            calls += Call(priority, url, method.uppercase(), headers)
            return answer
        }

        override suspend fun executeMultipart(
            priority: RaftRequestPriority,
            url: String,
            fields: Map<String, String>,
            files: List<MultipartFile>,
            headers: Map<String, String>,
            onUploadProgress: ((RaftWireTransferProgress) -> Unit)?
        ): RaftHttpExecutorResponse = error("unused")
    }
}
