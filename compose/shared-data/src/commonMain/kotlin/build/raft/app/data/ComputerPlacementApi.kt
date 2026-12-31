package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ServerId
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * Who may put agents on a Computer (`computer_allowed_users_v0`, `#wg-agent-migration:#53`,
 * `#wg-mobile-sync:#604`, botiverse/slock `#19904`/`#19911`, `docs/contracts/computer-placement.md`,
 * `packages/shared/src/computerPlacement.ts`):
 * - `GET /api/servers/:id/machines/:machineId/placement`
 * - `PUT /api/servers/:id/machines/:machineId/placement` `{ mode: "everyone" | "list" }`
 * - `PUT /api/servers/:id/machines/:machineId/placement/users/:userId`
 * - `DELETE /api/servers/:id/machines/:machineId/placement/users/:userId`
 * - `notTakenBy` on `GET /api/agents/:id`
 */

enum class ComputerPlacementMode(val wire: String) {
    Everyone("everyone"),
    List("list");

    companion object {
        fun fromWire(value: String?): ComputerPlacementMode? = entries.firstOrNull { it.wire == value }
    }
}

/** A person as the placement answers name them: their userId and handle in this server. */
data class ComputerPlacementPerson(
    val userId: String,
    val name: String,
)

/** Why a Computer did not take an agent that is on no Computer when it connected. */
enum class ComputerNotTakenReason(val wire: String) {
    CreatorNotAllowed("creator_not_allowed"),
    NoCreator("no_creator"),
    NotAutomatic("not_automatic");

    companion object {
        fun fromWire(value: String?): ComputerNotTakenReason? = entries.firstOrNull { it.wire == value }
    }
}

/** One entry of `users` on `GET .../placement`. */
data class ComputerPlacementUser(
    val userId: String,
    val name: String,
    val addedBy: ComputerPlacementPerson?,
    val addedAt: String,
) {
    fun asPerson(): ComputerPlacementPerson = ComputerPlacementPerson(userId = userId, name = name)
}

/** One entry of `notTaken` on `GET .../placement`. */
data class ComputerPlacementNotTakenAgent(
    val agentId: String,
    val name: String,
    val reason: ComputerNotTakenReason,
    val creator: ComputerPlacementPerson?,
)

/** Answer of `GET .../placement` and of each write under it (`computerPlacementSchema`). */
data class ComputerPlacement(
    val mode: ComputerPlacementMode,
    val attachedBy: ComputerPlacementPerson?,
    val users: List<ComputerPlacementUser>,
    val notTaken: List<ComputerPlacementNotTakenAgent>,
    val canEdit: Boolean,
    val canPlace: Boolean,
)

/** One entry of `notTakenBy` on `GET /api/agents/:id` (`agentNotTakenBySchema`). */
data class AgentNotTakenBy(
    val machineId: String,
    val machineName: String,
    val reason: ComputerNotTakenReason,
    val creator: ComputerPlacementPerson?,
    /** Whom to ask: the person it is attached by; null: an owner or admin of the server. */
    val ask: ComputerPlacementPerson?,
)

interface ComputerPlacementRepository {
    suspend fun getPlacement(serverId: ServerId, machineId: String): DataResult<ComputerPlacement>
    suspend fun setMode(serverId: ServerId, machineId: String, mode: ComputerPlacementMode): DataResult<ComputerPlacement>
    suspend fun addUser(serverId: ServerId, machineId: String, userId: String): DataResult<ComputerPlacement>
    suspend fun removeUser(serverId: ServerId, machineId: String, userId: String): DataResult<ComputerPlacement>
}

@RaftCoreInternalApi fun buildComputerPlacementModeBody(mode: ComputerPlacementMode): String =
    buildJsonObject { put("mode", mode.wire) }.toString()

private fun JsonObject.placementStringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.placementBooleanOrNull(key: String): Boolean? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull

private fun parsePlacementPerson(element: JsonElement?): ComputerPlacementPerson? {
    val obj = element as? JsonObject ?: return null
    val userId = obj.placementStringOrNull("userId")?.takeIf { it.isNotEmpty() } ?: return null
    val name = obj.placementStringOrNull("name")?.takeIf { it.isNotEmpty() } ?: return null
    return ComputerPlacementPerson(userId = userId, name = name)
}

