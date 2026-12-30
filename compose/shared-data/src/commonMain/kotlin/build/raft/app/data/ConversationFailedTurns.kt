package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.AgentFailedTurnAuthKind
import build.raft.app.model.AgentFailedTurnFailureClass
import build.raft.app.model.AgentFailedTurnNotice
import build.raft.app.model.AgentFailedTurnRefusalCategory
import build.raft.app.model.AgentTurnFailedCleared
import build.raft.app.model.AgentTurnFailedUpdated
import build.raft.app.model.ChannelId
import build.raft.app.model.MemberId
import build.raft.app.model.MessageId
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ServerId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Agent failed-turn notice & Retry (`failed_turn_notice`, botiverse/slock #17835/#17859/#17873/#17936,
 * `#proj-runtime:#139`, `#wg-mobile-sync:#420`): per-conversation active failed turns hydrated via
 * `GET /api/channels/:id/failed-turns` when a conversation opens or reconnects, kept live via
 * `agent:turn_failed` and `agent:turn_failed_cleared`, with idempotent manual Retry
 * (`POST /api/agents/:agentId/failed-turns/:turnId/retry`) and manager-only lazy diagnostic detail
 * reads (`GET /api/agents/:agentId/failed-turns/:turnId/detail`).
 *
 * When `failed_turn_notice` is OFF for the server, performs zero HTTP requests and mutates no state.
 */

/** Countdown refresh cadence for future `quota_exhausted` reset times (slock `QUOTA_TICK_MS`). */
const val FAILED_TURN_QUOTA_TICK_MS: Long = 60_000L

/** Server failed-turn row TTL (24 hours; slock `FAILED_TURN_NOTICE_TTL_MS`). */
const val FAILED_TURN_NOTICE_TTL_MS: Long = 24L * 60L * 60_000L

/** Safety margin before the 24h TTL expires (slock `QUOTA_AUTO_RESUME_TTL_MARGIN_MS`). */
const val QUOTA_AUTO_RESUME_TTL_MARGIN_MS: Long = 60_000L

/**
 * Matches web/shared `isFailedTurnQuotaResetElapsed` (botiverse/slock#18396): a `quota_exhausted`
 * notice with a known `resetsAt` that has not been unblocked early by a manager (`canRetry == false`)
 * expires automatically once `nowMs >= resetsAt` instead of flipping to Retry.
 */
fun isFailedTurnQuotaResetElapsed(
    notice: AgentFailedTurnNotice,
    nowMs: Long,
): Boolean {
    if (notice.failureClass != AgentFailedTurnFailureClass.QuotaExhausted) return false
    if (notice.canRetry) return false
    val resetsAtMs = notice.resetsAt?.let(::parseRaftTimestampEpochMillisOrNull) ?: return false
    return nowMs >= resetsAtMs
}

/**
 * Matches web/shared `isQuotaAutoResumeEligible` (botiverse/slock#18502/#18504, `#proj-runtime:#151`):
 * a `quota_exhausted` notice is eligible for automatic continuation when `resetsAt` is present
 * (which the server nulls out whenever a manager clears the blocker via `blockerClearedAt`) and
 * lands cleanly before the row's 24h TTL expires with [QUOTA_AUTO_RESUME_TTL_MARGIN_MS] headroom.
 * Weekly/multi-day limits (>24h) return false so the UI never promises auto-resume.
 */
fun isQuotaAutoResumeEligible(notice: AgentFailedTurnNotice): Boolean {
    if (notice.failureClass != AgentFailedTurnFailureClass.QuotaExhausted) return false
    val resetsAtMs = notice.resetsAt?.let(::parseRaftTimestampEpochMillisOrNull) ?: return false
    val createdAtMs = parseRaftTimestampEpochMillisOrNull(notice.createdAt) ?: return false
    return resetsAtMs + QUOTA_AUTO_RESUME_TTL_MARGIN_MS < createdAtMs + FAILED_TURN_NOTICE_TTL_MS
}

/**
 * Matches web `shouldAutoExpireQuotaLocally` (botiverse/slock#18504): when
 * `quota_reset_auto_resume_v0` is enabled and [notice] is eligible for automatic continuation,
 * never locally clear it at `resetsAt` (keep it visible as "continuing automatically soon" until
 * the server clears it or the user presses Retry). Ineligible rows (e.g. weekly >24h limits) and
 * flag-off servers preserve `#6522` local expiration at `resetsAt`.
 */
fun shouldAutoExpireQuotaLocally(
    notice: AgentFailedTurnNotice,
    nowMs: Long,
    autoResumeEnabled: Boolean,
): Boolean {
    if (autoResumeEnabled && isQuotaAutoResumeEligible(notice)) return false
    return isFailedTurnQuotaResetElapsed(notice, nowMs)
}

/** Target conversation for failed-turn notices: parent channel plus optional thread root message. */
data class FailedTurnConversationTarget(
    val channelId: String,
    val parentMessageId: String? = null,
)

/** Matches web `failedTurnConversationKey`: `${channelId}:${parentMessageId ?? ""}`. */
fun FailedTurnConversationTarget.conversationKey(): String =
    "$channelId:${parentMessageId.orEmpty()}"

/** Matches web `failedTurnConversationKey(notice.channelId, notice.parentMessageId)`. */
fun AgentFailedTurnNotice.conversationKey(): String =
    "${channelId.value}:${parentMessageId?.value.orEmpty()}"

/** Matches web `failedTurnConversationKey(cleared.channelId, cleared.parentMessageId)`. */
fun AgentTurnFailedCleared.conversationKey(): String =
    "${channelId.value}:${parentMessageId?.value.orEmpty()}"

