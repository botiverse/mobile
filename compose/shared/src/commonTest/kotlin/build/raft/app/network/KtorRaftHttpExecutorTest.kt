package build.raft.app.network

import build.raft.app.data.MobileHttp401FailureDeferral
import build.raft.app.data.MobileHttpAppState
import build.raft.app.data.MobileHttpRequestLifecycleContext
import io.ktor.client.HttpClient
import io.ktor.client.engine.ClientEngineClosedException
import io.ktor.client.request.HttpSendPipeline
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.network.sockets.SocketTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Ktor transport keeps the [RaftHttpExecutor] contract the curl executor had (artin 2026-10-23). */
class KtorRaftHttpExecutorTest {
    @Test
    fun ordinaryRequestRunsOnItsLaneAndKeepsAuthTraceAndAppHeaders() = runBlocking {
        val harness = Harness { respond("""{"ok":true}""", HttpStatusCode.OK) }

        val response =
            harness.executor.execute(
                priority = RaftRequestPriority.Visible,
                url = "https://api.raft.test/api/channels?limit=50",
                method = "get",
                headers = mapOf("Authorization" to "Bearer access-1", HEADER_SERVER_ID to "server-1"),
                bodyText = null,
                jsonBody = false
            )

        assertEquals(200, response.code)
        assertEquals("""{"ok":true}""", response.bodyText)
        assertEquals(listOf(RaftRequestPriority.Visible to RaftKtorCallKind.Idempotent), harness.lanes)
        val sent = harness.requests.single()
        assertEquals("GET", sent.method.value)
        // The auth middleware's header reaches the wire untouched; refresh/replay stays above the executor.
        assertEquals("Bearer access-1", sent.headers["Authorization"])
        assertEquals("server-1", sent.headers[HEADER_SERVER_ID])
        assertTrue(sent.headers["x-request-id"].orEmpty().startsWith("mobile-"))
        assertTrue(sent.headers["traceparent"].orEmpty().startsWith("00-"))
        assertTrue(sent.headers[RAFT_CLIENT_PLATFORM_HEADER].orEmpty().isNotBlank())
        val diagnostics = response.transportDiagnostics.orEmpty()
        assertTrue("engine=ktor_test status=200 kind=none" in diagnostics, diagnostics)
        val requestId = sent.headers["x-request-id"]
        assertTrue(harness.logs.any { it.startsWith("slock_http_execute_finish") && "clientRequestId=$requestId" in it && "code=200" in it })
    }

    @Test
    fun onlyGetHeadAndOptionsMayBeRetriedByTheEngine() = runBlocking {
        val harness = Harness { respond("{}", HttpStatusCode.OK) }
        val methods = listOf("GET", "HEAD", "OPTIONS", "POST", "PUT", "PATCH", "DELETE")

        RaftRequestPriority.entries.forEach { priority ->
            methods.forEach { method ->
                harness.executor.execute(priority, "https://api.raft.test/api/x", method, emptyMap(), null, false)
            }
            harness.executor.executeMultipart(priority, "https://api.raft.test/api/upload", mapOf("a" to "b"), emptyList(), emptyMap())
            harness.executor.executeBytes(priority, "https://bucket.test/k?sig=1", "PUT", emptyMap(), ByteArray(3))
        }

        val expectedPerLane =
            listOf(
                RaftKtorCallKind.Idempotent,
                RaftKtorCallKind.Idempotent,
                RaftKtorCallKind.Idempotent,
                RaftKtorCallKind.NonIdempotent,
                RaftKtorCallKind.NonIdempotent,
                RaftKtorCallKind.NonIdempotent,
                RaftKtorCallKind.NonIdempotent,
                RaftKtorCallKind.MultipartUpload,
                RaftKtorCallKind.PresignedUpload,
            )
        assertEquals(
            RaftRequestPriority.entries.flatMap { priority -> expectedPerLane.map { priority to it } },
            harness.lanes
        )
    }

    @Test
    fun presignedUrlIsSentVerbatimAndNeverLogged() = runBlocking {
        val url =
            "https://bucket.r2.test/obj/key%2Fa%20b.png?X-Amz-Credential=a%2F20261023%2Fauto&" +
                "X-Amz-Signature=ab%2Bcd%3D&x=1+2"
        val harness = Harness { respond("secret-body", HttpStatusCode.Forbidden) }

        val response =
            harness.executor.executeBytes(
                priority = RaftRequestPriority.Foreground,
                url = url,
                method = "PUT",
                headers = mapOf("Content-Type" to "image/png"),
                bodyBytes = ByteArray(10) { it.toByte() },
            )

        assertEquals(url, harness.requests.single().url.toString())
        assertEquals("image/png", harness.requests.single().body.contentType.toString())
        assertEquals(403, response.code)
        assertNull(response.bodyText)
        assertEquals("attachment_presigned_upload_http_403", response.errorBodyText)
        assertTrue(response.responseHeaders.isEmpty())
        assertFalse(harness.logs.any { "X-Amz" in it || "bucket.r2" in it || "secret-body" in it }, harness.logs.joinToString("\n"))
    }