private fun parseNullablePlacementPerson(
    obj: JsonObject,
    key: String,
): Pair<Boolean, ComputerPlacementPerson?> {
    val element = obj[key]
    return when (element) {
        is JsonNull -> true to null
        is JsonObject -> {
            val person = parsePlacementPerson(element)
            if (person != null) true to person else false to null
        }
        else -> false to null
    }
}

/**
 * Decodes `GET/PUT/DELETE /api/servers/:id/machines/:machineId/placement` matching shared
 * `computerPlacementSchema`. Returns null on blank, malformed, or contract-mismatched payloads.
 */
@RaftCoreInternalApi fun parseComputerPlacement(bodyText: String?): ComputerPlacement? {
    val body = bodyText?.takeIf { it.isNotBlank() } ?: return null
    val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return null
    val mode = ComputerPlacementMode.fromWire(root.placementStringOrNull("mode")) ?: return null
    val (attachedOk, attachedBy) = parseNullablePlacementPerson(root, "attachedBy")
    if (!attachedOk) return null
    val canEdit = root.placementBooleanOrNull("canEdit") ?: return null
    val canPlace = root.placementBooleanOrNull("canPlace") ?: return null

    val rawUsers = root["users"] as? JsonArray ?: return null
    val users = ArrayList<ComputerPlacementUser>(rawUsers.size)
    for (element in rawUsers) {
        val obj = element as? JsonObject ?: return null
        val userId = obj.placementStringOrNull("userId")?.takeIf { it.isNotEmpty() } ?: return null
        val name = obj.placementStringOrNull("name")?.takeIf { it.isNotEmpty() } ?: return null
        val (addedByOk, addedBy) = parseNullablePlacementPerson(obj, "addedBy")
        if (!addedByOk) return null
        val addedAt = obj.placementStringOrNull("addedAt") ?: return null
        users += ComputerPlacementUser(userId = userId, name = name, addedBy = addedBy, addedAt = addedAt)
    }

    val rawNotTaken = root["notTaken"] as? JsonArray ?: return null
    val notTaken = ArrayList<ComputerPlacementNotTakenAgent>(rawNotTaken.size)
    for (element in rawNotTaken) {
        val obj = element as? JsonObject ?: return null
        val agentId = obj.placementStringOrNull("agentId")?.takeIf { it.isNotEmpty() } ?: return null
        val name = obj.placementStringOrNull("name")?.takeIf { it.isNotEmpty() } ?: return null
        val reason = ComputerNotTakenReason.fromWire(obj.placementStringOrNull("reason")) ?: return null
        val (creatorOk, creator) = parseNullablePlacementPerson(obj, "creator")
        if (!creatorOk) return null
        notTaken += ComputerPlacementNotTakenAgent(agentId = agentId, name = name, reason = reason, creator = creator)
    }

    return ComputerPlacement(
        mode = mode,
        attachedBy = attachedBy,
        users = users,
        notTaken = notTaken,
        canEdit = canEdit,
        canPlace = canPlace,
    )
}

/**
 * Decodes `notTakenBy` from `GET /api/agents/:id` matching web `parseNotTakenBy`: lenient per
 * entry so a newer server's unknown reason or malformed item is left out without dropping the rest.
 */
@RaftCoreInternalApi fun parseAgentNotTakenByList(element: JsonElement?): List<AgentNotTakenBy> {
    val array = element as? JsonArray ?: return emptyList()
    val result = ArrayList<AgentNotTakenBy>(array.size)
    for (item in array) {
        val obj = item as? JsonObject ?: continue
        val machineId = obj.placementStringOrNull("machineId")?.takeIf { it.isNotEmpty() } ?: continue
        val machineName = obj.placementStringOrNull("machineName")?.takeIf { it.isNotEmpty() } ?: continue
        val reason = ComputerNotTakenReason.fromWire(obj.placementStringOrNull("reason")) ?: continue
        val (creatorOk, creator) = parseNullablePlacementPerson(obj, "creator")
        if (!creatorOk) continue
        val (askOk, ask) = parseNullablePlacementPerson(obj, "ask")
        if (!askOk) continue
        result +=
            AgentNotTakenBy(
                machineId = machineId,
                machineName = machineName,
                reason = reason,
                creator = creator,
                ask = ask,
            )
    }
    return result
}