/** One agent's active failed-turn notice as held locally (web `HeldFailedTurnNotice`). */
data class HeldFailedTurnNotice(
    val notice: AgentFailedTurnNotice,
    /** Local epoch ms when this notice was received (read or push). */
    val receivedAtMs: Long,
)

/** Manager-only scrubbed `rawDetail` fetch state keyed by `turnId`. */
sealed interface FailedTurnRawDetailState {
    data object Loading : FailedTurnRawDetailState

    data class Loaded(val detail: String?) : FailedTurnRawDetailState
}

/** Outcome of `POST /api/agents/:agentId/failed-turns/:turnId/retry`. */
sealed interface AgentFailedTurnRetryResult {
    data object Success : AgentFailedTurnRetryResult

    data object AlreadyInFlight : AgentFailedTurnRetryResult

    data object ComputerOffline : AgentFailedTurnRetryResult

    data object RateLimited : AgentFailedTurnRetryResult

    data object RefreshRequired : AgentFailedTurnRetryResult

    data object Failed : AgentFailedTurnRetryResult
}

/**
 * `agent:turn_failed_cleared` reason sent to the dismisser's other sessions after
 * `POST /api/agents/:agentId/failed-turns/:turnId/dismiss` (slock `FailedTurnClearedReason`).
 */
const val FAILED_TURN_CLEARED_REASON_DISMISSED: String = "dismissed"

/**
 * Outcome of `POST /api/agents/:agentId/failed-turns/:turnId/dismiss`. The server answers
 * `dismissed`, `already_dismissed` or `already_cleared` (all success), and 404 when the row is gone
 * or not visible to the caller: the notice must not show either way.
 */
sealed interface AgentFailedTurnDismissResult {
    data object Success : AgentFailedTurnDismissResult

    /** Network error, 5xx or another refusal; [traceId] is the response's `X-Trace-Id` when one came back. */
    data class Failed(val traceId: String? = null) : AgentFailedTurnDismissResult
}

/** Live failed-turn notices for the bound server, keyed by conversation key then `agentId`. */
data class ConversationFailedTurnStoreState(
    val serverId: String? = null,
    val byConversation: Map<String, Map<String, HeldFailedTurnNotice>> = emptyMap(),
    val retryingTurnIds: Set<String> = emptySet(),
    val rawDetailByTurnId: Map<String, FailedTurnRawDetailState> = emptyMap(),
)

/**
 * Active failed-turn notices for [target] on [serverId], ordered by `createdAt` ascending then
 * `agentId` lexicographically (matching web `useConversationFailedTurns`).
 */
fun ConversationFailedTurnStoreState.heldNoticesFor(
    serverId: String?,
    target: FailedTurnConversationTarget?,
): List<HeldFailedTurnNotice> {
    if (serverId.isNullOrBlank() || target == null || this.serverId != serverId) return emptyList()
    val entries = byConversation[target.conversationKey()] ?: return emptyList()
    return entries.values.sortedWith(
        compareBy<HeldFailedTurnNotice> { parseRaftTimestampEpochMillisOrNull(it.notice.createdAt) ?: Long.MAX_VALUE }
            .thenBy { it.notice.agentId.value },
    )
}

private val failedTurnJson = Json {
    ignoreUnknownKeys = true
    isLenient = false
}

/**
 * Strict wire parser matching web `failedTurnNoticeOf` (HTTP list item or `agent:turn_failed` push).
 * Intentionally ignores any unexpected `rawDetail` field on wire payloads.
 */
@RaftCoreInternalApi fun parseAgentFailedTurnNoticeJson(element: JsonElement?): AgentFailedTurnNotice? {
    val obj = element as? JsonObject ?: return null
    val turnId = obj.requiredNonBlankString("turnId") ?: return null
    val agentId = obj.requiredNonBlankString("agentId") ?: return null
    val serverId = obj.requiredNonBlankString("serverId") ?: return null
    val channelId = obj.requiredNonBlankString("channelId") ?: return null
    val createdAt = obj.requiredNonBlankString("createdAt") ?: return null
    val failureClassRaw = obj.requiredNonBlankString("failureClass") ?: return null
    val failureClass =
        AgentFailedTurnFailureClass.fromWireOrNull(failureClassRaw) ?: AgentFailedTurnFailureClass.Unknown
    val refusalCategory =
        if (failureClass == AgentFailedTurnFailureClass.ModelRefusedError) {
            AgentFailedTurnRefusalCategory.fromWireOrNull(obj.optionalNonBlankStringOrNull("refusalCategory"))
        } else {
            null
        }
    val partialOutput = obj.requiredBoolean("partialOutput") ?: return null
    val canRetry = obj.requiredBoolean("canRetry") ?: return null
    val canManage = obj.requiredBoolean("canManage") ?: return null

    val (parentOk, parentMessageId) = obj.nullableOptionalString("parentMessageId")
    if (!parentOk) return null
    val resetsAt = obj.optionalNonBlankStringOrNull("resetsAt")
    val managerDisplayName = obj.optionalNonBlankStringOrNull("managerDisplayName")
    val providerName = obj.optionalNonBlankStringOrNull("providerName")
    val runtimeName = obj.optionalNonBlankStringOrNull("runtimeName")
    val authKind = AgentFailedTurnAuthKind.fromWireOrNull(obj.optionalNonBlankStringOrNull("authKind"))
    // Optional and additive (`#proj-runtime:#173`): older servers omit it, so a missing or malformed
    // value means "no ×" rather than dropping the notice.
    val canDismiss = obj.optionalBoolean("canDismiss") ?: false

    return AgentFailedTurnNotice(
        turnId = turnId,
        agentId = MemberId(agentId),
        serverId = ServerId(serverId),
        channelId = ChannelId(channelId),
        parentMessageId = parentMessageId?.let(::MessageId),
        failureClass = failureClass,
        refusalCategory = refusalCategory,
        resetsAt = resetsAt,
        partialOutput = partialOutput,
        canRetry = canRetry,
        canManage = canManage,
        managerDisplayName = managerDisplayName,
        providerName = providerName,
        runtimeName = runtimeName,
        authKind = authKind,
        createdAt = createdAt,
        canDismiss = canDismiss,
    )
}