    /** `slock.attachment.upload_finished`: what the transport hands up for the two upload requests. */
    @Test
    fun uploadRequestsReportBodySizePhaseTimesAndEdgeLocation() = runBlocking {
        val facts = "reusedConnection=false connectSetupMs=57 requestBodyMs=1840 responseWaitMs=312"
        val harness =
            Harness(transportFacts = { requestId -> facts.takeIf { requestId.startsWith("mobile-") } }) {
                respond("{}", HttpStatusCode.OK, headersOf("X-Amz-Cf-Pop", "NRT57-P2"))
            }
        val traceparent = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"

        val legacy =
            harness.executor.executeMultipart(
                priority = RaftRequestPriority.Foreground,
                url = "https://api.raft.test/api/attachments/upload",
                fields = mapOf("channelId" to "c1"),
                files =
                    listOf(
                        MultipartFile(
                            name = "files",
                            fileName = "a much longer file name than the file is.jpg",
                            mimeType = "image/jpeg",
                            bytes = ByteArray(64) { 1 },
                        )
                    ),
                headers = mapOf("Authorization" to "Bearer access-1", "traceparent" to traceparent),
            )
        val direct =
            harness.executor.executeBytes(
                priority = RaftRequestPriority.Foreground,
                url = "https://bucket.r2.test/obj/key?X-Amz-Signature=abc",
                method = "PUT",
                // A traceparent handed to the presigned path by mistake is not sent either.
                headers = mapOf("Content-Type" to "image/jpeg", "traceparent" to traceparent),
                bodyBytes = ByteArray(10) { it.toByte() },
            )
        val ordinary = harness.executor.execute(RaftRequestPriority.Visible, "https://api.raft.test/api/x", "GET", emptyMap(), null, false)

        val (post, put, _) = harness.requests
        // The caller's traceparent (the upload's trace) goes to the API; the storage host gets none.
        assertEquals(traceparent, post.headers["traceparent"])
        assertNull(put.headers["traceparent"])
        assertTrue(put.headers["x-request-id"].orEmpty().startsWith("mobile-"))
        // The file's own bytes: the multipart framing (which holds the file name) is not counted.
        assertEquals(
            RaftUploadWireFacts(requestBytes = 64L, connectMs = 57L, requestBodyMs = 1_840L, responseWaitMs = 312L, edgePop = "NRT57-P2"),
            legacy.uploadFacts,
        )
        // The log line of an upload's API call names the trace it joins beside its own request id.
        assertTrue(
            harness.logs.any { it.startsWith("slock_http_multipart_start") && "sentTraceId=0af7651916cd43dd8448eb211c80319c " in it },
            harness.logs.joinToString("\n"),
        )
        // A presigned PUT keeps none of the storage answer's headers, only the edge location's code.
        assertTrue(direct.responseHeaders.isEmpty())
        assertEquals(
            RaftUploadWireFacts(requestBytes = 10L, connectMs = 57L, requestBodyMs = 1_840L, responseWaitMs = 312L, edgePop = "NRT57-P2"),
            direct.uploadFacts,
        )
        assertNull(ordinary.uploadFacts, "only upload requests carry upload facts")
    }

    @Test
    fun aMultipartUploadResetByTheConnectionIsSentOnceMore() = runBlocking {
        // Hands a5eae49e: a VPN reset the upload's stream after the body reached the server.
        var calls = 0
        val harness =
            Harness {
                calls += 1
                if (calls == 1) throw IllegalStateException("stream was reset: PROTOCOL_ERROR")
                respond("""{"ok":true}""", HttpStatusCode.OK)
            }

        val response =
            harness.executor.executeMultipart(
                RaftRequestPriority.Foreground, "https://api.raft.test/api/attachments/upload", mapOf("channelId" to "c1"), emptyList(), emptyMap()
            )

        assertEquals(200, response.code)
        assertEquals(2, harness.requests.size)
        assertTrue(harness.logs.any { it.startsWith("slock_http_multipart_retry") }, harness.logs.joinToString("\n"))
        // slock.attachment.upload_finished: the body went twice inside this one call.
        assertEquals(2, response.uploadFacts?.sends)
    }

    @Test
    fun aMultipartUploadIsRetriedOnlyOnceAndNeverAfterATimeout() = runBlocking {
        val reset = Harness { throw IllegalStateException("stream was reset: PROTOCOL_ERROR") }
        val resetResponse =
            reset.executor.executeMultipart(RaftRequestPriority.Foreground, "https://api.raft.test/api/attachments/upload", emptyMap(), emptyList(), emptyMap())
        assertEquals(0, resetResponse.code)
        assertEquals(2, reset.requests.size)

        val timeout = Harness { throw HttpRequestTimeoutException("https://api.raft.test/api/attachments/upload", 180_000L) }
        timeout.executor.executeMultipart(RaftRequestPriority.Foreground, "https://api.raft.test/api/attachments/upload", emptyMap(), emptyList(), emptyMap())
        assertEquals(1, timeout.requests.size)

        val server = Harness { respond("""{"error":"too_large"}""", HttpStatusCode.PayloadTooLarge) }
        server.executor.executeMultipart(RaftRequestPriority.Foreground, "https://api.raft.test/api/attachments/upload", emptyMap(), emptyList(), emptyMap())
        assertEquals(1, server.requests.size)
    }

    @Test
    fun httpErrorsAreReturnedNotThrownAndEdgeBlockPagesKeepTheirMarker() = runBlocking {
        val harness =
            Harness { request ->
                if (request.url.encodedPath.endsWith("/edge")) {
                    respond("<html>blocked</html>", HttpStatusCode.Forbidden, headersOf(HttpHeaders.ContentType, "text/html"))
                } else {
                    respond("""{"error":"nope"}""", HttpStatusCode.InternalServerError)
                }
            }

        val server = harness.executor.execute(RaftRequestPriority.Visible, "https://api.raft.test/api/x", "GET", emptyMap(), null, false)
        val edge = harness.executor.execute(RaftRequestPriority.Visible, "https://api.raft.test/api/edge", "GET", emptyMap(), null, false)

        assertEquals(500, server.code)
        assertEquals("""{"error":"nope"}""", server.errorBodyText)
        assertEquals(403, edge.code)
        assertEquals("""{"error":"edge_blocked"}""", edge.errorBodyText)
    }

