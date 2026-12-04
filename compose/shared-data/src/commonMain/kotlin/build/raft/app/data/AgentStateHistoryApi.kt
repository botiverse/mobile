package build.raft.app.data

import build.raft.app.model.ServerId
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** Default page size for the agent state-history read log. */
const val AGENT_STATE_HISTORY_READS_PAGE_SIZE: Int = 20

/**
 * REST transport for `/api/servers/:id/agent-state-history`.
 */
interface RaftAgentStateHistoryApi {
    /** `GET /api/servers/:id/agent-state-history/grants[?agentId=...]` */
    suspend fun listGrants(
        serverId: ServerId,
        agentId: String? = null,
    ): HomeNetworkResponse

    /** `POST /api/servers/:id/agent-state-history/grants` `{ readerAgentId, targetAgentId }` */
    suspend fun createGrant(
        serverId: ServerId,
        body: String,
    ): HomeNetworkResponse

    /** `DELETE /api/servers/:id/agent-state-history/grants/:grantId` */
    suspend fun revokeGrant(
        serverId: ServerId,
        grantId: String,
    ): HomeNetworkResponse

    /** `GET /api/servers/:id/agent-state-history/reads?limit=...[&agentId=...][&before=...&beforeId=...]` */
    suspend fun listReads(
        serverId: ServerId,
        agentId: String? = null,
        before: AgentStateReadLogCursor? = null,
        limit: Int = AGENT_STATE_HISTORY_READS_PAGE_SIZE,
    ): HomeNetworkResponse
}

class RaftAgentStateHistoryNetworkApi(
    private val networkClient: RaftNetworkClient,
) : RaftAgentStateHistoryApi {
    private fun basePath(serverId: ServerId): String =
        "servers/${encodeAgentContextPathSegment(serverId.value)}/agent-state-history"

    override suspend fun listGrants(
        serverId: ServerId,
        agentId: String?,
    ): HomeNetworkResponse {
        val query =
            agentId?.trim()?.takeIf { it.isNotEmpty() }?.let { listOf("agentId" to it) }
                ?: emptyList()
        return networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "${basePath(serverId)}/grants",
            query = query,
            serverIdOverride = serverId,
        )
    }

    override suspend fun createGrant(
        serverId: ServerId,
        body: String,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "${basePath(serverId)}/grants",
            method = "POST",
            serverIdOverride = serverId,
            bodyText = body,
        )

    override suspend fun revokeGrant(
        serverId: ServerId,
        grantId: String,
    ): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "${basePath(serverId)}/grants/${encodeAgentContextPathSegment(grantId)}",
            method = "DELETE",
            serverIdOverride = serverId,
        )

    override suspend fun listReads(
        serverId: ServerId,
        agentId: String?,
        before: AgentStateReadLogCursor?,
        limit: Int,
    ): HomeNetworkResponse {
        val query = buildList {
            add("limit" to limit.toString())
            agentId?.trim()?.takeIf { it.isNotEmpty() }?.let { add("agentId" to it) }
            if (before != null) {
                add("before" to before.readAt)
                add("beforeId" to before.id)
            }
        }
        return networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "${basePath(serverId)}/reads",
            query = query,
            serverIdOverride = serverId,
        )
    }
}

sealed interface AgentStateHistoryListResult<out T> {
    data class Ready<T>(val data: T) : AgentStateHistoryListResult<T>
    data object Forbidden : AgentStateHistoryListResult<Nothing>
    data class Failed(val traceId: String? = null) : AgentStateHistoryListResult<Nothing>
}

sealed interface AgentStateHistoryCreateResult {
    data class Created(val result: AgentStateReadGrantCreated) : AgentStateHistoryCreateResult
    data class Failed(
        val refusalKind: StateHistoryGrantRefusalKind?,
        val serverMessage: String? = null,
        val traceId: String? = null,
    ) : AgentStateHistoryCreateResult
}

