package build.raft.app.data

import build.raft.app.model.ServerId
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Default page size for the agent state-history read log. */
const val AGENT_STATE_HISTORY_READS_PAGE_SIZE: Int = 20

/**
 * REST transport for `/api/servers/:id/agent-state-history/reads` (`slock#18335`, `slock#18339`).
 */
interface RaftAgentStateHistoryApi {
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
        "servers/${encodePathSegment(serverId.value)}/agent-state-history"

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

/**
 * Repository for `/api/servers/:id/agent-state-history/reads`.
 *
 * Malformed or unexpected bodies (for example, an older server or proxy HTML page without a
 * `reads` JSON array) fail only the section via [AgentStateHistoryListResult.Failed] and never
 * throw into the surrounding administration screen.
 */
class AgentStateHistoryRepository(
    private val api: RaftAgentStateHistoryApi,
) {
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
}

private val agentStateHistoryJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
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

private fun encodePathSegment(value: String): String {
    val bytes = value.encodeToByteArray()
    val out = StringBuilder(bytes.size)
    for (byte in bytes) {
        val code = byte.toInt() and 0xFF
        val unreserved =
            (code in 'A'.code..'Z'.code) ||
                (code in 'a'.code..'z'.code) ||
                (code in '0'.code..'9'.code) ||
                code == '-'.code ||
                code == '_'.code ||
                code == '.'.code ||
                code == '~'.code
        if (unreserved) {
            out.append(code.toChar())
        } else {
            out.append('%')
            out.append(PATH_SEGMENT_HEX_DIGITS[code ushr 4])
            out.append(PATH_SEGMENT_HEX_DIGITS[code and 0x0F])
        }
    }
    return out.toString()
}

private const val PATH_SEGMENT_HEX_DIGITS = "0123456789ABCDEF"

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