    @Test
    fun callerCancellationPropagatesAndCancelsTheEngineCall() = runBlocking {
        val reachedEngine = CompletableDeferred<Unit>()
        val engineCancelled = CompletableDeferred<Unit>()
        val harness =
            Harness {
                reachedEngine.complete(Unit)
                try {
                    awaitCancellation()
                } finally {
                    engineCancelled.complete(Unit)
                }
            }

        val call = async { harness.executor.execute(RaftRequestPriority.Foreground, "https://api.raft.test/api/x", "POST", emptyMap(), "{}", true) }
        withTimeout(10_000) { reachedEngine.await() }
        call.cancel()

        assertFailsWith<CancellationException> { call.await() }
        withTimeout(10_000) { engineCancelled.await() }
        // Hands 50a29f61: a cancelled call must still log a finish line, never look like a hang.
        assertTrue(
            harness.logs.any { it.startsWith("slock_http_execute_finish") && "kind=CANCELLED" in it && "detail=caller_cancelled" in it },
            harness.logs.joinToString("\n")
        )
    }

    /** A lane whose platform replaces its connections after a timeout (iOS, Hands 43837e84). */
    private class RecyclingLane(private val recycleOnTimeout: Boolean) : RaftKtorClientProvider {
        var generation = 0L
        val sent = mutableListOf<Long>()
        val outcomes = mutableListOf<Pair<Long, Boolean>>()
        private val clients = mutableMapOf<Long, HttpClient>()

        override fun client(priority: RaftRequestPriority, kind: RaftKtorCallKind): HttpClient {
            val gen = generation
            return clients.getOrPut(gen) {
                HttpClient(
                    MockEngine {
                        sent += gen
                        if (gen == 0L) throw SocketTimeoutException("Socket timeout has expired") else respond("""{"ok":true}""", HttpStatusCode.OK)
                    }
                ) { configureRaftKtorClient() }
            }
        }

        override fun generation(priority: RaftRequestPriority): Long = generation

        override fun recordOutcome(priority: RaftRequestPriority, generation: Long, timedOut: Boolean) {
            outcomes += generation to timedOut
            if (timedOut && recycleOnTimeout && generation == this.generation) this.generation += 1
        }
    }

    private fun executorOn(lane: RaftKtorClientProvider, logs: MutableList<String>) =
        KtorRaftHttpExecutor(
            warningLogger = { logs += it },
            clients = lane,
            requestLifetimeCoordinator = RaftNetworkRequestLifetimeCoordinator(),
            transportFacts = { null },
            engineLabel = "ktor_test",
            uploadProgress = BodyWriterUploadProgressTracker,
        )

    @Test
    fun aGetThatTimedOutWhileItsLaneWasReplacedRunsOnceMoreOnTheFreshConnections() = runBlocking {
        val lane = RecyclingLane(recycleOnTimeout = true)
        val logs = mutableListOf<String>()

        val response = executorOn(lane, logs).execute(RaftRequestPriority.Visible, "https://api.raft.test/api/attachments/a/url", "GET", emptyMap(), null, false)

        assertEquals(200, response.code)
        assertEquals(listOf(0L, 1L), lane.sent)
        assertEquals(listOf(0L to true, 1L to false), lane.outcomes)
        assertTrue(logs.any { it.startsWith("slock_http_execute_retry_fresh_session lane=visible_idempotent") }, logs.joinToString("\n"))
    }

    @Test
    fun aPostIsNeverResentOnTheFreshConnections() = runBlocking {
        val lane = RecyclingLane(recycleOnTimeout = true)
        val response =
            executorOn(lane, mutableListOf()).execute(RaftRequestPriority.Visible, "https://api.raft.test/api/messages", "POST", emptyMap(), "{}", true)

        assertEquals(0, response.code)
        assertEquals(listOf(0L), lane.sent)
        assertEquals(1L, lane.generation, "the lane is still replaced for the next calls")
    }

    /** Stands in for iOS NSURLErrorNetworkConnectionLost (-1005) in common tests. */
    private class ConnectionLostException : Exception("The network connection was lost.")

    /**
     * A lane like iOS's (#proj-mobile:#602): generation 0 fails with [gen0Failure] (null: answers),
     * later generations answer 200; a lost connection replaces the lane, as the Darwin lane does.
     */
    private class LostConnectionLane(
        private val gen0Failure: (() -> Throwable)?,
        /** Generation 0 refuses every call before it reaches the engine (nothing is sent), after the lane was replaced. */
        private val gen0RefusalBeforeSend: (() -> Throwable)? = null,
        /** Generation 0 fails every call after the engine has sent it (the answer is lost on the way back). */
        private val gen0FailureAfterSend: (() -> Throwable)? = null,
    ) : RaftKtorClientProvider {
        var generation = 0L
        val sent = mutableListOf<Long>()
        val connectionLost = mutableListOf<Long>()
        var onSend: (Long) -> Unit = {}
        private val clients = mutableMapOf<Long, HttpClient>()

        override fun client(priority: RaftRequestPriority, kind: RaftKtorCallKind): HttpClient {
            val gen = generation
            return clients.getOrPut(gen) {
                HttpClient(
                    MockEngine {
                        sent += gen
                        onSend(gen)
                        val failure = if (gen == 0L) gen0Failure?.invoke() else null
                        if (failure != null) throw failure
                        respond("""{"ok":true}""", HttpStatusCode.OK)
                    }
                ) { configureRaftKtorClient() }.also { client ->
                    val refusal = gen0RefusalBeforeSend
                    if (gen == 0L && refusal != null) {
                        client.sendPipeline.intercept(HttpSendPipeline.Before) {
                            refreshConnections("test")
                            throw refusal()
                        }
                    }
                    val afterSend = gen0FailureAfterSend
                    if (gen == 0L && afterSend != null) {
                        client.sendPipeline.intercept(HttpSendPipeline.Before) {
                            proceed()
                            throw afterSend()
                        }
                    }
                }
            }
        }

        override fun generation(priority: RaftRequestPriority): Long = generation

        override fun isConnectionLost(error: Throwable): Boolean {
            var current: Throwable? = error
            while (current != null) {
                if (current is ConnectionLostException) return true
                current = current.cause.takeIf { it !== current }
            }
            return false
        }

        override fun recordConnectionLost(priority: RaftRequestPriority, generation: Long) {
            connectionLost += generation
            if (generation == this.generation) this.generation += 1
        }

        override fun refreshConnections(reason: String) {
            generation += 1
        }
    }