sealed interface AgentStateHistoryRevokeResult {
    data class Completed(val outcome: AgentStateReadGrantRevokeOutcome) : AgentStateHistoryRevokeResult
    data class Failed(
        val serverMessage: String? = null,
        val traceId: String? = null,
    ) : AgentStateHistoryRevokeResult
}

/**
 * Repository for `/api/servers/:id/agent-state-history`.
 *
 * Malformed or unexpected bodies (for example, an older server or proxy HTML page without a
 * `grants` or `reads` JSON array) fail only the section via [AgentStateHistoryListResult.Failed]
 * and never throw into the surrounding profile or administration screen.
 */
class AgentStateHistoryRepository(
    private val api: RaftAgentStateHistoryApi,
) {
    suspend fun listGrants(
        serverId: ServerId,
        agentId: String? = null,
    ): AgentStateHistoryListResult<List<AgentStateReadGrant>> {
        val response =
            try {
                api.listGrants(serverId = serverId, agentId = agentId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return AgentStateHistoryListResult.Failed()
            }
        if (response.code == 403) return AgentStateHistoryListResult.Forbidden
        if (!response.isSuccessful) {
            return AgentStateHistoryListResult.Failed(traceId = response.traceId)
        }
        val parsed = response.bodyText?.let(::parseAgentStateReadGrantList)
            ?: return AgentStateHistoryListResult.Failed(traceId = response.traceId)
        return AgentStateHistoryListResult.Ready(parsed)
    }

    suspend fun listReads(
        serverId: ServerId,
        agentId: String? = null,
        before: AgentStateReadLogCursor? = null,
        limit: Int = AGENT_STATE_HISTORY_READS_PAGE_SIZE,
    ): AgentStateHistoryListResult<AgentStateReadLogPage> {
        val response =
            try {
                api.listReads(serverId = serverId, agentId = agentId, before = before, limit = limit)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return AgentStateHistoryListResult.Failed()
            }
        if (response.code == 403) return AgentStateHistoryListResult.Forbidden
        if (!response.isSuccessful) {
            return AgentStateHistoryListResult.Failed(traceId = response.traceId)
        }
        val parsed = response.bodyText?.let(::parseAgentStateReadLogList)
            ?: return AgentStateHistoryListResult.Failed(traceId = response.traceId)
        return AgentStateHistoryListResult.Ready(parsed)
    }

    suspend fun createGrant(
        serverId: ServerId,
        readerAgentId: String,
        targetAgentId: String,
    ): AgentStateHistoryCreateResult {
        val body = encodeAgentStateReadGrantCreateBody(readerAgentId = readerAgentId, targetAgentId = targetAgentId)
        val response =
            try {
                api.createGrant(serverId = serverId, body = body)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return AgentStateHistoryCreateResult.Failed(refusalKind = null)
            }
        if (!response.isSuccessful) {
            val refusal = parseAgentStateHistoryRefusal(response.errorBodyText ?: response.bodyText)
            return AgentStateHistoryCreateResult.Failed(
                refusalKind = stateGrantRefusalKind(httpCode = response.code, serverCode = refusal?.code),
                serverMessage = refusal?.error?.takeIf { it.isNotBlank() },
                traceId = response.traceId,
            )
        }
        val parsed = response.bodyText?.let(::parseAgentStateReadGrantCreated)
            ?: return AgentStateHistoryCreateResult.Failed(refusalKind = null, traceId = response.traceId)
        return AgentStateHistoryCreateResult.Created(parsed)
    }

    /**
     * Revokes one live grant:
     * - 200 `{ ok: true, revoked: true }` -> [AgentStateReadGrantRevokeOutcome.Revoked]
     * - 200 `{ ok: true, revoked: false }` -> [AgentStateReadGrantRevokeOutcome.Gone]
     * - 404 with refusal code `state_history_grant_not_found` -> [AgentStateReadGrantRevokeOutcome.Gone]
     * - Any other failure -> [AgentStateHistoryRevokeResult.Failed]
     */
    suspend fun revokeGrant(
        serverId: ServerId,
        grantId: String,
    ): AgentStateHistoryRevokeResult {
        val response =
            try {
                api.revokeGrant(serverId = serverId, grantId = grantId)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return AgentStateHistoryRevokeResult.Failed()
            }
        if (response.code == 404) {
            val refusal = parseAgentStateHistoryRefusal(response.errorBodyText ?: response.bodyText)
            if (refusal?.code == "state_history_grant_not_found") {
                return AgentStateHistoryRevokeResult.Completed(AgentStateReadGrantRevokeOutcome.Gone)
            }
            return AgentStateHistoryRevokeResult.Failed(
                serverMessage = refusal?.error?.takeIf { it.isNotBlank() },
                traceId = response.traceId,
            )
        }
        if (!response.isSuccessful) {
            val refusal = parseAgentStateHistoryRefusal(response.errorBodyText ?: response.bodyText)
            return AgentStateHistoryRevokeResult.Failed(
                serverMessage = refusal?.error?.takeIf { it.isNotBlank() },
                traceId = response.traceId,
            )
        }
        val revoked = response.bodyText?.let(::parseAgentStateReadGrantRevoked)
            ?: return AgentStateHistoryRevokeResult.Failed(traceId = response.traceId)
        return AgentStateHistoryRevokeResult.Completed(
            if (revoked) AgentStateReadGrantRevokeOutcome.Revoked else AgentStateReadGrantRevokeOutcome.Gone,
        )
    }
}

@Serializable
private data class AgentStateReadGrantCreateBody(
    val readerAgentId: String,
    val targetAgentId: String,
)

internal data class AgentStateHistoryRefusal(
    val code: String? = null,
    val error: String? = null,
)

private val agentStateHistoryJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
}

