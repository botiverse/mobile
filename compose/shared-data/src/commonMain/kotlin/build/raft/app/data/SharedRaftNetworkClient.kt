package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.network.raftResponseTraceIdOrNull
import build.raft.app.data.realtime.RealtimeBaselineHistoryRequests
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.ServerId
import build.raft.app.network.HEADER_AUTHORIZATION
import build.raft.app.network.RaftAuthMeSingleFlight
import build.raft.app.network.HEADER_SERVER_ID
import build.raft.app.network.MultipartFile
import build.raft.app.network.MultipartFileStreamOpener
import build.raft.app.network.RAFT_ATTACHMENT_DRAFT_DISCARD_TIMEOUT_MILLIS
import build.raft.app.network.RAFT_ATTACHMENT_UPLOAD_COMPLETE_TIMEOUT_MILLIS
import build.raft.app.network.RAFT_DIRECT_UPLOAD_TOTAL_TIMEOUT_MILLIS
import build.raft.app.network.RAFT_UPLOAD_TOTAL_TIMEOUT_MILLIS
import build.raft.app.network.RaftHttpExecutor
import build.raft.app.network.RaftHttpExecutorResponse
import build.raft.app.network.RaftHttpFileBody
import build.raft.app.network.RaftRequestPriority
import build.raft.app.network.RaftRequestScheduler
import build.raft.app.network.hasStreamingFileRefParts
import build.raft.app.network.RaftRequestTimeoutException
import build.raft.app.network.RaftTransportFailureKind
import build.raft.app.network.RaftUploadWireFacts
import build.raft.app.network.createPlatformRaftHttpExecutor
import build.raft.app.network.toSafeDiagnosticsToken
import build.raft.app.network.redactPresignedUrlText
import build.raft.app.network.RaftByteStream
import build.raft.app.network.RAFT_KTOR_CONNECT_TIMEOUT_MILLIS
import build.raft.app.network.combineDownloadedChunks
import build.raft.app.network.raftStreamingGet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

@RaftCoreInternalApi const val RAFT_UPLOAD_SCHEDULER_DISPATCH_MARGIN_MILLIS = 15_000L

/**
 * task #788: scheduler backstop for streaming fileRef uploads, checked-derived
 * from the authoritative budgets of the real call chain
 * `scheduler → authMiddleware(≤RAFT_AUTH_MAX_REQUEST_ATTEMPTS upload attempts,
 * ≤AUTH_REFRESH_MAX_ATTEMPTS refresh waits) → transport(180s per attempt)`.
 * The NetworkKMM per-attempt 180s stays the single authoritative deadline
 * (product ruling: per-attempt semantics); this bound only fires if the
 * transport deadline machinery itself fails, so a Foreground semaphore permit
 * can never leak on an unbounded upload. 2×180s + 2×12s + 15s = 399s.
 */
@RaftCoreInternalApi const val RAFT_UPLOAD_SCHEDULER_BACKSTOP_MILLIS =
    RAFT_AUTH_MAX_REQUEST_ATTEMPTS * RAFT_UPLOAD_TOTAL_TIMEOUT_MILLIS +
        AUTH_REFRESH_MAX_ATTEMPTS * AUTH_REFRESH_ATTEMPT_TIMEOUT_MILLIS +
        RAFT_UPLOAD_SCHEDULER_DISPATCH_MARGIN_MILLIS