    @Test
    fun aGetWhoseConnectionWasLostRunsOnceMoreOnAFreshConnection() = runBlocking {
        val lane = LostConnectionLane(gen0Failure = { ConnectionLostException() })
        val logs = mutableListOf<String>()

        val response = executorOn(lane, logs).execute(RaftRequestPriority.Background, "https://api.raft.test/api/sync/changes", "GET", emptyMap(), null, false)

        assertEquals(200, response.code)
        assertEquals(listOf(0L, 1L), lane.sent)
        assertEquals(listOf(0L), lane.connectionLost)
        assertTrue(logs.any { it.startsWith("slock_http_execute_retry_connection_lost lane=background_idempotent") }, logs.joinToString("\n"))
    }

    @Test
    fun aGetWhoseConnectionWasLostKeepsItsPerAttemptBudget() = runBlocking {
        val lane = LostConnectionLane(gen0Failure = { ConnectionLostException() })
        val logs = mutableListOf<String>()

        // Less budget than a second attempt needs: the first failure stands.
        val response =
            executorOn(lane, logs).executeWithTotalTimeout(
                RaftRequestPriority.Background,
                "https://api.raft.test/api/sync/changes",
                "GET",
                emptyMap(),
                null,
                false,
                totalTimeoutMillis = RAFT_KTOR_CONNECTION_LOST_RETRY_MIN_BUDGET_MILLIS - 1L,
            )

        assertEquals(0, response.code)
        assertEquals(listOf(0L), lane.sent)
        assertFalse(logs.any { "retry_connection_lost" in it }, logs.joinToString("\n"))
    }

    @Test
    fun aPostWhoseConnectionWasLostIsNeverResent() = runBlocking {
        val lane = LostConnectionLane(gen0Failure = { ConnectionLostException() })

        val response = executorOn(lane, mutableListOf()).execute(RaftRequestPriority.Visible, "https://api.raft.test/api/messages", "POST", emptyMap(), "{}", true)

        assertEquals(0, response.code)
        assertEquals(listOf(0L), lane.sent)
        assertTrue(lane.connectionLost.isEmpty())
    }

    @Test
    fun aCallRefusedByAClientTheLaneJustClosedRunsOnTheCurrentClient() = runBlocking {
        // The lane is replaced between handing out its client and the call starting on it: the closed
        // engine refuses the call before it is sent, so it runs once on the current client, POST included.
        for (method in listOf("POST", "GET")) {
            val lane = LostConnectionLane(gen0Failure = null, gen0RefusalBeforeSend = { ClientEngineClosedException() })
            val logs = mutableListOf<String>()

            val response =
                executorOn(lane, logs).execute(RaftRequestPriority.Visible, "https://api.raft.test/api/messages", method, emptyMap(), if (method == "POST") "{}" else null, method == "POST")

            assertEquals(200, response.code, method)
            assertEquals(listOf(1L), lane.sent, "sent once, on the current client: $method")
            assertTrue(logs.any { it.startsWith("slock_http_execute_retry_superseded_session") }, logs.joinToString("\n"))
        }
    }

    @Test
    fun aGetRefusedWithACancellationByAClosedClientRunsOnTheCurrentClient() = runBlocking {
        val lane = LostConnectionLane(gen0Failure = null, gen0RefusalBeforeSend = { CancellationException("Darwin session is closed") })
        val logs = mutableListOf<String>()

        val response = executorOn(lane, logs).execute(RaftRequestPriority.Visible, "https://api.raft.test/api/channels", "GET", emptyMap(), null, false)

        assertEquals(200, response.code)
        assertEquals(listOf(1L), lane.sent)
    }

    @Test
    fun aPostThatReachedTheEngineIsNeverRunAgainWhenItsLaneIsReplaced() = runBlocking {
        // Review of #6658: a POST on the wire when the lane is replaced fails with a CancellationException
        // ("Darwin session is closed"); nothing proves it was not sent, so it must not be posted twice.
        for (failure in listOf<() -> Throwable>({ CancellationException("Darwin session is closed") }, { IllegalStateException("closed") })) {
            val lane = LostConnectionLane(gen0Failure = null, gen0FailureAfterSend = failure)
            lane.onSend = { gen -> if (gen == 0L) lane.refreshConnections("foreground_after_background") }
            val logs = mutableListOf<String>()

            val response = withTimeout(10_000) {
                executorOn(lane, logs).execute(RaftRequestPriority.Visible, "https://api.raft.test/api/messages", "POST", emptyMap(), "{}", true)
            }

            // Answered as a transport failure at once, not left waiting out the call's budget.
            assertEquals(0, response.code)
            assertEquals(listOf(0L), lane.sent, "sent once, never re-run")
            assertFalse(logs.any { "_retry_" in it }, logs.joinToString("\n"))
        }
    }

    @Test
    fun aPostRefusedWithOnlyACancellationIsNotRunAgain() = runBlocking {
        // A CancellationException without ClientEngineClosedException does not prove the POST was not sent.
        val lane = LostConnectionLane(gen0Failure = null, gen0RefusalBeforeSend = { CancellationException("Darwin session is closed") })
        val logs = mutableListOf<String>()

        val response = withTimeout(10_000) {
            executorOn(lane, logs).execute(RaftRequestPriority.Visible, "https://api.raft.test/api/messages", "POST", emptyMap(), "{}", true)
        }

        assertEquals(0, response.code)
        assertTrue(lane.sent.isEmpty(), "${lane.sent}")
        assertFalse(logs.any { "_retry_superseded_session" in it }, logs.joinToString("\n"))
    }