internal fun encodeAgentStateReadGrantCreateBody(
    readerAgentId: String,
    targetAgentId: String,
): String =
    agentStateHistoryJson.encodeToString(
        AgentStateReadGrantCreateBody(
            readerAgentId = readerAgentId,
            targetAgentId = targetAgentId,
        ),
    )

/**
 * Decodes `GET /grants` (`{ grants: [...] }`). Returns null if [raw] is not valid JSON or if
 * `grants` is absent or not a JSON array (so malformed answers fail only the section).
 */
fun parseAgentStateReadGrantList(raw: String): List<AgentStateReadGrant>? {
    val root = parseJsonObjectOrNull(raw) ?: return null
    val grantsArray = root["grants"] as? JsonArray ?: return null
    val out = ArrayList<AgentStateReadGrant>(grantsArray.size)
    for (element in grantsArray) {
        val obj = element as? JsonObject ?: return null
        val grant = obj.toGrantOrNull() ?: return null
        out.add(grant)
    }
    return out
}

/**
 * Decodes `GET /reads` (`{ reads: [...], nextBefore: { readAt, id } | null }`). Returns null if
 * [raw] is not valid JSON or if `reads` is absent or not a JSON array.
 */
fun parseAgentStateReadLogList(raw: String): AgentStateReadLogPage? {
    val root = parseJsonObjectOrNull(raw) ?: return null
    val readsArray = root["reads"] as? JsonArray ?: return null
    val out = ArrayList<AgentStateReadLogEntry>(readsArray.size)
    for (element in readsArray) {
        val obj = element as? JsonObject ?: return null
        val entry = obj.toReadLogEntryOrNull() ?: return null
        out.add(entry)
    }
    val nextBeforeEl = root["nextBefore"]
    val nextBefore =
        when (nextBeforeEl) {
            null, is JsonNull -> null
            is JsonObject -> {
                val readAt = nextBeforeEl.nonBlankString("readAt")
                val id = nextBeforeEl.nonBlankString("id")
                if (readAt != null && id != null) AgentStateReadLogCursor(readAt = readAt, id = id) else null
            }
            else -> null
        }
    return AgentStateReadLogPage(reads = out, nextBefore = nextBefore)
}

