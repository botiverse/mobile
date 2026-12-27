package build.raft.app.network

import build.raft.app.RaftCoreInternalApi
import build.raft.app.raftLogWarn

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.PortUnreachableException
import java.net.Proxy
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.ExecutorService
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLException
import kotlin.time.TimeSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.Handshake
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.internal.http2.ConnectionShutdownException
import okhttp3.internal.http2.ErrorCode
import okhttp3.internal.http2.StreamResetException
import okio.buffer

/**
 * Android app HTTP: Ktor over OkHttp (artin 2026-10-23). What replaces which curl workaround:
 *
 * - [RAFT_OKHTTP_PING_INTERVAL_SECONDS] (5 s) HTTP/2 PING detects a dead connection (no PONG before
 *   the next PING fails it — worst-case 10 s instead of 20 s, Hands 4d56f4cf) and, after any stream
 *   read timeout, OkHttp's degraded-PING health check stops handing that connection to new calls.
 *   Because short caller budgets (such as 5 s `sync/changes`) can cancel via Ktor's request timeout
 *   before OkHttp's read timeout fires, [RaftOkHttpLanes] also feeds consecutive stalled timeouts
 *   and HTTP/2 protocol resets into the shared [RaftConnectionRecyclePolicy] to rotate the
 *   [ConnectionPool] generation — isolating new calls from half-open connections that still carry
 *   stuck in-flight streams (`ConnectionPool.evictAll()` only evicts idle sockets).
 * - 5 s connect per attempt ([RAFT_KTOR_CONNECT_TIMEOUT_MILLIS]) with OkHttp's fast fallback
 *   (Happy Eyeballs, IPv4/IPv6 raced) instead of curl's 10 s connect timeout.
 * - Separate read / write idle timeouts; the whole-request budget stays with Ktor's request timeout
 *   (30 s ordinary, 3 min multipart, 30 min presigned PUT).
 * - retryOnConnectionFailure only on the idempotent clients (GET/HEAD/OPTIONS and server-verified
 *   idempotent writes sent via [RaftHttpExecutor.executeIdempotent]): a request that hit a stale
 *   pooled connection is re-run once on a fresh one. Non-idempotent writes never are.
 * - Uploads (presigned PUT and API multipart) run on HTTP/1.1, off the API's shared HTTP/2 connection.
 * - One connection pool per active generation; idle connections close after
 *   [RAFT_OKHTTP_POOL_KEEP_ALIVE_SECONDS], so a backgrounded app does not keep pinging.
 * - System DNS (Android caches per network and honours TTLs); OkHttp offers no resolver cache of its
 *   own, so none is added. System proxy settings apply via the default ProxySelector.
 * - Lanes: one OkHttp Dispatcher per [RaftRequestPriority] with the [RaftRequestScheduler] limits, so
 *   Background work can never take the slots of Foreground/Visible calls.
 */
@RaftCoreInternalApi const val RAFT_OKHTTP_PING_INTERVAL_SECONDS = 5L
@RaftCoreInternalApi const val RAFT_OKHTTP_READ_TIMEOUT_SECONDS = 20L
@RaftCoreInternalApi const val RAFT_OKHTTP_WRITE_TIMEOUT_SECONDS = 20L
@RaftCoreInternalApi const val RAFT_OKHTTP_POOL_MAX_IDLE = 8
@RaftCoreInternalApi const val RAFT_OKHTTP_POOL_KEEP_ALIVE_SECONDS = 90L

@RaftCoreInternalApi fun raftOkHttpLaneLimit(priority: RaftRequestPriority): Int =
    when (priority) {
        RaftRequestPriority.Foreground -> RAFT_DEFAULT_MAX_FOREGROUND_REQUESTS
        RaftRequestPriority.Visible -> RAFT_DEFAULT_MAX_VISIBLE_REQUESTS
        RaftRequestPriority.Background -> RAFT_DEFAULT_MAX_BACKGROUND_REQUESTS
    }