    @Test
    fun aCallInFlightWhenTheLaneIsRefreshedFinishesOnItsOwnConnection() = runBlocking {
        // #proj-mobile:#602: a foreground refresh replaces the pool for new calls only; the call already
        // running keeps its answer (no cancellation, no re-run).
        val lane = LostConnectionLane(gen0Failure = null)
        lane.onSend = { gen -> if (gen == 0L) lane.refreshConnections("foreground_after_background") }
        val logs = mutableListOf<String>()

        val response = executorOn(lane, logs).execute(RaftRequestPriority.Background, "https://api.raft.test/api/sync/changes", "GET", emptyMap(), null, false)

        assertEquals(200, response.code)
        assertEquals(listOf(0L), lane.sent)
        assertFalse(logs.any { "_retry_" in it }, logs.joinToString("\n"))
    }

    @Test
    fun aRequestTimeoutOfACallWhoseBudgetIsItsSocketTimeoutCountsAsAStalledConnection() = runBlocking {
        val outcomes = mutableListOf<Pair<Long, Boolean>>()
        val client = HttpClient(MockEngine { throw HttpRequestTimeoutException("https://api.raft.test/api/sync/changes", 5_000L) }) { configureRaftKtorClient() }
        val lane =
            object : RaftKtorClientProvider {
                override fun client(priority: RaftRequestPriority, kind: RaftKtorCallKind): HttpClient = client

                override fun recordOutcome(priority: RaftRequestPriority, generation: Long, timedOut: Boolean) {
                    outcomes += generation to timedOut
                }
            }

        executorOn(lane, mutableListOf()).executeWithTotalTimeout(
            RaftRequestPriority.Background,
            "https://api.raft.test/api/sync/changes",
            "GET",
            emptyMap(),
            null,
            false,
            totalTimeoutMillis = 5_000L,
        )
        // An ordinary call (30 s budget, 20 s idle timeout): its request timeout says nothing about the connection.
        executorOn(lane, mutableListOf()).execute(RaftRequestPriority.Background, "https://api.raft.test/api/channels", "GET", emptyMap(), null, false)

        assertEquals(listOf(0L to true, 0L to false), outcomes)
    }

    @Test
    fun failedResponseTraceIdIsLoggedAndRecordedForTheErrorShownNext() = runBlocking {
        val traceId = "4bf92f3577b34da6a3ce929d0e0e4736"
        for ((status, recorded) in listOf(HttpStatusCode.InternalServerError to traceId, HttpStatusCode.Unauthorized to null, HttpStatusCode.OK to null)) {
            val traceIds = RaftRecentFailedTraceId()
            val harness =
                Harness(failedTraceIds = traceIds) {
                    respond("""{"error":"boom"}""", status, headersOf("x-trace-id", traceId.uppercase()))
                }

            val response =
                harness.executor.execute(
                    priority = RaftRequestPriority.Visible,
                    url = "https://api.raft.test/api/messages/context",
                    method = "GET",
                    headers = emptyMap(),
                    bodyText = null,
                    jsonBody = false
                )

            assertEquals(status.value, response.code)
            assertEquals(recorded, traceIds.recent(), "recorded trace id for $status")
            val finish = harness.logs.single { it.startsWith("slock_http_execute_finish") }
            assertTrue("traceId=$traceId" in finish, finish)
        }
    }

    @Test
    fun failureTraceHookCapturesHttpAndEdgeFailuresAndSkipsSuccessAndCancellation() = runBlocking {
        class RecordedFailure(
            val method: String,
            val url: String,
            val sentTraceId: String?,
            val statusCode: Int,
            val errorBodyText: String?,
            val redactSensitive: Boolean,
        )
        val recorded = mutableListOf<RecordedFailure>()
        val traceparent = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"
        val reachedCancel = CompletableDeferred<Unit>()
        val harness =
            Harness(
                recordHttpFailureTrace = { method, url, _, sentTraceId, code, errorBody, _, _, redact, _ ->
                    recorded += RecordedFailure(method, url, sentTraceId, code, errorBody, redact)
                },
            ) { request ->
                when {
                    request.url.encodedPath.endsWith("/ok") -> respond("""{"ok":true}""", HttpStatusCode.OK)
                    request.url.encodedPath.endsWith("/edge") ->
                        respond("<html>blocked</html>", HttpStatusCode.Forbidden, headersOf(HttpHeaders.ContentType, "text/html"))
                    request.url.encodedPath.endsWith("/hang") -> {
                        reachedCancel.complete(Unit)
                        awaitCancellation()
                    }
                    else -> respond("""{"error":"boom"}""", HttpStatusCode.InternalServerError)
                }
            }

        harness.executor.execute(RaftRequestPriority.Visible, "https://api.raft.test/api/ok", "GET", emptyMap(), null, false)
        harness.executor.execute(
            RaftRequestPriority.Visible,
            "https://api.raft.test/api/edge",
            "GET",
            mapOf("traceparent" to traceparent),
            null,
            false,
        )
        harness.executor.executeBytes(
            RaftRequestPriority.Foreground,
            "https://bucket.r2.test/obj/key?X-Amz-Signature=abc",
            "PUT",
            emptyMap(),
            ByteArray(4),
        )
        val cancelled = async {
            harness.executor.execute(RaftRequestPriority.Visible, "https://api.raft.test/api/hang", "GET", emptyMap(), null, false)
        }
        withTimeout(10_000) { reachedCancel.await() }
        cancelled.cancel()
        assertFailsWith<CancellationException> { cancelled.await() }

        assertEquals(2, recorded.size)
        assertEquals("GET", recorded[0].method)
        assertEquals("0af7651916cd43dd8448eb211c80319c", recorded[0].sentTraceId)
        assertEquals(403, recorded[0].statusCode)
        assertEquals("""{"error":"edge_blocked"}""", recorded[0].errorBodyText)
        assertFalse(recorded[0].redactSensitive)

        assertEquals("PUT", recorded[1].method)
        assertEquals(500, recorded[1].statusCode)
        assertTrue(recorded[1].redactSensitive)
    }