/** Decodes `POST /grants` (`{ grant: {...}, created: boolean }`). */
fun parseAgentStateReadGrantCreated(raw: String): AgentStateReadGrantCreated? {
    val root = parseJsonObjectOrNull(raw) ?: return null
    val grantObj = root["grant"] as? JsonObject ?: return null
    val grant = grantObj.toGrantOrNull() ?: return null
    val created = (root["created"] as? JsonPrimitive)?.booleanOrNull ?: return null
    return AgentStateReadGrantCreated(grant = grant, created = created)
}

/** Decodes `DELETE /grants/:grantId` (`{ ok: true, revoked: boolean }`). */
fun parseAgentStateReadGrantRevoked(raw: String): Boolean? {
    val root = parseJsonObjectOrNull(raw) ?: return null
    val ok = (root["ok"] as? JsonPrimitive)?.booleanOrNull ?: return null
    if (!ok) return null
    return (root["revoked"] as? JsonPrimitive)?.booleanOrNull
}

internal fun parseAgentStateHistoryRefusal(raw: String?): AgentStateHistoryRefusal? {
    if (raw.isNullOrBlank()) return null
    val root = parseJsonObjectOrNull(raw) ?: return null
    val code = root.nonBlankString("code")
    val error = root.nonBlankString("error")
    if (code == null && error == null) return null
    return AgentStateHistoryRefusal(code = code, error = error)
}

private fun parseJsonObjectOrNull(raw: String): JsonObject? =
    try {
        agentStateHistoryJson.parseToJsonElement(raw) as? JsonObject
    } catch (_: Throwable) {
        null
    }

private fun JsonObject.nonBlankString(key: String): String? {
    val primitive = this[key] as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content.trim().takeIf { it.isNotEmpty() }
}

private fun JsonObject.toAgentRefOrNull(): AgentStateReadAgentRef? {
    val id = nonBlankString("id") ?: return null
    val name = nonBlankString("name") ?: return null
    return AgentStateReadAgentRef(id = id, name = name)
}

private fun JsonObject.toGrantOrNull(): AgentStateReadGrant? {
    val id = nonBlankString("id") ?: return null
    val reader = (this["reader"] as? JsonObject)?.toAgentRefOrNull() ?: return null
    val target = (this["target"] as? JsonObject)?.toAgentRefOrNull() ?: return null
    val grantedAt = nonBlankString("grantedAt") ?: return null
    val grantedByEl = this["grantedBy"]
    val grantedBy =
        when (grantedByEl) {
            null, is JsonNull -> null
            is JsonObject -> {
                val byId = grantedByEl.nonBlankString("id")
                val byName = grantedByEl.nonBlankString("name")
                if (byId != null && byName != null) AgentStateReadGrantedBy(id = byId, name = byName) else null
            }
            else -> null
        }
    return AgentStateReadGrant(
        id = id,
        reader = reader,
        target = target,
        grantedBy = grantedBy,
        grantedAt = grantedAt,
    )
}

private fun JsonObject.toReadLogEntryOrNull(): AgentStateReadLogEntry? {
    val id = nonBlankString("id") ?: return null
    val reader = (this["reader"] as? JsonObject)?.toAgentRefOrNull() ?: return null
    val target = (this["target"] as? JsonObject)?.toAgentRefOrNull() ?: return null
    val from = nonBlankString("from") ?: return null
    val to = nonBlankString("to") ?: return null
    val readAt = nonBlankString("readAt") ?: return null
    val eventCount = (this["eventCount"] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 } ?: return null
    return AgentStateReadLogEntry(
        id = id,
        reader = reader,
        target = target,
        from = from,
        to = to,
        eventCount = eventCount,
        readAt = readAt,
    )
}