/** Strict wire parser for `agent:turn_failed` socket pushes. */
@RaftCoreInternalApi fun parseAgentTurnFailedEventJson(element: JsonElement?): AgentTurnFailedUpdated? =
    parseAgentFailedTurnNoticeJson(element)?.let(::AgentTurnFailedUpdated)

/** Strict wire parser matching web `failedTurnClearedOf` for `agent:turn_failed_cleared` socket pushes. */
@RaftCoreInternalApi fun parseAgentTurnFailedClearedJson(element: JsonElement?): AgentTurnFailedCleared? {
    val obj = element as? JsonObject ?: return null
    val agentId = obj.requiredNonBlankString("agentId") ?: return null
    val turnId = obj.requiredNonBlankString("turnId") ?: return null
    val channelId = obj.requiredNonBlankString("channelId") ?: return null
    val reason = obj.requiredNonBlankString("reason") ?: return null
    val (parentOk, parentMessageId) = obj.nullableOptionalString("parentMessageId")
    if (!parentOk) return null
    return AgentTurnFailedCleared(
        agentId = MemberId(agentId),
        turnId = turnId,
        channelId = ChannelId(channelId),
        parentMessageId = parentMessageId?.let(::MessageId),
        reason = reason,
    )
}

/** Parses `GET /api/channels/:id/failed-turns` (`{ "failedTurns": [...] }`), keeping valid entries only. */
@RaftCoreInternalApi fun parseConversationFailedTurnsResponse(bodyText: String?): List<AgentFailedTurnNotice> =
    parseConversationFailedTurnsResponseOrNull(bodyText).orEmpty()

/** Like [parseConversationFailedTurnsResponse], but null when the body has no `failedTurns` array. */
private fun parseConversationFailedTurnsResponseOrNull(bodyText: String?): List<AgentFailedTurnNotice>? {
    if (bodyText.isNullOrBlank()) return null
    val root =
        try {
            failedTurnJson.parseToJsonElement(bodyText) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
    val list = root["failedTurns"] as? JsonArray ?: return null
    return list.mapNotNull(::parseAgentFailedTurnNoticeJson)
}

/** Parses `GET /api/agents/:id/failed-turns/:turnId/detail` (`{ "turnId": "...", "rawDetail": "..." }`). */
@RaftCoreInternalApi fun parseFailedTurnDetailResponse(bodyText: String?): String? {
    if (bodyText.isNullOrBlank()) return null
    val root =
        try {
            failedTurnJson.parseToJsonElement(bodyText) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
    val primitive = root["rawDetail"] as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content.trim().takeIf { it.isNotEmpty() }
}

private fun parseErrorCodeFromBody(bodyText: String?): String? {
    if (bodyText.isNullOrBlank()) return null
    val root =
        try {
            failedTurnJson.parseToJsonElement(bodyText) as? JsonObject
        } catch (_: Exception) {
            null
        } ?: return null
    return root.optionalNonBlankStringOrNull("code")
}

private fun JsonObject.requiredNonBlankString(key: String): String? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content.takeIf { it.isNotBlank() }
}

private fun JsonObject.requiredBoolean(key: String): Boolean? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    return primitive.booleanOrNull
}

private fun JsonObject.optionalBoolean(key: String): Boolean? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    return primitive.booleanOrNull
}

private fun JsonObject.nullableOptionalString(key: String): Pair<Boolean, String?> {
    if (!containsKey(key)) return true to null
    val raw = this[key]
    if (raw == null || raw is JsonNull) return true to null
    val primitive = raw as? JsonPrimitive ?: return false to null
    if (!primitive.isString) return false to null
    return true to primitive.content.takeIf { it.isNotBlank() }
}

private fun JsonObject.optionalNonBlankStringOrNull(key: String): String? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content.takeIf { it.isNotBlank() }
}

/**
 * `GET /api/channels/:id/failed-turns[?parentMessageId=...]`. Returns null when the read failed
 * (network error, non-2xx, or a body without a `failedTurns` array) so callers keep what they hold.
 */
