package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ServerId
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Page size of a pull: the server default (slock services/syncChanges.ts SYNC_CHANGES_DEFAULT_LIMIT). */
@RaftCoreInternalApi const val SYNC_CHANGES_PAGE_LIMIT: Int = 500

/** The result of one `GET /api/sync/changes` request. */
@RaftCoreInternalApi sealed interface RaftSyncChangesFetch {
    data class Page(val page: RaftSyncChangesPage) : RaftSyncChangesFetch

    /** 400 `invalid_cursor`: the stored cursor is not one this server issued; start over. */
    data object InvalidCursor : RaftSyncChangesFetch

    /**
     * Anything else (network, 5xx, auth, a body that does not match the contract). [transport]: what
     * the transport said about a request that got no answer (diagnostics for
     * `activity:foreground_sync_updated`), null otherwise.
     */
    data class Failed(val code: String, val transport: RaftSyncFetchTransport? = null) : RaftSyncChangesFetch
}

/**
 * Transport facts of a `sync/changes` request that got no HTTP answer (#proj-mobile:#602), for
 * `activity:foreground_sync_updated`: [kind] is the `mobile.http.client` `error_code` of the same
 * failure (`reset`, `offline`, `dns`, `connect`, `timeout`, `tls`, `other`), [reusedConnection]
 * whether the request went out on a pooled connection (null when the platform did not say).
 */
@RaftCoreInternalApi data class RaftSyncFetchTransport(
    val kind: String?,
    val reusedConnection: Boolean?,
    /**
     * Why the request never left the device, null when it went to the transport (or that is unknown, as
     * for a cancelled one): `gate_blocked` (the reachability gate answered for it) or
     * `auth_refresh_failed` (the token had expired and the refresh ahead of it failed).
     */
    val notSentReason: String? = null,
)

// `sync/changes` failure codes for a request that never got an answer from the network, as opposed
// to `http_0` (the network failed it) and `timeout` (#proj-mobile:#602). Neither says anything about
// the server or the cursor, so neither counts against it (SYNC_CHANGES_CURSOR_FAILURES_BEFORE_FORGET).

/** The request was cancelled on the client: the app left the foreground (lifecycle retirement) or the platform cancelled the task. */
@RaftCoreInternalApi const val SYNC_CHANGES_FAILURE_CANCELLED: String = "cancelled"

/** The host reachability gate ([RaftHostReachabilityGate]) answered without sending the request. */
@RaftCoreInternalApi const val SYNC_CHANGES_FAILURE_GATE_BLOCKED: String = "gate_blocked"

/**
 * The stored token had expired and the refresh ahead of the request failed with no answer: the request
 * was never sent, so the sync endpoint said nothing about the cursor. A request that was sent, got a
 * 401 and whose refresh after it failed is not this: the server answered it, so it stays `http_0` /
 * `timeout` and counts against the cursor as before.
 */
@RaftCoreInternalApi const val SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED: String = "auth_refresh_failed"

/**
 * A failure code that says nothing about the server's answer to the cursor
 * ([SYNC_CHANGES_FAILURE_CANCELLED], [SYNC_CHANGES_FAILURE_GATE_BLOCKED], [SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED]).
 */
@RaftCoreInternalApi fun isClientSideSyncChangesFailure(code: String): Boolean =
    code == SYNC_CHANGES_FAILURE_CANCELLED ||
        code == SYNC_CHANGES_FAILURE_GATE_BLOCKED ||
        code == SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED

@RaftCoreInternalApi fun interface RaftSyncChangesApi {
    /** [since] null asks for the current cursor only. */
    suspend fun changes(serverId: ServerId, since: String?, limit: Int): RaftSyncChangesFetch
}

@Serializable
private data class SyncChangesErrorWire(val code: String? = null)

private val syncChangesErrorJson = Json { ignoreUnknownKeys = true }

/** The `capabilities` query value (comma-separated, slock routes/sync.ts `parseCapabilities`), or null for none. */
@RaftCoreInternalApi fun syncChangesCapabilitiesQuery(capabilities: Set<String>): String? =
    capabilities.map(String::trim).filter(String::isNotEmpty).sorted().takeIf { it.isNotEmpty() }?.joinToString(",")

/**
 * `GET sync/changes?since=&limit=[&capabilities=]` through the shared network client, bound to [serverId].
 * [capabilities]: what to ask for on [serverId] now (the app always asks for `inbox_row`); none
 * sends no parameter, and the response is exactly as before the capability.
 */
@RaftCoreInternalApi class RaftSyncChangesNetworkApi(
    private val networkClient: RaftNetworkClient,
    private val priority: DataRequestPriority = DataRequestPriority.Background,
    private val capabilities: (ServerId) -> Set<String> = { emptySet() },
    private val requestTimeoutMillis: Long = SYNC_CHANGES_REQUEST_TIMEOUT_MILLIS,
) : RaftSyncChangesApi {
    override suspend fun changes(serverId: ServerId, since: String?, limit: Int): RaftSyncChangesFetch {
        val response =
            networkClient.requestWithPerAttemptTimeout(
                priority = priority,
                path = "sync/changes",
                perAttemptTimeoutMillis = requestTimeoutMillis,
                query =
                    listOfNotNull(
                        since?.let { "since" to it },
                        "limit" to limit.toString(),
                        syncChangesCapabilitiesQuery(capabilities(serverId))?.let { "capabilities" to it },
                    ),
                serverIdOverride = serverId,
            )
        return syncChangesFetchOf(response)
    }
}