    @Test
    fun alreadyCancelledCoroutineFailsFastWithoutLoggingOrRecordingPhantomTimeoutSpan() = runBlocking {
        val recorded = mutableListOf<String>()
        val harness =
            Harness(
                recordHttpFailureTrace = { method, url, _, _, statusCode, _, _, durationMs, _, _ ->
                    recorded += "$method $url status=$statusCode durationMs=$durationMs"
                },
            ) {
                respond("should_not_run", HttpStatusCode.OK)
            }

        var secondAttemptError: Throwable? = null
        withTimeoutOrNull(25L) {
            try {
                delay(1_000L)
            } finally {
                secondAttemptError =
                    runCatching {
                        harness.executor.execute(
                            RaftRequestPriority.Foreground,
                            "https://api.raft.test/api/servers/order",
                            "GET",
                            emptyMap(),
                            null,
                            false,
                        )
                    }.exceptionOrNull()
            }
        }

        assertTrue(
            secondAttemptError is TimeoutCancellationException,
            "Expected immediate TimeoutCancellationException on already-timed-out coroutine, got $secondAttemptError",
        )
        assertTrue(harness.requests.isEmpty(), "HTTP engine must not be invoked on an already-cancelled coroutine")
        assertTrue(harness.logs.isEmpty(), "No fake _start/_finish log should be written when already cancelled")
        assertTrue(recorded.isEmpty(), "No phantom 0ms timeout span should be recorded when already cancelled")
    }

    @Test
    fun timeoutAcrossBackgroundAndOsSleepReportsLifecycleContextToTraceAndLogs() = runBlocking {
        val coordinator = RaftNetworkRequestLifetimeCoordinator(nowMillis = { 10_000L })
        coordinator.onProcessVisibilityChanged(foreground = true)
        var currentClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 10_000L, boottimeMs = 50_000L)
        val reachedEngine = CompletableDeferred<Unit>()
        val releaseTimeout = CompletableDeferred<Unit>()
        val capturedContexts = mutableListOf<MobileHttpRequestLifecycleContext?>()
        val harness =
            Harness(
                coordinator = coordinator,
                deviceClockSnapshot = { currentClock },
                recordHttpFailureTrace = { _, _, _, _, _, _, _, _, _, lifecycleContext ->
                    capturedContexts += lifecycleContext
                },
            ) {
                reachedEngine.complete(Unit)
                releaseTimeout.await()
                throw HttpRequestTimeoutException("https://api.raft.test/api/messages", 30_000L)
            }

