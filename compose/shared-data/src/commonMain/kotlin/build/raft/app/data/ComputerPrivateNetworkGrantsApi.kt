package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ServerId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Private network grants in force on a Server (`botiverse/slock#19057`, `#19081`, `#proj-apps:#169`,
 * `#proj-apps:#173`): `GET /api/integrations/private-network-grants?machineId=<id>` lists the
 * server-private Apps allowed at private addresses and returns `appliesToComputer` — whether agents
 * on that Computer can reach them (its Owner is currently an owner or admin of the Server).
 */
data class ComputerPrivateNetworkGrantAuthor(
    val id: String,
    val name: String,
)

/** One private-network grant in force on this Server (web `PrivateNetworkGrantInForce`). */
data class ComputerPrivateNetworkGrant(
    val appId: String,
    val appName: String,
    val origin: String,
    val addressRanges: List<String>,
    val updatedAt: String,
    val updatedBy: ComputerPrivateNetworkGrantAuthor? = null,
)

/**
 * Grants in force on this Server and whether they apply to the asked-about Computer
 * (web `ComputerPrivateNetworkGrants`, `usePrivateNetworkGrants.ts`, slock `#19081`).
 */
data class ComputerPrivateNetworkGrants(
    val grants: List<ComputerPrivateNetworkGrant> = emptyList(),
    val appliesToComputer: Boolean = false,
) {
    companion object {
        val Empty = ComputerPrivateNetworkGrants()
    }
}

interface ComputerPrivateNetworkGrantsRepository {
    suspend fun listGrants(serverId: ServerId, machineId: String): DataResult<ComputerPrivateNetworkGrants>
}

private fun JsonObject.requiredStringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.requiredBooleanOrNull(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

/**
 * Decodes `GET /api/integrations/private-network-grants?machineId=<id>` matching web
 * `readPrivateNetworkGrants` (`usePrivateNetworkGrants.ts`, slock `#19057`, `#19081`): returns null
 * on blank, malformed, or contract-mismatched payloads (including missing or non-boolean
 * `appliesToComputer`) so the caller fails closed to [ComputerPrivateNetworkGrants.Empty].
 */
@RaftCoreInternalApi fun parseComputerPrivateNetworkGrants(bodyText: String?): ComputerPrivateNetworkGrants? {
    val body = bodyText?.takeIf { it.isNotBlank() } ?: return null
    val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
    val appliesToComputer = root.requiredBooleanOrNull("appliesToComputer") ?: return null
    val rawGrants = root["grants"] as? JsonArray ?: return null
    val parsed = ArrayList<ComputerPrivateNetworkGrant>(rawGrants.size)
    for (element in rawGrants) {
        val obj = element as? JsonObject ?: return null
        val app = obj["app"] as? JsonObject ?: return null
        val appId = app.requiredStringOrNull("id") ?: return null
        val appName = app.requiredStringOrNull("name") ?: return null
        val origin = obj.requiredStringOrNull("origin") ?: return null
        val rawRanges = obj["addressRanges"] as? JsonArray ?: return null
        val ranges = ArrayList<String>(rawRanges.size)
        for (rangeElement in rawRanges) {
            val range = (rangeElement as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            ranges += range
        }
        val updatedAt = obj.requiredStringOrNull("updatedAt") ?: return null
        val updatedByElement = obj["updatedBy"]
        val updatedBy =
            when (updatedByElement) {
                is JsonNull -> null
                is JsonObject -> {
                    val authorId = updatedByElement.requiredStringOrNull("id") ?: return null
                    val authorName = updatedByElement.requiredStringOrNull("name") ?: return null
                    ComputerPrivateNetworkGrantAuthor(id = authorId, name = authorName)
                }
                else -> return null
            }
        parsed +=
            ComputerPrivateNetworkGrant(
                appId = appId,
                appName = appName,
                origin = origin,
                addressRanges = ranges,
                updatedAt = updatedAt,
                updatedBy = updatedBy,
            )
    }
    return ComputerPrivateNetworkGrants(
        grants = parsed,
        appliesToComputer = appliesToComputer,
    )
}

class NetworkComputerPrivateNetworkGrantsRepository(
    private val networkClient: RaftNetworkClient,
) : ComputerPrivateNetworkGrantsRepository {
    override suspend fun listGrants(serverId: ServerId, machineId: String): DataResult<ComputerPrivateNetworkGrants> {
        val cleanMachineId = machineId.trim()
        if (serverId.value.isBlank() || cleanMachineId.isEmpty()) {
            return DataResult.Error(ScreenError(code = "private_network_grants_unavailable", retryable = false, traceId = null))
        }
        val response =
            runCatchingPreservingCancellation {
                networkClient.request(
                    priority = DataRequestPriority.Visible,
                    path = "integrations/private-network-grants",
                    method = "GET",
                    query = listOf("machineId" to cleanMachineId),
                    serverIdOverride = serverId,
                )
            }.getOrElse {
                return DataResult.Error(ScreenError(code = "private_network_grants_network", retryable = true, traceId = null))
            }
        if (!response.isSuccessful) {
            val envelope = response.parseHttpErrorEnvelope()
            return DataResult.Error(
                ScreenError(
                    code = envelope?.serverCode ?: "private_network_grants_http_${response.code}",
                    retryable = response.code >= 500 || response.code == 429,
                    serverMessage = envelope?.serverMessage,
                    serverCode = envelope?.serverCode,
                    traceId = response.traceId,
                )
            )
        }
        val grants =
            parseComputerPrivateNetworkGrants(response.bodyText)
                ?: return DataResult.Error(
                    ScreenError(code = "private_network_grants_contract_mismatch", retryable = false, traceId = response.traceId)
                )
        return DataResult.Content(grants)
    }
}