@RaftCoreInternalApi class SharedRaftNetworkClient(
    private val sessionStore: RaftAuthSessionStore,
    private val baseUrl: String = RAFT_API_BASE_URL,
    private val baseUrlProvider: () -> String = { baseUrl },
    private val warningLogger: (String) -> Unit = {},
    private val criticalWarningLogger: (String) -> Unit = warningLogger,
    private val terminalAuthLossReporter: suspend (StoredAuthSession, String) -> Unit = { _, _ -> },
    private val requestScheduler: RaftRequestScheduler = RaftRequestScheduler(),
    private val platformFileResolver: RaftPlatformFileResolver? = null,
    private val executor: RaftHttpExecutor = createPlatformRaftHttpExecutor(warningLogger),
    // Task #150: shared across every client built on the same executor, like the scheduler.
    private val reachabilityGates: RaftHostReachabilityGates = RaftHostReachabilityGates(),
    // Sync horizon (slock #10982): a starting horizon is usable only if no baseline history read of its
    // server was sent before its ack arrived. Recorded here, right before the request leaves.
    private val onBaselineHistoryRequestSent: (serverId: String) -> Unit = RealtimeBaselineHistoryRequests::recordSent,
    // A 403 `account_deletion_pending` on any request opens the web deletion page once (app shell).
    private val accountDeletionPendingSignal: RaftAccountDeletionPendingSignal = RaftAccountDeletionPendingSignal.Process,
    private val ssoRequiredSignal: RaftSsoRequiredSignal = RaftSsoRequiredSignal.Process,
    // Identical GETs started together share one request (fb-52cc0499); shared like the reachability gates.
    private val inFlightGets: RaftInFlightGetDedupe = RaftInFlightGetDedupe(),
    // Plain `GET channels/<uuid>` single-flight + short TTL coalescer (Hands 5abe9394); shared process-wide.
    private val channelDetailCoalescer: RaftChannelDetailGetCoalescer = RaftChannelDetailGetCoalescer(),
    private val accessTokenClock: RaftAccessTokenClock = ProcessRaftAccessTokenClock,
    private val nowMillis: () -> Long = { ProcessRaftDatetimeFoundationOwner.nowEpochMillis() },
    // Hands 6134cf15: every `GET auth/me` of one session shares one request. Production wiring passes
    // [RaftAuthMeSingleFlight.Process] so the app's clients, the auth restore and the prewarm share it.
    private val authMeFlight: RaftAuthMeSingleFlight = RaftAuthMeSingleFlight(),
    // #proj-deploy:#50: process-level service notice fed by 503 primary_unavailable and successful responses.
    private val serviceNoticeStore: ServiceNoticeStore? = null,
    private val primaryRetrySleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    private val primaryRetryRandom: () -> Double = { kotlin.random.Random.nextDouble() },
) : RaftNetworkClient, AuthorityBoundRaftNetworkClient, ProgressiveAttachmentNetworkClient, VideoEncodingAttachmentNetworkClient {
    override fun currentApiBaseUrl(): String = currentBaseUrl()

    private fun authMiddleware(authBaseUrl: String = currentBaseUrl()): RaftNetworkAuthMiddleware =
        RaftNetworkAuthMiddleware(
            sessionStore = sessionStore,
            authApi =
                RaftAuthApiClient(
                    SharedRaftAuthTransport(
                        baseUrlProvider = { authBaseUrl },
                        executor = executor,
                        warningLogger = warningLogger,
                        serviceNoticeStore = serviceNoticeStore,
                        primaryRetrySleep = primaryRetrySleep,
                        primaryRetryRandom = primaryRetryRandom,
                        nowMillis = nowMillis,
                    )
                ),
            logger = warningLogger,
            warningLogger = warningLogger,
            criticalLogger = criticalWarningLogger,
            terminalAuthLossReporter = terminalAuthLossReporter,
            environmentIdProvider = { currentBaseUrl() },
            accessTokenClock = accessTokenClock,
            nowMillis = nowMillis,
        )

    /**
     * Single lightweight recovery probe (`GET /servers`, account-scoped, no retry loop) used by
     * [ServiceNoticeStore] while the global primary-unavailable banner is shown (`#proj-deploy:#50`).
     */
    @RaftCoreInternalApi suspend fun probePrimaryServers(): HomeNetworkResponse =
        sendRequest(
            priority = DataRequestPriority.Background,
            path = PRIMARY_PROBE_PATH,
            method = "GET",
            query = emptyList(),
            serverIdOverride = null,
            capturedServerScope = null,
            bodyText = null,
            expectedAuthority = null,
            extraHeaders = emptyMap(),
            totalTimeoutMillis = null,
            perAttemptTimeoutMillis = null,
            includeServerId = false,
            isPrimaryProbe = true,
        )

    override suspend fun request(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?
    ): HomeNetworkResponse =
        requestInternal(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = serverIdOverride,
            bodyText = bodyText,
            expectedAuthority = null
        )

    override suspend fun requestWithPerAttemptTimeout(
        priority: DataRequestPriority,
        path: String,
        perAttemptTimeoutMillis: Long,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?,
    ): HomeNetworkResponse =
        requestInternal(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = serverIdOverride,
            bodyText = bodyText,
            expectedAuthority = null,
            perAttemptTimeoutMillis = perAttemptTimeoutMillis,
        )

    override suspend fun requestWithHeaders(
        priority: DataRequestPriority,
        path: String,
        headers: Map<String, String>,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?
    ): HomeNetworkResponse =
        requestInternal(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = serverIdOverride,
            bodyText = bodyText,
            expectedAuthority = null,
            extraHeaders = headers
        )

    override suspend fun requestIdempotent(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?,
        headers: Map<String, String>,
    ): HomeNetworkResponse =
        requestInternal(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = serverIdOverride,
            bodyText = bodyText,
            expectedAuthority = null,
            extraHeaders = headers,
            idempotent = true,
        )

    override suspend fun requestAccountScoped(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        headers: Map<String, String>,
        bodyText: String?,
    ): HomeNetworkResponse =
        requestInternal(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = null,
            bodyText = bodyText,
            expectedAuthority = null,
            extraHeaders = headers,
            includeServerId = false,
        )

    override suspend fun requestBound(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?,
        expectedAuthority: RaftExpectedAuthBinding
    ): HomeNetworkResponse =
        requestInternal(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = serverIdOverride,
            bodyText = bodyText,
            expectedAuthority = expectedAuthority
        )

    override suspend fun requestBoundWithHeaders(
        priority: DataRequestPriority,
        path: String,
        headers: Map<String, String>,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?,
        expectedAuthority: RaftExpectedAuthBinding
    ): HomeNetworkResponse =
        requestInternal(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = serverIdOverride,
            bodyText = bodyText,
            expectedAuthority = expectedAuthority,
            extraHeaders = headers
        )

    override suspend fun requestBoundIdempotent(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?,
        headers: Map<String, String>,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse =
        requestInternal(
            priority = priority,
            path = path,
            method = method,
            query = query,
            serverIdOverride = serverIdOverride,
            bodyText = bodyText,
            expectedAuthority = expectedAuthority,
            extraHeaders = headers,
            idempotent = true,
        )

    private suspend fun requestInternal(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?,
        expectedAuthority: RaftExpectedAuthBinding?,
        extraHeaders: Map<String, String> = emptyMap(),
        /** The call's own whole budget (scheduler and transport); null: the ordinary 30 s. */
        totalTimeoutMillis: Long? = null,
        /** Per-HTTP-attempt transport budget outside auth refresh; scheduler keeps its default 30 s. */
        perAttemptTimeoutMillis: Long? = null,
        includeServerId: Boolean = true,
        idempotent: Boolean = false,
    ): HomeNetworkResponse {
        // #proj-mobile:#604: inside a silent background prefetch every request is a Background read
        // that names its tier; a write is refused before it leaves (see [RaftPrefetchRequestContext]).
        val prefetch =
            currentCoroutineContext()[RaftPrefetchRequestContext]
                ?: return requestInternalResolved(
                    priority = priority,
                    path = path,
                    method = method,
                    query = query,
                    serverIdOverride = serverIdOverride,
                    bodyText = bodyText,
                    expectedAuthority = expectedAuthority,
                    extraHeaders = extraHeaders,
                    totalTimeoutMillis = totalTimeoutMillis,
                    perAttemptTimeoutMillis = perAttemptTimeoutMillis,
                    includeServerId = includeServerId,
                    idempotent = idempotent,
                ).also { response ->
                    currentCoroutineContext()[RaftRateLimitNote]?.noteAnswer(path, response.code, response.raftRetryAfterMillis())
                }
        if (prefetch.aborted) {
            // The queue dropped this prefetch (owner change, app backgrounded): work it started on another
            // scope ends here instead of sending the rest of its reads.
            return HomeNetworkResponse(
                code = RaftPrefetchWriteRefusedCode,
                bodyText = null,
                errorBodyText = RaftPrefetchAbortedBody,
            )
        }
        if (!raftPrefetchMaySend(method, bodyText)) {
            prefetch.noteRefusedWrite()
            warningLogger(
                "endpoint category=${path.networkDiagnosticsCategory()} path=${path.networkDiagnosticsPath()} " +
                    "method=${method.uppercase()} code=0 durationMs=0 result=prefetch_write_refused " +
                    "prefetch=${prefetch.tier.wireValue}"
            )
            return HomeNetworkResponse(
                code = RaftPrefetchWriteRefusedCode,
                bodyText = null,
                errorBodyText = RaftPrefetchWriteRefusedBody,
            )
        }
        // An open that took this prefetch over waits on it: its reads go out as the open's own (the caller's
        // priority, no prefetch header), never behind the Background lane.
        val ticket = prefetch.beginRequest()
        val sharedRead =
            RaftPrefetchSharedRead(
                openPriority = priority,
                openHeaders = extraHeaders,
                prefetchHeaders = extraHeaders + prefetch.headers(),
                answeredForOpenAtStart = ticket == null,
            )
        val response =
            try {
                withContext(if (ticket != null) ticket + sharedRead else sharedRead) {
                    requestInternalResolved(
                        priority = if (ticket != null) DataRequestPriority.Background else priority,
                        path = path,
                        method = method,
                        query = query,
                        serverIdOverride = serverIdOverride,
                        bodyText = bodyText,
                        expectedAuthority = expectedAuthority,
                        extraHeaders = if (ticket != null) sharedRead.prefetchHeaders else extraHeaders,
                        totalTimeoutMillis = totalTimeoutMillis,
                        perAttemptTimeoutMillis = perAttemptTimeoutMillis,
                        includeServerId = includeServerId,
                        prefetchRead = sharedRead,
                        idempotent = idempotent,
                    )
                }
            } finally {
                ticket?.close()
            }
        // Only what the prefetch itself was answered feeds its backoff and pause: a read an open took over (or a
        // retry that went out for an open that joined it) is the open's, its 5xx / 429 included.
        if (!sharedRead.answeredForOpen) {
            prefetch.noteAnswer(response.code, response.raftRetryAfterMillis())
            currentCoroutineContext()[RaftRateLimitNote]?.noteAnswer(path, response.code, response.raftRetryAfterMillis())
        }
        return response
    }

    private suspend fun requestInternalResolved(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        bodyText: String?,
        expectedAuthority: RaftExpectedAuthBinding?,
        extraHeaders: Map<String, String> = emptyMap(),
        totalTimeoutMillis: Long? = null,
        perAttemptTimeoutMillis: Long? = null,
        includeServerId: Boolean = true,
        /** A read of a background prefetch: how its retries go out (see [prefetchRetryAttempt]). */
        prefetchRead: RaftPrefetchSharedRead? = null,
        idempotent: Boolean = false,
    ): HomeNetworkResponse {
        val session = sessionStore.readSession()
        val capturedServerScope = if (includeServerId && serverIdOverride == null) session.captureServerScope() else null
        val send: suspend () -> HomeNetworkResponse = {
            sendRequest(
                priority = priority,
                path = path,
                method = method,
                query = query,
                serverIdOverride = serverIdOverride,
                capturedServerScope = capturedServerScope,
                bodyText = bodyText,
                expectedAuthority = expectedAuthority,
                extraHeaders = extraHeaders,
                totalTimeoutMillis = totalTimeoutMillis,
                perAttemptTimeoutMillis = perAttemptTimeoutMillis,
                includeServerId = includeServerId,
                prefetchRead = prefetchRead,
                idempotent = idempotent,
            )
        }
        val baseUrl = expectedAuthority?.environmentId?.normalizedEnvironmentId() ?: currentBaseUrl()
        val normalizedBaseUrl = baseUrl.normalizedEnvironmentId()
        if (!method.equals("GET", ignoreCase = true) || bodyText != null) {
            // A write closes this account's GETs already in flight to later joiners (read-after-write),
            // and any non-GET targeting `channels/<uuid>` (or `channels/...`) immediately evicts and
            // invalidates the short-TTL channel detail coalescer.
            val writeScope = RaftInFlightGetDedupe.WriteScope(baseUrl, session?.user?.id)
            val mutatedChannelId = extractMutatedChannelId(path)
            return when {
                mutatedChannelId != null ->
                    channelDetailCoalescer.writeChannel(normalizedBaseUrl, session?.user?.id, mutatedChannelId) {
                        inFlightGets.write(writeScope, send)
                    }
                isChannelRoutePath(path) ->
                    channelDetailCoalescer.writeAllChannels(normalizedBaseUrl, session?.user?.id) {
                        inFlightGets.write(writeScope, send)
                    }
                else -> inFlightGets.write(writeScope, send)
            }
        }
        val nonObservabilityHeaders =
            extraHeaders.entries
                .filter { it.key !in RaftFetchObservabilityHeaders }
                .map { it.key to it.value }
                .sortedBy { it.first }
        val hasOnlyObservabilityHeaders =
            extraHeaders.keys.all { it in RaftFetchObservabilityHeaders || it == RaftFetchReasonHeader }
        val plainChannelId =
            if (query.isEmpty() && hasOnlyObservabilityHeaders) {
                extractPlainChannelDetailId(path)
            } else {
                null
            }
        if (includeServerId && plainChannelId != null && session != null && session.accessToken.isNotBlank()) {
            val effectiveServerId = (serverIdOverride?.value ?: session.currentServerId)?.trim().orEmpty()
            val sessionUserId = session.user.id.trim()
            val liveBaseUrl = currentBaseUrl()
            val authorityValid =
                expectedAuthority == null ||
                    (
                        expectedAuthority.matchesCurrentEnvironment(liveBaseUrl) &&
                            session.matchesExpectedAuthorityForRequest(expectedAuthority, effectiveServerId, liveBaseUrl)
                        )
            if (authorityValid && effectiveServerId.isNotEmpty() && sessionUserId.isNotEmpty()) {
                val channelKey =
                    RaftChannelDetailGetCoalescer.Key(
                        baseUrl = normalizedBaseUrl,
                        sessionUserId = sessionUserId,
                        sessionIdentity = session.accessToken,
                        serverId = effectiveServerId,
                        channelId = plainChannelId,
                    )
                val response = channelDetailCoalescer.run(channelKey, priority.toNetworkPriority(), send)
                if (expectedAuthority != null) {
                    val postBaseUrl = currentBaseUrl()
                    val postSession = sessionStore.readSession()
                    val postServerId = (serverIdOverride?.value ?: postSession?.currentServerId)?.trim().orEmpty()
                    val stillValid =
                        expectedAuthority.matchesCurrentEnvironment(postBaseUrl) &&
                            postSession?.matchesExpectedAuthorityIdentity(expectedAuthority, postServerId, postBaseUrl) == true
                    if (!stillValid) return routeEnvironmentChangedResponse()
                }
                return response
            }
        }
        val key =
            RaftInFlightGetDedupe.Key(
                baseUrl = baseUrl,
                path = path,
                query = query,
                serverIdOverride = if (includeServerId) serverIdOverride?.value else null,
                // A read's trigger label never splits a shared request (observability only).
                headers = nonObservabilityHeaders,
                authority = expectedAuthority,
                sessionUserId = session?.user?.id,
                sessionServerId = if (includeServerId) session?.currentServerId else null,
            )
        return inFlightGets.run(key, priority.toNetworkPriority(), send)
    }

    private suspend fun sendRequest(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        capturedServerScope: RaftCapturedServerScope?,
        bodyText: String?,
        expectedAuthority: RaftExpectedAuthBinding?,
        extraHeaders: Map<String, String>,
        totalTimeoutMillis: Long?,
        perAttemptTimeoutMillis: Long? = null,
        includeServerId: Boolean = true,
        isPrimaryProbe: Boolean = false,
        prefetchRead: RaftPrefetchSharedRead? = null,
        idempotent: Boolean = false,
    ): HomeNetworkResponse {
        val repeatableRead = !isPrimaryProbe && isRepeatableHttpMethod(method) && bodyText == null
        val normalizedPath = path.networkDiagnosticsPath()
        var retryState = PrimaryReadRetryState()
        var attempt = PrefetchReadAttempt(priority, extraHeaders, ticket = null)
        while (true) {
            val current = attempt
            val sendOnce: suspend () -> HomeNetworkResponse = {
                sendRequestOnce(
                    priority = current.priority,
                    path = path,
                    method = method,
                    query = query,
                    serverIdOverride = serverIdOverride,
                    capturedServerScope = capturedServerScope,
                    bodyText = bodyText,
                    expectedAuthority = expectedAuthority,
                    extraHeaders = current.headers,
                    totalTimeoutMillis = totalTimeoutMillis,
                    perAttemptTimeoutMillis = perAttemptTimeoutMillis,
                    includeServerId = includeServerId,
                    idempotent = idempotent,
                )
            }
            val retryTicket = current.ticket
            val response =
                if (retryTicket == null) {
                    sendOnce()
                } else {
                    try {
                        withContext(retryTicket) { sendOnce() }
                    } finally {
                        retryTicket.close()
                    }
                }
            val primaryInfo = response.primaryUnavailableInfo()
            if (primaryInfo != null) {
                if (!primaryInfo.isReplicaConflict) {
                    serviceNoticeStore?.notePrimaryUnavailable(
                        parseRetryAfterMillis(response.responseHeaders, nowMillis)
                    )
                }
                if (repeatableRead) {
                    val delayMillis =
                        primaryReadRetryDelayMillis(
                            statusCode = response.code,
                            errorBodyText = response.errorBodyText,
                            responseHeaders = response.responseHeaders,
                            state = retryState,
                            bodyText = response.bodyText,
                            random = primaryRetryRandom,
                            nowEpochMillis = nowMillis,
                        )
                    // #proj-mobile:#604: an aborted background prefetch does not keep retrying, unless a
                    // Foreground / Visible read joined its request: the retry is that caller's then.
                    val prefetch = currentCoroutineContext()[RaftPrefetchRequestContext]
                    if (delayMillis != null && !prefetchRetryStops(prefetch, prefetchRead)) {
                        retryState =
                            PrimaryReadRetryState(
                                retries = retryState.retries + 1,
                                waitedMillis = retryState.waitedMillis + delayMillis,
                            )
                        warningLogger(
                            "primary_unavailable_read_retry path=$normalizedPath method=${method.uppercase()} " +
                                "replicaConflict=${primaryInfo.isReplicaConflict} retry=${retryState.retries} " +
                                "delayMs=$delayMillis"
                        )
                        primaryRetrySleep(delayMillis)
                        // Aborted while it slept: it stops here too.
                        if (prefetchRetryStops(prefetch, prefetchRead)) return response
                        attempt = prefetchRetryAttempt(attempt, prefetch, prefetchRead)
                        continue
                    }
                }
                return response
            }
            if (response.isSuccessful) {
                serviceNoticeStore?.noteServiceAnswered()
            }
            return response
        }
    }

    /** One attempt of a read: its priority and headers, and (a prefetch's retry) the ticket it waits under. */
    private class PrefetchReadAttempt(
        val priority: DataRequestPriority,
        val headers: Map<String, String>,
        val ticket: RaftPrefetchSendTicket?,
    )

    /**
     * #proj-mobile:#604: an aborted prefetch's read is not retried, unless a Foreground / Visible caller joined
     * its request ([RaftPrefetchSharedRead.closeForAbort] refuses later ones).
     */
    private fun prefetchRetryStops(prefetch: RaftPrefetchRequestContext?, prefetchRead: RaftPrefetchSharedRead?): Boolean =
        prefetch?.aborted == true && prefetchRead?.closeForAbort() != false

    /**
     * #proj-mobile:#604: the next attempt of a primary-unavailable retry of a prefetch's read.
     * - A Foreground / Visible caller joined the shared request: the retry is that caller's (its priority, or the
     *   open's when that is higher, without the prefetch header), never behind the background lane.
     * - An open took the prefetch over: the retry is the open's read ([RaftPrefetchSharedRead.openPriority],
     *   without the header).
     * - Otherwise it is the prefetch's: Background with the header, waiting for the scheduler again under a new
     *   ticket (an open cannot take the prefetch over while it waits).
     * The joiner check and the Background decision are one step ([RaftPrefetchSharedRead.decideRetry]): a
     * Foreground / Visible ask arriving after a Background retry was decided, until it leaves, is refused and
     * sends its own request rather than waiting behind the background lane.
     */
    private fun prefetchRetryAttempt(
        previous: PrefetchReadAttempt,
        prefetch: RaftPrefetchRequestContext?,
        prefetchRead: RaftPrefetchSharedRead?,
    ): PrefetchReadAttempt {
        prefetchRead ?: return previous
        prefetch ?: return previous
        return when (val route = prefetchRead.decideRetry { prefetch.beginRetry() }) {
            is RaftPrefetchRetryRoute.Joined -> {
                prefetchRead.noteAnsweredForOpen()
                val joined = route.priority.toDataPriority()
                val open = prefetchRead.openPriority.takeIf { prefetch.takenOverByOpen }
                val retryPriority = if (open != null && open.ordinal < joined.ordinal) open else joined
                PrefetchReadAttempt(retryPriority, prefetchRead.openHeaders, ticket = null)
            }
            is RaftPrefetchRetryRoute.Background ->
                PrefetchReadAttempt(DataRequestPriority.Background, prefetchRead.prefetchHeaders, route.ticket)
            RaftPrefetchRetryRoute.Open -> {
                prefetchRead.noteAnsweredForOpen()
                PrefetchReadAttempt(prefetchRead.openPriority, prefetchRead.openHeaders, ticket = null)
            }
        }
    }

    private suspend fun sendRequestOnce(
        priority: DataRequestPriority,
        path: String,
        method: String,
        query: List<Pair<String, String>>,
        serverIdOverride: ServerId?,
        capturedServerScope: RaftCapturedServerScope?,
        bodyText: String?,
        expectedAuthority: RaftExpectedAuthBinding?,
        extraHeaders: Map<String, String>,
        totalTimeoutMillis: Long?,
        perAttemptTimeoutMillis: Long? = null,
        includeServerId: Boolean = true,
        idempotent: Boolean = false,
    ): HomeNetworkResponse {
        val startedAt = TimeSource.Monotonic.markNow()
        val category = path.networkDiagnosticsCategory()
        val normalizedPath = path.networkDiagnosticsPath()
        val requestBaseUrl = expectedAuthority?.environmentId?.normalizedEnvironmentId() ?: currentBaseUrl()
        if (!expectedAuthority.matchesCurrentEnvironment(currentBaseUrl())) {
            return routeEnvironmentChangedResponse()
        }
        val gate = reachabilityGates.forBaseUrl(requestBaseUrl)
        val allowForegroundProbe = priority == DataRequestPriority.Foreground
        val admission =
            when (val result = gate.admit(allowForegroundProbe = allowForegroundProbe)) {
                is RaftHostReachabilityGate.Admission.Blocked -> {
                    warningLogger(
                        "endpoint category=$category path=$normalizedPath method=${method.uppercase()} " +
                            "code=0 durationMs=0 result=network_error" +
                            result.response.transportDiagnosticsLogSuffix()
                    )
                    return result.response
                }
                is RaftHostReachabilityGate.Admission.Proceed -> result
            }
        var recorded = false
        return try {
            requestScheduler.run(
                priority = priority.toNetworkPriority(),
                key = path,
                reason = method.uppercase(),
                timeoutMillis = totalTimeoutMillis,
                // #proj-mobile:#504: the reconnect burst cap holds Background reads only.
                burstCapped = method.equals("GET", ignoreCase = true),
            ) scheduled@{
                if (!expectedAuthority.matchesCurrentEnvironment(currentBaseUrl())) {
                    return@scheduled routeEnvironmentChangedResponse()
                }
                // #proj-mobile:#604: a prefetch read this coroutine itself puts on the wire (not one it joined).
                currentCoroutineContext()[RaftPrefetchSendTicket]?.markSent()
                // A decided Background retry is on the wire now: Foreground / Visible asks may join it again.
                currentCoroutineContext()[RaftPrefetchSharedRead]?.noteSent()
                val transportResponse =
                    authMiddleware(requestBaseUrl).request(
                        serverIdOverride = serverIdOverride,
                        expectedAuthority = expectedAuthority,
                        caller = "shared_network:$normalizedPath",
                        capturedServerScope = capturedServerScope,
                        requireServerId = includeServerId,
                    ) authenticated@{ auth ->
                        if (!expectedAuthority.matchesCurrentEnvironment(currentBaseUrl())) {
                            return@authenticated routeEnvironmentChangedResponse()
                        }
                        if (RealtimeBaselineHistoryRequests.isBaselineHistoryRequest(method, path)) {
                            onBaselineHistoryRequestSent(auth.serverId)
                        }
                        val requestUrl = absoluteUrl(requestBaseUrl, path, query.withThreadPreviewChars(method, path))
                        val requestHeaders =
                            buildMap<String, String> {
                                putAll(extraHeaders)
                                put(HEADER_AUTHORIZATION, auth.authorization)
                                if (includeServerId) {
                                    put(HEADER_SERVER_ID, auth.serverId)
                                } else {
                                    keys.removeAll { it.equals(HEADER_SERVER_ID, ignoreCase = true) }
                                }
                            }
                        val effectiveTransportTimeoutMillis = perAttemptTimeoutMillis ?: totalTimeoutMillis
                        val sent =
                            authMeFlight.execute(method.uppercase(), requestUrl, requestHeaders, priority.toNetworkPriority()) {
                                when {
                                    idempotent ->
                                        executor.executeIdempotent(
                                            priority = priority.toNetworkPriority(),
                                            url = requestUrl,
                                            method = method.uppercase(),
                                            headers = requestHeaders,
                                            bodyText = bodyText,
                                            jsonBody = bodyText != null,
                                            totalTimeoutMillis = effectiveTransportTimeoutMillis,
                                        )
                                    effectiveTransportTimeoutMillis == null ->
                                        executor.execute(
                                            priority = priority.toNetworkPriority(),
                                            url = requestUrl,
                                            method = method.uppercase(),
                                            headers = requestHeaders,
                                            bodyText = bodyText,
                                            jsonBody = bodyText != null
                                        )
                                    else ->
                                        // The transport enforces either the whole-call budget or the per-attempt
                                        // budget (leaving auth refresh outside the per-attempt HTTP timeout).
                                        executor.executeWithTotalTimeout(
                                            priority = priority.toNetworkPriority(),
                                            url = requestUrl,
                                            method = method.uppercase(),
                                            headers = requestHeaders,
                                            bodyText = bodyText,
                                            jsonBody = bodyText != null,
                                            totalTimeoutMillis = effectiveTransportTimeoutMillis,
                                        )
                                }
                            }
                        val response = sent.toHomeNetworkResponse()
                        if (expectedAuthority.matchesCurrentEnvironment(currentBaseUrl())) {
                            response
                        } else {
                            routeEnvironmentChangedResponse()
                        }
                    }
                val response =
                    if (expectedAuthority.matchesCurrentEnvironment(currentBaseUrl())) {
                        transportResponse
                    } else {
                        routeEnvironmentChangedResponse()
                    }
                val endpointDiagnostic =
                    "endpoint category=$category path=$normalizedPath method=${method.uppercase()} " +
                        "queryKeys=${query.networkDiagnosticsQueryKeys()} " +
                        "queryMeta=${query.networkDiagnosticsQueryMeta()} " +
                        "requestBytes=${bodyText?.encodeToByteArray()?.size ?: 0} " +
                        "responseBytes=${response.bodyText?.encodeToByteArray()?.size ?: 0} " +
                        "errorBytes=${response.errorBodyText?.encodeToByteArray()?.size ?: 0} " +
                        "code=${response.code} durationMs=${startedAt.elapsedNow().inWholeMilliseconds} " +
                        "result=${response.networkDiagnosticsResult()}" +
                        response.errorBodyLogSuffix(normalizedPath) +
                        response.requestIdLogSuffix() +
                        response.transportDiagnosticsLogSuffix()
                if (response.code == 401) {
                    criticalWarningLogger(endpointDiagnostic)
                } else {
                    warningLogger(endpointDiagnostic)
                }
                if (accountDeletionPendingSignal.observe(response.code, response.errorBodyText)) {
                    criticalWarningLogger("account_deletion_pending path=$normalizedPath action=open_deletion_page")
                }
                if (ssoRequiredSignal.observe(response.code, response.errorBodyText, response.responseHeaders.raftResponseTraceIdOrNull())) {
                    criticalWarningLogger("sso_required path=$normalizedPath action=sign_in_again")
                }
                gate.record(
                    response = response,
                    probe = admission.probe,
                    epoch = admission.epoch,
                    isForeground = allowForegroundProbe,
                )
                recorded = true
                response
            }
        } catch (timeout: RaftRequestTimeoutException) {
            timeout.toTimeoutNetworkResponse(
                category = category,
                path = normalizedPath,
                method = method.uppercase(),
                requestBytes = (bodyText?.encodeToByteArray()?.size ?: 0).toLong(),
                durationMs = startedAt.elapsedNow().inWholeMilliseconds,
                warningLogger = warningLogger
            )
        } finally {
            // Cancelled, timed out or thrown: a probe that never reported must not keep the gate shut.
            if (!recorded) gate.abandon(probe = admission.probe, epoch = admission.epoch)
        }
    }

    override suspend fun requestRawAbsoluteUrl(
        priority: DataRequestPriority,
        url: String,
        method: String,
        headers: Map<String, String>,
        bodyText: String?
    ): HomeNetworkResponse {
        val startedAt = TimeSource.Monotonic.markNow()
        val diagnosticPath = raftRedactSensitivePath(url.substringBefore('?'))
        return try {
            requestScheduler.run(
                priority = priority.toNetworkPriority(),
                key = diagnosticPath,
                reason = "raw:${method.uppercase()}",
                burstCapped = method.equals("GET", ignoreCase = true),
            ) {
                val response =
                    authMeFlight.execute(method.uppercase(), url, headers, priority.toNetworkPriority()) {
                        executor.execute(
                            priority = priority.toNetworkPriority(),
                            url = url,
                            method = method.uppercase(),
                            headers = headers,
                            bodyText = bodyText,
                            jsonBody = false
                        )
                    }.toHomeNetworkResponse()
                warningLogger(
                    "endpoint category=raw_absolute_url path=$diagnosticPath method=${method.uppercase()} " +
                        "requestBytes=${bodyText?.encodeToByteArray()?.size ?: 0} " +
                        "responseBytes=${response.bodyText?.encodeToByteArray()?.size ?: 0} " +
                        "errorBytes=${response.errorBodyText?.encodeToByteArray()?.size ?: 0} " +
                        "code=${response.code} durationMs=${startedAt.elapsedNow().inWholeMilliseconds} " +
                        "result=${response.networkDiagnosticsResult()}" +
                        response.requestIdLogSuffix()
                )
                response
            }
        } catch (timeout: RaftRequestTimeoutException) {
            timeout.toTimeoutNetworkResponse(
                category = "raw_absolute_url",
                path = diagnosticPath,
                method = method.uppercase(),
                requestBytes = (bodyText?.encodeToByteArray()?.size ?: 0).toLong(),
                durationMs = startedAt.elapsedNow().inWholeMilliseconds,
                warningLogger = warningLogger
            )
        }
    }

    override suspend fun requestBytes(
        priority: DataRequestPriority,
        path: String,
        serverIdOverride: ServerId?,
        maxBytes: Int,
    ): HomeNetworkBytesResponse = requestBytesInternal(priority, path, serverIdOverride, maxBytes, extraHeaders = emptyMap())

    override suspend fun requestBytesWithHeaders(
        priority: DataRequestPriority,
        path: String,
        headers: Map<String, String>,
        serverIdOverride: ServerId?,
        maxBytes: Int,
    ): HomeNetworkBytesResponse = requestBytesInternal(priority, path, serverIdOverride, maxBytes, extraHeaders = headers)

    private suspend fun requestBytesInternal(
        priority: DataRequestPriority,
        path: String,
        serverIdOverride: ServerId?,
        maxBytes: Int,
        extraHeaders: Map<String, String>,
    ): HomeNetworkBytesResponse {
        val startedAt = TimeSource.Monotonic.markNow()
        val normalizedPath = path.networkDiagnosticsPath()
        val requestBaseUrl = currentBaseUrl()
        val capturedServerScope = if (serverIdOverride == null) captureCurrentServerScope() else null
        var body: ByteArray? = null
        var contentType: String? = null
        var failure: String? = null
        val response =
            try {
                requestScheduler.run(
                    priority = priority.toNetworkPriority(),
                    key = path,
                    reason = "GET_BYTES"
                ) {
                    authMiddleware(requestBaseUrl).request(
                        serverIdOverride = serverIdOverride,
                        caller = "shared_network_bytes:$normalizedPath",
                        capturedServerScope = capturedServerScope,
                    ) { auth ->
                        // A retry after a refresh starts over.
                        body = null
                        contentType = null
                        val chunks = mutableListOf<ByteArray>()
                        var received = 0
                        val answer =
                            raftStreamingGet(
                                url = absoluteUrl(requestBaseUrl, path),
                                // Auth and server binding win over a same-named extra header.
                                requestHeaders =
                                    extraHeaders.filterKeys { name ->
                                        !name.equals(HEADER_AUTHORIZATION, ignoreCase = true) &&
                                            !name.equals(HEADER_SERVER_ID, ignoreCase = true) &&
                                            !name.equals("Accept", ignoreCase = true)
                                    } +
                                        mapOf(
                                            "Accept" to "*/*",
                                            HEADER_AUTHORIZATION to auth.authorization,
                                            HEADER_SERVER_ID to auth.serverId,
                                        ),
                                priority = priority.toNetworkPriority(),
                                connectTimeoutMillis = RAFT_KTOR_CONNECT_TIMEOUT_MILLIS,
                                socketTimeoutMillis = null,
                                totalTimeoutMillis = RAFT_NETWORK_BYTES_TIMEOUT_MILLIS,
                                onResponseStart = { status, length, _ ->
                                    if (length != null && length > maxBytes) throw RaftNetworkBytesTooLarge()
                                    status in 200..299
                                },
                                onChunk = { chunk ->
                                    received += chunk.size
                                    if (received > maxBytes) throw RaftNetworkBytesTooLarge()
                                    chunks += chunk
                                },
                            )
                        if (answer.statusCode in 200..299) {
                            body = combineDownloadedChunks(chunks, received)
                            contentType =
                                answer.headers.entries
                                    .firstOrNull { (name, _) -> name.equals("Content-Type", ignoreCase = true) }
                                    ?.value?.firstOrNull()
                                    ?.substringBefore(';')?.trim()?.lowercase()?.takeIf(String::isNotBlank)
                        }
                        HomeNetworkResponse(code = answer.statusCode, bodyText = null, responseHeaders = answer.headers)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (tooLarge: RaftNetworkBytesTooLarge) {
                failure = "too_large"
                HomeNetworkResponse(code = 0, bodyText = null)
            } catch (error: Throwable) {
                failure = error::class.simpleName?.toSafeDiagnosticsToken() ?: "transport"
                HomeNetworkResponse(code = 0, bodyText = null)
            }
        warningLogger(
            "endpoint category=${path.networkDiagnosticsCategory()} path=$normalizedPath method=GET_BYTES " +
                "responseBytes=${body?.size ?: 0} code=${response.code} " +
                "durationMs=${startedAt.elapsedNow().inWholeMilliseconds} " +
                "result=${failure ?: response.networkDiagnosticsResult()}" +
                response.requestIdLogSuffix()
        )
        return HomeNetworkBytesResponse(
            code = response.code,
            bytes = body.takeIf { response.isSuccessful },
            contentType = contentType.takeIf { response.isSuccessful },
        )
    }

    override suspend fun createAttachmentUploadSession(
        priority: DataRequestPriority,
        request: AttachmentUploadSessionCreateRequest,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    override suspend fun completeAttachmentUploadSession(
        priority: DataRequestPriority,
        uploadId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    override suspend fun cancelAttachmentUploadSession(
        priority: DataRequestPriority,
        uploadId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    override suspend fun statusAttachmentUploadSession(
        priority: DataRequestPriority,
        uploadId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    override suspend fun discardDraftAttachment(
        priority: DataRequestPriority,
        attachmentId: String,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse =
        discardDraftAttachmentInternal(
            priority = priority,
            attachmentId = attachmentId,
            serverIdOverride = serverIdOverride,
            expectedAuthority = null,
        )

    override suspend fun putAttachmentUploadBytes(
        priority: DataRequestPriority,
        upload: AttachmentUploadSessionPut,
        bytes: ByteArray,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    override suspend fun putAttachmentUploadFile(
        priority: DataRequestPriority,
        upload: AttachmentUploadSessionPut,
        file: PlatformFile,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): HomeNetworkResponse = authorityBindingRequiredResponse()

    override suspend fun prepareAttachmentUploadFile(
        file: PlatformFile,
    ): RaftPlatformFilePreparationResult =
        RaftPlatformFilePreparationResult.Rejected("auth_authority_binding_required")

    override suspend fun uploadAttachments(
        priority: DataRequestPriority,
        channelId: ChannelId,
        files: List<MultipartFile>
    ): HomeNetworkResponse =
        uploadAttachmentsInternal(priority, channelId, files, expectedAuthority = null, onProgress = null)

    override suspend fun uploadAttachmentsWithProgress(
        priority: DataRequestPriority,
        channelId: ChannelId,
        files: List<MultipartFile>,
        onProgress: (build.raft.app.network.RaftWireTransferProgress) -> Unit
    ): HomeNetworkResponse =
        uploadAttachmentsInternal(
            priority = priority,
            channelId = channelId,
            files = files,
            expectedAuthority = null,
            onProgress = onProgress,
            videoEncoding = null,
        )

    override suspend fun uploadAttachmentsWithVideoEncoding(
        priority: DataRequestPriority,
        channelId: ChannelId,
        files: List<MultipartFile>,
        videoEncoding: String?,
        onProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): HomeNetworkResponse =
        uploadAttachmentsInternal(
            priority = priority,
            channelId = channelId,
            files = files,
            expectedAuthority = null,
            onProgress = onProgress,
            videoEncoding = videoEncoding,
        )

    override suspend fun uploadAttachmentsBound(
        priority: DataRequestPriority,
        channelId: ChannelId,
        files: List<MultipartFile>,
        expectedAuthority: RaftExpectedAuthBinding
    ): HomeNetworkResponse =
        uploadAttachmentsInternal(priority, channelId, files, expectedAuthority, onProgress = null)

    override suspend fun createAttachmentUploadSessionBound(
        priority: DataRequestPriority,
        request: AttachmentUploadSessionCreateRequest,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse {
        // A composer upload's first request: its preparation ends here, and the call joins its trace.
        val uploadTiming = currentCoroutineContext()[RaftAttachmentUploadTimingRecorder]
        val route =
            if (request.transfer == ATTACHMENT_UPLOAD_TRANSFER_CHUNKED) {
                RaftAttachmentUploadRouteChunked
            } else {
                RaftAttachmentUploadRouteDirect
            }
        uploadTiming?.uploadRequestStarting(route)
        return requestInternal(
            priority = priority,
            path = "attachments/upload-sessions",
            method = "POST",
            query = emptyList(),
            serverIdOverride = ServerId(expectedAuthority.serverId),
            bodyText = encodeSharedAttachmentUploadSessionCreateRequest(request),
            expectedAuthority = expectedAuthority,
            extraHeaders = uploadTiming?.traceHeaders().orEmpty(),
        ).also { answer ->
            uploadTiming?.controlCallFinished(RaftAttachmentUploadPhaseCreate, answer.raftRequestTimedOut())
        }
    }

    override suspend fun completeAttachmentUploadSessionBound(
        priority: DataRequestPriority,
        uploadId: String,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse {
        val normalizedUploadId = uploadId.trim()
        if (!isLegalAttachmentUploadSessionId(normalizedUploadId)) {
            return invalidAttachmentUploadSessionIdResponse()
        }
        val uploadTiming = currentCoroutineContext()[RaftAttachmentUploadTimingRecorder]
        return requestInternal(
            priority = priority,
            path = "attachments/upload-sessions/$normalizedUploadId/complete",
            method = "POST",
            query = emptyList(),
            serverIdOverride = ServerId(expectedAuthority.serverId),
            bodyText = null,
            expectedAuthority = expectedAuthority,
            extraHeaders = uploadTiming?.traceHeaders().orEmpty(),
            // Past the server's own 30 s storage check, so its answer is heard (web slock #15743).
            totalTimeoutMillis = RAFT_ATTACHMENT_UPLOAD_COMPLETE_TIMEOUT_MILLIS,
        ).also { answer ->
            uploadTiming?.controlCallFinished(RaftAttachmentUploadPhaseComplete, answer.raftRequestTimedOut())
        }
    }

    override suspend fun cancelAttachmentUploadSessionBound(
        priority: DataRequestPriority,
        uploadId: String,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse {
        val normalizedUploadId = uploadId.trim()
        if (!isLegalAttachmentUploadSessionId(normalizedUploadId)) {
            return invalidAttachmentUploadSessionIdResponse()
        }
        return requestInternal(
            priority = priority,
            path = "attachments/upload-sessions/$normalizedUploadId",
            method = "DELETE",
            query = emptyList(),
            serverIdOverride = ServerId(expectedAuthority.serverId),
            bodyText = null,
            expectedAuthority = expectedAuthority,
            // Joins the upload's trace; a cleanup call is not one of the event's phases.
            extraHeaders = currentCoroutineContext()[RaftAttachmentUploadTimingRecorder]?.traceHeaders().orEmpty(),
        )
    }

    override suspend fun statusAttachmentUploadSessionBound(
        priority: DataRequestPriority,
        uploadId: String,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse {
        val normalizedUploadId = uploadId.trim()
        if (!isLegalAttachmentUploadSessionId(normalizedUploadId)) {
            return invalidAttachmentUploadSessionIdResponse()
        }
        val uploadTiming = currentCoroutineContext()[RaftAttachmentUploadTimingRecorder]
        return requestInternal(
            priority = priority,
            path = "attachments/upload-sessions/$normalizedUploadId",
            method = "GET",
            query = emptyList(),
            serverIdOverride = ServerId(expectedAuthority.serverId),
            bodyText = null,
            expectedAuthority = expectedAuthority,
            extraHeaders = uploadTiming?.traceHeaders().orEmpty(),
        ).also { answer ->
            uploadTiming?.controlCallFinished(RaftAttachmentUploadPhaseStatus, answer.raftRequestTimedOut())
        }
    }

    override suspend fun listActiveAttachmentUploadSessionsBound(
        priority: DataRequestPriority,
        channelId: ChannelId,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse {
        val normalizedChannelId = channelId.value.trim()
        if (normalizedChannelId.isEmpty() || normalizedChannelId.any { it == '/' || it == '?' || it == '#' || it.isWhitespace() }) {
            return HomeNetworkResponse(
                code = 400,
                bodyText = null,
                errorBodyText = """{"code":"UPLOAD_INVALID_REQUEST","message":"Invalid channel ID.","retryable":false}""",
            )
        }
        val uploadTiming = currentCoroutineContext()[RaftAttachmentUploadTimingRecorder]
        return requestInternal(
            priority = priority,
            path = "attachments/upload-sessions/$normalizedChannelId/active",
            method = "GET",
            query = emptyList(),
            serverIdOverride = ServerId(expectedAuthority.serverId),
            bodyText = null,
            expectedAuthority = expectedAuthority,
            extraHeaders = uploadTiming?.traceHeaders().orEmpty(),
        )
    }

    override suspend fun getAttachmentUploadSessionPartsBound(
        priority: DataRequestPriority,
        uploadId: String,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse {
        val normalizedUploadId = uploadId.trim()
        if (!isLegalAttachmentUploadSessionId(normalizedUploadId)) {
            return invalidAttachmentUploadSessionIdResponse()
        }
        val uploadTiming = currentCoroutineContext()[RaftAttachmentUploadTimingRecorder]
        return requestInternal(
            priority = priority,
            path = "attachments/upload-sessions/$normalizedUploadId/parts",
            method = "GET",
            query = emptyList(),
            serverIdOverride = ServerId(expectedAuthority.serverId),
            bodyText = null,
            expectedAuthority = expectedAuthority,
            extraHeaders = uploadTiming?.traceHeaders().orEmpty(),
        ).also { answer ->
            uploadTiming?.controlCallFinished(RaftAttachmentUploadPhaseStatus, answer.raftRequestTimedOut())
        }
    }

    override suspend fun getAttachmentUploadPartUrlsBound(
        priority: DataRequestPriority,
        uploadId: String,
        partNumbers: List<Int>,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse {
        val normalizedUploadId = uploadId.trim()
        if (!isLegalAttachmentUploadSessionId(normalizedUploadId)) {
            return invalidAttachmentUploadSessionIdResponse()
        }
        val body =
            runCatching { encodeSharedAttachmentUploadPartUrlsRequest(partNumbers) }
                .getOrElse {
                    return HomeNetworkResponse(
                        code = 400,
                        bodyText = null,
                        errorBodyText = """{"code":"UPLOAD_INVALID_REQUEST","message":"Invalid part numbers.","retryable":false}""",
                    )
                }
        val uploadTiming = currentCoroutineContext()[RaftAttachmentUploadTimingRecorder]
        return requestInternal(
            priority = priority,
            path = "attachments/upload-sessions/$normalizedUploadId/part-urls",
            method = "POST",
            query = emptyList(),
            serverIdOverride = ServerId(expectedAuthority.serverId),
            bodyText = body,
            expectedAuthority = expectedAuthority,
            extraHeaders = uploadTiming?.traceHeaders().orEmpty(),
        ).also { answer ->
            uploadTiming?.controlCallFinished(RaftAttachmentUploadPhaseStatus, answer.raftRequestTimedOut())
        }
    }

    override suspend fun putAttachmentUploadPartBytesBound(
        priority: DataRequestPriority,
        part: AttachmentUploadPartUrl,
        bytes: ByteArray,
        expectedAuthority: RaftExpectedAuthBinding,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): HomeNetworkResponse =
        executePresignedPartPut(
            priority = priority,
            part = part,
            bodyBytes = bytes,
            bodyFile = null,
            expectedAuthority = expectedAuthority,
            onUploadProgress = onUploadProgress,
        )

    override suspend fun putAttachmentUploadPartFileRangeBound(
        priority: DataRequestPriority,
        part: AttachmentUploadPartUrl,
        file: PlatformFile,
        offsetBytes: Long,
        lengthBytes: Long,
        expectedAuthority: RaftExpectedAuthBinding,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): HomeNetworkResponse {
        if (!expectedAuthority.isCurrentForPresignedPut()) {
            return routeEnvironmentChangedResponse()
        }
        val ref = file.fileRef?.trim()?.takeIf { it.isNotBlank() }
        val expectedFileSize = file.sizeBytes?.takeIf { it > 0L }
        if (ref == null || expectedFileSize == null || offsetBytes < 0L || lengthBytes <= 0L || offsetBytes + lengthBytes > expectedFileSize) {
            return invalidPlatformFileLengthResponse()
        }
        val resolver = platformFileResolver
            ?: return HomeNetworkResponse(
                code = 400,
                bodyText = null,
                errorBodyText = """{"error":"file_ref_upload_requires_app_scope_file_resolver"}""",
            )
        return executePresignedPartPut(
            priority = priority,
            part = part,
            bodyBytes = null,
            bodyFile = RaftHttpFileBody(
                path = ref,
                // UploadPart MUST NOT carry Content-Type (not signed by R2).
                contentType = "",
                contentLength = lengthBytes,
                openStream = {
                    val source = resolver.openFileRangeStream(ref, expectedFileSize, offsetBytes, lengthBytes)
                    boundedPlatformFileRangeNetworkStream(lengthBytes, source)
                },
            ),
            expectedAuthority = expectedAuthority,
            onUploadProgress = onUploadProgress,
        )
    }

    override suspend fun computeAttachmentUploadFileHeadSha256Bound(
        file: PlatformFile,
        headBytes: Long,
        expectedAuthority: RaftExpectedAuthBinding,
    ): String? {
        if (!expectedAuthority.isCurrentForPresignedPut()) return null
        val digest = computePlatformFileHeadSha256(file, platformFileResolver, headBytes)
        return if (expectedAuthority.isCurrentForPresignedPut()) digest else null
    }

    override suspend fun discardDraftAttachmentBound(
        priority: DataRequestPriority,
        attachmentId: String,
        expectedAuthority: RaftExpectedAuthBinding,
    ): HomeNetworkResponse =
        discardDraftAttachmentInternal(
            priority = priority,
            attachmentId = attachmentId,
            serverIdOverride = ServerId(expectedAuthority.serverId),
            expectedAuthority = expectedAuthority,
        )

    private suspend fun discardDraftAttachmentInternal(
        priority: DataRequestPriority,
        attachmentId: String,
        serverIdOverride: ServerId?,
        expectedAuthority: RaftExpectedAuthBinding?,
    ): HomeNetworkResponse {
        val normalizedId = attachmentId.trim()
        if (!isSafeDraftAttachmentIdSegment(normalizedId)) {
            return HomeNetworkResponse(
                code = 400,
                bodyText = """{"code":"invalid_input","error":"Invalid attachment ID."}""",
            )
        }
        return requestInternal(
            priority = priority,
            path = "attachments/$normalizedId/draft",
            method = "DELETE",
            query = emptyList(),
            serverIdOverride = serverIdOverride,
            bodyText = null,
            expectedAuthority = expectedAuthority,
            totalTimeoutMillis = RAFT_ATTACHMENT_DRAFT_DISCARD_TIMEOUT_MILLIS,
        )
    }

    override suspend fun putAttachmentUploadBytesBound(
        priority: DataRequestPriority,
        upload: AttachmentUploadSessionPut,
        bytes: ByteArray,
        expectedAuthority: RaftExpectedAuthBinding,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): HomeNetworkResponse =
        executePresignedPut(
            priority = priority,
            upload = upload,
            bodyBytes = bytes,
            bodyFile = null,
            expectedAuthority = expectedAuthority,
            onUploadProgress = onUploadProgress,
        )

    override suspend fun putAttachmentUploadFileBound(
        priority: DataRequestPriority,
        upload: AttachmentUploadSessionPut,
        file: PlatformFile,
        expectedAuthority: RaftExpectedAuthBinding,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): HomeNetworkResponse {
        // Do not even stat a private file after the captured route authority has gone stale.
        // [executePresignedPut] repeats this check immediately before and after transport; this
        // earlier fence keeps local-file resolution in the same authority-bound operation.
        if (!expectedAuthority.isCurrentForPresignedPut()) {
            return routeEnvironmentChangedResponse()
        }
        val resolved =
            when (
                val result =
                    listOf(
                        MultipartFile(
                            name = "file",
                            fileName = file.fileName,
                            mimeType = file.mimeType ?: "application/octet-stream",
                            bytes = file.bytes,
                            fileRef = file.fileRef,
                            sizeBytes = file.sizeBytes,
                        )
                    ).preparePlatformFileStreams()
            ) {
                is ResolvedPlatformFiles.Content -> result.files.single()
                is ResolvedPlatformFiles.Error -> return result.response
            }
        val opener = resolved.streamOpener
        val ref = resolved.fileRef
        return if (opener != null && ref != null && resolved.bytes.isEmpty()) {
            // `executeFile` must receive the length obtained from the resolver's successful stat
            // operation.  Never fall back to the caller's optional hint (or zero): a stale/missing
            // hint would let the HTTP engine advertise a length which is not what the opened file
            // can produce, and some platforms reject that only after bytes have started flowing.
            val verifiedContentLength =
                resolved.sizeBytes?.takeIf { it > 0L }
                    ?: return invalidPlatformFileLengthResponse()
            executePresignedPut(
                priority = priority,
                upload = upload,
                bodyBytes = null,
                bodyFile = RaftHttpFileBody(
                    path = ref,
                    contentType = upload.headers["Content-Type"].orEmpty(),
                    contentLength = verifiedContentLength,
                    openStream = { opener.open() },
                ),
                expectedAuthority = expectedAuthority,
                onUploadProgress = onUploadProgress,
            )
        } else {
            executePresignedPut(
                priority = priority,
                upload = upload,
                bodyBytes = resolved.bytes,
                bodyFile = null,
                expectedAuthority = expectedAuthority,
                onUploadProgress = onUploadProgress,
            )
        }
    }

    override suspend fun prepareAttachmentUploadFileBound(
        file: PlatformFile,
        expectedAuthority: RaftExpectedAuthBinding,
    ): RaftPlatformFilePreparationResult {
        if (!expectedAuthority.isCurrentForPresignedPut()) {
            return RaftPlatformFilePreparationResult.Rejected(
                code = "auth_authority_changed",
                retryable = true,
            )
        }
        val ref = file.fileRef?.trim()?.takeIf { it.isNotBlank() }
        if (ref == null) {
            if (file.bytes.isEmpty()) {
                return RaftPlatformFilePreparationResult.Rejected(
                    code = "attachment_size_unavailable",
                    retryable = false,
                )
            }
            return RaftPlatformFilePreparationResult.Ready(
                sizeBytes = file.bytes.size.toLong(),
                lastModifiedMillis = file.lastModifiedMillis?.takeIf { it >= 0L },
            )
        }
        if (file.bytes.isNotEmpty()) {
            return RaftPlatformFilePreparationResult.Rejected(
                code = "attachment_file_input_conflict",
                retryable = false,
            )
        }
        val resolver = platformFileResolver
            ?: return RaftPlatformFilePreparationResult.Rejected(
                code = "file_ref_upload_requires_app_scope_file_resolver",
                retryable = false,
            )
        val stat = try {
            resolver.statFile(ref)
        } catch (cancellation: kotlinx.coroutines.CancellationException) {
            // Cancellation is a caller-owned lifecycle signal, not a local stat failure.  Do
            // not turn it into a retryable admission error: the coordinator must propagate it
            // so its NonCancellable compensation path can run for any already-created sibling.
            throw cancellation
        } catch (_: Throwable) {
            return RaftPlatformFilePreparationResult.Rejected(
                code = "attachment_size_unavailable",
                retryable = true,
            )
        }
        if (!expectedAuthority.isCurrentForPresignedPut()) {
            return RaftPlatformFilePreparationResult.Rejected(
                code = "auth_authority_changed",
                retryable = true,
            )
        }
        val size = stat.sizeBytes?.takeIf { stat.code in 200..299 && it > 0L }
            ?: return RaftPlatformFilePreparationResult.Rejected(
                // Platform resolver codes/messages may contain implementation details or private
                // file paths. Direct-session admission exposes one canonical local error only.
                code = "attachment_size_unavailable",
                retryable = stat.code == 0 || stat.code in 500..599,
            )
        return RaftPlatformFilePreparationResult.Ready(
            sizeBytes = size,
            lastModifiedMillis = stat.lastModifiedMillis?.takeIf { it >= 0L } ?: file.lastModifiedMillis?.takeIf { it >= 0L },
        )
    }

    private suspend fun uploadAttachmentsInternal(
        priority: DataRequestPriority,
        channelId: ChannelId,
        files: List<MultipartFile>,
        expectedAuthority: RaftExpectedAuthBinding?,
        onProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
        videoEncoding: String? = null,
    ): HomeNetworkResponse {
        val capturedServerScope = if (expectedAuthority == null) captureCurrentServerScope() else null
        val resolvedFiles = files.preparePlatformFileStreams().getOrElse { return it }
        // A composer upload (RaftAttachmentUploadTelemetry.kt): the POST joins its trace and reports
        // what the transport measured. Any other caller has no recorder.
        val uploadTiming = currentCoroutineContext()[RaftAttachmentUploadTimingRecorder]
        // As on the direct route (the session create call): before the request queues for a slot.
        uploadTiming?.uploadRequestStarting(RaftAttachmentUploadRouteLegacy)
        val normalizedVideoEncoding = videoEncoding?.trim()?.takeIf { it in ATTACHMENT_VALID_VIDEO_ENCODINGS }
        val fields =
            buildMap {
                put("channelId", channelId.value)
                if (normalizedVideoEncoding != null) {
                    put("videoEncoding", normalizedVideoEncoding)
                }
            }
        return uploadMultipart(
            priority = priority,
            path = "attachments/upload",
            category = "attachments_upload",
            diagnosticPath = "attachments/upload",
            fields = fields,
            files = resolvedFiles,
            requestBytes = resolvedFiles.uploadByteEstimate(),
            key = "attachments/upload",
            expectedAuthority = expectedAuthority,
            onUploadProgress = onProgress,
            extraHeaders = uploadTiming?.traceHeaders().orEmpty(),
            capturedServerScope = capturedServerScope,
            uploadTiming = uploadTiming,
        )
    }

    /** Execute a presigned object PUT without exposing the bearer URL to diagnostics. */
    private suspend fun executePresignedPut(
        priority: DataRequestPriority,
        upload: AttachmentUploadSessionPut,
        bodyBytes: ByteArray?,
        bodyFile: RaftHttpFileBody?,
        expectedAuthority: RaftExpectedAuthBinding,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): HomeNetworkResponse {
        // A presigned URL is intentionally sent without Authorization, but it remains part of
        // the same captured route operation.  Fence both sides of the I/O against session,
        // account, server, and environment changes so a URL issued for A cannot be used after a
        // switch to B (or a runtime environment change).
        if (!expectedAuthority.isCurrentForPresignedPut()) {
            return routeEnvironmentChangedResponse()
        }
        // A presigned PUT has exactly one admitted body source. An empty in-memory body (or a
        // file body without a positive resolver-derived length) is never a valid attachment and
        // must fail before scheduler admission or transport can issue an empty object.
        if (bodyFile == null && (bodyBytes == null || bodyBytes.isEmpty())) {
            return invalidPlatformFileLengthResponse()
        }
        if (bodyFile != null && bodyFile.contentLength <= 0L) {
            return invalidPlatformFileLengthResponse()
        }
        if (upload.method != "PUT") {
            return HomeNetworkResponse(
                code = 400,
                bodyText = null,
                errorBodyText = "{\"error\":\"attachment_upload_method_invalid\"}",
            )
        }
        val contractError = runCatching {
            requireValidAttachmentUploadPresignedUrl(upload.url)
            requireValidAttachmentUploadPutHeaders(upload.headers)
        }.exceptionOrNull()
        if (contractError != null) {
            return HomeNetworkResponse(
                code = 400,
                bodyText = null,
                errorBodyText = "{\"error\":\"attachment_upload_contract_invalid\"}",
            )
        }
        val key = "attachments/upload-sessions/presigned-put"
        val uploadTiming = currentCoroutineContext()[RaftAttachmentUploadTimingRecorder]
        return try {
            val schedulerTimeoutMillis =
                if (bodyFile != null) {
                    RAFT_DIRECT_UPLOAD_TOTAL_TIMEOUT_MILLIS + RAFT_UPLOAD_SCHEDULER_DISPATCH_MARGIN_MILLIS
                } else {
                    RAFT_UPLOAD_TOTAL_TIMEOUT_MILLIS + RAFT_UPLOAD_SCHEDULER_DISPATCH_MARGIN_MILLIS
                }
            requestScheduler.run(
                priority = priority.toNetworkPriority(),
                key = key,
                reason = "PUT",
                timeoutMillis = schedulerTimeoutMillis,
                burstCapped = false,
            ) {
                if (!expectedAuthority.isCurrentForPresignedPut()) {
                    return@run routeEnvironmentChangedResponse()
                }
                var openedFileStream: RaftByteStream? = null
                uploadTiming?.transferStarting(RaftAttachmentUploadRouteDirect)
                val observedProgress = uploadTiming.observing(onUploadProgress)
                val transportBody =
                    bodyFile?.copy(
                        openStream = {
                            bodyFile.openStream().also { openedFileStream = it }
                        }
                    )
                val response =
                    try {
                        if (transportBody != null) {
                            executor.executeFile(
                                priority = priority.toNetworkPriority(),
                                url = upload.url,
                                method = upload.method,
                                headers = upload.headers,
                                body = transportBody,
                                onUploadProgress = observedProgress,
                            )
                        } else {
                            executor.executeBytes(
                                priority = priority.toNetworkPriority(),
                                url = upload.url,
                                method = upload.method,
                                headers = upload.headers,
                                bodyBytes = bodyBytes!!,
                                onUploadProgress = observedProgress,
                            )
                        }
                    } catch (failure: Throwable) {
                        // The bottom executor owns normal stream consumption. If it opens the
                        // stream and then fails during request setup, reclaim that source here;
                        // RaftByteStream.cancel is idempotent with bounded stream cleanup.
                        openedFileStream?.cancel()
                        throw failure
                    }
                // Times, body size and edge location only; nothing of the URL or the answer.
                uploadTiming?.transferFinished(RaftAttachmentUploadRouteDirect, response.uploadFacts)
                // Deliberately log only the stable category; the signed URL is never emitted.
                // The presigned URL is a bearer capability.  Redact URL-bearing transport error
                // text before it can reach repository error mapping or a user-facing message.
                val homeResponse = response.toHomeNetworkResponse(redactSensitive = true)
                warningLogger(
                    "endpoint category=attachment_presigned_put method=PUT " +
                        "bodyKind=${if (bodyFile == null) "bytes" else "file"} " +
                        "requestBytes=${bodyFile?.contentLength ?: bodyBytes?.size ?: 0} " +
                        "responseBytes=${response.bodyText?.encodeToByteArray()?.size ?: 0} " +
                        "errorBytes=${response.errorBodyText?.encodeToByteArray()?.size ?: 0} " +
                        "code=${response.code} result=${homeResponse.networkDiagnosticsResult()}" +
                        homeResponse.requestIdLogSuffix() + homeResponse.transportDiagnosticsLogSuffix()
                )
                if (expectedAuthority.isCurrentForPresignedPut()) {
                    homeResponse
                } else {
                    routeEnvironmentChangedResponse()
                }
            }
        } catch (timeout: RaftRequestTimeoutException) {
            // The scheduler's own deadline: the transport returned nothing to read times from.
            uploadTiming?.transferFinished(
                RaftAttachmentUploadRouteDirect,
                RaftUploadWireFacts(
                    requestBytes = bodyFile?.contentLength ?: bodyBytes?.size?.toLong(),
                    failureKind = RaftTransportFailureKind.TIMEOUT,
                ),
            )
            timeout.toTimeoutNetworkResponse(
                category = "attachment_presigned_put",
                path = "attachments/upload-sessions/{uploadId}/put",
                method = "PUT",
                requestBytes = bodyFile?.contentLength ?: bodyBytes?.size?.toLong() ?: 0L,
                durationMs = 0L,
                safeMessage = "attachment_presigned_upload_timeout",
                warningLogger = warningLogger,
            )
        }
    }

    /**
     * Execute one presigned UploadPart PUT for a chunked upload (#raft-architecture:#85).
     * Sends ONLY the server-signed headers (never `Content-Type`, never `Authorization`, never
     * `traceparent`) and never logs the presigned URL.
     */
    private suspend fun executePresignedPartPut(
        priority: DataRequestPriority,
        part: AttachmentUploadPartUrl,
        bodyBytes: ByteArray?,
        bodyFile: RaftHttpFileBody?,
        expectedAuthority: RaftExpectedAuthBinding,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?,
    ): HomeNetworkResponse {
        if (!expectedAuthority.isCurrentForPresignedPut()) {
            return routeEnvironmentChangedResponse()
        }
        val expectedLength = bodyFile?.contentLength ?: bodyBytes?.size?.toLong() ?: 0L
        if (expectedLength <= 0L) {
            return invalidPlatformFileLengthResponse()
        }
        val contractError = runCatching {
            requireValidAttachmentUploadPresignedUrl(part.url)
            requireValidAttachmentUploadPartPutHeaders(part.headers)
            require(part.headers["Content-Length"]?.toLongOrNull() == expectedLength) {
                "chunked part body length does not match signed Content-Length"
            }
        }.exceptionOrNull()
        if (contractError != null) {
            return HomeNetworkResponse(
                code = 400,
                bodyText = null,
                errorBodyText = "{\"error\":\"attachment_upload_contract_invalid\"}",
            )
        }
        val key = "attachments/upload-sessions/presigned-part-put/${part.partNumber}"
        return try {
            val schedulerTimeoutMillis =
                if (bodyFile != null) {
                    RAFT_DIRECT_UPLOAD_TOTAL_TIMEOUT_MILLIS + RAFT_UPLOAD_SCHEDULER_DISPATCH_MARGIN_MILLIS
                } else {
                    RAFT_UPLOAD_TOTAL_TIMEOUT_MILLIS + RAFT_UPLOAD_SCHEDULER_DISPATCH_MARGIN_MILLIS
                }
            requestScheduler.run(
                priority = priority.toNetworkPriority(),
                key = key,
                reason = "PUT",
                timeoutMillis = schedulerTimeoutMillis,
                burstCapped = false,
            ) {
                if (!expectedAuthority.isCurrentForPresignedPut()) {
                    return@run routeEnvironmentChangedResponse()
                }
                var openedFileStream: RaftByteStream? = null
                val transportBody =
                    bodyFile?.copy(
                        contentType = "",
                        openStream = {
                            bodyFile.openStream().also { openedFileStream = it }
                        },
                    )
                val response =
                    try {
                        if (transportBody != null) {
                            executor.executeFile(
                                priority = priority.toNetworkPriority(),
                                url = part.url,
                                method = "PUT",
                                headers = part.headers,
                                body = transportBody,
                                onUploadProgress = onUploadProgress,
                            )
                        } else {
                            executor.executeBytes(
                                priority = priority.toNetworkPriority(),
                                url = part.url,
                                method = "PUT",
                                headers = part.headers,
                                bodyBytes = bodyBytes!!,
                                onUploadProgress = onUploadProgress,
                            )
                        }
                    } catch (failure: Throwable) {
                        openedFileStream?.cancel()
                        throw failure
                    }
                val homeResponse = response.toHomeNetworkResponse(redactSensitive = true)
                warningLogger(
                    "endpoint category=attachment_presigned_part_put method=PUT " +
                        "partNumber=${part.partNumber} " +
                        "bodyKind=${if (bodyFile == null) "bytes" else "file"} " +
                        "requestBytes=$expectedLength " +
                        "code=${response.code} result=${homeResponse.networkDiagnosticsResult()}" +
                        homeResponse.requestIdLogSuffix() + homeResponse.transportDiagnosticsLogSuffix()
                )
                if (expectedAuthority.isCurrentForPresignedPut()) {
                    homeResponse
                } else {
                    routeEnvironmentChangedResponse()
                }
            }
        } catch (timeout: RaftRequestTimeoutException) {
            timeout.toTimeoutNetworkResponse(
                category = "attachment_presigned_part_put",
                path = "attachments/upload-sessions/{uploadId}/parts/${part.partNumber}",
                method = "PUT",
                requestBytes = expectedLength,
                durationMs = 0L,
                safeMessage = "attachment_presigned_upload_timeout",
                warningLogger = warningLogger,
            )
        }
    }

    private suspend fun RaftExpectedAuthBinding.isCurrentForPresignedPut(): Boolean {
        val expected = this
        val environment = expected.environmentId.normalizedEnvironmentId()
        if (environment.isBlank() || environment != currentBaseUrl().normalizedEnvironmentId()) {
            return false
        }
        val session = sessionStore.readSession() ?: return false
        return session.matchesExpectedAuthorityForRequest(
            expected = expected,
            effectiveServerId = expected.serverId,
            effectiveEnvironmentId = environment,
        ) && session.servers.any { server -> server.id.trim() == expected.serverId.trim() }
    }

    override suspend fun requestMultipartWithHeaders(
        priority: DataRequestPriority,
        path: String,
        headers: Map<String, String>,
        fields: Map<String, String>,
        files: List<MultipartFile>,
        serverIdOverride: ServerId?,
    ): HomeNetworkResponse {
        val capturedServerScope = if (serverIdOverride == null) captureCurrentServerScope() else null
        val resolvedFiles = files.preparePlatformFileStreams().getOrElse { return it }
        return uploadMultipart(
            priority = priority,
            path = path,
            category = "multipart_request",
            diagnosticPath = path,
            fields = fields,
            files = resolvedFiles,
            requestBytes = resolvedFiles.uploadByteEstimate(),
            key = path,
            extraHeaders = headers,
            serverIdOverride = serverIdOverride,
            capturedServerScope = capturedServerScope,
        )
    }

    override suspend fun uploadAccountAvatar(
        priority: DataRequestPriority,
        file: MultipartFile
    ): HomeNetworkResponse {
        val capturedServerScope = captureCurrentServerScope()
        val resolvedFile = listOf(file).resolvePlatformFileRefs().getOrElse { return it }.single()
        return uploadMultipart(
            priority = priority,
            path = "auth/me/avatar",
            category = "account_avatar_upload",
            diagnosticPath = "auth/me/avatar",
            fields = emptyMap(),
            files = listOf(resolvedFile),
            requestBytes = resolvedFile.bytes.size.toLong(),
            key = "auth/me/avatar",
            capturedServerScope = capturedServerScope,
        )
    }

    override suspend fun uploadAgentAvatar(
        priority: DataRequestPriority,
        agentId: MemberId,
        file: MultipartFile
    ): HomeNetworkResponse {
        val capturedServerScope = captureCurrentServerScope()
        val resolvedFile = listOf(file).resolvePlatformFileRefs().getOrElse { return it }.single()
        val path = "agents/${agentId.value}/avatar"
        return uploadMultipart(
            priority = priority,
            path = path,
            category = "agent_avatar_upload",
            diagnosticPath = path,
            fields = emptyMap(),
            files = listOf(resolvedFile),
            requestBytes = resolvedFile.bytes.size.toLong(),
            key = path,
            capturedServerScope = capturedServerScope,
        )
    }

    override suspend fun uploadServerAvatar(
        priority: DataRequestPriority,
        serverId: String,
        file: MultipartFile
    ): HomeNetworkResponse {
        val capturedServerScope = captureCurrentServerScope()
        val resolvedFile = listOf(file).resolvePlatformFileRefs().getOrElse { return it }.single()
        val cleanServerId = serverId.trim()
        val path = "servers/$cleanServerId/avatar"
        return uploadMultipart(
            priority = priority,
            path = path,
            category = "server_avatar_upload",
            diagnosticPath = "servers/:id/avatar",
            fields = emptyMap(),
            files = listOf(resolvedFile),
            requestBytes = resolvedFile.bytes.size.toLong(),
            key = path,
            serverIdOverride = ServerId(cleanServerId),
            capturedServerScope = capturedServerScope,
        )
    }

    override suspend fun uploadConnectedAppLogo(
        priority: DataRequestPriority,
        clientRecordId: String,
        file: MultipartFile
    ): HomeNetworkResponse {
        val capturedServerScope = captureCurrentServerScope()
        val resolvedFile = listOf(file).resolvePlatformFileRefs().getOrElse { return it }.single()
        val path = "integrations/clients/$clientRecordId/logo"
        return uploadMultipart(
            priority = priority,
            path = path,
            category = "connected_app_logo_upload",
            diagnosticPath = "integrations/clients/:id/logo",
            fields = emptyMap(),
            files = listOf(resolvedFile),
            requestBytes = resolvedFile.bytes.size.toLong(),
            key = path,
            capturedServerScope = capturedServerScope,
        )
    }

    private suspend fun List<MultipartFile>.preparePlatformFileStreams(): ResolvedPlatformFiles {
        // A file reference and an in-memory body are two competing sources for one upload.  Do
        // not let the presence of bytes make the resolver predicate false and silently choose the
        // byte array: direct-session create admitted the reference's identity/size, while the PUT
        // would otherwise send unrelated bytes.  Reject the tuple before any stat, stream open,
        // scheduler, or transport work.
        if (any { it.fileRef?.trim()?.isNotBlank() == true && it.bytes.isNotEmpty() }) {
            return ResolvedPlatformFiles.Error(
                HomeNetworkResponse(
                    code = 400,
                    bodyText = null,
                    errorBodyText = "{\"error\":\"attachment_file_input_conflict\"}",
                )
            )
        }
        if (!requiresPlatformFileResolver()) return ResolvedPlatformFiles.Content(this)
        val resolver = platformFileResolver
            ?: return ResolvedPlatformFiles.Error(fileRefUnsupportedResponse())
        val resolved = mutableListOf<MultipartFile>()
        forEach { file ->
            val fileRef = file.fileRef
            if (fileRef == null || file.bytes.isNotEmpty()) {
                resolved += file
                return@forEach
            }
            val stat =
                try {
                    resolver.statFile(fileRef)
                } catch (cancellation: kotlinx.coroutines.CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    // Resolver failures are local admission failures.  Do not expose exception
                    // text (which may contain a private path), open the source, or execute the
                    // request after a stat failure.
                    return ResolvedPlatformFiles.Error(invalidPlatformFileLengthResponse())
                }
            if (stat.code !in 200..299) {
                // Resolver diagnostics may contain private paths or platform-specific codes.
                // Direct-session admission has one stable local failure contract; do not let
                // those details cross the network/data boundary.
                return ResolvedPlatformFiles.Error(invalidPlatformFileLengthResponse())
            }
            val actualSizeBytes = stat.sizeBytes?.takeIf { it > 0L }
                ?: return ResolvedPlatformFiles.Error(
                    invalidPlatformFileLengthResponse()
                )
            resolved +=
                file.copy(
                    sizeBytes = actualSizeBytes,
                    streamOpener =
                        MultipartFileStreamOpener {
                            boundedPlatformFileNetworkStream(
                                expectedSizeBytes = actualSizeBytes,
                                source =
                                    resolver.openFileStream(
                                        fileRef = fileRef,
                                        expectedSizeBytes = actualSizeBytes
                                    )
                            )
                        }
                )
        }
        return ResolvedPlatformFiles.Content(resolved)
    }

    private suspend fun List<MultipartFile>.resolvePlatformFileRefs(): ResolvedPlatformFiles {
        if (!requiresPlatformFileResolver()) return ResolvedPlatformFiles.Content(this)
        val resolver = platformFileResolver
            ?: return ResolvedPlatformFiles.Error(fileRefUnsupportedResponse())
        val resolved = mutableListOf<MultipartFile>()
        forEach { file ->
            val fileRef = file.fileRef
            if (fileRef == null || file.bytes.isNotEmpty()) {
                resolved += file
                return@forEach
            }
            val response = resolver.readFile(fileRef)
            if (!response.success) {
                return ResolvedPlatformFiles.Error(
                    HomeNetworkResponse(
                        code = 400,
                        bodyText = null,
                        errorBodyText =
                            platformFileReadErrorBody(
                                errorCode = response.errorCode,
                                message = response.message
                            )
                    )
                )
            }
            resolved +=
                file.copy(
                    bytes = response.bytes,
                    fileRef = null,
                    sizeBytes = file.sizeBytes ?: response.sizeBytes ?: response.bytes.size.toLong()
                )
        }
        return ResolvedPlatformFiles.Content(resolved)
    }

    private suspend fun uploadMultipart(
        priority: DataRequestPriority,
        path: String,
        category: String,
        diagnosticPath: String,
        fields: Map<String, String>,
        files: List<MultipartFile>,
        requestBytes: Long,
        key: String,
        expectedAuthority: RaftExpectedAuthBinding? = null,
        onUploadProgress: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? = null,
        extraHeaders: Map<String, String> = emptyMap(),
        serverIdOverride: ServerId? = null,
        capturedServerScope: RaftCapturedServerScope? = null,
        uploadTiming: RaftAttachmentUploadTimingRecorder? = null,
    ): HomeNetworkResponse {
        val startedAt = TimeSource.Monotonic.markNow()
        val requestBaseUrl = expectedAuthority?.environmentId?.normalizedEnvironmentId() ?: currentBaseUrl()
        if (!expectedAuthority.matchesCurrentEnvironment(currentBaseUrl())) {
            return routeEnvironmentChangedResponse()
        }
        val effectiveServerIdOverride = serverIdOverride ?: expectedAuthority?.serverId?.let(::ServerId)
        val effectiveCapturedScope =
            if (effectiveServerIdOverride == null) capturedServerScope ?: captureCurrentServerScope() else null
        // task #788: same files instance and same predicate the executor uses.
        // The transport's per-attempt 180s budget is the single authoritative
        // deadline; the scheduler carries only the strictly-higher derived
        // backstop covering the full legal auth-retry chain.
        val schedulerTimeoutMillis =
            if (files.hasStreamingFileRefParts()) RAFT_UPLOAD_SCHEDULER_BACKSTOP_MILLIS else null
        return try {
            requestScheduler.run(
                priority = priority.toNetworkPriority(),
                key = key,
                reason = "multipart",
                timeoutMillis = schedulerTimeoutMillis,
                burstCapped = false,
            ) scheduled@{
                if (!expectedAuthority.matchesCurrentEnvironment(currentBaseUrl())) {
                    return@scheduled routeEnvironmentChangedResponse()
                }
                val transportResponse =
                    authMiddleware(requestBaseUrl).request(
                        serverIdOverride = effectiveServerIdOverride,
                        expectedAuthority = expectedAuthority,
                        caller = "shared_network:$diagnosticPath",
                        capturedServerScope = effectiveCapturedScope,
                    ) authenticated@{ auth ->
                        if (!expectedAuthority.matchesCurrentEnvironment(currentBaseUrl())) {
                            return@authenticated routeEnvironmentChangedResponse()
                        }
                        uploadTiming?.transferStarting(RaftAttachmentUploadRouteLegacy)
                        val multipartUrl = absoluteUrl(requestBaseUrl, path)
                        // Avatar upload (`auth/me/avatar`) changes what `GET auth/me` answers.
                        val response =
                            authMeFlight.invalidating(multipartUrl) {
                                executor.executeMultipart(
                                    priority = priority.toNetworkPriority(),
                                    url = multipartUrl,
                                    fields = fields,
                                    files = files,
                                    // Auth and server binding win over a same-named extra header.
                                    headers =
                                        extraHeaders.filterKeys { name ->
                                            !name.equals(HEADER_AUTHORIZATION, ignoreCase = true) &&
                                                !name.equals(HEADER_SERVER_ID, ignoreCase = true)
                                        } +
                                            mapOf(
                                                HEADER_AUTHORIZATION to auth.authorization,
                                                HEADER_SERVER_ID to auth.serverId
                                            ),
                                    onUploadProgress = uploadTiming.observing(onUploadProgress)
                                )
                            }.also { sent ->
                                // A send after a token refresh replaces the earlier one.
                                uploadTiming?.transferFinished(RaftAttachmentUploadRouteLegacy, sent.uploadFacts)
                            }.toHomeNetworkResponse()
                        if (expectedAuthority.matchesCurrentEnvironment(currentBaseUrl())) {
                            response
                        } else {
                            routeEnvironmentChangedResponse()
                        }
                    }
                val response =
                    if (expectedAuthority.matchesCurrentEnvironment(currentBaseUrl())) {
                        transportResponse
                    } else {
                        routeEnvironmentChangedResponse()
                    }
                warningLogger(
                    "endpoint category=$category path=$diagnosticPath method=POST " +
                        "fieldKeys=${fields.networkDiagnosticsFieldKeys()} " +
                        "fileNameMeta=${files.networkDiagnosticsFileNameMeta()} requestBytes=$requestBytes " +
                        "responseBytes=${response.bodyText?.encodeToByteArray()?.size ?: 0} " +
                        "errorBytes=${response.errorBodyText?.encodeToByteArray()?.size ?: 0} " +
                        "code=${response.code} durationMs=${startedAt.elapsedNow().inWholeMilliseconds} " +
                        "result=${response.networkDiagnosticsResult()}" +
                        response.errorBodyLogSuffix(diagnosticPath) +
                        response.requestIdLogSuffix() +
                        response.transportDiagnosticsLogSuffix()
                )
                response
            }
        } catch (timeout: RaftRequestTimeoutException) {
            // The scheduler's own deadline: the transport returned nothing to read times from.
            uploadTiming?.transferFinished(
                RaftAttachmentUploadRouteLegacy,
                RaftUploadWireFacts(requestBytes = requestBytes.takeIf { it > 0L }, failureKind = RaftTransportFailureKind.TIMEOUT),
            )
            timeout.toTimeoutNetworkResponse(
                category = category,
                path = diagnosticPath,
                method = "POST",
                requestBytes = requestBytes,
                durationMs = startedAt.elapsedNow().inWholeMilliseconds,
                warningLogger = warningLogger
            )
        }
    }

    private suspend fun captureCurrentServerScope(): RaftCapturedServerScope? =
        sessionStore.readSession().captureServerScope()

    private fun currentBaseUrl(): String =
        baseUrlProvider().ifBlank { baseUrl }

    private fun absoluteUrl(path: String, query: List<Pair<String, String>> = emptyList()): String =
        absoluteUrl(currentBaseUrl(), path, query)

    private fun absoluteUrl(
        requestBaseUrl: String,
        path: String,
        query: List<Pair<String, String>> = emptyList(),
    ): String {
        val url = "${requestBaseUrl.trimEnd('/')}/${path.trimStart('/')}"
        if (query.isEmpty()) return url
        return "$url?${query.joinToString("&") { (key, value) -> "${key.percentEncode()}=${value.percentEncode()}" }}"
    }
}

private fun StoredAuthSession?.captureServerScope(): RaftCapturedServerScope? {
    val session = this ?: return null
    val serverId = session.currentServerId?.takeIf { it.isNotBlank() } ?: return null
    return RaftCapturedServerScope(accountId = session.user.id, serverId = ServerId(serverId))
}

private fun RaftExpectedAuthBinding?.matchesCurrentEnvironment(currentBaseUrl: String): Boolean {
    val expected = this?.environmentId?.normalizedEnvironmentId() ?: return true
    return expected.isNotBlank() && expected == currentBaseUrl.normalizedEnvironmentId()
}

private fun routeEnvironmentChangedResponse(): HomeNetworkResponse =
    HomeNetworkResponse(
        code = 409,
        bodyText = null,
        errorBodyText = """{"error":"auth_authority_changed"}""",
    )

class SharedRaftAuthTransport @RaftCoreInternalApi constructor(
    private val baseUrlProvider: () -> String,
    private val executor: RaftHttpExecutor,
    private val warningLogger: (String) -> Unit = {},
    private val requestScheduler: RaftRequestScheduler = RaftRequestScheduler(),
    // Hands 6134cf15: production transports (the convenience constructors below) pass
    // [RaftAuthMeSingleFlight.Process], so the restore's `auth/me` shares one request with every
    // other reader in the process. Test doubles built on an explicit executor keep their own.
    private val authMeFlight: RaftAuthMeSingleFlight = RaftAuthMeSingleFlight(),
    private val serviceNoticeStore: ServiceNoticeStore? = null,
    private val primaryRetrySleep: suspend (Long) -> Unit = { kotlinx.coroutines.delay(it) },
    private val primaryRetryRandom: () -> Double = { kotlin.random.Random.nextDouble() },
    private val nowMillis: () -> Long = { ProcessRaftDatetimeFoundationOwner.nowEpochMillis() },
) : RaftAuthTransport {
    @RaftCoreInternalApi constructor(
        baseUrlProvider: () -> String,
        warningLogger: (String) -> Unit = {},
        serviceNoticeStore: ServiceNoticeStore? = null,
    ) : this(
        baseUrlProvider = baseUrlProvider,
        executor = createPlatformRaftHttpExecutor(warningLogger),
        warningLogger = warningLogger,
        authMeFlight = RaftAuthMeSingleFlight.Process,
        serviceNoticeStore = serviceNoticeStore,
    )

    @RaftCoreInternalApi constructor(
        baseUrl: String,
        executor: RaftHttpExecutor,
        warningLogger: (String) -> Unit = {},
        requestScheduler: RaftRequestScheduler = RaftRequestScheduler()
    ) : this(
        baseUrlProvider = { baseUrl },
        executor = executor,
        warningLogger = warningLogger,
        requestScheduler = requestScheduler
    )

    constructor(
        baseUrl: String = RAFT_API_BASE_URL,
        warningLogger: (String) -> Unit = {}
    ) : this(
        baseUrlProvider = { baseUrl },
        executor = createPlatformRaftHttpExecutor(warningLogger),
        warningLogger = warningLogger,
        authMeFlight = RaftAuthMeSingleFlight.Process,
    )

    override suspend fun serverVersion(): AuthNetworkResponse =
        request(path = "version", method = "GET")

    override suspend fun login(bodyText: String): AuthNetworkResponse =
        request(path = "auth/login", method = "POST", bodyText = bodyText)

    override suspend fun completeSocialLogin(provider: String, bodyText: String): AuthNetworkResponse =
        request(path = "auth/${provider.trim().lowercase()}/complete", method = "POST", bodyText = bodyText)

    override suspend fun socialAuthProviders(platform: String): AuthNetworkResponse {
        val normalizedPlatform = platform.trim().lowercase().let { if (it == "mobile") "mobile" else "web" }
        return request(path = "auth/providers?platform=$normalizedPlatform", method = "GET")
    }

    override suspend fun startAppLogin(bodyText: String): AuthNetworkResponse =
        request(path = "auth/app-login/start", method = "POST", bodyText = bodyText)

    override suspend fun completeAppLogin(bodyText: String): AuthNetworkResponse =
        request(path = "auth/app-login/complete", method = "POST", bodyText = bodyText)

    override suspend fun startNativeAppleMobileOAuth(bodyText: String, authorization: String?): AuthNetworkResponse =
        request(
            path = "auth/mobile/oauth/apple/native/start",
            method = "POST",
            authorization = authorization,
            bodyText = bodyText
        )

    override suspend fun authorizeNativeAppleMobileOAuth(bodyText: String, authorization: String?): AuthNetworkResponse =
        request(
            path = "auth/mobile/oauth/apple/native/authorize",
            method = "POST",
            authorization = authorization,
            bodyText = bodyText
        )

    override suspend fun startMobileOAuthLink(
        provider: String,
        bodyText: String,
        authorization: String
    ): AuthNetworkResponse =
        request(
            path = "auth/mobile/oauth/${provider.trim().lowercase()}/link/start",
            method = "POST",
            authorization = authorization,
            bodyText = bodyText
        )

    override suspend fun completeMobileOAuthLink(
        provider: String,
        bodyText: String,
        authorization: String
    ): AuthNetworkResponse =
        request(
            path = "auth/mobile/oauth/${provider.trim().lowercase()}/link/complete",
            method = "POST",
            authorization = authorization,
            bodyText = bodyText
        )

    override suspend fun resendVerification(authorization: String): AuthNetworkResponse =
        request(path = "auth/resend-verification", method = "POST", authorization = authorization)

    override suspend fun verifyEmail(bodyText: String): AuthNetworkResponse =
        request(path = "auth/verify-email", method = "POST", bodyText = bodyText)

    override suspend fun currentUser(authorization: String): AuthNetworkResponse =
        request(path = "auth/me", method = "GET", authorization = authorization)

    override suspend fun completeProfile(authorization: String, bodyText: String): AuthNetworkResponse =
        request(path = "auth/me/complete-profile", method = "POST", authorization = authorization, bodyText = bodyText)

    override suspend fun refresh(bodyText: String): AuthNetworkResponse =
        request(path = "auth/refresh", method = "POST", bodyText = bodyText)

    override suspend fun refreshWithAttempt(
        bodyText: String,
        attemptId: String,
        installationId: String,
    ): AuthNetworkResponse =
        request(
            path = "auth/refresh",
            method = "POST",
            bodyText = bodyText,
            extraHeaders =
                mapOf(
                    RAFT_AUTH_REFRESH_ATTEMPT_HEADER to attemptId,
                    RAFT_AUTH_INSTALLATION_HEADER to installationId,
                ),
        )

    override suspend fun logout(bodyText: String, authorization: String?): AuthNetworkResponse =
        request(path = "auth/logout", method = "POST", authorization = authorization, bodyText = bodyText)

    override suspend fun servers(authorization: String): AuthNetworkResponse =
        request(path = "servers", method = "GET", authorization = authorization)

    override suspend fun serverOrder(authorization: String): AuthNetworkResponse =
        request(path = "servers/order", method = "GET", authorization = authorization)

    override suspend fun createServer(authorization: String, bodyText: String): AuthNetworkResponse =
        request(path = "servers", method = "POST", authorization = authorization, bodyText = bodyText)

    override suspend fun consumeQaBootstrap(bodyText: String): AuthNetworkResponse =
        request(path = "qa/session-bootstrap/consume", method = "POST", bodyText = bodyText)

    override suspend fun readyQaBootstrap(
        ticketDigest: String,
        authorization: String,
        bodyText: String
    ): AuthNetworkResponse =
        request(
            path = "qa/session-bootstrap/tickets/${ticketDigest.removePrefix("sha256:")}/ready",
            method = "POST",
            authorization = authorization,
            bodyText = bodyText
        )

    override suspend fun statusQaBootstrap(ticketDigest: String, authorization: String): AuthNetworkResponse =
        request(
            path = "qa/session-bootstrap/tickets/${ticketDigest.removePrefix("sha256:")}/status",
            method = "GET",
            authorization = authorization
        )

    private suspend fun request(
        path: String,
        method: String,
        authorization: String? = null,
        bodyText: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): AuthNetworkResponse {
        val normalizedMethod = method.uppercase()
        val repeatableRead = isRepeatableHttpMethod(normalizedMethod) && bodyText == null
        var retryState = PrimaryReadRetryState()
        while (true) {
            val response =
                requestOnce(
                    path = path,
                    normalizedMethod = normalizedMethod,
                    authorization = authorization,
                    bodyText = bodyText,
                    extraHeaders = extraHeaders,
                )
            val primaryInfo = response.primaryUnavailableInfo()
            if (primaryInfo != null) {
                if (!primaryInfo.isReplicaConflict) {
                    serviceNoticeStore?.notePrimaryUnavailable(
                        parseRetryAfterMillis(response.responseHeaders, nowMillis)
                    )
                }
                if (repeatableRead) {
                    val delayMillis =
                        primaryReadRetryDelayMillis(
                            statusCode = response.code,
                            errorBodyText = response.errorBodyText,
                            responseHeaders = response.responseHeaders,
                            state = retryState,
                            bodyText = response.bodyText,
                            random = primaryRetryRandom,
                            nowEpochMillis = nowMillis,
                        )
                    if (delayMillis != null) {
                        retryState =
                            PrimaryReadRetryState(
                                retries = retryState.retries + 1,
                                waitedMillis = retryState.waitedMillis + delayMillis,
                            )
                        warningLogger(
                            "primary_unavailable_auth_read_retry path=$path method=$normalizedMethod " +
                                "replicaConflict=${primaryInfo.isReplicaConflict} retry=${retryState.retries} " +
                                "delayMs=$delayMillis"
                        )
                        primaryRetrySleep(delayMillis)
                        continue
                    }
                }
                return response
            }
            if (response.isSuccessful) {
                serviceNoticeStore?.noteServiceAnswered()
            }
            return response
        }
    }

    private suspend fun requestOnce(
        path: String,
        normalizedMethod: String,
        authorization: String? = null,
        bodyText: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): AuthNetworkResponse {
        val startedAt = TimeSource.Monotonic.markNow()
        val requestBytes = (bodyText?.encodeToByteArray()?.size ?: 0).toLong()
        warningLogger(
            "slock_auth_transport_start path=$path method=$normalizedMethod " +
                "authorizationPresent=${authorization != null} requestBytes=$requestBytes"
        )
        val response =
            try {
                requestScheduler.run(
                    priority = RaftRequestPriority.Foreground,
                    key = path,
                    reason = normalizedMethod
                ) {
                    val url = "${baseUrlProvider().trimEnd('/')}/${path.trimStart('/')}"
                    val headers =
                        buildMap {
                            authorization?.let { put(HEADER_AUTHORIZATION, it) }
                            putAll(extraHeaders)
                        }
                    authMeFlight.execute(normalizedMethod, url, headers, RaftRequestPriority.Foreground) {
                        executor.execute(
                            priority = RaftRequestPriority.Foreground,
                            url = url,
                            method = normalizedMethod,
                            headers = headers,
                            bodyText = bodyText,
                            jsonBody = bodyText != null
                        )
                    }
                }
            } catch (timeout: RaftRequestTimeoutException) {
                return timeout.toTimeoutAuthNetworkResponse(
                    path = path,
                    method = normalizedMethod,
                    requestBytes = requestBytes,
                    durationMs = startedAt.elapsedNow().inWholeMilliseconds,
                    warningLogger = warningLogger
                )
            }
        warningLogger(
            "slock_auth_transport_finish path=$path method=$normalizedMethod " +
                "authorizationPresent=${authorization != null} requestBytes=$requestBytes " +
                "responseBytes=${response.bodyText?.encodeToByteArray()?.size ?: 0} " +
                "errorBytes=${response.errorBodyText?.encodeToByteArray()?.size ?: 0} " +
                "code=${response.code} durationMs=${startedAt.elapsedNow().inWholeMilliseconds} " +
                (response.transportDiagnostics ?: "engine=unknown status=none kind=none rawCode=none detail=none") +
                response.requestIdLogSuffix()
        )
        // Authenticated auth routes (`auth/me`, `servers`) answer the same 403 while a deletion is pending
        // or SSO is required. Skip `auth/logout`, which sends Bearer only as a session-revocation fallback
        // (slock #16981) and must never trigger a deletion redirect or recursive SSO sign-out loop.
        val observeAuthGates = authorization != null && path != "auth/logout"
        if (observeAuthGates && RaftAccountDeletionPendingSignal.Process.observe(response.code, response.errorBodyText)) {
            warningLogger("account_deletion_pending path=$path action=open_deletion_page")
        }
        if (
            observeAuthGates &&
            RaftSsoRequiredSignal.Process.observe(response.code, response.errorBodyText, response.responseHeaders.raftResponseTraceIdOrNull())
        ) {
            warningLogger("sso_required path=$path action=sign_in_again")
        }
        if (response.code == 0) {
            warningLogger(
                "slock_auth_transport_failed path=$path method=$normalizedMethod " +
                    "requestBytes=$requestBytes " +
                    "responseBytes=${response.bodyText?.encodeToByteArray()?.size ?: 0} " +
                    "errorBytes=${response.errorBodyText?.encodeToByteArray()?.size ?: 0} " +
                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds} " +
                    (response.transportDiagnostics ?: "engine=unknown status=none kind=none rawCode=none detail=none") +
                    response.requestIdLogSuffix()
            )
        }
        return response.toAuthNetworkResponse()
    }
}

@RaftCoreInternalApi const val RAFT_AUTH_REFRESH_ATTEMPT_HEADER = "X-Slock-Auth-Refresh-Attempt-Id"
@RaftCoreInternalApi const val RAFT_AUTH_INSTALLATION_HEADER = "X-Slock-Auth-Installation-Id"

private fun RaftRequestTimeoutException.toTimeoutAuthNetworkResponse(
    path: String,
    method: String,
    requestBytes: Long,
    durationMs: Long,
    warningLogger: (String) -> Unit
): AuthNetworkResponse {
    val errorBody =
        """{"error":"network_timeout","message":"${message.orEmpty().jsonString()}"}"""
    warningLogger(
        "slock_auth_transport_failed path=$path method=${method.uppercase()} " +
            "requestBytes=$requestBytes responseBytes=0 " +
            "errorBytes=${errorBody.encodeToByteArray().size} " +
            "durationMs=$durationMs engine=networkkmm status=none kind=timeout rawCode=FORCE_TIMEOUT detail=request_timeout"
    )
    return AuthNetworkResponse(code = 0, bodyText = null, errorBodyText = errorBody)
}

private fun RaftHttpExecutorResponse.toHomeNetworkResponse(
    redactSensitive: Boolean = false
): HomeNetworkResponse =
    HomeNetworkResponse(
        code = code,
        bodyText = if (redactSensitive) null else bodyText,
        errorBodyText =
            if (redactSensitive) {
                when {
                    code in 200..299 -> null
                    code == 0 -> "attachment_presigned_upload_transport_failed"
                    else -> "attachment_presigned_upload_http_$code"
                }
            } else {
                errorBodyText
            },
        transportDiagnostics = transportDiagnostics?.let { text -> if (redactSensitive) text.redactPresignedUrlText() else text },
        responseHeaders = if (redactSensitive) emptyMap() else responseHeaders
    )

/** A request that got no answer in time: the transport's `kind=TIMEOUT`, or the scheduler's `network_timeout` body. */
private fun HomeNetworkResponse.raftRequestTimedOut(): Boolean =
    code == 0 &&
        (transportDiagnostics?.contains("kind=TIMEOUT ") == true ||
            errorBodyText?.startsWith("{\"error\":\"network_timeout\"") == true)

/** Feeds the upload's progress to its timing recorder on the way to the caller's listener. */
private fun RaftAttachmentUploadTimingRecorder?.observing(
    listener: ((build.raft.app.network.RaftWireTransferProgress) -> Unit)?
): ((build.raft.app.network.RaftWireTransferProgress) -> Unit)? {
    val recorder = this ?: return listener
    return { progress ->
        recorder.transferProgress(progress.bytesTransferred)
        listener?.invoke(progress)
    }
}

private fun RaftRequestTimeoutException.toTimeoutNetworkResponse(
    category: String,
    path: String,
    method: String,
    requestBytes: Long,
    durationMs: Long,
    safeMessage: String = message.orEmpty(),
    warningLogger: (String) -> Unit
): HomeNetworkResponse {
    val errorBody =
        """{"error":"network_timeout","message":"${safeMessage.jsonString()}"}"""
    warningLogger(
        "endpoint category=$category path=$path method=$method " +
            "requestBytes=$requestBytes responseBytes=0 " +
            "errorBytes=${errorBody.encodeToByteArray().size} " +
            "code=0 durationMs=$durationMs result=network_error"
    )
    return HomeNetworkResponse(code = 0, bodyText = null, errorBodyText = errorBody)
}

private fun RaftHttpExecutorResponse.toAuthNetworkResponse(): AuthNetworkResponse =
    AuthNetworkResponse(
        code = code,
        bodyText = bodyText?.takeUnless { it.isBlank() },
        errorBodyText = errorBodyText?.takeUnless { it.isBlank() },
        responseHeaders = responseHeaders,
        transportDiagnostics = transportDiagnostics?.takeIf { code == 0 && it.isNotBlank() },
    )

private fun RaftRequestPriority.toDataPriority(): DataRequestPriority =
    when (this) {
        RaftRequestPriority.Foreground -> DataRequestPriority.Foreground
        RaftRequestPriority.Visible -> DataRequestPriority.Visible
        RaftRequestPriority.Background -> DataRequestPriority.Background
    }

private fun DataRequestPriority.toNetworkPriority(): RaftRequestPriority =
    when (this) {
        DataRequestPriority.Foreground -> RaftRequestPriority.Foreground
        DataRequestPriority.Visible -> RaftRequestPriority.Visible
        DataRequestPriority.Background -> RaftRequestPriority.Background
    }

private fun List<MultipartFile>.requiresPlatformFileResolver(): Boolean =
    any { it.requiresPlatformFileResolver() }

private fun MultipartFile.requiresPlatformFileResolver(): Boolean =
    fileRef != null && bytes.isEmpty() && streamOpener == null

private fun fileRefUnsupportedResponse(): HomeNetworkResponse =
    HomeNetworkResponse(
        code = 501,
        bodyText = null,
        errorBodyText = """{"error":"file_ref_upload_requires_app_scope_file_resolver"}"""
    )

private fun invalidPlatformFileLengthResponse(): HomeNetworkResponse =
    HomeNetworkResponse(
        code = 400,
        bodyText = null,
        errorBodyText = """{"error":"attachment_size_unavailable"}"""
    )

private fun invalidAttachmentUploadSessionIdResponse(): HomeNetworkResponse =
    HomeNetworkResponse(
        code = 400,
        bodyText = null,
        errorBodyText = """{"error":"attachment_upload_session_invalid_request"}"""
    )

private sealed interface ResolvedPlatformFiles {
    data class Content(val files: List<MultipartFile>) : ResolvedPlatformFiles
    data class Error(val response: HomeNetworkResponse) : ResolvedPlatformFiles
}

private inline fun ResolvedPlatformFiles.getOrElse(onError: (HomeNetworkResponse) -> Nothing): List<MultipartFile> =
    when (this) {
        is ResolvedPlatformFiles.Content -> files
        is ResolvedPlatformFiles.Error -> onError(response)
    }

private fun platformFileReadErrorBody(errorCode: String, message: String): String =
    """{"error":"${errorCode.ifBlank { "attachment_read_failed" }.jsonString()}","message":"${message.jsonString()}"}"""

private fun List<MultipartFile>.uploadByteEstimate(): Long =
    sumOf { file -> file.bytes.size.toLong().takeIf { it > 0L } ?: file.sizeBytes ?: 0L }

private fun String.jsonString(): String =
    buildString {
        this@jsonString.forEach { char ->
            when (char) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(char)
            }
        }
    }

/** botiverse/slock #14921 `?threadPreviewChars=N`: thread summaries' `latestReplies[].preview` cut to N characters. */
@RaftCoreInternalApi const val ThreadPreviewCharsQueryKey = "threadPreviewChars"

/** Mobile shows a reply preview as one row (and a cut one as a loading stand-in), so 200 is plenty. */
@RaftCoreInternalApi const val ThreadPreviewCharsQueryValue = "200"

/**
 * Whether a request reads thread summaries the server can cut on request: `GET /messages/channel/:id`
 * (and its `/by-activity` page), `GET /messages/context/:id` and `GET /channels/:id/threads`
 * (botiverse/slock #14921). The activity inbox builds no thread summaries of its own.
 */
@RaftCoreInternalApi fun isThreadPreviewCharsRequest(method: String, path: String): Boolean {
    if (!method.equals("GET", ignoreCase = true)) return false
    val segments = path.trim().trimStart('/').trimEnd('/').split('/')
    if (segments.any { it.isBlank() }) return false
    return when {
        segments.size == 3 && segments[0] == "messages" && segments[1] in setOf("channel", "context") -> true
        segments.size == 4 && segments[0] == "messages" && segments[1] == "channel" && segments[3] == "by-activity" -> true
        segments.size == 3 && segments[0] == "channels" && segments[1] != "threads" && segments[2] == "threads" -> true
        else -> false
    }
}

/**
 * Every read of cuttable thread summaries asks for cut previews ([ThreadPreviewCharsQueryKey]); the
 * server marks each cut preview `truncated: true`, which the Activity open seed shows as a loading
 * stand-in, never as the reply's body. A query that already names the key is left as it is.
 */
@RaftCoreInternalApi fun List<Pair<String, String>>.withThreadPreviewChars(method: String, path: String): List<Pair<String, String>> =
    if (isThreadPreviewCharsRequest(method, path) && none { it.first == ThreadPreviewCharsQueryKey }) {
        this + (ThreadPreviewCharsQueryKey to ThreadPreviewCharsQueryValue)
    } else {
        this
    }

private fun String.networkDiagnosticsCategory(): String {
    val normalized = trim().trimStart('/')
    return when {
        normalized.startsWith("channels/dm") -> "direct_messages"
        normalized.startsWith("channels/threads/followed") -> "followed_threads"
        normalized.startsWith("channels/threads/follow") -> "thread_follow"
        normalized.startsWith("channels/threads") -> "thread_actions"
        normalized.startsWith("channels/unread") -> "channel_unread_counts"
        normalized.startsWith("channels/inbox/read-all") -> "inbox_read_all"
        normalized.startsWith("channels/") && normalized.endsWith("/read-all") -> "channel_read_all"
        normalized.startsWith("channels/") && normalized.endsWith("/unread") -> "channel_unread"
        normalized.startsWith("channels/") && normalized.endsWith("/threads") -> "channel_threads"
        normalized.startsWith("channels/") && normalized.endsWith("/files") -> "channel_files"
        normalized.startsWith("messages/channel/") -> "messages_channel"
        normalized.startsWith("messages/context/") -> "messages_context"
        normalized.startsWith("messages/sync") -> "messages_sync"
        normalized.startsWith("sync/changes") -> "sync_changes"
        normalized.startsWith("client-config") -> "client_config"
        normalized.startsWith("channels") -> "channels"
        normalized.startsWith("servers/unread-summary") -> "server_unread_summary"
        normalized.startsWith("servers") -> "servers"
        normalized.startsWith("members") -> "members"
        normalized.startsWith("messages/search") -> "message_search"
        normalized.startsWith("messages") -> "messages"
        normalized == "v2/messages" -> "messages"
        normalized.startsWith("saved") -> "saved_items"
        normalized.startsWith("attachments/upload") -> "attachments_upload"
        normalized.startsWith("tasks") -> "tasks"
        normalized.startsWith("settings") -> "settings"
        else -> normalized.substringBefore('/').ifBlank { "unknown" }
    }
}

private fun String.networkDiagnosticsPath(): String =
    raftRedactSensitivePath(trim().trimStart('/')).ifBlank { "root" }

private fun List<Pair<String, String>>.networkDiagnosticsQueryKeys(): String =
    if (isEmpty()) {
        "none"
    } else {
        joinToString(",") { it.first }
    }

private fun List<Pair<String, String>>.networkDiagnosticsQueryMeta(): String {
    val query = firstOrNull { it.first == "q" }?.second ?: return "none"
    val trimmed = query.trim()
    val wordCount =
        trimmed
            .split(Regex("\\s+"))
            .count { it.isNotBlank() }
    val flags =
        buildList {
            if (query.any { it.isWhitespace() }) add("space")
            if ('+' in query) add("plus")
            if ('#' in query) add("hash")
            if (query.any { it.code > 127 }) add("nonAscii")
        }
            .ifEmpty { listOf("plain") }
            .joinToString("|")
    return "qLen=${trimmed.length};qWords=$wordCount;qFlags=$flags"
}

private fun HomeNetworkResponse.networkDiagnosticsResult(): String =
    when {
        code in 200..299 -> "success"
        code == 304 -> "not_modified"
        code == 0 -> "network_error"
        code == 401 || code == 403 -> "auth_or_permission_error"
        else -> "http_error"
    }

private fun HomeNetworkResponse.transportDiagnosticsLogSuffix(): String {
    val diagnostics = transportDiagnostics?.takeIf { it.isNotBlank() } ?: return ""
    return " $diagnostics"
}

private fun HomeNetworkResponse.requestIdLogSuffix(): String =
    if (isSuccessful) {
        ""
    } else {
        responseHeaders.requestIdLogSuffix()
    }

private fun RaftHttpExecutorResponse.requestIdLogSuffix(): String =
    if (isSuccessful) {
        ""
    } else {
        responseHeaders.requestIdLogSuffix()
    }

private fun Map<String, List<String>>.requestIdLogSuffix(): String {
    val requestId =
        entries.firstOrNull { (name, _) -> name.equals("x-request-id", ignoreCase = true) }
            ?.value
            ?.firstOrNull { it.isNotBlank() }
            ?.toSafeDiagnosticsToken()
            ?: return ""
    return " requestId=$requestId"
}

private fun HomeNetworkResponse.errorBodyLogSuffix(normalizedPath: String): String {
    if (isSuccessful) return ""
    // Never echo raw permit refusal bodies into diagnostics logs (`#wg-call:#10` privacy boundary).
    if (normalizedPath == VOICE_DICTATION_PERMITS_PATH) return ""
    val error = errorBodyText?.takeIf { it.isNotBlank() } ?: return ""
    return " errorBody=${error.toSafeDiagnosticsToken()}"
}

private fun Map<String, String>.networkDiagnosticsFieldKeys(): String =
    keys
        .sorted()
        .joinToString("|")
        .ifBlank { "none" }
        .toSafeDiagnosticsToken()

private fun List<MultipartFile>.networkDiagnosticsFileFields(): String =
    map { it.name.ifBlank { "blank" } }
        .distinct()
        .sorted()
        .joinToString("|")
        .ifBlank { "none" }
        .toSafeDiagnosticsToken()

private fun List<MultipartFile>.networkDiagnosticsFileNameMeta(): String {
    if (isEmpty()) return "none"
    val extensions =
        map { file ->
            file.fileName
                .substringAfterLast('.', missingDelimiterValue = "")
                .lowercase()
                .ifBlank { "none" }
        }
            .distinct()
            .sorted()
            .joinToString("|")
            .toSafeDiagnosticsToken()
    return "named=${count { it.fileName.isNotBlank() }};ext=$extensions"
}

@RaftCoreInternalApi fun String.percentEncode(): String {
    val bytes = encodeToByteArray()
    val builder = StringBuilder(bytes.size)
    bytes.forEach { byte ->
        val value = byte.toInt() and 0xFF
        val char = value.toChar()
        if (
            char in 'A'..'Z' ||
                char in 'a'..'z' ||
                char in '0'..'9' ||
                char == '-' ||
                char == '.' ||
                char == '_' ||
                char == '~'
        ) {
            builder.append(char)
        } else {
            builder.append('%')
            builder.append(value.toString(16).uppercase().padStart(2, '0'))
        }
    }
    return builder.toString()
}

/** [SharedRaftNetworkClient.requestBytes]: a body is read within a minute, as other downloads are. */
private const val RAFT_NETWORK_BYTES_TIMEOUT_MILLIS = 60_000L

/** A binary body past its cap: the read stops there. */
private class RaftNetworkBytesTooLarge : IllegalStateException("binary body over its cap")
