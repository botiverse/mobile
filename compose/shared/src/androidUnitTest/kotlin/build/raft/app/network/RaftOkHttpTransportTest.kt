package build.raft.app.network

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.get
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.SocketEffect
import okhttp3.Dns
import okhttp3.OkHttpClient
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The OkHttp side of the Ktor transport: config, lanes, idempotent-only retry, real error mapping. */
class RaftOkHttpTransportTest {
    private val server = MockWebServer()
    private val debugLogs = java.util.Collections.synchronizedList(mutableListOf<String>())

    @BeforeTest
    fun startServer() {
        server.start()
    }

    @AfterTest
    fun stopServer() {
        runCatching { server.close() }
    }

    @Test
    fun staleConnectionIsRetriedForGetButNeverForPost() = runBlocking {
        val executor = executorAgainst(twoRoutes = true)
        server.enqueue(MockResponse.Builder().body("seed connection pool").build())
        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().body("retry success").build())

        assertEquals("seed connection pool", executor.get("/seed").bodyText)
        val get = executor.get("/read")
        assertEquals(200, get.code, get.transportDiagnostics)
        assertEquals("retry success", get.bodyText)
        assertEquals(3, server.requestCount)

        server.enqueue(MockResponse.Builder().onResponseStart(SocketEffect.CloseSocket()).build())
        server.enqueue(MockResponse.Builder().body("must not be reached").build())
        val post =
            executor.execute(RaftRequestPriority.Foreground, server.url("/write").toString(), "POST", emptyMap(), "{}", true)
        assertEquals(0, post.code, "count=${server.requestCount} body=${post.bodyText} diag=${post.transportDiagnostics} logs=$debugLogs")
        assertEquals(4, server.requestCount, "POST was re-sent")
    }

    @Test
    fun realOkHttpFailuresMapToConnectTlsDnsAndTimeout() = runBlocking {
        val executor = executorAgainst(twoRoutes = false)

        // A peer that answers the TLS ClientHello with plain text.
        val plain = java.net.ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val plainServer = Thread {
            runCatching { plain.accept().use { socket -> socket.getOutputStream().write("HTTP/1.1 400 Bad\r\n\r\n".toByteArray()) } }
        }.apply { start() }
        val tls = executor.execute(RaftRequestPriority.Visible, "https://127.0.0.1:${plain.localPort}/", "GET", emptyMap(), null, false)
        plainServer.join(5_000)
        plain.close()
        assertTrue("kind=TLS " in tls.transportDiagnostics.orEmpty(), tls.transportDiagnostics)

        val dns = executorAgainst(twoRoutes = false, dns = { host -> throw java.net.UnknownHostException(host) })
            .get("/dns")
        assertTrue("kind=DNS " in dns.transportDiagnostics.orEmpty(), dns.transportDiagnostics)

        val refusedUrl = server.url("/refused").toString()
        server.close()
        val refused = executor.execute(RaftRequestPriority.Visible, refusedUrl, "GET", emptyMap(), null, false)
        assertTrue("kind=CONNECT " in refused.transportDiagnostics.orEmpty(), refused.transportDiagnostics)
    }

    /**
     * Hands ae47bba1: on Ktor 2.3.7 streamed upload bodies went through ktor-io's blocking adapter and
     * died with NoSuchMethodError on coroutines 1.11. These run the real Ktor 3 OkHttp engine end to end.
     */
    @Test
    fun presignedFilePutSendsExactlyTheSignedHeadersAndAFixedLength() = runBlocking {
        val executor = uploadExecutor()
        val fileBytes = ByteArray(200 * 1024) { (it % 253).toByte() }
        server.enqueue(MockResponse.Builder().code(200).body("<etag/>").build())
        val progress = mutableListOf<RaftWireTransferProgress>()

        val response =
            executor.executeFile(
                priority = RaftRequestPriority.Foreground,
                url = server.url("/bucket/obj%2Fkey.jpg?X-Amz-Signature=ab%2Bcd&X-Amz-Expires=600").toString(),
                method = "PUT",
                headers = mapOf("Content-Type" to "image/jpeg"),
                body =
                    RaftHttpFileBody(
                        path = "content://photo",
                        contentType = "image/jpeg",
                        contentLength = fileBytes.size.toLong(),
                        openStream = {
                            build.raft.app.data.boundedPlatformFileNetworkStream(fileBytes.size.toLong(), ArrayChunkSource(fileBytes))
                        }
                    ),
                onUploadProgress = { progress += it },
            )

        assertEquals(200, response.code, response.transportDiagnostics)
        val recorded = server.takeRequest()
        assertEquals("PUT", recorded.method)
        assertEquals("/bucket/obj%2Fkey.jpg?X-Amz-Signature=ab%2Bcd&X-Amz-Expires=600", recorded.target)
        assertEquals(fileBytes.size.toString(), recorded.headers["Content-Length"])
        assertEquals(null, recorded.headers["Transfer-Encoding"])
        assertEquals("image/jpeg", recorded.headers["Content-Type"])
        assertEquals(null, recorded.headers["Authorization"])
        // Nothing beyond what OkHttp / Ktor always send (Accept */*, Accept-Encoding, User-Agent, Connection)
        // and the request id: no Authorization or other header that would break a SigV4 signature, and
        // no traceparent to the storage host (the web's direct PUT sends none).
        assertEquals(
            setOf(
                "content-length", "content-type", "host", "connection", "accept", "accept-encoding", "user-agent",
                "x-request-id",
            ),
            recorded.headers.names().map { it.lowercase() }.toSet()
        )
        assertTrue(recorded.body!!.toByteArray().contentEquals(fileBytes))
        assertEquals(RaftWireTransferProgress(fileBytes.size.toLong(), fileBytes.size.toLong()), progress.last())
    }

    /**
     * `slock.attachment.upload_finished`: the real OkHttp EventListener times the body's send and the
     * wait after its last byte, and the executor hands them up with the body size and the edge location.
     */
    @Test
    fun uploadsReportBodySendTimeResponseWaitSizeAndEdgeLocation() = runBlocking {
        val executor =
            KtorRaftHttpExecutor(
                clients = RaftOkHttpLanes(buildRaftBaseOkHttpClient()).ktorProvider(),
                requestLifetimeCoordinator = RaftNetworkRequestLifetimeCoordinator(),
                engineLabel = "ktor_okhttp",
            )
        val fileBytes = ByteArray(150 * 1024) { 9 }
        server.enqueue(
            MockResponse.Builder().code(200).addHeader("X-Amz-Cf-Pop", "NRT57-P2").body("""{"attachments":[{"id":"a1"}]}""").build()
        )
        server.enqueue(MockResponse.Builder().code(200).body("").build())

        val legacy =
            executor.executeMultipart(
                priority = RaftRequestPriority.Foreground,
                url = server.url("/api/attachments/upload").toString(),
                fields = mapOf("channelId" to "c1"),
                files = listOf(MultipartFile(name = "files", fileName = "85734.jpg", mimeType = "image/jpeg", bytes = fileBytes)),
                headers = mapOf("Authorization" to "Bearer access-1"),
            )
        val direct =
            executor.executeBytes(
                priority = RaftRequestPriority.Foreground,
                url = server.url("/bucket/obj?X-Amz-Signature=ab").toString(),
                method = "PUT",
                headers = mapOf("Content-Type" to "image/jpeg"),
                bodyBytes = fileBytes,
            )

        assertEquals(200, legacy.code, legacy.transportDiagnostics)
        assertEquals(200, direct.code, direct.transportDiagnostics)
        val post = server.takeRequest()
        val put = server.takeRequest()
        val legacyFacts = requireNotNull(legacy.uploadFacts) { "multipart upload facts" }
        // The file's bytes; the body on the wire is longer by the multipart framing.
        assertEquals(fileBytes.size.toLong(), legacyFacts.requestBytes)
        assertTrue(post.headers["Content-Length"]!!.toLong() > fileBytes.size.toLong())
        assertTrue(legacyFacts.requestBodyMs != null && legacyFacts.responseWaitMs != null, legacy.transportDiagnostics)
        // The first call opened the connection: DNS + TCP (+ TLS) is reported, and it is not a failure.
        assertTrue(legacyFacts.connectMs != null, legacy.transportDiagnostics)
        assertEquals(null, legacyFacts.failureKind)
        assertEquals(1, legacyFacts.sends)
        assertEquals("NRT57-P2", legacyFacts.edgePop)
        assertTrue(post.headers["traceparent"].orEmpty().startsWith("00-"))
        val directFacts = requireNotNull(direct.uploadFacts) { "presigned PUT facts" }
        assertEquals(fileBytes.size.toLong(), directFacts.requestBytes)
        assertTrue(directFacts.requestBodyMs != null && directFacts.responseWaitMs != null, direct.transportDiagnostics)
        assertEquals(null, directFacts.edgePop, "this answer did not pass CloudFront")
        assertEquals(null, put.headers["traceparent"])
    }

    /**
     * Hands e9baeedb: progress must follow bytes written to the connection, not to Ktor's body
     * channel. The server never reads the body, so once the socket buffers fill the upload stalls and
     * progress must stop well short of the total (it used to read 100% at once).
     */
    @Test
    fun uploadProgressFollowsTheConnectionNotTheBodyChannel() = runBlocking {
        server.enqueue(MockResponse.Builder().doNotReadRequestBody().onResponseStart(SocketEffect.Stall).build())
        val total = 16L * 1024L * 1024L
        val fileBytes = ByteArray(total.toInt())
        val progress = java.util.concurrent.CopyOnWriteArrayList<RaftWireTransferProgress>()
        // Loopback socket buffers can hold tens of MB; pin the client's send buffer so "the
        // connection stopped taking bytes" happens early, as on a real slow uplink.
        val smallSendBuffer =
            object : javax.net.SocketFactory() {
                private val delegate = javax.net.SocketFactory.getDefault()
                private fun tune(socket: java.net.Socket) = socket.apply { sendBufferSize = 64 * 1024 }
                override fun createSocket() = tune(delegate.createSocket())
                override fun createSocket(host: String, port: Int) = tune(delegate.createSocket(host, port))
                override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int) =
                    tune(delegate.createSocket(host, port, localHost, localPort))
                override fun createSocket(host: InetAddress, port: Int) = tune(delegate.createSocket(host, port))
                override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int) =
                    tune(delegate.createSocket(address, port, localAddress, localPort))
            }
        val executor = uploadExecutor { socketFactory(smallSendBuffer) }

        val upload =
            launch(kotlinx.coroutines.Dispatchers.IO) {
                executor.executeFile(
                    priority = RaftRequestPriority.Foreground,
                    url = server.url("/bucket/big.bin?sig=1").toString(),
                    method = "PUT",
                    headers = emptyMap(),
                    body =
                        RaftHttpFileBody(
                            path = "content://big",
                            contentType = "application/octet-stream",
                            contentLength = total,
                            openStream = {
                                build.raft.app.data.boundedPlatformFileNetworkStream(total, ArrayChunkSource(fileBytes))
                            }
                        ),
                    onUploadProgress = { progress += it },
                )
            }
        // Wait until the transfer has started and then stopped moving (socket buffers full).
        var last = -1L
        var stableSince = System.nanoTime()
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
        while (System.nanoTime() < deadline) {
            val now = progress.lastOrNull()?.bytesTransferred ?: -1L
            if (now != last) {
                last = now
                stableSince = System.nanoTime()
            } else if (now > 0 && System.nanoTime() - stableSince > TimeUnit.MILLISECONDS.toNanos(750)) {
                break
            }
            Thread.sleep(25)
        }
        upload.cancel()

        assertTrue(last > 0, "no progress reported")
        // Measured with this setup: ~0.2 MB at the connection vs ~2 MB when counted at the body
        // writer (Ktor's body channel and buffers), which is what made small photos jump to 100%.
        assertTrue(last < 1024L * 1024L, "progress ran ahead of the connection: $last of $total")
        assertTrue(progress.all { it.bytesTotal == total })
    }

    /**
     * WeChat connect (batch 3) carries the attempt's binding cookie by hand, since the app keeps no
     * cookies: on the real OkHttp lanes (Android and desktop), a caller's `Cookie` header must reach
     * the server unchanged (OkHttp's BridgeInterceptor only writes `Cookie` when a CookieJar returns
     * some; the lanes have none), the response's `Set-Cookie` must reach the caller, and neither
     * value may reach a log line.
     */
    @Test
    fun aCookieHeaderGoesOutUnchangedSetCookieComesBackAndNeitherIsLogged() = runBlocking {
        val executor = executorAgainst(twoRoutes = false)
        val cookie = "raft_wechat_bind_3fa1c2d4e5b6a798=Zx9-Qm3_vT8kLp2Ws4Rt6Yu0Io1Pa5Sd7Fg9Hj2Kl4"
        val setCookie = "raft_wechat_bind_0123456789abcdef=Sv1-secret_Value; Path=/api/x/attempts; Max-Age=300; HttpOnly; SameSite=Lax"
        server.enqueue(MockResponse.Builder().code(201).addHeader("Set-Cookie", setCookie).body("{}").build())

        val response =
            executor.execute(
                RaftRequestPriority.Visible,
                server.url("/api/x/attempts/a1/poll").toString(),
                "POST",
                mapOf("Cookie" to cookie, HEADER_AUTHORIZATION to "Bearer access-1"),
                "{}",
                true,
            )

        assertEquals(201, response.code, response.transportDiagnostics)
        assertEquals(cookie, server.takeRequest().headers["Cookie"])
        val received = response.responseHeaders.entries.filter { it.key.equals("set-cookie", ignoreCase = true) }.flatMap { it.value }
        assertEquals(listOf(setCookie), received)
        assertTrue(debugLogs.any { it.startsWith("slock_http_execute_start") && "Cookie=present" in it }, debugLogs.toString())
        for (line in debugLogs) {
            assertFalse("Zx9-Qm3_vT8kLp2Ws4Rt6Yu0Io1Pa5Sd7Fg9Hj2Kl4" in line, line)
            assertFalse("Sv1-secret_Value" in line, line)
        }
    }

    @Test
    fun okHttpPingIntervalPoolRotationPolicyAndOffThreadEviction() = runBlocking {
        // Hands 4d56f4cf: tightened 5 s HTTP/2 ping (10 s worst-case half-open detection vs 20 s),
        // shared RaftConnectionRecyclePolicy driving pool rotation on consecutive stalled timeouts,
        // HTTP/2 protocol resets, and foreground resume, off-thread idle eviction, and shared lane
        // dispatchers surviving Ktor engine close.
        val defaultBase = buildRaftBaseOkHttpClient(eventListenerFactory = null)
        assertEquals(5_000, defaultBase.pingIntervalMillis)

        val protocolError = okhttp3.internal.http2.StreamResetException(okhttp3.internal.http2.ErrorCode.PROTOCOL_ERROR)
        val internalError = okhttp3.internal.http2.StreamResetException(okhttp3.internal.http2.ErrorCode.INTERNAL_ERROR)
        val benignCancel = okhttp3.internal.http2.StreamResetException(okhttp3.internal.http2.ErrorCode.CANCEL)
        val shutdown = okhttp3.internal.http2.ConnectionShutdownException()

        assertTrue(isRaftOkHttpPoolResetFailure(protocolError))
        assertTrue(isRaftOkHttpPoolResetFailure(internalError))
        assertTrue(isRaftOkHttpPoolResetFailure(RuntimeException("wrapped", protocolError)))
        assertTrue(isRaftOkHttpPoolResetFailure(shutdown))
        assertFalse(isRaftOkHttpPoolResetFailure(benignCancel))
        assertFalse(isRaftOkHttpPoolResetFailure(java.net.SocketTimeoutException("timeout")))
        assertFalse(isRaftOkHttpPoolResetFailure(java.io.IOException("Canceled")))

        val callerThread = Thread.currentThread()
        val evictThreads = java.util.Collections.synchronizedList(mutableListOf<Thread>())
        val evictLatch = java.util.concurrent.CountDownLatch(3)
        val executor =
            java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "raft-okhttp-evict-test").apply { isDaemon = true }
            }
        val trackedDispatcher =
            object : kotlinx.coroutines.CoroutineDispatcher() {
                override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                    executor.execute {
                        evictThreads += Thread.currentThread()
                        try {
                            block.run()
                        } finally {
                            evictLatch.countDown()
                        }
                    }
                }
            }
        try {
            var fakeNowMs = 1_000L
            val lanes =
                RaftOkHttpLanes(
                    base = defaultBase,
                    nowMillis = { fakeNowMs },
                    evictDispatcher = trackedDispatcher,
                    policy = RaftConnectionRecyclePolicy(timeoutsToRecycle = 2, minIntervalMillis = 10_000L),
                )
            val provider = lanes.ktorProvider()
            val gen0Pool = lanes.okHttp(RaftRequestPriority.Foreground, RaftKtorCallKind.Idempotent).connectionPool
            val sharedDispatcher = lanes.okHttp(RaftRequestPriority.Foreground, RaftKtorCallKind.Idempotent).dispatcher
            // Instantiate a Ktor client on gen 0 so retiring exercises client.close() without killing sharedDispatcher.
            provider.client(RaftRequestPriority.Foreground, RaftKtorCallKind.Idempotent)

            // 1) Two consecutive stalled timeouts rotate generation 0 -> 1.
            assertEquals(0L, provider.generation(RaftRequestPriority.Foreground))
            provider.recordOutcome(RaftRequestPriority.Background, 0L, timedOut = true)
            assertEquals(0L, provider.generation(RaftRequestPriority.Foreground))
            provider.recordOutcome(RaftRequestPriority.Background, 0L, timedOut = true)
            assertEquals(1L, provider.generation(RaftRequestPriority.Foreground))
            val gen1Pool = lanes.okHttp(RaftRequestPriority.Foreground, RaftKtorCallKind.Idempotent).connectionPool
            assertTrue(gen1Pool !== gen0Pool, "pool rotation must allocate a fresh ConnectionPool")
            assertTrue(
                lanes.okHttp(RaftRequestPriority.Foreground, RaftKtorCallKind.Idempotent).dispatcher === sharedDispatcher,
                "lane Dispatcher concurrency budget must remain shared across pool rotations",
            )

            // 2) Benign CANCEL reset and reset inside cooldown window do not rotate; after cooldown, PROTOCOL_ERROR rotates 1 -> 2.
            provider.recordTransportReset(RaftRequestPriority.Foreground, 1L, benignCancel)
            assertEquals(1L, provider.generation(RaftRequestPriority.Foreground))
            fakeNowMs = 5_000L
            provider.recordTransportReset(RaftRequestPriority.Foreground, 1L, protocolError)
            assertEquals(1L, provider.generation(RaftRequestPriority.Foreground))
            fakeNowMs = 12_000L
            provider.recordTransportReset(RaftRequestPriority.Foreground, 1L, protocolError)
            assertEquals(2L, provider.generation(RaftRequestPriority.Foreground))

            // 3) Explicit refreshConnections bypasses cooldown (2 -> 3) and schedules idle eviction off caller thread.
            fakeNowMs = 12_500L
            provider.refreshConnections("foreground_resume")
            assertEquals(3L, provider.generation(RaftRequestPriority.Foreground))

            assertTrue(evictLatch.await(5, TimeUnit.SECONDS), "expected 3 off-thread pool evictions")
            assertEquals(3, evictThreads.size)
            assertTrue(
                evictThreads.all { it !== callerThread && it.name == "raft-okhttp-evict-test" },
                "pool eviction must never close sockets on the calling (main) thread: $evictThreads",
            )
            assertFalse(
                sharedDispatcher.executorService.isShutdown,
                "closing retired Ktor HttpClients must never shut down the shared lane Dispatcher",
            )
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun idempotentPostAutoRetriesOnNewHttp2ConnectionEvenWhileSiblingStreamRemainsInFlight() = runBlocking {
        // First-principles Hands 4d56f4cf verification (DiRenJie #wg-mobile-feedback:b5e3a749):
        // With a sibling GET actively in-flight on HTTP/2 connection #0 (so connection #0 is NOT idle),
        // BOTH a bodyless idempotent POST (`actions/m1/close`) and a JSON-body idempotent POST
        // (`v2/messages` carrying `randomId`) routed via `executeIdempotent` hit real
        // `RST_STREAM PROTOCOL_ERROR` on connection #0 and are AUTOMATICALLY retried by OkHttp on a
        // brand-new HTTP/2 connection without per-endpoint retry code and without killing the sibling GET.
        val h2Server = MockWebServer()
        h2Server.protocols = listOf(okhttp3.Protocol.H2_PRIOR_KNOWLEDGE)
        val slowStarted = java.util.concurrent.CountDownLatch(1)
        val slowRelease = java.util.concurrent.CountDownLatch(1)
        val serverConnByPath = java.util.Collections.synchronizedList(mutableListOf<Triple<String, Int, Int>>())
        val attemptsByPath = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.atomic.AtomicInteger>()
        val bodiesByPath = java.util.Collections.synchronizedList(mutableListOf<Pair<String, String>>())
        val nextResetReady = java.util.concurrent.atomic.AtomicBoolean(false)
        h2Server.dispatcher =
            object : mockwebserver3.Dispatcher() {
                override fun peek(): MockResponse =
                    if (nextResetReady.compareAndSet(true, false)) {
                        MockResponse.Builder()
                            .onResponseStart(SocketEffect.CloseStream(http2ErrorCode = 1 /* PROTOCOL_ERROR */))
                            .build()
                    } else {
                        MockResponse()
                    }

                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                    val path = request.target
                    serverConnByPath += Triple(path, request.connectionIndex, request.exchangeIndex)
                    val attempt = attemptsByPath.computeIfAbsent(path) { java.util.concurrent.atomic.AtomicInteger(0) }.incrementAndGet()
                    if (request.body != null) {
                        bodiesByPath += path to request.body!!.utf8()
                    }
                    return when (path) {
                        "/api/slow-inflight" -> {
                            slowStarted.countDown()
                            slowRelease.await(15, TimeUnit.SECONDS)
                            MockResponse.Builder().code(200).body("""{"ok":true}""").build()
                        }
                        "/api/actions/m1/close" ->
                            if (attempt == 1) {
                                MockResponse.Builder()
                                    .onResponseStart(SocketEffect.CloseStream(http2ErrorCode = 1 /* PROTOCOL_ERROR */))
                                    .build()
                            } else {
                                MockResponse.Builder()
                                    .code(200)
                                    .body("""{"messageId":"m1","metadata":{"kind":"action-card","state":"closed","action":{"type":"question:ask"}}}""")
                                    .build()
                            }
                        "/api/v2/messages" ->
                            if (attempt == 1) {
                                MockResponse.Builder()
                                    .onResponseStart(SocketEffect.CloseStream(http2ErrorCode = 1 /* PROTOCOL_ERROR */))
                                    .build()
                            } else {
                                MockResponse.Builder()
                                    .code(201)
                                    .body("""{"message":{"id":"msg-1","channelId":"c-1","content":"hello","randomId":"rnd-1"}}""")
                                    .build()
                            }
                        else -> MockResponse.Builder().code(404).build()
                    }
                }
            }
        h2Server.start()
        try {
            val clientConnIds = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
            val trackingListenerFactory =
                okhttp3.EventListener.Factory { call ->
                    object : okhttp3.EventListener() {
                        override fun connectionAcquired(call: okhttp3.Call, connection: okhttp3.Connection) {
                            clientConnIds += call.request().url.encodedPath to System.identityHashCode(connection)
                        }
                    }
                }
            val base =
                buildRaftBaseOkHttpClient(eventListenerFactory = trackingListenerFactory)
                    .newBuilder()
                    .protocols(listOf(okhttp3.Protocol.H2_PRIOR_KNOWLEDGE))
                    .build()
            val lanes = RaftOkHttpLanes(base = base)
            val executor =
                KtorRaftHttpExecutor(
                    clients = lanes.ktorProvider(),
                    requestLifetimeCoordinator = RaftNetworkRequestLifetimeCoordinator(),
                    transportFacts = { null },
                    engineLabel = "ktor_okhttp",
                )
            val baseUrl = h2Server.url("/api/").toString().trimEnd('/')

            // 1) Hold a sibling GET in-flight on HTTP/2 connection #0 so connection #0 stays busy (non-idle).
            val slowCall =
                async(kotlinx.coroutines.Dispatchers.IO) {
                    executor.execute(
                        priority = RaftRequestPriority.Visible,
                        url = "$baseUrl/slow-inflight",
                        method = "GET",
                        headers = emptyMap(),
                        bodyText = null,
                        jsonBody = false,
                    )
                }
            assertTrue(slowStarted.await(10, TimeUnit.SECONDS), "slow sibling stream must be active on connection #0")

            // 2) Single bodyless executeIdempotent call (`POST /api/actions/m1/close`) hits RST_STREAM PROTOCOL_ERROR
            //    on connection #0 and OkHttp automatically retries on brand-new connection #1 in one executor call.
            nextResetReady.set(true)
            val closeResponse =
                executor.executeIdempotent(
                    priority = RaftRequestPriority.Foreground,
                    url = "$baseUrl/actions/m1/close",
                    method = "POST",
                    headers = emptyMap(),
                    bodyText = null,
                    jsonBody = false,
                )
            assertEquals(200, closeResponse.code, closeResponse.transportDiagnostics)

            val slowServerConn = serverConnByPath.first { it.first == "/api/slow-inflight" }.second
            val closeServerConns = serverConnByPath.filter { it.first == "/api/actions/m1/close" }
            assertEquals(2, closeServerConns.size, "expected 1 reset + 1 OkHttp auto-retry: $serverConnByPath")
            assertEquals(slowServerConn, closeServerConns[0].second, "attempt 1 must share active h2 connection with sibling GET")
            assertTrue(closeServerConns[1].second != slowServerConn, "OkHttp auto-retry must switch to a brand-new h2 connection")

            val slowClientConn = clientConnIds.first { it.first == "/api/slow-inflight" }.second
            val closeClientConns = clientConnIds.filter { it.first == "/api/actions/m1/close" }.map { it.second }
            assertEquals(2, closeClientConns.size, "clientConnIds=$clientConnIds")
            assertEquals(slowClientConn, closeClientConns[0], "attempt 1 must share client connection with in-flight GET")
            assertTrue(closeClientConns[1] != slowClientConn, "attempt 2 must acquire a distinct OkHttp Connection")

            // 3) Single JSON-body executeIdempotent call (`POST /api/v2/messages` with `randomId`) also auto-retries
            //    with the identical repeatable JSON body on a fresh HTTP/2 connection.
            val sendBody = """{"channelId":"c-1","content":"hello","randomId":"rnd-1"}"""
            nextResetReady.set(true)
            val sendResponse =
                executor.executeIdempotent(
                    priority = RaftRequestPriority.Foreground,
                    url = "$baseUrl/v2/messages",
                    method = "POST",
                    headers = emptyMap(),
                    bodyText = sendBody,
                    jsonBody = true,
                )
            assertEquals(201, sendResponse.code, sendResponse.transportDiagnostics)
            val sendServerConns = serverConnByPath.filter { it.first == "/api/v2/messages" }
            assertEquals(2, sendServerConns.size, "expected 1 reset + 1 auto-retry for JSON-body idempotent POST: $serverConnByPath")
            assertTrue(sendServerConns[1].second != sendServerConns[0].second, "JSON-body auto-retry must switch to a new h2 connection")
            val sendBodies = bodiesByPath.filter { it.first == "/api/v2/messages" }.map { it.second }
            assertEquals(listOf(sendBody, sendBody), sendBodies, "repeatable JSON body must be resent identically")

            // 4) Release the sibling GET on connection #0: it must still finish cleanly with 200.
            slowRelease.countDown()
            val slowResponse = slowCall.await()
            assertEquals(200, slowResponse.code, slowResponse.transportDiagnostics)
        } finally {
            slowRelease.countDown()
            runCatching { h2Server.close() }
        }
    }

    @Test
    fun consecutiveStalledTimeoutsRotateOkHttpPoolAndEscapeActiveZombieHttp2Connection() = runBlocking {
        // First-principles Hands 4d56f4cf Layer 2 verification:
        // `ConnectionPool.evictAll()` skips connections with in-flight calls, so new calls keep
        // multiplexing onto a half-open HTTP/2 connection until the ping timeout kills it. Rotating
        // the ConnectionPool generation on consecutive stalled timeouts lets new calls escape onto a
        // fresh HTTP/2 connection immediately while the older in-flight stream finishes undisturbed.
        val h2Server = MockWebServer()
        h2Server.protocols = listOf(okhttp3.Protocol.H2_PRIOR_KNOWLEDGE)
        val stuckStarted = java.util.concurrent.CountDownLatch(1)
        val stuckRelease = java.util.concurrent.CountDownLatch(1)
        val serverConnByPath = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
        h2Server.dispatcher =
            object : mockwebserver3.Dispatcher() {
                override fun dispatch(request: mockwebserver3.RecordedRequest): MockResponse {
                    serverConnByPath += request.target to request.connectionIndex
                    return when (request.target) {
                        "/api/stuck" -> {
                            stuckStarted.countDown()
                            stuckRelease.await(15, TimeUnit.SECONDS)
                            MockResponse.Builder().code(200).body("""{"ok":true}""").build()
                        }
                        "/api/actions/m2/close" ->
                            MockResponse.Builder()
                                .code(200)
                                .body("""{"messageId":"m2","metadata":{"kind":"action-card","state":"closed","action":{"type":"question:ask"}}}""")
                                .build()
                        else -> MockResponse.Builder().code(404).build()
                    }
                }
            }
        h2Server.start()
        try {
            val clientConnIds = java.util.Collections.synchronizedList(mutableListOf<Pair<String, Int>>())
            val trackingListenerFactory =
                okhttp3.EventListener.Factory { call ->
                    object : okhttp3.EventListener() {
                        override fun connectionAcquired(call: okhttp3.Call, connection: okhttp3.Connection) {
                            clientConnIds += call.request().url.encodedPath to System.identityHashCode(connection)
                        }
                    }
                }
            val base =
                buildRaftBaseOkHttpClient(eventListenerFactory = trackingListenerFactory)
                    .newBuilder()
                    .protocols(listOf(okhttp3.Protocol.H2_PRIOR_KNOWLEDGE))
                    .build()
            val lanes = RaftOkHttpLanes(base = base)
            val provider = lanes.ktorProvider()
            val executor =
                KtorRaftHttpExecutor(
                    clients = provider,
                    requestLifetimeCoordinator = RaftNetworkRequestLifetimeCoordinator(),
                    transportFacts = { null },
                    engineLabel = "ktor_okhttp",
                )
            val baseUrl = h2Server.url("/api/").toString().trimEnd('/')

            // 1) Keep an active stream stuck on gen-0 HTTP/2 connection #0.
            val stuckCall =
                async(kotlinx.coroutines.Dispatchers.IO) {
                    executor.execute(
                        priority = RaftRequestPriority.Visible,
                        url = "$baseUrl/stuck",
                        method = "GET",
                        headers = emptyMap(),
                        bodyText = null,
                        jsonBody = false,
                    )
                }
            assertTrue(stuckStarted.await(10, TimeUnit.SECONDS))

            // 2) Two consecutive stalled timeouts (e.g., two 5s sync/changes timeouts) rotate pool 0 -> 1.
            provider.recordOutcome(RaftRequestPriority.Background, 0L, timedOut = true)
            provider.recordOutcome(RaftRequestPriority.Background, 0L, timedOut = true)
            assertEquals(1L, provider.generation(RaftRequestPriority.Foreground))

            // 3) New foreground call immediately escapes onto a brand-new HTTP/2 connection while /stuck is still active.
            val escaped =
                executor.executeIdempotent(
                    priority = RaftRequestPriority.Foreground,
                    url = "$baseUrl/actions/m2/close",
                    method = "POST",
                    headers = emptyMap(),
                    bodyText = null,
                    jsonBody = false,
                )
            assertEquals(200, escaped.code, escaped.transportDiagnostics)

            val stuckServerConn = serverConnByPath.first { it.first == "/api/stuck" }.second
            val closeServerConn = serverConnByPath.first { it.first == "/api/actions/m2/close" }.second
            assertTrue(
                closeServerConn != stuckServerConn,
                "post-rotation request must open a fresh h2 connection even while gen-0 stream stays in-flight: $serverConnByPath",
            )
            val stuckClientConn = clientConnIds.first { it.first == "/api/stuck" }.second
            val closeClientConn = clientConnIds.first { it.first == "/api/actions/m2/close" }.second
            assertTrue(closeClientConn != stuckClientConn, "post-rotation request must acquire a distinct OkHttp Connection")

            // 4) Releasing the gen-0 stream confirms pool rotation never cancelled in-flight calls.
            stuckRelease.countDown()
            assertEquals(200, stuckCall.await().code)
        } finally {
            stuckRelease.countDown()
            runCatching { h2Server.close() }
        }
    }

    private fun uploadExecutor(customize: OkHttpClient.Builder.() -> Unit = {}): KtorRaftHttpExecutor {
        val lanes = RaftOkHttpLanes(buildRaftBaseOkHttpClient(eventListenerFactory = null).newBuilder().apply(customize).build())
        return KtorRaftHttpExecutor(
            clients = lanes.ktorProvider(),
            requestLifetimeCoordinator = RaftNetworkRequestLifetimeCoordinator(),
            transportFacts = { null },
            engineLabel = "ktor_okhttp",
        )
    }

    private class ArrayChunkSource(private val bytes: ByteArray) : build.raft.app.data.RaftPlatformFileChunkSource {
        private var offset = 0

        override suspend fun read(maxBytes: Int): ByteArray {
            val end = minOf(bytes.size, offset + maxBytes)
            return bytes.copyOfRange(offset, end).also { offset = end }
        }

        override fun close() = Unit
    }

    private suspend fun KtorRaftHttpExecutor.get(path: String) =
        execute(RaftRequestPriority.Visible, server.url(path).toString(), "GET", emptyMap(), null, false)

    private fun executorAgainst(twoRoutes: Boolean, dns: Dns? = null): KtorRaftHttpExecutor {
        val resolver =
            dns ?: if (twoRoutes) {
                // OkHttp only re-runs a call when there is a route to retry on, as on a real dual-address host.
                Dns { host -> Dns.SYSTEM.lookup(host).let { it + it } }
            } else {
                Dns { host -> listOf(InetAddress.getByName(host)) }
            }
        val base = buildRaftBaseOkHttpClient(eventListenerFactory = null).newBuilder().dns(resolver).build()
        return KtorRaftHttpExecutor(
            warningLogger = { debugLogs += it },
            clients = laneProvider(base),
            requestLifetimeCoordinator = RaftNetworkRequestLifetimeCoordinator(),
            transportFacts = { null },
            engineLabel = "ktor_okhttp",
        )
    }

    private fun laneProvider(base: OkHttpClient): RaftKtorClientProvider {
        val clients = mutableMapOf<Pair<RaftRequestPriority, RaftKtorCallKind>, HttpClient>()
        return RaftKtorClientProvider { priority, kind ->
            synchronized(clients) {
                clients.getOrPut(priority to kind) {
                    raftKtorClientFor(buildRaftLaneOkHttpClient(base, raftLaneDispatcher(priority), kind))
                }
            }
        }
    }
}
