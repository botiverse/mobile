package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/**
 * Per-agent agent-to-agent DM send/receive overrides (`agent_dm_policy_v0`, #raft-architecture:#102).
 *
 * Server contract (botiverse/slock `bdc6574ed`):
 *  - `GET /api/agents/:id/dm-policy` and `PATCH /api/agents/:id/dm-policy`
 *    (`packages/server/src/routes/agents.ts:4209` / `:4232`) answer
 *    `AgentDmPolicySettings` (`packages/shared/src/index.ts:8324`):
 *    `{ sendOverride: boolean | null, receiveOverride: boolean | null, serverSendDefault,
 *    serverReceiveDefault, effectiveSend, effectiveReceive, canManage }`.
 *  - PATCH body `{ sendOverride?: boolean | null, receiveOverride?: boolean | null }`: a field
 *    that is absent stays as it is, `null` puts the agent back on the server default.
 *  - 404 when the flag is off for the server, the agent is gone or not in this server; 403
 *    `insufficient_role` when the caller is not the agent's creator or a server owner/admin.
 *    Both hide the controls quietly, as the web's `isAgentDmPolicyUnavailableError` does.
 */
@Serializable
internal data class AgentDmPolicySettingsWireDto(
    val sendOverride: Boolean? = null,
    val receiveOverride: Boolean? = null,
    val serverSendDefault: Boolean,
    val serverReceiveDefault: Boolean,
    val effectiveSend: Boolean,
    val effectiveReceive: Boolean,
    val canManage: Boolean,
) {
    fun toSettings(): AgentDmPolicySettings =
        AgentDmPolicySettings(
            sendOverride = sendOverride,
            receiveOverride = receiveOverride,
            serverSendDefault = serverSendDefault,
            serverReceiveDefault = serverReceiveDefault,
            effectiveSend = effectiveSend,
            effectiveReceive = effectiveReceive,
            canManage = canManage,
        )
}

@RaftCoreInternalApi data class AgentDmPolicySettings(
    val sendOverride: Boolean?,
    val receiveOverride: Boolean?,
    val serverSendDefault: Boolean,
    val serverReceiveDefault: Boolean,
    val effectiveSend: Boolean,
    val effectiveReceive: Boolean,
    val canManage: Boolean,
)

/** Which half of the policy a choice sets. */
@RaftCoreInternalApi enum class AgentDmPolicyDirection(val wireField: String) {
    Send("sendOverride"),
    Receive("receiveOverride"),
}

/** The three choices of a Can send / Can receive select (web `AgentDmPolicyChoice`). */
@RaftCoreInternalApi enum class AgentDmPolicyChoice(val wireOverride: Boolean?) {
    Default(null),
    On(true),
    Off(false);

    companion object {
        /** Web `agentDmOverrideToChoice`. */
        fun fromOverride(value: Boolean?): AgentDmPolicyChoice =
            when (value) {
                true -> On
                false -> Off
                null -> Default
            }
    }
}

@RaftCoreInternalApi fun AgentDmPolicySettings.choice(direction: AgentDmPolicyDirection): AgentDmPolicyChoice =
    AgentDmPolicyChoice.fromOverride(
        when (direction) {
            AgentDmPolicyDirection.Send -> sendOverride
            AgentDmPolicyDirection.Receive -> receiveOverride
        }
    )

@RaftCoreInternalApi fun AgentDmPolicySettings.serverDefault(direction: AgentDmPolicyDirection): Boolean =
    when (direction) {
        AgentDmPolicyDirection.Send -> serverSendDefault
        AgentDmPolicyDirection.Receive -> serverReceiveDefault
    }

/** What a load or a change of the policy came back with. */
@RaftCoreInternalApi sealed interface AgentDmPolicyResult {
    data class Ready(val settings: AgentDmPolicySettings) : AgentDmPolicyResult

    /** 403 or 404: not offered for this agent or this viewer. The controls hide without an error. */
    data object Unavailable : AgentDmPolicyResult

    data class Failed(val error: ScreenError) : AgentDmPolicyResult
}

/**
 * `PATCH /agents/:id/dm-policy` body for one changed select: only that field, `null` for
 * Default (web `updateAgentDmPolicy(agentId, { sendOverride: agentDmChoiceToOverride(next) })`).
 */
@RaftCoreInternalApi fun buildAgentDmPolicyPatchBody(
    direction: AgentDmPolicyDirection,
    choice: AgentDmPolicyChoice,
): String =
    buildJsonObject {
        put(direction.wireField, JsonPrimitive(choice.wireOverride))
    }.toString()
