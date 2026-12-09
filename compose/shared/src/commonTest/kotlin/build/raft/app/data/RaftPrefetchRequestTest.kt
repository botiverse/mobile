package build.raft.app.data

import build.raft.app.SharedThreadStoreTestFixtures.replyPayload
import build.raft.app.network.MultipartFile
import build.raft.app.network.RaftHttpExecutor
import build.raft.app.network.RaftHttpExecutorResponse
import build.raft.app.network.RaftRequestPriority
import build.raft.app.network.RaftRequestScheduler
import build.raft.app.network.RaftWireTransferProgress
import build.raft.app.thread.RaftThreadScreenPayload
import build.raft.app.thread.SharedThreadPayloadStore
import build.raft.app.thread.SharedThreadPrefetchSource
import build.raft.app.thread.SharedThreadPrewarmJoinOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * #proj-mobile:#604 (Tenny's points 1–3): inside a Sync Core prefetch every request is a Background
 * read carrying `X-Raft-Prefetch: p1`; a write (markRead, createOrOpenThread, any POST) never leaves
 * the device; the worst answer and its `Retry-After` are recorded for the queue.
 */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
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
        assertEquals(0, request.sent, "an answer alone is not a request this prefetch sent")
        assertEquals(429, request.status)
        assertEquals(7_000L, request.retryAfterMillis)
    }

    @Test
    fun anAbortedPrefetchStopsRetryingAPrimaryUnavailableRead() = runTest {
        // Review 2 of #6663: the primary-unavailable read retry loop ignored the prefetch's abort.
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val executor =
            RecordingExecutor(
                RaftHttpExecutorResponse(
                    code = 503,
                    bodyText = null,
                    errorBodyText = """{"code":"primary_unavailable","error":"Primary database is temporarily unavailable."}""",
                ),
                onCall = { request.abort() },
            )
        val sleeps = mutableListOf<Long>()
        val client = client(executor, primaryRetrySleep = { sleeps += it })

        val response = withContext(request) { client.request(DataRequestPriority.Background, "messages/channel/thread-1") }

        assertEquals(503, response.code)
        assertEquals(1, executor.calls.size, "aborted while the first answer came back: no retry")
        assertEquals(emptyList(), sleeps)
    }

    @Test
    fun aJoinedChannelDetailAnswerIsNotARequestOfThePrefetch() = runTest {
        // Review 2 of #6663: `requests` counted a read the prefetch joined (or took from the coalescer's cache).
        val channel = "550e8400-e29b-41d4-a716-446655440010"
        val executor = RecordingExecutor()
        val client = client(executor)
        client.request(DataRequestPriority.Foreground, "channels/$channel")
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)

        val response = withContext(request) { client.request(DataRequestPriority.Foreground, "channels/$channel") }

        assertEquals(200, response.code)
        assertEquals(1, executor.calls.size, "answered by the coalescer")
        assertEquals(0, request.sent)
        assertEquals(0, request.unsentRequests)
    }

    @Test
    fun aPrefetchTakenOverByAnOpenSendsItsLaterReadsAsTheOpens() = runTest {
        val executor = RecordingExecutor()
        val client = client(executor)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1") }
        assertTrue(request.tryTakeOverForOpen(), "nothing of it waits unsent")

        withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1/replies") }

        val later = executor.calls.last()
        assertEquals(RaftRequestPriority.Foreground, later.priority)
        assertNull(later.headers[RaftPrefetchHeader])
    }

    @Test
    fun anAbortedPrefetchCannotBeTakenOverAndATakenOverOneIgnoresAbort() {
        val aborted = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        aborted.abort()
        assertFalse(aborted.tryTakeOverForOpen(), "its next read would fail: the open fetches itself")

        val takenOver = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        assertTrue(takenOver.tryTakeOverForOpen())
        takenOver.abort()
        assertFalse(takenOver.aborted, "the open's load is not the queue's to abort")
    }

    @Test
    fun anAbortAfterAnOpenTookThePrefetchOverDoesNotFailTheOpensReads() = runTest {
        // Review 3 of #6663: the client refused every later read of an aborted prefetch (code 0
        // prefetch_aborted) though an open had taken it over; the open got an Error and fetched again.
        val executor = RecordingExecutor()
        val client = client(executor)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1") }
        assertTrue(request.tryTakeOverForOpen())

        request.abort() // backgrounded for a moment, a flag flip, an owner decision of the queue
        val later = withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1/replies") }

        assertEquals(200, later.code)
        assertEquals(2, executor.calls.size)
        assertEquals(RaftRequestPriority.Foreground, executor.calls.last().priority)
        assertNull(executor.calls.last().headers[RaftPrefetchHeader])
    }

    @Test
    fun aPrimaryUnavailableRetryAfterATakeoverGoesOutAsTheOpensRead() = runTest {
        // Review 3 of #6663: the retry loop kept the Background priority and the prefetch header it started with,
        // so after a takeover the open waited behind the background lane for the retry.
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val executor = RecordingExecutor(answerAt = { index -> if (index == 0) primaryUnavailable else null })
        val client = client(executor, primaryRetrySleep = { assertTrue(request.tryTakeOverForOpen(), "nothing waits unsent while it sleeps") })

        val response = withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1") }

        assertEquals(200, response.code)
        assertEquals(2, executor.calls.size)
        assertEquals(RaftRequestPriority.Background, executor.calls.first().priority)
        assertEquals("p1", executor.calls.first().headers[RaftPrefetchHeader])
        assertEquals(RaftRequestPriority.Foreground, executor.calls.last().priority, "the retry is the open's")
        assertNull(executor.calls.last().headers[RaftPrefetchHeader])
        assertEquals(1, request.sent, "the retry after the takeover is not the prefetch's")
    }

    @Test
    fun aPrimaryUnavailableRetryStaysAPrefetchReadAndCountsOnce() = runTest {
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val unsentWhileRetrying = mutableListOf<Int>()
        val executor = RecordingExecutor(answerAt = { index -> if (index == 0) primaryUnavailable else null })
        val client = client(executor, primaryRetrySleep = { unsentWhileRetrying += request.unsentRequests })

        withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1") }

        assertEquals(2, executor.calls.size)
        assertTrue(executor.calls.all { it.priority == RaftRequestPriority.Background && it.headers[RaftPrefetchHeader] == "p1" })
        assertEquals(1, request.sent, "a retry counts once with its read")
        assertEquals(0, request.unsentRequests)
        assertEquals(listOf(0), unsentWhileRetrying)
    }

    @Test
    fun anOpenThatTookThePrefetchFlightOverGetsItsAnswerThoughThePrefetchWasAbortedMeanwhile() = runTest {
        // Review 3 of #6663, end to end: the payload store's prefetch flight on the real client; an open takes it
        // over while its first read is on the wire, the queue then aborts the prefetch (app backgrounded for a
        // moment); the flight's second read still goes out, as the open's, and the open is served by the flight.
        val firstOnTheWire = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        lateinit var executor: RecordingExecutor
        executor =
            RecordingExecutor(
                onCall = {
                    if (executor.calls.size == 1) {
                        firstOnTheWire.complete(Unit)
                        releaseFirst.await()
                    }
                },
            )
        val client = client(executor)
        val store = SharedThreadPayloadStore(backgroundScope, prewarmStartIntervalMillis = 0L)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val prefetch =
            async {
                store.prefetchPrewarm("server-1", "thread-1", "owner-1", request) {
                    withContext(request) {
                        val page = client.request(DataRequestPriority.Foreground, "messages/channel/thread-1")
                        val replies = client.request(DataRequestPriority.Foreground, "messages/channel/thread-1/replies")
                        if (page.code == 200 && replies.code == 200) {
                            DataResult.Content(replyPayload(parentMessageId = "m1", threadId = "thread-1"))
                        } else {
                            DataResult.Error(ScreenError(code = replies.errorBodyText ?: "failed", retryable = true))
                        }
                    }
                }
            }
        runCurrent()
        firstOnTheWire.await()
        assertEquals(1, request.sent)

        assertFalse(store.promoteQueuedPrewarm("server-1", "thread-1", "owner-1"), "joined, not detached")
        val join = async { store.joinOrConsumePrewarmWithOutcome("server-1", "thread-1", "owner-1") }
        runCurrent()
        request.abort()
        releaseFirst.complete(Unit)
        val joined = join.await()

        assertEquals(SharedThreadPrewarmJoinOutcome.JoinedInFlight, joined.outcome)
        assertIs<DataResult.Content<RaftThreadScreenPayload>>(joined.result)
        assertEquals(2, executor.calls.size, "one page read and one replies read, no second fetch")
        assertEquals(RaftRequestPriority.Foreground, executor.calls.last().priority)
        assertNull(executor.calls.last().headers[RaftPrefetchHeader])
        assertEquals(SharedThreadPrefetchSource.Fetched, prefetch.await().source)
        assertEquals(1, request.sent)
    }

    /** The prefetch's first read is on the wire and held until [release]; a later index answers 200. */
    private class HeldFirstRead {
        val onTheWire = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        lateinit var executor: RecordingExecutor

        fun executor(firstAnswer: RaftHttpExecutorResponse): RecordingExecutor =
            RecordingExecutor(
                answerAt = { index -> if (index == 0) firstAnswer else null },
                onCall = {
                    if (executor.calls.size == 1) {
                        onTheWire.complete(Unit)
                        release.await()
                    }
                },
            ).also { executor = it }
    }

    @Test
    fun anOpenJoinedToThePrefetchsReadGetsTheRetryAtItsOwnPriority() = runTest {
        // Review 4 of #6663: the prefetch header does not split a shared request, so an open joined the prefetch's
        // read on the wire; its primary-unavailable retry then went out Background with the header, and the open
        // waited behind the background lane.
        val held = HeldFirstRead()
        val executor = held.executor(primaryUnavailable)
        val dedupe = RaftInFlightGetDedupe(nowMillis = { testScheduler.currentTime })
        val client = client(executor, inFlightGets = dedupe)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val prefetch = async { withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1") } }
        runCurrent()
        held.onTheWire.await()
        val open = async { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1") }
        runCurrent()
        assertEquals(1L, dedupe.joined, "the open joined the prefetch's read")

        held.release.complete(Unit)

        assertEquals(200, open.await().code)
        assertEquals(200, prefetch.await().code)
        assertEquals(2, executor.calls.size, "one retry, shared")
        assertEquals(RaftRequestPriority.Background, executor.calls.first().priority)
        assertEquals("p1", executor.calls.first().headers[RaftPrefetchHeader])
        assertEquals(RaftRequestPriority.Foreground, executor.calls.last().priority, "the retry is the open's")
        assertNull(executor.calls.last().headers[RaftPrefetchHeader])
        assertEquals(1, request.sent)
        assertNull(request.status, "what the open's retry was answered does not feed the prefetch's backoff")
    }

    @Test
    fun anOpenJoinedToThePrefetchsChannelDetailReadGetsTheRetryAtItsOwnPriority() = runTest {
        val channel = "550e8400-e29b-41d4-a716-446655440011"
        val held = HeldFirstRead()
        val executor = held.executor(primaryUnavailable)
        val coalescer = RaftChannelDetailGetCoalescer(nowMillis = { testScheduler.currentTime })
        val client = client(executor, channelDetailCoalescer = coalescer)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val prefetch = async { withContext(request) { client.request(DataRequestPriority.Foreground, "channels/$channel") } }
        runCurrent()
        held.onTheWire.await()
        val open = async { client.request(DataRequestPriority.Foreground, "channels/$channel") }
        runCurrent()
        assertEquals(1L, coalescer.joined)

        held.release.complete(Unit)

        assertEquals(200, open.await().code)
        assertEquals(200, prefetch.await().code)
        assertEquals(2, executor.calls.size)
        assertEquals(RaftRequestPriority.Foreground, executor.calls.last().priority)
        assertNull(executor.calls.last().headers[RaftPrefetchHeader])
    }

    @Test
    fun anAbortBeforeTheRetryDoesNotHandAJoinedOpenTheRaw503() = runTest {
        // Review 4 of #6663: aborted before the retry decision, the prefetch stopped and the joined open got the 503
        // instead of its own retry.
        val held = HeldFirstRead()
        val executor = held.executor(primaryUnavailable)
        val dedupe = RaftInFlightGetDedupe(nowMillis = { testScheduler.currentTime })
        val client = client(executor, inFlightGets = dedupe)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val prefetch = async { withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1") } }
        runCurrent()
        held.onTheWire.await()
        val open = async { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1") }
        runCurrent()
        assertEquals(1L, dedupe.joined)

        request.abort()
        held.release.complete(Unit)

        assertEquals(200, open.await().code, "retried for the open")
        prefetch.await()
        assertEquals(2, executor.calls.size)
        assertEquals(RaftRequestPriority.Foreground, executor.calls.last().priority)
        assertNull(executor.calls.last().headers[RaftPrefetchHeader])
    }

    @Test
    fun anAbortedPrefetchReadRefusesALaterForegroundJoinerWhichSendsItsOwn() = runTest {
        // The aborted read stopped retrying: an open that comes after must not take its raw 503.
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val read = RaftPrefetchSharedRead(DataRequestPriority.Foreground, emptyMap(), emptyMap(), answeredForOpenAtStart = false)
        request.abort()
        assertTrue(read.closeForAbort())
        assertFalse(read.tryJoin(RaftRequestPriority.Foreground))
        assertTrue(read.tryJoin(RaftRequestPriority.Background), "a background ask takes whatever it answered")

        val joined = RaftPrefetchSharedRead(DataRequestPriority.Foreground, emptyMap(), emptyMap(), answeredForOpenAtStart = false)
        assertTrue(joined.tryJoin(RaftRequestPriority.Visible))
        assertFalse(joined.closeForAbort(), "a joiner is waiting: the read goes on")
        assertEquals(RaftRequestPriority.Visible, joined.joinedForegroundPriority)
    }

    @Test
    fun aPrefetchAbortedWhileItsRetrySleptStops() = runTest {
        // Review 4 of #6663 (nit): the retry loop did not look at the abort again after its sleep.
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        val executor = RecordingExecutor(answerAt = { index -> if (index == 0) primaryUnavailable else null })
        val client = client(executor, primaryRetrySleep = { request.abort() })

        val response = withContext(request) { client.request(DataRequestPriority.Background, "messages/channel/thread-1") }

        assertEquals(503, response.code)
        assertEquals(1, executor.calls.size, "no retry after the abort")
    }

    @Test
    fun theAnswersOfAReadAfterATakeoverDoNotFeedThePrefetchsBackoff() = runTest {
        // Review 4 of #6663 (nit): the open's own 5xx / 429 after the takeover fed the prefetch's backoff and pause.
        val executor =
            RecordingExecutor(
                RaftHttpExecutorResponse(
                    code = 429,
                    bodyText = null,
                    errorBodyText = """{"code":"rate_limited"}""",
                    responseHeaders = mapOf("Retry-After" to listOf("30")),
                )
            )
        val client = client(executor)
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        assertTrue(request.tryTakeOverForOpen())

        withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1") }

        assertNull(request.status)
        assertNull(request.retryAfterMillis)
        assertEquals(0, request.sent)
    }

    @Test
    fun aRetryAfterTheOpenGaveThePrefetchBackIsBackgroundAgain() = runTest {
        // Review 4 of #6663 (nit): a released takeover's retries kept the open's priority and could not be stopped.
        val request = RaftPrefetchRequestContext(RaftPrefetchTier.P1)
        assertTrue(request.tryTakeOverForOpen())
        val executor = RecordingExecutor(answerAt = { index -> if (index == 0) primaryUnavailable else null })
        val client = client(executor, primaryRetrySleep = { request.releaseOpenTakeover() })

        withContext(request) { client.request(DataRequestPriority.Foreground, "messages/channel/thread-1") }

        assertEquals(2, executor.calls.size)
        assertEquals(RaftRequestPriority.Foreground, executor.calls.first().priority, "the open's read")
        assertEquals(RaftRequestPriority.Background, executor.calls.last().priority, "given back: background again")
        assertEquals("p1", executor.calls.last().headers[RaftPrefetchHeader])
    }

    @Test
    fun thePrefetchHeaderIsAnObservabilityHeader() {
        // Excluded from the in-flight GET join key: a prefetch read joins an identical open read.
        assertTrue(RaftPrefetchHeader in RaftFetchObservabilityHeaders)
    }

    private val primaryUnavailable =
        RaftHttpExecutorResponse(
            code = 503,
            bodyText = null,
            errorBodyText = """{"code":"primary_unavailable","error":"Primary database is temporarily unavailable."}""",
        )

    private fun TestScope.client(
        executor: RaftHttpExecutor,
        primaryRetrySleep: suspend (Long) -> Unit = {},
        inFlightGets: RaftInFlightGetDedupe = RaftInFlightGetDedupe(nowMillis = { testScheduler.currentTime }),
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
            requestScheduler = RaftRequestScheduler(nowMillis = { testScheduler.currentTime }),
            executor = executor,
            inFlightGets = inFlightGets,
            channelDetailCoalescer = channelDetailCoalescer,
            primaryRetrySleep = primaryRetrySleep,
        )

    private class Call(val priority: RaftRequestPriority, val url: String, val method: String, val headers: Map<String, String>)

    private class RecordingExecutor(
        private val answer: RaftHttpExecutorResponse = RaftHttpExecutorResponse(code = 200, bodyText = "{}", errorBodyText = null),
        private val onCall: suspend () -> Unit = {},
        /** The answer to the call at this index, when it differs from [answer]. */
        private val answerAt: (Int) -> RaftHttpExecutorResponse? = { null },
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
            val index = calls.size
            calls += Call(priority, url, method.uppercase(), headers)
            onCall()
            return answerAt(index) ?: answer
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