@RaftCoreInternalApi suspend fun fetchConversationFailedTurns(
    networkClient: RaftNetworkClient,
    serverId: ServerId,
    target: FailedTurnConversationTarget,
): List<AgentFailedTurnNotice>? {
    val query =
        target.parentMessageId?.trim()?.takeIf { it.isNotEmpty() }?.let { listOf("parentMessageId" to it) }
            ?: emptyList()
    val response =
        try {
            networkClient.request(
                priority = DataRequestPriority.Visible,
                path = "channels/${target.channelId}/failed-turns",
                query = query,
                serverIdOverride = serverId,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return null
        }
    if (!response.isSuccessful) return null
    return parseConversationFailedTurnsResponseOrNull(response.bodyText)
}

/** Manager-only lazy read: `GET /api/agents/:agentId/failed-turns/:turnId/detail`. */
@RaftCoreInternalApi suspend fun fetchAgentFailedTurnDetail(
    networkClient: RaftNetworkClient,
    serverId: ServerId,
    agentId: String,
    turnId: String,
): String? {
    val response =
        try {
            networkClient.request(
                priority = DataRequestPriority.Visible,
                path = "agents/$agentId/failed-turns/$turnId/detail",
                serverIdOverride = serverId,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return null
        }
    if (!response.isSuccessful) return null
    return parseFailedTurnDetailResponse(response.bodyText)
}

/** Manual Retry: `POST /api/agents/:agentId/failed-turns/:turnId/retry`. */
@RaftCoreInternalApi suspend fun retryAgentFailedTurn(
    networkClient: RaftNetworkClient,
    serverId: ServerId,
    notice: AgentFailedTurnNotice,
): AgentFailedTurnRetryResult {
    val payload =
        buildJsonObject {
            put("channelId", notice.channelId.value)
            val parent = notice.parentMessageId?.value
            if (parent != null) put("parentMessageId", parent) else put("parentMessageId", JsonNull)
        }.toString()
    val response =
        try {
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = "agents/${notice.agentId.value}/failed-turns/${notice.turnId}/retry",
                method = "POST",
                bodyText = payload,
                serverIdOverride = serverId,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return AgentFailedTurnRetryResult.Failed
        }
    if (response.isSuccessful) return AgentFailedTurnRetryResult.Success
    val errorCode = parseErrorCodeFromBody(response.bodyText)
    return when {
        response.code == 503 && errorCode == AgentControlErrorCodes.ComputerOffline ->
            AgentFailedTurnRetryResult.ComputerOffline
        response.code == 429 || errorCode == "retry_rate_limited" ->
            AgentFailedTurnRetryResult.RateLimited
        response.code == 409 || response.code == 403 || errorCode == AgentControlErrorCodes.ComputerUpgradeRequired ->
            AgentFailedTurnRetryResult.RefreshRequired
        else -> AgentFailedTurnRetryResult.Failed
    }
}

/**
 * Per-user dismiss of a channel main-timeline notice (`#proj-runtime:#173`):
 * `POST /api/agents/:agentId/failed-turns/:turnId/dismiss` with `{ channelId, parentMessageId: null }`.
 * 2xx (`dismissed` / `already_dismissed` / `already_cleared`) and 404 (gone or not visible) are success.
 */
@RaftCoreInternalApi suspend fun dismissAgentFailedTurn(
    networkClient: RaftNetworkClient,
    serverId: ServerId,
    notice: AgentFailedTurnNotice,
): AgentFailedTurnDismissResult {
    val payload =
        buildJsonObject {
            put("channelId", notice.channelId.value)
            put("parentMessageId", JsonNull)
        }.toString()
    val response =
        try {
            networkClient.request(
                priority = DataRequestPriority.Foreground,
                path = "agents/${notice.agentId.value}/failed-turns/${notice.turnId}/dismiss",
                method = "POST",
                bodyText = payload,
                serverIdOverride = serverId,
            )
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Exception) {
            return AgentFailedTurnDismissResult.Failed()
        }
    if (response.isSuccessful || response.code == 404) return AgentFailedTurnDismissResult.Success
    return AgentFailedTurnDismissResult.Failed(response.traceId)
}

private fun isNewerFailedTurnNotice(
    candidate: AgentFailedTurnNotice,
    existing: AgentFailedTurnNotice?,
): Boolean {
    if (existing == null) return true
    if (candidate.turnId == existing.turnId) return true
    val candMs = parseRaftTimestampEpochMillisOrNull(candidate.createdAt)
    val existMs = parseRaftTimestampEpochMillisOrNull(existing.createdAt)
    if (candMs != null && existMs != null) return candMs >= existMs
    return true
}

/** How long a finished failed-turns read counts as fresh: a remount within it does not re-read. */
const val CONVERSATION_FAILED_TURNS_FRESH_READ_TTL_MS: Long = 5_000L

/**
 * Shell-scoped conversation failed-turn store (port of web `useConversationFailedTurnStore`).
 *
 * Ref-counts mounted lines per conversation. Only the first mount of a conversation reads, and
 * only when no read finished for it within [freshReadTtlMs]; a conversation whose last line closes
 * keeps its notices (still updated by live pushes) for that window, so a quick close/reopen or a
 * transient remount does not re-read, and is forgotten after it (preventing stale flash on reopen).
 * At most one read per conversation is in flight: a forced [refresh] (reconnect, quota reset,
 * reset session, 409/403) that arrives meanwhile runs once after it lands instead of cancelling a
 * request already sent. Live socket pushes arriving while a read is in flight win over the older
 * read response via per-(conversation, agent) `pushedAtMs` timestamps.
 */
class SharedConversationFailedTurnStore @RaftCoreInternalApi constructor(
    private val scope: CoroutineScope,
    /** Returns null when the read failed: the store then keeps what it holds and does not count it fresh. */
    private val fetchNotices: suspend (ServerId, FailedTurnConversationTarget) -> List<AgentFailedTurnNotice>?,
    private val fetchDetail: suspend (ServerId, String, String) -> String?,
    private val dispatchRetry: suspend (ServerId, AgentFailedTurnNotice) -> AgentFailedTurnRetryResult,
    private val dispatchDismiss: suspend (ServerId, AgentFailedTurnNotice) -> AgentFailedTurnDismissResult = { _, _ ->
        AgentFailedTurnDismissResult.Failed()
    },
    private val isEnabledForServer: (String) -> Boolean = { true },
    private val isAutoResumeEnabledForServer: (String) -> Boolean = { false },
    /** A live push brought a failed turn this store neither held nor dismissed: `(serverId, agentId)`. */
    private val onNewFailedTurn: (String, String) -> Unit = { _, _ -> },
    private val now: () -> Long = ::defaultNowMillis,
    private val freshReadTtlMs: Long = CONVERSATION_FAILED_TURNS_FRESH_READ_TTL_MS,
) {
    /**
     * One in-flight REST read; [followUp] asks for one more read after it lands, [retryOnFailure]
     * for one more only if it fails.
     */
    private class InFlightFailedTurnRead {
        var job: Job? = null
        var followUp = false
        var retryOnFailure = false
    }

    private val mutableState = MutableStateFlow(ConversationFailedTurnStoreState())
    val state: StateFlow<ConversationFailedTurnStoreState> = mutableState.asStateFlow()

    private val lock = SynchronizedObject()
    private val pushedAtMs = mutableMapOf<String, MutableMap<String, Long>>()
    private val mountedCounts = mutableMapOf<String, Int>()
    private val inFlightReads = mutableMapOf<String, InFlightFailedTurnRead>()
    private val lastReadAtMs = mutableMapOf<String, Long>()
    private val inFlightDetails = mutableMapOf<String, Job>()

    /**
     * `turnId`s this session dismissed. Reads and pushes drop them, so a blocker-cleared or quota
     * re-publish of the same failure racing the dismiss cannot bring the notice back (design §2.6).
     * A new failure always has a new `turnId` and shows again.
     */
    private val dismissedTurnIds = mutableSetOf<String>()

    /** Routes one accepted realtime event for [serverId]. Ignored when flag is OFF or unmounted. */
    fun consume(serverId: String, event: RealtimeEvent) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        if (!isEnabledForServer(cleanServer)) return
        when (event) {
            is AgentTurnFailedUpdated -> {
                if (event.notice.serverId.value != cleanServer) return
                val key = event.notice.conversationKey()
                val mounted = synchronized(lock) { isLiveLocked(cleanServer, key) }
                if (!mounted) return
                applyNotice(cleanServer, event.notice, now())
            }
            is AgentTurnFailedCleared -> {
                val key = event.conversationKey()
                val mounted = synchronized(lock) { isLiveLocked(cleanServer, key) }
                if (!mounted) return
                applyCleared(cleanServer, event, now())
            }
            else -> Unit
        }
    }

    /** Switches the bound server; clears cached notices, push timestamps, retries, and details on change. */
    fun bindServer(serverId: String?): Boolean =
        synchronized(lock) {
            val clean = serverId?.trim()?.takeIf { it.isNotEmpty() }
            val current = mutableState.value
            if (clean == null || clean == current.serverId) return@synchronized false
            cancelAllJobsLocked()
            pushedAtMs.clear()
            mountedCounts.clear()
            dismissedTurnIds.clear()
            mutableState.value = ConversationFailedTurnStoreState(serverId = clean)
            true
        }

    /**
     * Registers a mounted conversation line. The first mount starts a REST read unless one is
     * already in flight or one finished within [freshReadTtlMs]; further mounts never read.
     */
    fun acquire(serverId: String, target: FailedTurnConversationTarget) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        if (!isEnabledForServer(cleanServer)) return
        val key = target.conversationKey()
        val read =
            synchronized(lock) {
                ensureServerLocked(cleanServer)
                val previous = mountedCounts[key] ?: 0
                mountedCounts[key] = previous + 1
                forgetStaleUnmountedLocked()
                when {
                    previous > 0 || key in inFlightReads || isFreshLocked(key) -> null
                    else -> {
                        forgetLocked(key)
                        startReadLocked(cleanServer, key, target)
                    }
                }
            }
        read?.start()
    }

    /**
     * Unregisters a mounted conversation line. When the last mount leaves, its notices stay (and
     * keep taking live pushes) while a read is in flight or fresh, then are forgotten.
     */
    fun release(serverId: String, target: FailedTurnConversationTarget) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val key = target.conversationKey()
        synchronized(lock) {
            if (mutableState.value.serverId != cleanServer) return@synchronized
            val remaining = (mountedCounts[key] ?: 0) - 1
            if (remaining > 0) {
                mountedCounts[key] = remaining
            } else {
                mountedCounts.remove(key)
                if (key !in inFlightReads && !isFreshLocked(key)) forgetLocked(key)
                forgetStaleUnmountedLocked()
            }
        }
    }

    /**
     * Forces a REST read (reconnect, quota reset, reset session, or 409/403 conflict). If a read for
     * the conversation is already in flight it is kept, and one more read runs after it lands.
     */
    fun refresh(serverId: String, target: FailedTurnConversationTarget) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        if (!isEnabledForServer(cleanServer)) return
        val key = target.conversationKey()
        val read =
            synchronized(lock) {
                if (mutableState.value.serverId != cleanServer || (mountedCounts[key] ?: 0) <= 0) {
                    return@synchronized null
                }
                val inFlight = inFlightReads[key]
                if (inFlight != null) {
                    inFlight.followUp = true
                    null
                } else {
                    startReadLocked(cleanServer, key, target)
                }
            }
        read?.start()
    }

    /**
     * Reads again unless a read for the mounted conversation succeeded within [freshReadTtlMs]; a
     * read already in flight is kept and retried once only if it fails. Used when the line becomes
     * showable (the user joined a previewed channel): a read made before the join was refused, but
     * the composer flag settling while a page loads must not add a read to one that succeeds.
     */
    fun refreshIfStale(serverId: String, target: FailedTurnConversationTarget) {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        if (!isEnabledForServer(cleanServer)) return
        val key = target.conversationKey()
        val read =
            synchronized(lock) {
                if (mutableState.value.serverId != cleanServer || (mountedCounts[key] ?: 0) <= 0) {
                    return@synchronized null
                }
                val inFlight = inFlightReads[key]
                when {
                    inFlight != null -> {
                        inFlight.retryOnFailure = true
                        null
                    }
                    isFreshLocked(key) -> null
                    else -> startReadLocked(cleanServer, key, target)
                }
            }
        read?.start()
    }

    /** Registers a lazily started read for [key]; the caller starts the returned job outside the lock. */
    private fun startReadLocked(cleanServer: String, key: String, target: FailedTurnConversationTarget): Job {
        val read = InFlightFailedTurnRead()
        val requestStartMs = now()
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    // null = the read failed: keep what is held, and do not count it fresh.
                    val fetched =
                        try {
                            fetchNotices(ServerId(cleanServer), target)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Exception) {
                            null
                        }
                    val next =
                        synchronized(lock) {
                            if (inFlightReads[key] !== read) return@synchronized null
                            inFlightReads.remove(key)
                            if (mutableState.value.serverId != cleanServer) return@synchronized null
                            if (fetched != null) {
                                val autoResume = isAutoResumeEnabledForServer(cleanServer)
                                replaceLocked(key, fetched, now(), requestStartMs, autoResume)
                            }
                            val mounted = (mountedCounts[key] ?: 0) > 0
                            // A read that lands after the last mount left with a refresh still queued
                            // is already stale: a remount must read again.
                            if (fetched != null && (mounted || !read.followUp)) {
                                lastReadAtMs[key] = now()
                            } else {
                                lastReadAtMs.remove(key)
                            }
                            when {
                                !mounted -> {
                                    if (key !in lastReadAtMs) forgetLocked(key)
                                    null
                                }
                                read.followUp || (fetched == null && read.retryOnFailure) ->
                                    startReadLocked(cleanServer, key, target)
                                else -> null
                            }
                        }
                    next?.start()
                } finally {
                    // A stray CancellationException (or the job being cancelled) must not leave this
                    // read registered as in flight, or the conversation would never read again.
                    synchronized(lock) {
                        if (inFlightReads[key] === read) inFlightReads.remove(key)
                    }
                }
            }
        read.job = job
        inFlightReads[key] = read
        return job
    }

    private fun isFreshLocked(key: String): Boolean {
        val readAt = lastReadAtMs[key] ?: return false
        return now() - readAt < freshReadTtlMs
    }

    /** A conversation takes live pushes while mounted, or while kept after its last mount left. */
    private fun isLiveLocked(cleanServer: String, key: String): Boolean =
        mutableState.value.serverId == cleanServer &&
            ((mountedCounts[key] ?: 0) > 0 || key in inFlightReads || isFreshLocked(key))

    private fun forgetStaleUnmountedLocked() {
        val stale =
            lastReadAtMs.keys.filter { key ->
                (mountedCounts[key] ?: 0) <= 0 && key !in inFlightReads && !isFreshLocked(key)
            }
        stale.forEach(::forgetLocked)
    }

    /** Applies one live `agent:turn_failed` push and records its timestamp. */
    fun applyNotice(
        serverId: String,
        notice: AgentFailedTurnNotice,
        nowMs: Long = now(),
        autoResumeEnabled: Boolean? = null,
    ): Boolean {
        var isNewTurn = false
        val applied = synchronized(lock) {
            val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return@synchronized false
            val effectiveAutoResume = autoResumeEnabled ?: isAutoResumeEnabledForServer(cleanServer)
            if (shouldAutoExpireQuotaLocally(notice, nowMs, effectiveAutoResume)) return@synchronized false
            ensureServerLocked(cleanServer)
            if (notice.turnId in dismissedTurnIds) return@synchronized false
            val key = notice.conversationKey()
            val agentId = notice.agentId.value
            val current = mutableState.value
            val previous = current.byConversation[key].orEmpty()
            val existing = previous[agentId]?.notice
            if (!isNewerFailedTurnNotice(notice, existing)) return@synchronized false
            val nextEntries = previous + (agentId to HeldFailedTurnNotice(notice = notice, receivedAtMs = nowMs))
            pushedAtMs.getOrPut(key) { mutableMapOf() }[agentId] = nowMs
            mutableState.value = current.copy(byConversation = current.byConversation + (key to nextEntries))
            // The server re-publishes a held turn (blocker cleared, quota): that is not a new failure.
            isNewTurn = existing?.turnId != notice.turnId
            true
        }
        if (isNewTurn) onNewFailedTurn(serverId.trim(), notice.agentId.value)
        return applied
    }

    /**
     * Immediately drops locally held `quota_exhausted` notices whose `resetsAt` has elapsed
     * (slock#18396), unless `quota_reset_auto_resume_v0` is enabled and the notice is eligible for
     * automatic continuation (slock#18504).
     */
    fun pruneExpiredQuotaNotices(
        serverId: String,
        target: FailedTurnConversationTarget,
        nowMs: Long = now(),
        autoResumeEnabled: Boolean? = null,
    ): Int =
        synchronized(lock) {
            val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return@synchronized 0
            val current = mutableState.value
            if (current.serverId != cleanServer) return@synchronized 0
            val key = target.conversationKey()
            val previous = current.byConversation[key] ?: return@synchronized 0
            val effectiveAutoResume = autoResumeEnabled ?: isAutoResumeEnabledForServer(cleanServer)
            val expired = previous.filterValues { shouldAutoExpireQuotaLocally(it.notice, nowMs, effectiveAutoResume) }
            if (expired.isEmpty()) return@synchronized 0
            val nextEntries = previous - expired.keys
            val nextByConversation =
                if (nextEntries.isEmpty()) current.byConversation - key else current.byConversation + (key to nextEntries)
            val expiredTurnIds = expired.values.mapTo(HashSet()) { it.notice.turnId }
            mutableState.value =
                current.copy(
                    byConversation = nextByConversation,
                    retryingTurnIds = current.retryingTurnIds - expiredTurnIds,
                )
            expired.size
        }

    /** Applies one `agent:turn_failed_cleared` push (or optimistic local retry clear) and records its timestamp. */
    fun applyCleared(
        serverId: String,
        cleared: AgentTurnFailedCleared,
        nowMs: Long = now(),
    ): Boolean =
        synchronized(lock) {
            val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return@synchronized false
            ensureServerLocked(cleanServer)
            val key = cleared.conversationKey()
            val agentId = cleared.agentId.value
            val current = mutableState.value
            pushedAtMs.getOrPut(key) { mutableMapOf() }[agentId] = nowMs
            val previous = current.byConversation[key] ?: return@synchronized false
            val existing = previous[agentId] ?: return@synchronized false
            if (existing.notice.turnId != cleared.turnId) return@synchronized false
            val nextEntries = previous - agentId
            val nextByConversation =
                if (nextEntries.isEmpty()) current.byConversation - key else current.byConversation + (key to nextEntries)
            mutableState.value =
                current.copy(
                    byConversation = nextByConversation,
                    retryingTurnIds = current.retryingTurnIds - cleared.turnId,
                )
            true
        }

    /** Applies a REST read snapshot for [key], preserving any live push at or after [requestStartMs]. */
    fun replace(
        serverId: String,
        key: String,
        notices: List<AgentFailedTurnNotice>,
        nowMs: Long = now(),
        requestStartMs: Long,
        autoResumeEnabled: Boolean? = null,
    ): Boolean =
        synchronized(lock) {
            val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return@synchronized false
            ensureServerLocked(cleanServer)
            val effectiveAutoResume = autoResumeEnabled ?: isAutoResumeEnabledForServer(cleanServer)
            replaceLocked(key, notices, nowMs, requestStartMs, effectiveAutoResume)
            true
        }

    /**
     * Triggers idempotent manual Retry for [notice], flipping its button to `Retrying…`, clearing
     * the notice on 2xx, refreshing authoritative server state on 409/403, and returning the
     * outcome so the caller can show offline/rate-limit toasts.
     */
    suspend fun retry(
        serverId: String,
        notice: AgentFailedTurnNotice,
    ): AgentFailedTurnRetryResult {
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return AgentFailedTurnRetryResult.Failed
        if (!isEnabledForServer(cleanServer)) return AgentFailedTurnRetryResult.Failed
        val turnId = notice.turnId
        val acquired =
            synchronized(lock) {
                val current = mutableState.value
                if (turnId in current.retryingTurnIds) {
                    false
                } else {
                    mutableState.value = current.copy(retryingTurnIds = current.retryingTurnIds + turnId)
                    true
                }
            }
        if (!acquired) return AgentFailedTurnRetryResult.AlreadyInFlight
        return try {
            val result = dispatchRetry(ServerId(cleanServer), notice)
            when (result) {
                AgentFailedTurnRetryResult.Success -> {
                    applyCleared(
                        serverId = cleanServer,
                        cleared =
                            AgentTurnFailedCleared(
                                agentId = notice.agentId,
                                turnId = turnId,
                                channelId = notice.channelId,
                                parentMessageId = notice.parentMessageId,
                                reason = "retrying",
                            ),
                        nowMs = now(),
                    )
                }
                AgentFailedTurnRetryResult.RefreshRequired -> {
                    refresh(
                        cleanServer,
                        FailedTurnConversationTarget(
                            channelId = notice.channelId.value,
                            parentMessageId = notice.parentMessageId?.value,
                        ),
                    )
                }
                else -> Unit
            }
            result
        } finally {
            synchronized(lock) {
                val current = mutableState.value
                if (turnId in current.retryingTurnIds) {
                    mutableState.value = current.copy(retryingTurnIds = current.retryingTurnIds - turnId)
                }
            }
        }
    }

    /**
     * Hides [notice] for this user (`#proj-runtime:#173`). The notice disappears at once; when the
     * server call fails it comes back (unless something newer for that agent arrived meanwhile), an
     * authoritative read is queued, and `Failed` is returned so the caller shows an error toast.
     * Cancelling the caller does not cancel the request.
     */
    suspend fun dismiss(
        serverId: String,
        notice: AgentFailedTurnNotice,
    ): AgentFailedTurnDismissResult {
        val cleanServer =
            serverId.trim().takeIf { it.isNotEmpty() } ?: return AgentFailedTurnDismissResult.Failed()
        if (!isEnabledForServer(cleanServer)) return AgentFailedTurnDismissResult.Failed()
        val key = notice.conversationKey()
        val agentId = notice.agentId.value
        val turnId = notice.turnId
        val hideMs = now()
        val hidden =
            synchronized(lock) {
                ensureServerLocked(cleanServer)
                if (!dismissedTurnIds.add(turnId)) return@synchronized null
                val current = mutableState.value
                val previous = current.byConversation[key].orEmpty()
                val held = previous[agentId]?.takeIf { it.notice.turnId == turnId }
                val pushes = pushedAtMs.getOrPut(key) { mutableMapOf() }
                val previousPushMs = pushes[agentId]
                if (held != null) {
                    val nextEntries = previous - agentId
                    mutableState.value =
                        current.copy(
                            byConversation =
                                if (nextEntries.isEmpty()) {
                                    current.byConversation - key
                                } else {
                                    current.byConversation + (key to nextEntries)
                                },
                            retryingTurnIds = current.retryingTurnIds - turnId,
                        )
                    pushes[agentId] = hideMs
                }
                OptimisticDismiss(held, previousPushMs)
            } ?: return AgentFailedTurnDismissResult.Success
        // In the store's scope: hiding the last notice removes the line that made this call (and the
        // user may leave the page), and that must neither cancel the request nor bring the notice back.
        return scope
            .async {
                val result =
                    try {
                        dispatchDismiss(ServerId(cleanServer), notice)
                    } catch (cancellation: CancellationException) {
                        rollbackDismiss(cleanServer, key, agentId, turnId, hideMs, hidden)
                        throw cancellation
                    } catch (_: Exception) {
                        AgentFailedTurnDismissResult.Failed()
                    }
                if (result is AgentFailedTurnDismissResult.Failed) {
                    rollbackDismiss(cleanServer, key, agentId, turnId, hideMs, hidden)
                    refresh(
                        cleanServer,
                        FailedTurnConversationTarget(
                            channelId = notice.channelId.value,
                            parentMessageId = notice.parentMessageId?.value,
                        ),
                    )
                }
                result
            }.await()
    }

    private class OptimisticDismiss(
        val held: HeldFailedTurnNotice?,
        val previousPushMs: Long?,
    )

    /** Undoes an optimistic dismiss unless a push or read for that agent landed after it. */
    private fun rollbackDismiss(
        cleanServer: String,
        key: String,
        agentId: String,
        turnId: String,
        hideMs: Long,
        hidden: OptimisticDismiss,
    ) {
        synchronized(lock) {
            dismissedTurnIds.remove(turnId)
            val held = hidden.held ?: return@synchronized
            val current = mutableState.value
            if (current.serverId != cleanServer) return@synchronized
            val pushes = pushedAtMs[key] ?: return@synchronized
            if (pushes[agentId] != hideMs) return@synchronized
            val previous = current.byConversation[key].orEmpty()
            if (agentId in previous) return@synchronized
            if (hidden.previousPushMs != null) pushes[agentId] = hidden.previousPushMs else pushes.remove(agentId)
            mutableState.value = current.copy(byConversation = current.byConversation + (key to (previous + (agentId to held))))
        }
    }

    /**
     * Manager-only lazy fetch for scrubbed `rawDetail`. No-op if [notice.canManage] is false,
     * if the flag is OFF, or if this `turnId` has already been requested/loaded.
     */
    fun loadRawDetailIfManager(serverId: String, notice: AgentFailedTurnNotice) {
        if (!notice.canManage || notice.failureClass == AgentFailedTurnFailureClass.ModelRefusedError) return
        val cleanServer = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        if (!isEnabledForServer(cleanServer)) return
        val turnId = notice.turnId
        val shouldStart =
            synchronized(lock) {
                val current = mutableState.value
                if (current.serverId != cleanServer || turnId in current.rawDetailByTurnId) {
                    false
                } else {
                    mutableState.value =
                        current.copy(
                            rawDetailByTurnId = current.rawDetailByTurnId + (turnId to FailedTurnRawDetailState.Loading),
                        )
                    true
                }
            }
        if (!shouldStart) return
        val job =
            scope.launch {
                val detail =
                    try {
                        fetchDetail(ServerId(cleanServer), notice.agentId.value, turnId)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        null
                    }
                synchronized(lock) {
                    inFlightDetails.remove(turnId)
                    val current = mutableState.value
                    if (current.serverId != cleanServer) return@synchronized
                    mutableState.value =
                        current.copy(
                            rawDetailByTurnId =
                                current.rawDetailByTurnId + (turnId to FailedTurnRawDetailState.Loaded(detail)),
                        )
                }
            }
        synchronized(lock) {
            if (mutableState.value.serverId != cleanServer) {
                job.cancel()
                return@synchronized
            }
            inFlightDetails[turnId] = job
        }
    }

    /** Drops cached notices and push timestamps for [key]. */
    fun forget(serverId: String, key: String) {
        synchronized(lock) {
            if (mutableState.value.serverId != serverId) return@synchronized
            inFlightReads.remove(key)?.job?.cancel()
            forgetLocked(key)
        }
    }

    @RaftCoreInternalApi fun close() {
        synchronized(lock) {
            cancelAllJobsLocked()
            pushedAtMs.clear()
            mountedCounts.clear()
            dismissedTurnIds.clear()
            mutableState.value = ConversationFailedTurnStoreState()
        }
    }

    private fun ensureServerLocked(cleanServer: String) {
        if (mutableState.value.serverId == cleanServer) return
        cancelAllJobsLocked()
        pushedAtMs.clear()
        mountedCounts.clear()
        dismissedTurnIds.clear()
        mutableState.value = ConversationFailedTurnStoreState(serverId = cleanServer)
    }

    private fun replaceLocked(
        key: String,
        notices: List<AgentFailedTurnNotice>,
        nowMs: Long,
        requestStartMs: Long,
        autoResumeEnabled: Boolean,
    ) {
        val current = mutableState.value
        val previous = current.byConversation[key].orEmpty()
        val pushed = pushedAtMs[key].orEmpty()
        fun isNewerPush(agentId: String): Boolean = (pushed[agentId] ?: Long.MIN_VALUE) >= requestStartMs
        val nextEntries = LinkedHashMap<String, HeldFailedTurnNotice>()
        for (incoming in notices) {
            if (shouldAutoExpireQuotaLocally(incoming, nowMs, autoResumeEnabled)) continue
            if (incoming.turnId in dismissedTurnIds) continue
            val agentId = incoming.agentId.value
            if (isNewerPush(agentId)) continue
            if (isNewerFailedTurnNotice(incoming, nextEntries[agentId]?.notice)) {
                nextEntries[agentId] = HeldFailedTurnNotice(notice = incoming, receivedAtMs = nowMs)
            }
        }
        for ((agentId, held) in previous) {
            if (isNewerPush(agentId) && !shouldAutoExpireQuotaLocally(held.notice, nowMs, autoResumeEnabled)) {
                nextEntries[agentId] = held
            }
        }
        val nextByConversation =
            if (nextEntries.isEmpty()) current.byConversation - key else current.byConversation + (key to nextEntries)
        mutableState.value = current.copy(byConversation = nextByConversation)
    }

    private fun forgetLocked(key: String) {
        pushedAtMs.remove(key)
        lastReadAtMs.remove(key)
        val current = mutableState.value
        if (key in current.byConversation) {
            mutableState.value = current.copy(byConversation = current.byConversation - key)
        }
    }

    private fun cancelAllJobsLocked() {
        inFlightReads.values.forEach { it.job?.cancel() }
        inFlightReads.clear()
        lastReadAtMs.clear()
        inFlightDetails.values.forEach { it.cancel() }
        inFlightDetails.clear()
    }
}