        val pending =
            async {
                harness.executor.execute(
                    priority = RaftRequestPriority.Foreground,
                    url = "https://api.raft.test/api/messages",
                    method = "POST",
                    headers = mapOf(HEADER_SERVER_ID to "srv-1"),
                    bodyText = """{"text":"hi"}""",
                    jsonBody = true,
                )
            }
        withTimeout(10_000) { reachedEngine.await() }
        coordinator.onProcessVisibilityChanged(foreground = false)
        currentClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 12_000L, boottimeMs = 3_812_000L)
        coordinator.onProcessVisibilityChanged(foreground = true)
        releaseTimeout.complete(Unit)

        val response = withTimeout(10_000) { pending.await() }
        assertEquals(0, response.code)
        val recorded = capturedContexts.single()
        assertEquals(
            MobileHttpRequestLifecycleContext(
                appStateAtStart = MobileHttpAppState.Foreground,
                appStateAtEnd = MobileHttpAppState.Foreground,
                backgroundedDuringRequest = true,
                osSleepMs = 3_760_000L,
            ),
            recorded,
        )
        assertTrue(
            harness.logs.any {
                it.startsWith("slock_http_execute_finish") &&
                    "appStateStart=foreground appStateEnd=foreground bgDuringReq=true osSleepMs=3760000" in it
            },
            harness.logs.joinToString("\n"),
        )
    }

    @Test
    fun callerTimeoutAcrossBackgroundAndOsSleepReportsLifecycleContext() = runBlocking {
        val coordinator = RaftNetworkRequestLifetimeCoordinator(nowMillis = { 10_000L })
        coordinator.onProcessVisibilityChanged(foreground = true)
        var currentClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 1_000L, boottimeMs = 5_000L)
        val reachedEngine = CompletableDeferred<Unit>()
        val capturedContexts = mutableListOf<MobileHttpRequestLifecycleContext?>()
        val harness =
            Harness(
                coordinator = coordinator,
                deviceClockSnapshot = { currentClock },
                recordHttpFailureTrace = { _, _, _, _, _, _, _, _, _, lifecycleContext ->
                    capturedContexts += lifecycleContext
                },
            ) {
                reachedEngine.complete(Unit)
                awaitCancellation()
            }

        val call =
            async {
                harness.executor.execute(
                    priority = RaftRequestPriority.Foreground,
                    url = "https://api.raft.test/api/messages",
                    method = "POST",
                    headers = mapOf(HEADER_SERVER_ID to "srv-1"),
                    bodyText = """{"text":"hi"}""",
                    jsonBody = true,
                )
            }
        withTimeout(10_000) { reachedEngine.await() }
        coordinator.onProcessVisibilityChanged(foreground = false)
        currentClock = RaftDeviceMonotonicClockSnapshot(uptimeMs = 1_100L, boottimeMs = 605_100L)
        val timeoutCause =
            runCatching { withTimeout(1L) { awaitCancellation() } }.exceptionOrNull()
                as TimeoutCancellationException
        call.cancel(timeoutCause)

        assertFailsWith<TimeoutCancellationException> { call.await() }
        val recorded = capturedContexts.single()
        assertEquals(
            MobileHttpRequestLifecycleContext(
                appStateAtStart = MobileHttpAppState.Foreground,
                appStateAtEnd = MobileHttpAppState.Background,
                backgroundedDuringRequest = true,
                osSleepMs = 600_000L,
            ),
            recorded,
        )
        assertTrue(
            harness.logs.any {
                it.startsWith("slock_http_execute_finish") &&
                    "detail=caller_timeout" in it &&
                    "appStateStart=foreground appStateEnd=background bgDuringReq=true osSleepMs=600000" in it
            },
            harness.logs.joinToString("\n"),
        )
    }

    @Test
    fun deferralHolds401TraceUntilFlushedOrDiscardedWithoutAffectingOtherStatusCodes() = runBlocking {
        val recorded = mutableListOf<Pair<String, Int>>()
        val harness =
            Harness(
                recordHttpFailureTrace = { _, url, _, _, statusCode, _, _, _, _, _ ->
                    recorded += url to statusCode
                },
            ) { request ->
                if (request.url.encodedPath.endsWith("/500")) {
                    respond("""{"error":"boom"}""", HttpStatusCode.InternalServerError)
                } else {
                    respond("""{"error":"unauthorized"}""", HttpStatusCode.Unauthorized)
                }
            }

        // Deferred 401 discarded -> never recorded; non-401 (500) under the same context records immediately.
        val discarded = MobileHttp401FailureDeferral()
        withContext(discarded) {
            harness.executor.execute(RaftRequestPriority.Visible, "https://api.raft.test/api/discarded", "GET", emptyMap(), null, false)
            harness.executor.execute(RaftRequestPriority.Visible, "https://api.raft.test/api/500", "GET", emptyMap(), null, false)
        }
        assertEquals(listOf("https://api.raft.test/api/500" to 500), recorded)
        discarded.discard()
        assertEquals(listOf("https://api.raft.test/api/500" to 500), recorded)

        // Deferred 401 flushed -> recorded exactly once.
        val flushed = MobileHttp401FailureDeferral()
        withContext(flushed) {
            harness.executor.execute(RaftRequestPriority.Visible, "https://api.raft.test/api/flushed", "GET", emptyMap(), null, false)
        }
        assertEquals(listOf("https://api.raft.test/api/500" to 500), recorded)
        flushed.flush()
        flushed.flush()
        assertEquals(
            listOf(
                "https://api.raft.test/api/500" to 500,
                "https://api.raft.test/api/flushed" to 401,
            ),
            recorded,
        )
    }

    @Test
    fun executorNotifiesClientProviderOnNonCancelledTransportResetOnly() = runBlocking {
        val resets = mutableListOf<Pair<RaftRequestPriority, String>>()
        val client =
            HttpClient(
                MockEngine { request ->
                    if (request.url.encodedPath.endsWith("/cancel")) {
                        throw CancellationException("caller_cancelled")
                    }
                    throw IllegalStateException("StreamResetException: stream was reset: PROTOCOL_ERROR")
                }
            ) { configureRaftKtorClient() }
        val provider =
            object : RaftKtorClientProvider {
                override fun client(priority: RaftRequestPriority, kind: RaftKtorCallKind): HttpClient = client

                override fun recordTransportReset(priority: RaftRequestPriority, generation: Long, error: Throwable) {
                    resets += priority to error.message.orEmpty()
                }
            }
        val executor =
            KtorRaftHttpExecutor(
                clients = provider,
                requestLifetimeCoordinator = RaftNetworkRequestLifetimeCoordinator(),
                engineLabel = "ktor_test",
                uploadProgress = BodyWriterUploadProgressTracker,
            )

        val resetResponse =
            executor.execute(RaftRequestPriority.Foreground, "https://api.raft.test/api/actions/m1/close", "POST", emptyMap(), null, false)
        assertEquals(0, resetResponse.code)
        assertEquals(1, resets.size)
        assertEquals(RaftRequestPriority.Foreground, resets.single().first)

        val cancelResponse =
            executor.execute(RaftRequestPriority.Foreground, "https://api.raft.test/api/cancel", "POST", emptyMap(), null, false)
        assertEquals(0, cancelResponse.code)
        assertEquals(1, resets.size, "cancelled request must not trigger transport reset pool eviction")
    }

    @Test
    fun executeIdempotentRoutesWritesToIdempotentLaneRetriesOnConnectionLostAndKeepsMutationLifecycle() = runBlocking {
        // First-principles transport idempotency (Hands 4d56f4cf): server-verified idempotent POST/DELETE
        // writes run on RaftKtorCallKind.Idempotent (enabling platform connection-lost & fresh-session
        // retries on Android OkHttp and iOS Darwin) while keeping ProcessMutation lifecycle semantics
        // so backgrounding the app never retires an in-flight write like a GET screen read.
        val lane = LostConnectionLane(gen0Failure = { ConnectionLostException() })
        val kinds = mutableListOf<RaftKtorCallKind>()
        val trackingLane =
            object : RaftKtorClientProvider {
                override fun client(priority: RaftRequestPriority, kind: RaftKtorCallKind): HttpClient {
                    kinds += kind
                    return lane.client(priority, kind)
                }

                override fun generation(priority: RaftRequestPriority): Long = lane.generation(priority)

                override fun isConnectionLost(error: Throwable): Boolean = lane.isConnectionLost(error)

                override fun recordConnectionLost(priority: RaftRequestPriority, generation: Long) =
                    lane.recordConnectionLost(priority, generation)

                override fun recordOutcome(priority: RaftRequestPriority, generation: Long, timedOut: Boolean) =
                    lane.recordOutcome(priority, generation, timedOut)
            }
        val logs = mutableListOf<String>()
        val executor = executorOn(trackingLane, logs)

        val response =
            executor.executeIdempotent(
                priority = RaftRequestPriority.Foreground,
                url = "https://api.raft.test/api/actions/m1/close",
                method = "POST",
                headers = emptyMap(),
                bodyText = null,
                jsonBody = false,
            )
        assertEquals(200, response.code)
        assertEquals(listOf(0L, 1L), lane.sent, "idempotent POST must retry once on fresh generation after lost connection")
        assertEquals(listOf(RaftKtorCallKind.Idempotent, RaftKtorCallKind.Idempotent), kinds)

        // Plain non-idempotent POST stays on NonIdempotent and never retries on connection loss.
        val nonIdempotentLane = LostConnectionLane(gen0Failure = { ConnectionLostException() })
        val nonIdempotentResponse =
            executorOn(nonIdempotentLane, mutableListOf()).execute(
                priority = RaftRequestPriority.Foreground,
                url = "https://api.raft.test/api/non-idempotent",
                method = "POST",
                headers = emptyMap(),
                bodyText = "{}",
                jsonBody = true,
            )
        assertEquals(0, nonIdempotentResponse.code)
        assertEquals(listOf(0L), nonIdempotentLane.sent, "non-idempotent POST must never auto-retry")

        // Process visibility background edge retires GET screen reads, but NEVER retires executeIdempotent POST writes.
        val coordinator = RaftNetworkRequestLifetimeCoordinator()
        val requestStarted = CompletableDeferred<Unit>()
        val releaseRequest = CompletableDeferred<Unit>()
        val harness =
            Harness(coordinator = coordinator) {
                requestStarted.complete(Unit)
                releaseRequest.await()
                respond("""{"ok":true}""", HttpStatusCode.OK)
            }
        val inFlight =
            async {
                harness.executor.executeIdempotent(
                    priority = RaftRequestPriority.Foreground,
                    url = "https://api.raft.test/api/actions/m1/close",
                    method = "POST",
                    headers = emptyMap(),
                    bodyText = null,
                    jsonBody = false,
                )
            }
        requestStarted.await()
        coordinator.onProcessVisibilityChanged(foreground = false)
        releaseRequest.complete(Unit)
        val completed = inFlight.await()
        assertEquals(200, completed.code, "idempotent POST write must keep ProcessMutation lifecycle across background edge")
        assertEquals(listOf(RaftRequestPriority.Foreground to RaftKtorCallKind.Idempotent), harness.lanes)
    }

    @Test
    fun retryTransportResetAttributesPreAttemptGenerationNotNewerPostRotationGeneration() = runBlocking {
        // When a retry on generation 1 hits a transport reset after another request already rotated
        // the pool to generation 2 while the retry was in flight, recordTransportReset must receive
        // generation 1 (the pre-attempt generation), never generation 2.
        var currentGeneration = 0L
        val resetGenerations = mutableListOf<Long>()
        val gen0Client =
            HttpClient(MockEngine { throw ConnectionLostException() }) { configureRaftKtorClient() }
        val gen1Client =
            HttpClient(
                MockEngine {
                    // Simulate another call rotating generation 1 -> 2 while this retry is in flight.
                    currentGeneration = 2L
                    throw IllegalStateException("h2_reset_on_gen1")
                },
            ) { configureRaftKtorClient() }
        val provider =
            object : RaftKtorClientProvider {
                override fun client(priority: RaftRequestPriority, kind: RaftKtorCallKind): HttpClient =
                    if (currentGeneration == 0L) gen0Client else gen1Client

                override fun generation(priority: RaftRequestPriority): Long = currentGeneration

                override fun isConnectionLost(error: Throwable): Boolean = error is ConnectionLostException

                override fun recordConnectionLost(priority: RaftRequestPriority, generation: Long) {
                    if (generation == currentGeneration) currentGeneration = 1L
                }

                override fun recordTransportReset(priority: RaftRequestPriority, generation: Long, error: Throwable) {
                    resetGenerations += generation
                }
            }

        val response =
            executorOn(provider, mutableListOf()).executeIdempotent(
                priority = RaftRequestPriority.Foreground,
                url = "https://api.raft.test/api/actions/m1/close",
                method = "POST",
                headers = emptyMap(),
                bodyText = null,
                jsonBody = false,
            )

        assertEquals(0, response.code)
        assertEquals(listOf(0L, 1L), resetGenerations, "retry reset must report pre-attempt gen 1, not rotated gen 2")
    }

    private class Harness(
        coordinator: RaftNetworkRequestLifetimeCoordinator = RaftNetworkRequestLifetimeCoordinator(),
        engineReportsProtocol: Boolean = true,
        failedTraceIds: RaftRecentFailedTraceId = RaftRecentFailedTraceId(),
        transportFacts: (requestId: String) -> String? = { null },
        deviceClockSnapshot: () -> RaftDeviceMonotonicClockSnapshot? = { null },
        recordHttpFailureTrace: (
            method: String,
            url: String,
            requestHeaders: Map<String, String>,
            sentTraceId: String?,
            statusCode: Int,
            errorBodyText: String?,
            transportDiagnostics: String?,
            durationMs: Long,
            redactSensitive: Boolean,
            lifecycleContext: MobileHttpRequestLifecycleContext?,
        ) -> Unit = { _, _, _, _, _, _, _, _, _, _ -> },
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
    ) {
        val requests = mutableListOf<HttpRequestData>()
        val lanes = mutableListOf<Pair<RaftRequestPriority, RaftKtorCallKind>>()
        val logs = mutableListOf<String>()
        private val client =
            HttpClient(
                MockEngine { request ->
                    requests += request
                    handler(request)
                }
            ) { configureRaftKtorClient() }
        val executor =
            KtorRaftHttpExecutor(
                warningLogger = { logs += it },
                clients = RaftKtorClientProvider { priority, kind ->
                    lanes += priority to kind
                    client
                },
                requestLifetimeCoordinator = coordinator,
                transportFacts = transportFacts,
                engineLabel = "ktor_test",
                engineReportsProtocol = engineReportsProtocol,
                // MockEngine consumes the body itself: count at the body writer here.
                uploadProgress = BodyWriterUploadProgressTracker,
                failedTraceIds = failedTraceIds,
                recordHttpFailureTrace = recordHttpFailureTrace,
                deviceClockSnapshot = deviceClockSnapshot,
            )
    }
}

/** Platform exception types (java.net / NSURLError) and the kind each must map to. */
internal expect fun platformFailureCases(): List<Pair<Throwable, String>>