/** The base client every lane derives from: shared pool, ping, timeouts, idempotent retry on. */
@RaftCoreInternalApi fun buildRaftBaseOkHttpClient(
    eventListenerFactory: EventListener.Factory? = RaftOkHttpTransportFacts,
): OkHttpClient =
    OkHttpClient.Builder()
        .connectionPool(ConnectionPool(RAFT_OKHTTP_POOL_MAX_IDLE, RAFT_OKHTTP_POOL_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS))
        .connectTimeout(RAFT_KTOR_CONNECT_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
        .readTimeout(RAFT_OKHTTP_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(RAFT_OKHTTP_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        // Ktor's per-request requestTimeout owns the whole-call budget.
        .callTimeout(0L, TimeUnit.MILLISECONDS)
        .pingInterval(RAFT_OKHTTP_PING_INTERVAL_SECONDS, TimeUnit.SECONDS)
        .fastFallback(true)
        .retryOnConnectionFailure(true)
        .followRedirects(true)
        .followSslRedirects(true)
        .apply { eventListenerFactory?.let(::eventListenerFactory) }
        .addNetworkInterceptor(RaftUploadProgressInterceptor)
        .build()

/** Per lane and call kind, derived from [base] (same pool) with the lane's own dispatcher. */
@RaftCoreInternalApi fun buildRaftLaneOkHttpClient(
    base: OkHttpClient,
    dispatcher: Dispatcher,
    kind: RaftKtorCallKind,
): OkHttpClient =
    base.newBuilder()
        .dispatcher(dispatcher)
        .apply {
            when (kind) {
                RaftKtorCallKind.Idempotent -> retryOnConnectionFailure(true)
                RaftKtorCallKind.NonIdempotent -> retryOnConnectionFailure(false)
                RaftKtorCallKind.PresignedUpload, RaftKtorCallKind.MultipartUpload -> {
                    retryOnConnectionFailure(false)
                    // Same HTTP/1.1 pin curl had for presigned PUTs; also keeps a long upload off the
                    // API's shared HTTP/2 connection.
                    protocols(listOf(Protocol.HTTP_1_1))
                }
            }
        }
        .build()

@RaftCoreInternalApi fun raftLaneDispatcher(priority: RaftRequestPriority): Dispatcher =
    Dispatcher(raftLaneExecutorService(priority)).apply {
        val limit = raftOkHttpLaneLimit(priority)
        maxRequests = limit
        // HTTP/2 multiplexes one connection per host; the per-host cap must not be OkHttp's default 5.
        maxRequestsPerHost = limit
    }

/**
 * Shared lane executor immune to Ktor `OkHttpEngine.close()` calling `dispatcher.executorService.shutdown()`
 * when draining a retired pool generation. Threads are daemon threads with OkHttp's standard 60 s
 * idle timeout, so per-priority concurrency limits stay strict across rotations with zero thread-pool
 * churn and zero `RejectedExecutionException` on active generations.
 */
private class NonShuttingDownExecutorService(
    private val delegate: ExecutorService,
) : ExecutorService by delegate {
    override fun shutdown() = Unit

    override fun shutdownNow(): MutableList<Runnable> = mutableListOf()
}

private fun raftLaneExecutorService(priority: RaftRequestPriority): ExecutorService {
    val threadIndex = AtomicInteger(0)
    val label = "RaftOkHttp ${priority.name}"
    val delegate =
        ThreadPoolExecutor(
            0,
            Int.MAX_VALUE,
            60L,
            TimeUnit.SECONDS,
            SynchronousQueue(),
        ) { runnable ->
            Thread(runnable, "$label #${threadIndex.incrementAndGet()}").apply { isDaemon = true }
        }
    return NonShuttingDownExecutorService(delegate)
}

private fun newRaftOkHttpConnectionPool(): ConnectionPool =
    ConnectionPool(RAFT_OKHTTP_POOL_MAX_IDLE, RAFT_OKHTTP_POOL_KEEP_ALIVE_SECONDS, TimeUnit.SECONDS)

private val raftJvmClock = TimeSource.Monotonic.markNow()

private fun raftJvmMonotonicMillis(): Long = raftJvmClock.elapsedNow().inWholeMilliseconds

@RaftCoreInternalApi fun raftKtorClientFor(okHttpClient: OkHttpClient): HttpClient =
    HttpClient(OkHttp) {
        configureRaftKtorClient()
        engine {
            preconfigured = okHttpClient
            // Ktor derives a client from `preconfigured` per timeout setting and, before running this
            // block, swaps in a fresh Dispatcher and forces retryOnConnectionFailure(true) (its OkHttp
            // defaults). Put the lane's dispatcher and this client's retry policy back, or every lane
            // would share no limits and non-idempotent POSTs would be re-sent after a connection failure.
            val laneDispatcher = okHttpClient.dispatcher
            val retryOnConnectionFailure = okHttpClient.retryOnConnectionFailure
            config {
                dispatcher(laneDispatcher)
                retryOnConnectionFailure(retryOnConnectionFailure)
            }
        }
    }

/**
 * The process's OkHttp lanes: one shared [Dispatcher] per priority, one swappable [ConnectionPool]
 * generation rotated via [RaftConnectionRecyclePolicy] on consecutive stalled timeouts, HTTP/2
 * protocol resets, or foreground resume (Hands 4d56f4cf).
 *
 * Rotating the pool generation never cancels calls already in flight: closing retired Ktor
 * `HttpClient`s marks their `requestsJob` complete (not cancelled) so running calls finish cleanly
 * before Ktor's IO cleanup evicts the retired pool, while idle sockets on the retired pool are
 * evicted immediately on [evictDispatcher] (never on the Android Main Thread). New calls move to
 * the fresh pool immediately, escaping any half-open HTTP/2 connection that still carries stuck
 * in-flight streams.
 */
@RaftCoreInternalApi class RaftOkHttpLanes(
    private val base: OkHttpClient = buildRaftBaseOkHttpClient(),
    private val nowMillis: () -> Long = ::raftJvmMonotonicMillis,
    private val evictDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val policy: RaftConnectionRecyclePolicy = RaftConnectionRecyclePolicy(),
) {
    private class PoolGeneration(
        val generation: Long,
        val connectionPool: ConnectionPool,
        private val baseForPool: OkHttpClient,
        private val dispatchers: Map<RaftRequestPriority, Dispatcher>,
    ) {
        private val okHttpClients = mutableMapOf<Pair<RaftRequestPriority, RaftKtorCallKind>, OkHttpClient>()
        private val ktorClients = mutableMapOf<Pair<RaftRequestPriority, RaftKtorCallKind>, HttpClient>()

        fun okHttp(priority: RaftRequestPriority, kind: RaftKtorCallKind): OkHttpClient =
            okHttpClients.getOrPut(priority to kind) {
                buildRaftLaneOkHttpClient(baseForPool, dispatchers.getValue(priority), kind)
            }

        fun ktor(priority: RaftRequestPriority, kind: RaftKtorCallKind): HttpClient =
            ktorClients.getOrPut(priority to kind) {
                raftKtorClientFor(okHttp(priority, kind))
            }

        fun snapshotKtorClients(): List<HttpClient> = ktorClients.values.toList()
    }

    private val lock = Any()
    private val evictScope = CoroutineScope(SupervisorJob() + evictDispatcher)
    private val dispatchers: Map<RaftRequestPriority, Dispatcher> =
        RaftRequestPriority.entries.associateWith(::raftLaneDispatcher)
    private var current: PoolGeneration =
        PoolGeneration(
            generation = policy.generation,
            connectionPool = base.connectionPool,
            baseForPool = base,
            dispatchers = dispatchers,
        )

    fun generation(): Long = synchronized(lock) { current.generation }

    fun okHttp(priority: RaftRequestPriority, kind: RaftKtorCallKind): OkHttpClient =
        synchronized(lock) { current.okHttp(priority, kind) }

    fun ktorClient(priority: RaftRequestPriority, kind: RaftKtorCallKind): HttpClient =
        synchronized(lock) { current.ktor(priority, kind) }

    fun recordOutcome(priority: RaftRequestPriority, callGeneration: Long, timedOut: Boolean): Boolean =
        rotateIfNeeded(lane = priority.name.lowercase()) {
            policy.record(callGeneration, timedOut, nowMillis = nowMillis())
        }

    fun recordTransportReset(priority: RaftRequestPriority, callGeneration: Long, error: Throwable): Boolean {
        if (!isRaftOkHttpPoolResetFailure(error)) return false
        return rotateIfNeeded(lane = priority.name.lowercase()) {
            policy.recordConnectionLost(
                callGeneration = callGeneration,
                nowMillis = nowMillis(),
                reason = "h2_reset_${priority.name.lowercase()}",
            )
        }
    }

    fun refreshConnections(reason: String): Boolean =
        rotateIfNeeded(lane = "all") {
            policy.forceRecycle(reason = reason, nowMillis = nowMillis())
        }

    private inline fun rotateIfNeeded(
        lane: String,
        decide: () -> RaftConnectionRecyclePolicy.Recycle?,
    ): Boolean {
        val retired: PoolGeneration
        val retiredClients: List<HttpClient>
        val decision: RaftConnectionRecyclePolicy.Recycle
        synchronized(lock) {
            decision = decide() ?: return false
            retired = current
            retiredClients = retired.snapshotKtorClients()
            val freshPool = newRaftOkHttpConnectionPool()
            current =
                PoolGeneration(
                    generation = decision.generation,
                    connectionPool = freshPool,
                    baseForPool = base.newBuilder().connectionPool(freshPool).build(),
                    dispatchers = dispatchers,
                )
        }
        raftLogWarn(
            "SlockSharedNetwork",
            "shared_network okhttp_pool_recycled lane=$lane reason=${decision.reason} " +
                "timeouts=${decision.consecutiveTimeouts} generation=${decision.generation}",
        )
        // Non-blocking: marks each retired Ktor engine's requestsJob complete (in-flight calls
        // finish cleanly without cancellation; late arrivals get ClientEngineClosedException and
        // KtorRaftHttpExecutor re-runs them on the new generation).
        retiredClients.forEach { client -> runCatching { client.close() } }
        // Evict idle sockets on the retired pool off the calling (possibly Android Main) thread.
        evictScope.launch {
            runCatching { retired.connectionPool.evictAll() }
        }
        return true
    }

    fun ktorProvider(): RaftKtorClientProvider =
        object : RaftKtorClientProvider {
            override fun client(priority: RaftRequestPriority, kind: RaftKtorCallKind): HttpClient =
                ktorClient(priority, kind)

            override fun generation(priority: RaftRequestPriority): Long = this@RaftOkHttpLanes.generation()

            override fun recordOutcome(priority: RaftRequestPriority, generation: Long, timedOut: Boolean) {
                this@RaftOkHttpLanes.recordOutcome(priority, generation, timedOut)
            }

            override fun refreshConnections(reason: String) {
                this@RaftOkHttpLanes.refreshConnections(reason)
            }

            override fun recordTransportReset(priority: RaftRequestPriority, generation: Long, error: Throwable) {
                this@RaftOkHttpLanes.recordTransportReset(priority, generation, error)
            }
        }
}

/**
 * True when [error] indicates an HTTP/2 connection-level or middlebox protocol reset (such as
 * OkHttp's `StreamResetException(ErrorCode.PROTOCOL_ERROR)` or `ConnectionShutdownException`,
 * Hands 4d56f4cf). Benign per-stream `ErrorCode.CANCEL` resets and caller timeouts return false.
 */
@RaftCoreInternalApi fun isRaftOkHttpPoolResetFailure(error: Throwable): Boolean {
    var current: Throwable? = error
    var depth = 0
    while (current != null && depth < 6) {
        when (current) {
            is ConnectionShutdownException -> return true
            is StreamResetException -> return current.errorCode != ErrorCode.CANCEL
        }
        current = current.cause.takeIf { it !== current }
        depth += 1
    }
    return false
}

private val processLanes: RaftOkHttpLanes by lazy { RaftOkHttpLanes() }

@RaftCoreInternalApi actual fun createPlatformRaftKtorClientProvider(): RaftKtorClientProvider = processLanes.ktorProvider()

@RaftCoreInternalApi actual fun raftKtorEngineLabel(): String = "ktor_okhttp"

@RaftCoreInternalApi actual fun raftKtorEngineReportsProtocol(): Boolean = true

@RaftCoreInternalApi actual fun classifyPlatformTransportFailure(error: Throwable): RaftTransportFailureKind? =
    when (error) {
        is UnknownHostException -> RaftTransportFailureKind.DNS
        is SocketTimeoutException -> RaftTransportFailureKind.TIMEOUT
        is ConnectException, is NoRouteToHostException, is PortUnreachableException -> RaftTransportFailureKind.CONNECT
        is SSLException -> RaftTransportFailureKind.TLS
        is InterruptedIOException ->
            if (error.message.orEmpty().contains("timeout", ignoreCase = true)) RaftTransportFailureKind.TIMEOUT else null
        is IOException ->
            // OkHttp reports Call.cancel() as IOException("Canceled").
            if (error.message == "Canceled") RaftTransportFailureKind.CANCELLED else null
        else -> null
    }

@RaftCoreInternalApi actual fun takeRaftKtorTransportFacts(requestId: String): String? = RaftOkHttpTransportFacts.take(requestId)

/** The exception classes OkHttp / the JDK report for a failed call; anything else is not named. */
private val RaftJvmTransportErrorNames =
    setOf(
        "SocketTimeoutException", "ConnectTimeoutException", "HttpRequestTimeoutException", "InterruptedIOException",
        "UnknownHostException", "ConnectException", "NoRouteToHostException", "PortUnreachableException",
        "SocketException", "ProtocolException", "StreamResetException", "ConnectionShutdownException", "EOFException",
        "SSLException", "SSLHandshakeException", "SSLPeerUnverifiedException", "SSLProtocolException",
        "IOException",
    )

/** `okhttp:<exception class>`: the class's simple name from the fixed list above, never its message. */
@RaftCoreInternalApi actual fun raftPlatformTransportErrorToken(error: Throwable): String? {
    var current: Throwable? = error
    var depth = 0
    var ioFailure = false
    while (current != null && depth < 6) {
        val name = current.javaClass.simpleName
        if (name in RaftJvmTransportErrorNames) return "okhttp:$name"
        if (current is IOException) ioFailure = true
        current = current.cause.takeIf { it !== current }
        depth += 1
    }
    // An I/O failure of a class the list does not name.
    return if (ioFailure) "okhttp:IOException" else null
}

/**
 * Per-call connection facts for diagnostics, keyed by the request's `x-request-id`: whether a pooled
 * connection was reused, DNS / connect / TLS time, connect attempts, protocol and route. Bounded; an
 * entry nobody takes is evicted after [MAX_ENTRIES] newer calls.
 */
@RaftCoreInternalApi object RaftOkHttpTransportFacts : EventListener.Factory {
    private const val MAX_ENTRIES = 256
    private const val REQUEST_ID_HEADER = "x-request-id"

    private val completed =
        object : LinkedHashMap<String, String>(64, 0.75f, false) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?): Boolean = size > MAX_ENTRIES
        }

    fun take(requestId: String): String? =
        if (requestId.isEmpty()) null else synchronized(completed) { completed.remove(requestId) }

    private fun publish(requestId: String, facts: String) {
        synchronized(completed) { completed[requestId] = facts }
    }

    override fun create(call: Call): EventListener {
        val requestId = call.request().header(REQUEST_ID_HEADER).orEmpty()
        return if (requestId.isEmpty()) EventListener.NONE else Listener(requestId)
    }

    private class Listener(private val requestId: String) : EventListener() {
        private var dnsStartNs = 0L
        private var dnsMs = 0L
        private var connectStartNs = 0L
        private var connectMs = 0L
        private var tlsStartNs = 0L
        private var tlsMs = 0L
        private var connectAttempts = 0
        private var reused = true
        private var protocol: String? = null
        private var addressFamily: String? = null
        private var tlsVersion: String? = null
        private var setupStartNs = 0L
        private var setupMs = -1L
        private var requestHeadersEndNs = 0L
        private var requestBodyStartNs = 0L
        private var requestBodyEndNs = 0L
        private var requestBodyMs = -1L
        private var responseWaitMs = -1L
        private var ttfbMs = -1L

        @Synchronized
        override fun dnsStart(call: Call, domainName: String) {
            dnsStartNs = System.nanoTime()
            if (setupStartNs == 0L) setupStartNs = dnsStartNs
        }

        @Synchronized
        override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) {
            dnsMs += elapsedMs(dnsStartNs)
        }

        @Synchronized
        override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
            reused = false
            connectAttempts += 1
            if (connectStartNs == 0L) connectStartNs = System.nanoTime()
            if (setupStartNs == 0L) setupStartNs = connectStartNs
            addressFamily = if (inetSocketAddress.address is java.net.Inet6Address) "ipv6" else "ipv4"
        }

        @Synchronized
        override fun secureConnectStart(call: Call) {
            tlsStartNs = System.nanoTime()
        }

        @Synchronized
        override fun secureConnectEnd(call: Call, handshake: Handshake?) {
            tlsMs += elapsedMs(tlsStartNs)
            tlsVersion = handshake?.tlsVersion?.javaName
        }

        @Synchronized
        override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) {
            connectMs = elapsedMs(connectStartNs)
            // connectEnd comes after the TLS handshake: DNS + TCP + TLS of this call's new connection.
            if (setupStartNs != 0L) setupMs = elapsedMs(setupStartNs)
            addressFamily = if (inetSocketAddress.address is java.net.Inet6Address) "ipv6" else "ipv4"
        }

        @Synchronized
        override fun connectionAcquired(call: Call, connection: okhttp3.Connection) {
            protocol = connection.protocol().toString()
        }

        @Synchronized
        override fun requestHeadersEnd(call: Call, request: okhttp3.Request) {
            requestHeadersEndNs = System.nanoTime()
            requestBodyStartNs = 0L
            requestBodyEndNs = 0L
            requestBodyMs = -1L
            responseWaitMs = -1L
            ttfbMs = -1L
        }

        // The body's send time and the wait after its last byte, for uploads. A body sent again on
        // the same call (a follow-up request) starts over, so the last send is the one reported.
        @Synchronized
        override fun requestBodyStart(call: Call) {
            requestBodyStartNs = System.nanoTime()
            requestBodyEndNs = 0L
            requestBodyMs = -1L
            responseWaitMs = -1L
            ttfbMs = -1L
        }

        @Synchronized
        override fun requestBodyEnd(call: Call, byteCount: Long) {
            if (requestBodyStartNs == 0L) return
            requestBodyEndNs = System.nanoTime()
            requestBodyMs = TimeUnit.NANOSECONDS.toMillis(requestBodyEndNs - requestBodyStartNs)
        }

        @Synchronized
        override fun responseHeadersStart(call: Call) {
            val now = System.nanoTime()
            if (requestBodyEndNs != 0L && responseWaitMs < 0L) {
                responseWaitMs = TimeUnit.NANOSECONDS.toMillis(now - requestBodyEndNs)
            }
            if (ttfbMs < 0L) {
                val waitOriginNs = if (requestBodyEndNs != 0L) requestBodyEndNs else requestHeadersEndNs
                if (waitOriginNs != 0L) {
                    ttfbMs = TimeUnit.NANOSECONDS.toMillis(now - waitOriginNs).coerceAtLeast(0L)
                }
            }
        }

        override fun callEnd(call: Call) = publishFacts()

        override fun callFailed(call: Call, ioe: IOException) = publishFacts()

        override fun canceled(call: Call) = publishFacts()

        @Synchronized
        private fun publishFacts() {
            publish(
                requestId,
                "reusedConnection=$reused connectionAttempts=$connectAttempts dnsMs=$dnsMs " +
                    "connectTotalMs=$connectMs tlsMs=$tlsMs negotiatedProtocol=${protocol ?: "none"} " +
                    "addressFamily=${addressFamily ?: "none"} tlsVersion=${tlsVersion ?: "none"}" +
                    // Only when measured: a reused connection has no setup; a request without a body, or
                    // one that got no answer, has no body time or wait.
                    (if (!reused && setupMs >= 0L) " $RAFT_FACT_CONNECT_SETUP_MS=$setupMs" else "") +
                    (if (requestBodyMs >= 0L) " $RAFT_FACT_REQUEST_BODY_MS=$requestBodyMs" else "") +
                    (if (responseWaitMs >= 0L) " $RAFT_FACT_RESPONSE_WAIT_MS=$responseWaitMs" else "") +
                    (if (ttfbMs >= 0L) " $RAFT_FACT_TTFB_MS=$ttfbMs" else "") +
                    // The call ended (failed, timed out, cancelled) with its body still going out.
                    (if (requestBodyStartNs != 0L && requestBodyEndNs == 0L) {
                        " $RAFT_FACT_REQUEST_BODY_PARTIAL_MS=${elapsedMs(requestBodyStartNs)}"
                    } else {
                        ""
                    })
            )
        }

        private fun elapsedMs(startNs: Long): Long =
            if (startNs == 0L) 0L else TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
    }
}

