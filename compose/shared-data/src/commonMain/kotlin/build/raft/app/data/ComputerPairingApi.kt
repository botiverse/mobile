package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Add Computer's pairing, the window's side (botiverse/slock b6d12b319, #15622; contract
 * `docs/contracts/computer-pairing.md`, routes `packages/server/src/routes/computerPairings.ts`).
 * Every route needs the person's own full sign-in; every route but create answers only the sign-in
 * that created the pairing (a uniform `404 computer_pairing_not_found` to anyone else). The raw
 * pairing id goes in POST bodies only, never in an address, a log or a trace.
 *
 *     POST /api/servers/:id/computer-pairings {channel: "main"|"alpha"}
 *       → 201 {pairingId, pairingRef, serverId, expiresAt}
 *       409 computer_pairing_unavailable (the channel's Computer predates --pair) ·
 *       403 computer_pairing_not_allowed · 429 computer_pairing_limit
 *     POST /api/computer-pairings/renew {pairingId} → {expiresAt}
 *       409 computer_pairing_ended | computer_pairing_conflict
 *     POST /api/computer-pairings/cancel {pairingId} → {ok}
 *     POST /api/computer-pairings/status {pairingId}
 *       → {pairingRef, serverId, state, expiresAt, request?, machine?}
 *       request (only while `requested`): describe's fields and its approvalTicket, grant
 *         {kind, machineName, hostname, os} (no servers: the pairing's server is the pick);
 *       machine {id, name} (only while `already_attached`, absent when that machine is gone)
 *     POST /api/computer-pairings/approve {pairingId, approve, approvalTicket?}
 *       → the device approve's answer and refusals (second_factor_step_up_required, …);
 *       409 computer_pairing_ended | computer_pairing_conflict | computer_pairing_unavailable
 */
@RaftCoreInternalApi const val COMPUTER_PAIRING_RENEW_PATH = "computer-pairings/renew"
@RaftCoreInternalApi const val COMPUTER_PAIRING_CANCEL_PATH = "computer-pairings/cancel"
@RaftCoreInternalApi const val COMPUTER_PAIRING_STATUS_PATH = "computer-pairings/status"
@RaftCoreInternalApi const val COMPUTER_PAIRING_APPROVE_PATH = "computer-pairings/approve"

@RaftCoreInternalApi fun computerPairingCreatePath(serverId: String): String = "servers/$serverId/computer-pairings"

/** Refusal codes the window acts on (slock shared `REFUSAL_CODES`). */
@RaftCoreInternalApi const val COMPUTER_PAIRING_CONFLICT = "computer_pairing_conflict"
@RaftCoreInternalApi const val COMPUTER_PAIRING_ENDED = "computer_pairing_ended"
@RaftCoreInternalApi const val COMPUTER_PAIRING_NOT_FOUND = "computer_pairing_not_found"
@RaftCoreInternalApi const val COMPUTER_PAIRING_CODE_PREFIX = "computer_pairing_"

/** The Hands channel an unpinned install command for [deploymentEnv] installs from (web `computerInstallChannel`). */
@RaftCoreInternalApi fun computerPairingInstallChannel(deploymentEnv: String?): String = if (deploymentEnv == "staging") "alpha" else "main"

/** A pairing the window holds: [pairingId] for the command (returned once), [pairingRef] to match events by. */
data class ComputerPairing(val pairingId: String, val pairingRef: String) {
    // Never print the id (contract: only its hash's first characters may appear anywhere).
    override fun toString(): String = "ComputerPairing(pairingRef=$pairingRef)"
}

/** The pairing's lifecycle state (contract "Lifecycle"); [Unknown] for one this app doesn't know. */
enum class ComputerPairingPhase(val wireName: String) {
    Waiting("waiting"),
    Requested("requested"),
    Conflict("conflict"),
    Voided("voided"),
    Expired("expired"),
    Approved("approved"),
    Denied("denied"),
    AlreadyAttached("already_attached"),
    Unknown(""),
}

/** The machine already attached to the pairing's server that ran the command (#171); [name] null when it has none (web's unnamed text). */
data class ComputerPairingMachine(val id: String, val name: String? = null)

/**
 * What status answers. [request]: the linked request as describe shows it (its grant without
 * servers), only while [ComputerPairingPhase.Requested]; [machine] only while already attached.
 */
data class ComputerPairingStatus(
    val pairingRef: String,
    val phase: ComputerPairingPhase,
    val request: DeviceLoginRequest? = null,
    val machine: ComputerPairingMachine? = null,
)

private val computerPairingJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

@Serializable
@RaftCoreInternalApi data class ComputerPairingCreateBody(val channel: String)

@Serializable
@RaftCoreInternalApi data class ComputerPairingIdBody(val pairingId: String)

@Serializable
@RaftCoreInternalApi data class ComputerPairingApproveBody(val pairingId: String, val approve: Boolean, val approvalTicket: String? = null)

@Serializable
private data class ComputerPairingCreatedDto(val pairingId: String? = null, val pairingRef: String? = null)

@RaftCoreInternalApi fun buildComputerPairingCreateBody(channel: String): String =
    computerPairingJson.encodeToString(ComputerPairingCreateBody.serializer(), ComputerPairingCreateBody(channel))

@RaftCoreInternalApi fun buildComputerPairingIdBody(pairingId: String): String =
    computerPairingJson.encodeToString(ComputerPairingIdBody.serializer(), ComputerPairingIdBody(pairingId))

/** Approve with the request's ticket, or deny with neither (web `resolve` for a paired request). */
@RaftCoreInternalApi fun buildComputerPairingApproveBody(pairingId: String, approve: Boolean, approvalTicket: String?): String =
    computerPairingJson.encodeToString(
        ComputerPairingApproveBody.serializer(),
        ComputerPairingApproveBody(pairingId, approve, approvalTicket.takeIf { approve }),
    )

/** create's 201; null when it is not that shape. */
@RaftCoreInternalApi fun parseComputerPairingCreated(bodyText: String?): ComputerPairing? {
    val body = bodyText?.takeIf { it.isNotBlank() } ?: return null
    val wire = runCatching { computerPairingJson.decodeFromString(ComputerPairingCreatedDto.serializer(), body) }.getOrNull() ?: return null
    val id = wire.pairingId?.takeIf { it.isNotBlank() } ?: return null
    val ref = wire.pairingRef?.takeIf { it.isNotBlank() } ?: return null
    return ComputerPairing(id, ref)
}

/** status's 200; null when it is not that shape (no pairingRef or no state). */
@RaftCoreInternalApi fun parseComputerPairingStatus(bodyText: String?): ComputerPairingStatus? {
    val body = bodyText?.takeIf { it.isNotBlank() } ?: return null
    val root = runCatching { computerPairingJson.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
    val ref = root.string("pairingRef")?.takeIf { it.isNotBlank() } ?: return null
    val state = root.string("state")?.takeIf { it.isNotBlank() } ?: return null
    val phase = ComputerPairingPhase.entries.firstOrNull { it.wireName == state } ?: ComputerPairingPhase.Unknown
    // describe's shape: the same parser, so the confirm screen reads it the same way.
    val request = (root["request"] as? JsonObject)?.let { parseSharedDeviceLoginRequest(it.toString()) }
    val machine =
        (root["machine"] as? JsonObject)?.let { wire ->
            val id = wire.string("id")?.takeIf { it.isNotBlank() } ?: return@let null
            ComputerPairingMachine(id, wire.string("name")?.trim()?.takeIf { it.isNotBlank() })
        }
    return ComputerPairingStatus(ref, phase, request, machine)
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

/** The pairing routes through the shared network client (user-blocking: Foreground). */
class ComputerPairingRepository(private val networkClient: RaftNetworkClient) {
    suspend fun create(serverId: String, channel: String): DataResult<ComputerPairing> =
        networkClient.sendDeviceLoginCall(computerPairingCreatePath(serverId), buildComputerPairingCreateBody(channel)) { response ->
            parseComputerPairingCreated(response.bodyText)?.let { DataResult.Content(it) }
                ?: DataResult.Error(ScreenError("computer_pairing_create_contract_mismatch", retryable = false, traceId = response.traceId))
        }

    suspend fun renew(pairingId: String): DataResult<Unit> =
        networkClient.sendDeviceLoginCall(COMPUTER_PAIRING_RENEW_PATH, buildComputerPairingIdBody(pairingId)) { DataResult.Content(Unit) }

    suspend fun cancel(pairingId: String): DataResult<Unit> =
        networkClient.sendDeviceLoginCall(COMPUTER_PAIRING_CANCEL_PATH, buildComputerPairingIdBody(pairingId)) { DataResult.Content(Unit) }

    suspend fun status(pairingId: String): DataResult<ComputerPairingStatus> =
        networkClient.sendDeviceLoginCall(COMPUTER_PAIRING_STATUS_PATH, buildComputerPairingIdBody(pairingId)) { response ->
            parseComputerPairingStatus(response.bodyText)?.let { DataResult.Content(it) }
                ?: DataResult.Error(ScreenError("computer_pairing_status_contract_mismatch", retryable = false, traceId = response.traceId))
        }

    /** Approve (or deny) the request the server linked to the pairing, for the pairing's server. */
    suspend fun resolve(pairingId: String, approve: Boolean, approvalTicket: String?): DataResult<Unit> =
        networkClient.sendDeviceLoginCall(COMPUTER_PAIRING_APPROVE_PATH, buildComputerPairingApproveBody(pairingId, approve, approvalTicket)) {
            DataResult.Content(Unit)
        }
}