@RaftCoreInternalApi fun syncChangesFetchOf(response: HomeNetworkResponse): RaftSyncChangesFetch {
    if (!response.isSuccessful) {
        if (response.code == 0) {
            // Before the timeout check: none of these is the sync endpoint's answer.
            if (response.isReachabilityGateBlocked()) {
                return RaftSyncChangesFetch.Failed(
                    SYNC_CHANGES_FAILURE_GATE_BLOCKED,
                    RaftSyncFetchTransport(kind = null, reusedConnection = null, notSentReason = SYNC_CHANGES_FAILURE_GATE_BLOCKED),
                )
            }
            response.authRefreshFailureDetail()?.let { detail ->
                // The refresh's own failure is the transport fact: why the token could not be renewed.
                val refreshTransport =
                    RaftSyncFetchTransport(
                        kind = response.diagnosticsToken(AUTH_REFRESH_FAILURE_KEY),
                        reusedConnection = parseTransportFactBoolean(response.transportDiagnostics, "reusedConnection"),
                    )
                if (detail == AUTH_REFRESH_FAILED_DETAIL_PROACTIVE) {
                    return RaftSyncChangesFetch.Failed(
                        SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED,
                        refreshTransport.copy(notSentReason = SYNC_CHANGES_FAILURE_AUTH_REFRESH_FAILED),
                    )
                }
                // Sent and answered 401: counts against the cursor, as before (see the constant).
                val code = if (refreshTransport.kind == "timeout") "timeout" else "http_0"
                return RaftSyncChangesFetch.Failed(code, refreshTransport)
            }
            if (response.isClientCancelled()) return RaftSyncChangesFetch.Failed(SYNC_CHANGES_FAILURE_CANCELLED)
            val transport = response.syncFetchTransport()
            if (response.isSyncChangesTimeout()) return RaftSyncChangesFetch.Failed("timeout", transport)
            return RaftSyncChangesFetch.Failed("http_0", transport)
        }
        if (response.code == 400) {
            val code =
                response.errorBodyText?.let { body ->
                    runCatching { syncChangesErrorJson.decodeFromString(SyncChangesErrorWire.serializer(), body).code }
                        .getOrNull()
                }
            if (code == "invalid_cursor") return RaftSyncChangesFetch.InvalidCursor
        }
        return RaftSyncChangesFetch.Failed("http_${response.code}")
    }
    val body = response.bodyText?.takeIf { it.isNotBlank() } ?: return RaftSyncChangesFetch.Failed("empty_body")
    val page = parseSyncChangesPage(body) ?: return RaftSyncChangesFetch.Failed("contract_mismatch")
    return RaftSyncChangesFetch.Page(page)
}

/** The `detail=` of a failed-token-refresh answer ([AUTH_REFRESH_FAILED_ENGINE_TOKEN]), null for any other response. */
private fun HomeNetworkResponse.authRefreshFailureDetail(): String? {
    if (transportDiagnostics?.startsWith(AUTH_REFRESH_FAILED_ENGINE_TOKEN) != true) return null
    return diagnosticsToken("detail")
}

/** The value of a ` key=value` token of [HomeNetworkResponse.transportDiagnostics], null when absent. */
private fun HomeNetworkResponse.diagnosticsToken(key: String): String? =
    transportDiagnostics
        ?.split(' ')
        ?.firstOrNull { it.startsWith("$key=") }
        ?.removePrefix("$key=")
        ?.takeIf { it.isNotEmpty() && it != "none" }

/** [RaftHostReachabilityGate]'s short-circuit answer (`engine=reachability_gate`): the request was never sent. */
private fun HomeNetworkResponse.isReachabilityGateBlocked(): Boolean =
    transportDiagnostics?.lowercase()?.contains("engine=reachability_gate") == true

/**
 * A request the client cancelled: retired at a process visibility edge (`network_request_lifecycle_retired`),
 * or cancelled by the platform (`kind=CANCELLED`, e.g. iOS `NSURLErrorCancelled`). `mobile.http.client`
 * drops the same set ([classifyMobileHttpFailure]).
 */
private fun HomeNetworkResponse.isClientCancelled(): Boolean {
    val diag = transportDiagnostics?.lowercase().orEmpty()
    val err = errorBodyText?.lowercase().orEmpty()
    return "kind=cancelled" in diag ||
        "detail=lifecycle_retired" in diag ||
        "detail=caller_cancelled" in diag ||
        err.startsWith("network_request_lifecycle_retired") ||
        err.startsWith("network_cancelled")
}

private fun HomeNetworkResponse.syncFetchTransport(): RaftSyncFetchTransport =
    RaftSyncFetchTransport(
        kind = classifyMobileHttpFailure(code, errorBodyText, transportDiagnostics)?.errorCode?.wireValue,
        reusedConnection = parseTransportFactBoolean(transportDiagnostics, "reusedConnection"),
    )

private fun HomeNetworkResponse.isSyncChangesTimeout(): Boolean {
    val diag = transportDiagnostics?.lowercase().orEmpty()
    val err = errorBodyText?.lowercase().orEmpty()
    return "kind=timeout" in diag || err.startsWith("network_timeout")
}
