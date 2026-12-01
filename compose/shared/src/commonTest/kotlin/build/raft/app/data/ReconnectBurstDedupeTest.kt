package build.raft.app.data

import build.raft.app.network.MultipartFile
import build.raft.app.network.RaftHttpExecutor
import build.raft.app.network.RaftHttpExecutorResponse
import build.raft.app.network.RaftRequestPriority
import build.raft.app.network.RaftRequestScheduler
import build.raft.app.network.RaftWireTransferProgress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #proj-mobile:#504: during the reconnect burst cap, an identical read asked while the first one is
 * still waiting for a Background slot joins it (nothing was sent yet, so its answer is as new as the
 * later ask). Once sent, the ordinary 500 ms join window applies from the moment it left.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReconnectBurstDedupeTest {
    @Test
    fun repeatedCatchUpReadsQueuedBehindTheCapShareOneRequest() = runTest {
        val executor = HeldExecutor()
        val scheduler = RaftRequestScheduler(nowMillis = { testScheduler.currentTime })
        val client = client(executor, scheduler)
        scheduler.limitBackgroundFor(durationMillis = 15_000L, maxInFlight = 2)

        // Two slow reads hold the cap.
        val holders =
            listOf("channels/c1/threads", "messages/search").map { path ->
                async { client.request(DataRequestPriority.Background, path) }
            }
        runCurrent()
        // Each page's catch-up asks for the inbox, seconds apart, while it waits for a slot.
        val inboxReads =
            (1..5).map {
                advanceTimeBy(2_000L)
                async { client.request(DataRequestPriority.Background, "channels/inbox", query = listOf("limit" to "50")) }
            }
        runCurrent()
        assertEquals(0, executor.calls("channels/inbox"), "still queued")

        executor.release.complete(Unit)
        (holders + inboxReads).awaitAll()
        assertEquals(1, executor.calls("channels/inbox"), "before: 5 inbox requests (each past the 500 ms join window)")
    }

    @Test
    fun aSentReadIsJoinedOnlyInsideTheOrdinaryWindow() = runTest {
        val executor = HeldExecutor()
        val scheduler = RaftRequestScheduler(nowMillis = { testScheduler.currentTime })
        val client = client(executor, scheduler)

        val first = async { client.request(DataRequestPriority.Background, "channels/inbox") }
        runCurrent()
        advanceTimeBy(RaftInFlightGetJoinWindowMillis + 1L)
        val second = async { client.request(DataRequestPriority.Background, "channels/inbox") }
        runCurrent()
        assertEquals(2, executor.calls("channels/inbox"), "no cap: unchanged behaviour")
        executor.release.complete(Unit)
        first.await()
        second.await()
    }

    @Test
    fun clientConfigIsReadAtVisiblePriority() = runTest {
        val executor = HeldExecutor()
        val client = client(executor, RaftRequestScheduler(nowMillis = { testScheduler.currentTime }))
        executor.release.complete(Unit)
        NetworkRaftClientConfigApi(client).read("https://api.raft.build/api/")
        assertEquals(listOf(RaftRequestPriority.Visible), executor.priorities)
    }

    private fun TestScope.client(executor: RaftHttpExecutor, scheduler: RaftRequestScheduler): SharedRaftNetworkClient =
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
            requestScheduler = scheduler,
            executor = executor,
            inFlightGets = RaftInFlightGetDedupe(nowMillis = { testScheduler.currentTime }),
        )

    private class HeldExecutor : RaftHttpExecutor {
        val urls = mutableListOf<String>()
        val priorities = mutableListOf<RaftRequestPriority>()
        val release = CompletableDeferred<Unit>()

        fun calls(path: String): Int = urls.count { it.substringBefore('?').endsWith("/$path") }

        override suspend fun execute(
            priority: RaftRequestPriority,
            url: String,
            method: String,
            headers: Map<String, String>,
            bodyText: String?,
            jsonBody: Boolean
        ): RaftHttpExecutorResponse {
            urls += url
            priorities += priority
            release.await()
            return RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null)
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
