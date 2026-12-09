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
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * #proj-mobile:#504: during the reconnect burst cap, an identical Background read asked while the
 * first one is still waiting for a Background slot joins it (nothing was sent yet, so its answer is
 * as new as the later ask). A Foreground or Visible ask sends its own. Once sent, the ordinary 500 ms
 * join window applies from the moment it left.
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

    @Test
    fun aForegroundOrVisibleReadNeverJoinsAQueuedBackgroundRead() = runTest {
        // Review of #6296: opening a conversation after a reconnect joined the catch-up's identical
        // read still waiting for a Background slot, and waited 15 s+ for it.
        val executor = HeldExecutor()
        val scheduler = RaftRequestScheduler(nowMillis = { testScheduler.currentTime })
        val dedupe = RaftInFlightGetDedupe(nowMillis = { testScheduler.currentTime })
        val client = client(executor, scheduler, dedupe)
        scheduler.limitBackgroundFor(durationMillis = 15_000L, maxInFlight = 1)

        val holder = async { client.request(DataRequestPriority.Background, "channels/c1/threads") }
        runCurrent()
        val catchUp = async { client.request(DataRequestPriority.Background, "channels/c2/messages") }
        runCurrent()
        assertEquals(0, executor.calls("channels/c2/messages"), "the catch-up read is queued")

        val open = async { client.request(DataRequestPriority.Foreground, "channels/c2/messages") }
        runCurrent()
        assertEquals(1, executor.calls("channels/c2/messages"), "the conversation's own read went out at once")
        val visible = async { client.request(DataRequestPriority.Visible, "channels/c2/messages") }
        runCurrent()
        assertEquals(1, executor.calls("channels/c2/messages"), "a later Visible ask joins the Foreground one on the wire")
        assertEquals(RaftRequestPriority.Foreground, executor.priorityOf("channels/c2/messages"))

        // A later Background ask takes the read already on the wire too.
        val secondCatchUp = async { client.request(DataRequestPriority.Background, "channels/c2/messages") }
        runCurrent()
        assertEquals(2L, dedupe.joined, "the Visible ask and the second catch-up joined the Foreground read")

        executor.release.complete(Unit)
        listOf(holder, catchUp, open, visible, secondCatchUp).awaitAll()
        assertEquals(2, executor.calls("channels/c2/messages"), "the queued catch-up still answers its own caller")
    }

    @Test
    fun anOpenNeverJoinsAQueuedBackgroundPrefetchOfTheSameChannelDetail() = runTest {
        // Review of #6663: `X-Raft-Prefetch` is an observability header, so a prefetch's plain
        // `GET channels/<uuid>` goes through the channel detail coalescer. A foreground open of the same
        // channel joined the prefetch still waiting for a Background slot.
        val channel = "550e8400-e29b-41d4-a716-446655440009"
        val executor = HeldExecutor()
        val scheduler = RaftRequestScheduler(nowMillis = { testScheduler.currentTime })
        val coalescer = RaftChannelDetailGetCoalescer(nowMillis = { testScheduler.currentTime })
        val client = client(executor, scheduler, channelDetailCoalescer = coalescer)
        scheduler.limitBackgroundFor(durationMillis = 15_000L, maxInFlight = 1)

        val holder = async { client.request(DataRequestPriority.Background, "channels/c1/threads") }
        runCurrent()
        val prefetch =
            async {
                withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) {
                    client.request(DataRequestPriority.Foreground, "channels/$channel")
                }
            }
        runCurrent()
        assertEquals(0, executor.calls("channels/$channel"), "the prefetch read is queued behind the cap")

        val open = async { client.request(DataRequestPriority.Foreground, "channels/$channel") }
        runCurrent()
        assertEquals(1, executor.calls("channels/$channel"), "the open's own read went out at once")
        assertEquals(RaftRequestPriority.Foreground, executor.priorityOf("channels/$channel"))

        val secondPrefetch =
            async {
                withContext(RaftPrefetchRequestContext(RaftPrefetchTier.P1)) {
                    client.request(DataRequestPriority.Foreground, "channels/$channel")
                }
            }
        runCurrent()
        assertEquals(1L, coalescer.joined, "a later Background ask takes the read already on the wire")

        executor.release.complete(Unit)
        listOf(holder, prefetch, open, secondPrefetch).awaitAll()
        assertEquals(2, executor.calls("channels/$channel"), "the queued prefetch still answers its own caller")
    }

    @Test
    fun anOpenCannotTakeOverAPrefetchWhoseReadIsHeldByTheBurstCap() = runTest {
        // Review 2 of #6663: an open joined a prefetch whose Background GET the scheduler still held, and waited
        // up to 5 s for it. The prefetch says whether a read of it waits unsent; only then may an open join it.
        val executor = HeldExecutor()
        val scheduler = RaftRequestScheduler(nowMillis = { testScheduler.currentTime })
        val client = client(executor, scheduler)
        scheduler.limitBackgroundFor(durationMillis = 15_000L, maxInFlight = 1)

        val holder = async { client.request(DataRequestPriority.Background, "channels/c1/threads") }
        runCurrent()
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val prefetch = async { withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/c2") } }
        runCurrent()
        assertEquals(0, executor.calls("messages/channel/c2"), "held behind the cap")
        assertEquals(1, request.unsentRequests)
        assertEquals(false, request.tryTakeOverForOpen(), "the open must fetch for itself")

        executor.release.complete(Unit)
        listOf(holder, prefetch).awaitAll()
        assertEquals(0, request.unsentRequests)
        assertEquals(1, request.sent)
        assertEquals(true, request.tryTakeOverForOpen())
    }

    private fun TestScope.client(
        executor: RaftHttpExecutor,
        scheduler: RaftRequestScheduler,
        dedupe: RaftInFlightGetDedupe = RaftInFlightGetDedupe(nowMillis = { testScheduler.currentTime }),
        channelDetailCoalescer: RaftChannelDetailGetCoalescer = RaftChannelDetailGetCoalescer(nowMillis = { testScheduler.currentTime }),
    ): SharedRaftNetworkClient =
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
            inFlightGets = dedupe,
            channelDetailCoalescer = channelDetailCoalescer,
        )

    private class HeldExecutor : RaftHttpExecutor {
        val urls = mutableListOf<String>()
        val priorities = mutableListOf<RaftRequestPriority>()
        val release = CompletableDeferred<Unit>()

        fun calls(path: String): Int = urls.count { it.substringBefore('?').endsWith("/$path") }

        fun priorityOf(path: String): RaftRequestPriority =
            priorities[urls.indexOfFirst { it.substringBefore('?').endsWith("/$path") }]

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
