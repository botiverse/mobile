package build.raft.app.data

import build.raft.app.data.generated.ReadMutationBusyResponseDto
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `429 read_mutation_busy` (botiverse/slock #18911, `#triage:#824`): nothing was written, so the
 * write is sent again after `Retry-After`, a bounded number of times, and never reads as a failure
 * while a resend is left.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReadMutationBusyRetryTest {

    @Test
    fun busyIsResentAfterRetryAfterAndTheResendsAnswerIsTheAnswer() = runTest {
        val answers = ArrayDeque(listOf(busy(retryAfter = "1"), busy(retryAfter = "2"), ok()))
        val sentAt = mutableListOf<Long>()
        val response = retryingReadMutationBusy { sentAt += currentTime; answers.removeFirst() }
        assertEquals(200, response.code)
        assertEquals(listOf(0L, 1_000L, 3_000L), sentAt)
    }

    @Test
    fun resendsAreBoundedAndTheLastRefusalIsHandedBack() = runTest {
        var sends = 0
        val response = retryingReadMutationBusy { sends += 1; busy(retryAfter = "1") }
        assertEquals(1 + ReadMutationBusyMaxRetries, sends)
        assertTrue(response.isReadMutationBusy())
    }

    @Test
    fun anOther429OrFailureIsNotResent() = runTest {
        var sends = 0
        val rateLimited = HomeNetworkResponse(code = 429, bodyText = null, errorBodyText = """{"error":"slow down","code":"rate_limited"}""")
        retryingReadMutationBusy { sends += 1; rateLimited }
        retryingReadMutationBusy { sends += 1; HomeNetworkResponse(code = 500, bodyText = null, errorBodyText = """{"code":"read_mutation_busy"}""") }
        assertEquals(2, sends)
    }

    @Test
    fun theResendGuardStopsAResendAfterTheWriterChanged() = runTest {
        var signedIn = "user-1"
        var sends = 0
        val response =
            withContext(ReadMutationResendGuard { signedIn == "user-1" }) {
                retryingReadMutationBusy {
                    sends += 1
                    signedIn = "user-2"
                    busy(retryAfter = "1")
                }
            }
        assertEquals(1, sends)
        assertTrue(response.isReadMutationBusy())
    }

    @Test
    fun theWaitComesFromRetryAfterElseTheBodyAndStaysWithinBounds() {
        assertEquals(1_000L, busy(retryAfter = "1").readMutationBusyRetryAfterMillis())
        assertEquals(1_000L, busy(retryAfter = "0").readMutationBusyRetryAfterMillis())
        assertEquals(10_000L, busy(retryAfter = "600").readMutationBusyRetryAfterMillis())
        assertEquals(3_000L, busy(retryAfter = null, bodySeconds = 3).readMutationBusyRetryAfterMillis())
        assertEquals(1_000L, HomeNetworkResponse(code = 429, bodyText = null, errorBodyText = """{"code":"read_mutation_busy"}""").readMutationBusyRetryAfterMillis())
    }

    @Test
    fun theRefusalBodyParsesAsTheGeneratedReadStateDto() {
        val dto = Json.decodeFromString(ReadMutationBusyResponseDto.serializer(), busyBody(1))
        assertEquals(ReadMutationBusyCode, dto.code)
        assertEquals(ReadMutationBusyCode, dto.errorCode)
        assertEquals(1L, dto.retryAfterSeconds)
        assertFalse(ok().isReadMutationBusy())
    }

    @Test
    fun readAllIsResentAfterABusyRefusalAndSucceeds() = runTest {
        val network = ScriptedNetworkClient(ArrayDeque(listOf(busy(retryAfter = "1"), HomeNetworkResponse(code = 200, bodyText = """{"ok":true,"seq":44,"readStateVersion":9}"""))))
        val repository =
            RealReadReceiptRepository(
                sessionStore = InMemoryRaftAuthSessionStore(sampleSession()),
                networkClient = network,
            )
        val result = repository.markChannelReadAll(ServerId("server-1"), ChannelId("channel-1"))
        assertTrue(result is DataResult.Content, "a busy refusal is not a failure: $result")
        assertEquals(listOf("channels/channel-1/read-all", "channels/channel-1/read-all"), network.paths)
        assertEquals(1_000L, currentTime)
    }

    private class ScriptedNetworkClient(private val answers: ArrayDeque<HomeNetworkResponse>) : RaftNetworkClient {
        val paths = mutableListOf<String>()

        override suspend fun request(
            priority: DataRequestPriority,
            path: String,
            method: String,
            query: List<Pair<String, String>>,
            serverIdOverride: ServerId?,
            bodyText: String?
        ): HomeNetworkResponse {
            paths += path
            return answers.removeFirst()
        }
    }

    private fun busyBody(seconds: Long): String =
        """{"error":"Too many read writes in flight","code":"read_mutation_busy","errorCode":"read_mutation_busy","retryAfterSeconds":$seconds}"""

    private fun busy(retryAfter: String?, bodySeconds: Long = 1): HomeNetworkResponse =
        HomeNetworkResponse(
            code = 429,
            bodyText = null,
            errorBodyText = busyBody(bodySeconds),
            responseHeaders = retryAfter?.let { mapOf("Retry-After" to listOf(it)) }.orEmpty(),
        )

    private fun ok(): HomeNetworkResponse = HomeNetworkResponse(code = 200, bodyText = """{"ok":true}""")
}