/** Decodes `notTakenBy` directly from a raw `GET /api/agents/:id` JSON body. */
@RaftCoreInternalApi fun parseAgentNotTakenByFromDetailBody(bodyText: String?): List<AgentNotTakenBy> {
    val body = bodyText?.takeIf { it.isNotBlank() } ?: return emptyList()
    val root = runCatching { Json.parseToJsonElement(body) }.getOrNull() as? JsonObject ?: return emptyList()
    return parseAgentNotTakenByList(root["notTakenBy"])
}

class NetworkComputerPlacementRepository(
    private val networkClient: RaftNetworkClient,
) : ComputerPlacementRepository {
    override suspend fun getPlacement(serverId: ServerId, machineId: String): DataResult<ComputerPlacement> =
        executePlacementRequest(
            serverId = serverId,
            machineId = machineId,
            priority = DataRequestPriority.Visible,
            method = "GET",
            subPath = "",
            bodyText = null,
        )

    override suspend fun setMode(
        serverId: ServerId,
        machineId: String,
        mode: ComputerPlacementMode,
    ): DataResult<ComputerPlacement> =
        executePlacementRequest(
            serverId = serverId,
            machineId = machineId,
            priority = DataRequestPriority.Foreground,
            method = "PUT",
            subPath = "",
            bodyText = buildComputerPlacementModeBody(mode),
        )

    override suspend fun addUser(
        serverId: ServerId,
        machineId: String,
        userId: String,
    ): DataResult<ComputerPlacement> {
        val cleanUserId = userId.trim()
        if (cleanUserId.isEmpty()) {
            return DataResult.Error(ScreenError(code = "placement_user_invalid", retryable = false))
        }
        return executePlacementRequest(
            serverId = serverId,
            machineId = machineId,
            priority = DataRequestPriority.Foreground,
            method = "PUT",
            subPath = "/users/$cleanUserId",
            bodyText = null,
        )
    }

    override suspend fun removeUser(
        serverId: ServerId,
        machineId: String,
        userId: String,
    ): DataResult<ComputerPlacement> {
        val cleanUserId = userId.trim()
        if (cleanUserId.isEmpty()) {
            return DataResult.Error(ScreenError(code = "placement_user_invalid", retryable = false))
        }
        return executePlacementRequest(
            serverId = serverId,
            machineId = machineId,
            priority = DataRequestPriority.Foreground,
            method = "DELETE",
            subPath = "/users/$cleanUserId",
            bodyText = null,
        )
    }

    private suspend fun executePlacementRequest(
        serverId: ServerId,
        machineId: String,
        priority: DataRequestPriority,
        method: String,
        subPath: String,
        bodyText: String?,
    ): DataResult<ComputerPlacement> {
        val cleanServerId = serverId.value.trim()
        val cleanMachineId = machineId.trim()
        if (cleanServerId.isEmpty() || cleanMachineId.isEmpty()) {
            return DataResult.Error(ScreenError(code = "computer_placement_unavailable", retryable = false))
        }
        val response =
            runCatchingPreservingCancellation {
                networkClient.request(
                    priority = priority,
                    path = "servers/$cleanServerId/machines/$cleanMachineId/placement$subPath",
                    method = method,
                    serverIdOverride = ServerId(cleanServerId),
                    bodyText = bodyText,
                )
            }.getOrElse {
                return DataResult.Error(ScreenError(code = "computer_placement_network", retryable = true))
            }
        if (!response.isSuccessful) {
            val envelope = response.parseHttpErrorEnvelope()
            val httpStatus = response.code.takeIf { it > 0 }
            val serverMessage = if (response.code >= 500) null else envelope?.serverMessage
            val serverCode = envelope?.serverCode
            return DataResult.Error(
                ScreenError(
                    code = serverCode ?: "computer_placement_http_${response.code}",
                    retryable = response.code >= 500 || response.code == 429 || response.code <= 0,
                    serverMessage = serverMessage,
                    serverCode = serverCode,
                    traceId = response.traceId,
                    httpStatus = httpStatus,
                )
            )
        }
        val placement =
            parseComputerPlacement(response.bodyText)
                ?: return DataResult.Error(
                    ScreenError(
                        code = "computer_placement_contract_mismatch",
                        retryable = false,
                        traceId = response.traceId,
                        httpStatus = response.code.takeIf { it > 0 },
                    )
                )
        return DataResult.Content(placement)
    }
}