@RaftCoreInternalApi actual fun platformRaftUploadProgressTracker(): RaftUploadProgressTracker =
    RaftUploadProgressInterceptor.tracker

/**
 * Measures upload progress where bytes leave OkHttp for the connection (Hands e9baeedb: counting at
 * the body writer filled Ktor's ~1 MB channel instantly, so a photo showed 100% before it was sent).
 * A request that carries [HEADER] gets the header removed and its body wrapped in a counting sink;
 * HTTP/2 flow control and socket backpressure pace those writes to the real transfer. A retried or
 * rewritten body restarts the count from zero.
 */
@RaftCoreInternalApi object RaftUploadProgressInterceptor : okhttp3.Interceptor {
    const val HEADER = "X-Raft-Upload-Progress"
    private const val REPORT_STEP_BYTES = 32L * 1024L

    private val listeners = java.util.concurrent.ConcurrentHashMap<String, (RaftWireTransferProgress) -> Unit>()
    private val nextId = java.util.concurrent.atomic.AtomicLong(0L)

    val tracker =
        RaftUploadProgressTracker { listener ->
            if (listener == null) {
                RaftUploadProgressRoute(null, null) {}
            } else {
                val id = nextId.incrementAndGet().toString()
                listeners[id] = listener
                RaftUploadProgressRoute(null, HEADER to id) { listeners.remove(id) }
            }
        }

    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val request = chain.request()
        val id = request.header(HEADER) ?: return chain.proceed(request)
        val stripped = request.newBuilder().removeHeader(HEADER)
        val body = request.body
        val listener = listeners[id]
        if (body == null || listener == null) return chain.proceed(stripped.build())
        return chain.proceed(stripped.method(request.method, CountingBody(body, listener)).build())
    }

    private class CountingBody(
        private val delegate: okhttp3.RequestBody,
        private val listener: (RaftWireTransferProgress) -> Unit,
    ) : okhttp3.RequestBody() {
        override fun contentType() = delegate.contentType()

        override fun contentLength(): Long = delegate.contentLength()

        override fun isOneShot(): Boolean = delegate.isOneShot()

        override fun isDuplex(): Boolean = delegate.isDuplex()

        override fun writeTo(sink: okio.BufferedSink) {
            val total = contentLength().takeIf { it >= 0L }
            var written = 0L
            var reported = 0L
            val counting =
                object : okio.ForwardingSink(sink) {
                    override fun write(source: okio.Buffer, byteCount: Long) {
                        super.write(source, byteCount)
                        written += byteCount
                        if (written - reported >= REPORT_STEP_BYTES || written == total) {
                            reported = written
                            runCatching { listener(RaftWireTransferProgress(bytesTransferred = written, bytesTotal = total)) }
                        }
                    }
                }
            val buffered = counting.buffer()
            delegate.writeTo(buffered)
            buffered.flush()
            if (reported != written) {
                runCatching { listener(RaftWireTransferProgress(bytesTransferred = written, bytesTotal = total)) }
            }
        }
    }
}
