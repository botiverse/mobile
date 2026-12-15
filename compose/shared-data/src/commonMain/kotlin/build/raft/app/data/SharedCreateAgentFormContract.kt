package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.ResolvedRuntimeRaftCapabilities
import build.raft.app.RuntimeCapabilitySource
import build.raft.app.model.BrandIcon
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

@RaftCoreInternalApi const val CREATE_AGENT_BUILTIN_RUNTIME_ID = "builtin"

/** The cloud agents' provider: an API value only, copy says "cloud agent" (slock cloudAgentWording). */
@RaftCoreInternalApi const val CREATE_AGENT_HOSTED_PROVIDER = "antiproton"

@RaftCoreInternalApi data class HostedRuntimeModelOption(
    val id: String,
    val label: String,
    val icon: BrandIcon? = null
)

/** Web `HostedRuntimeModelsView`. */
@RaftCoreInternalApi data class HostedRuntimeModels(
    val models: List<HostedRuntimeModelOption>,
    val defaultLabel: String?,
    val defaultModel: String? = null,
    /** An administrator decides the model: a create must not name one. */
    val locked: Boolean = false,
    /** Whether this server may pick a model (`antiproton_model_picker`). */
    val picker: Boolean = true
)

/**
 * Web shared `HostedAgentModelView` (`GET /agents/:id/hosted-runtime/model`): the models the
 * provider offers and what a cloud agent's next turn runs on. [source] is `default` (nothing
 * picked), `chosen` or `admin`; [picker] false = Raft decides and no Model row is shown.
 */
@RaftCoreInternalApi data class HostedAgentModelView(
    val models: List<HostedRuntimeModelOption>,
    val defaultLabel: String?,
    val model: String?,
    val label: String?,
    val source: String?,
    val locked: Boolean = false,
    val picker: Boolean? = null,
    /** Server-served brand icon for the active hosted model (`#oar-raft:#136`), if provided. */
    val icon: BrandIcon? = null
)

@RaftCoreInternalApi data class SharedCreateAgentRuntimeCatalog(
    val machineId: String,
    val options: List<SharedCreateAgentRuntimeOption>
)

@RaftCoreInternalApi data class SharedCreateAgentRuntimeOption(
    val runtimeId: String,
    val capabilityStatus: String,
    val admissionStatus: String,
    val admissionReason: String?,
    val current: Boolean,
    val availableForNew: Boolean,
    val manageableForCurrentAgent: Boolean,
    val canSelectInThisContext: Boolean,
    /** The row carries the `runtimeFormV2` marker: the server has a v2 form for this runtime. */
    val runtimeFormV2: Boolean = false,
    /**
     * Resolved Raft capabilities for this runtime on this Computer and server (slock #16178),
     * returned when the request sends `X-Raft-Client-Capabilities: runtime-options-capabilities@1`;
     * null on older servers (pickers fall back to the bundled table).
     */
    val raftCapabilities: ResolvedRuntimeRaftCapabilities? = null,
    /** Server-served runtime brand icon (`#oar-raft:#136`); null on older servers or unrecognized runtimes. */
    val icon: BrandIcon? = null
) {
    val selectable: Boolean
        get() =
            canSelectInThisContext &&
                capabilityStatus == "available" &&
                admissionStatus == "available_for_new" &&
                admissionReason == null &&
                availableForNew &&
                !current
}

/**
 * Lenient decode of `option.raftCapabilities` (`/runtime-options`, slock #16178) and
 * `entry.raftCapabilities` (`GET /api/servers/:id/runtimes`, catalogVersion >= 2).
 *
 * Requires strict JSON booleans for the 3 picker flags (`midTurnSteering`, `subagents`,
 * `compactionReported`). Ignores `internal` and unknown keys. A malformed value returns null
 * (falling back to the bundled table) instead of failing the enclosing runtime row.
 */
@RaftCoreInternalApi fun decodeResolvedRuntimeRaftCapabilities(element: JsonElement?): ResolvedRuntimeRaftCapabilities? {
    val obj = element as? JsonObject ?: return null
    fun strictBoolean(key: String): Boolean? =
        (obj[key] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull
    val midTurnSteering = strictBoolean("midTurnSteering") ?: return null
    val subagents = strictBoolean("subagents") ?: return null
    val compactionReported = strictBoolean("compactionReported") ?: return null
    val rawSource = (obj["source"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
    val source =
        when (rawSource) {
            "machine" -> RuntimeCapabilitySource.Machine
            "default" -> RuntimeCapabilitySource.Default
            else -> RuntimeCapabilitySource.Unknown
        }
    return ResolvedRuntimeRaftCapabilities(
        midTurnSteering = midTurnSteering,
        subagents = subagents,
        compactionReported = compactionReported,
        source = source
    )
}

/**
 * `GET agents/:id/runtime-options`: the runtimes an existing agent may switch to on this server, as
 * the server decides them (a deprecated runtime it offers again included). [machineId] is null
 * when the agent has no computer here.
 */
@RaftCoreInternalApi data class ExistingAgentRuntimeOptions(
    val agentId: String,
    val machineId: String?,
    val options: List<SharedCreateAgentRuntimeOption>
) {
    /**
     * The row of the agent's current runtime: `current` AND the same [runtimeId]. Rows read before a
     * switch still mark the old runtime current, so a `current` row for another runtime says nothing
     * about this one (web AgentProfileInfo, botiverse/slock #14584).
     */
    fun currentRow(runtimeId: String): SharedCreateAgentRuntimeOption? =
        runtimeId.trim().takeIf { it.isNotBlank() }?.let { id -> options.firstOrNull { it.current && it.runtimeId == id } }
}

/** The server deprecated this runtime here (`admissionReason: "deprecated"`; a runtime it offers again is not). */
@RaftCoreInternalApi val SharedCreateAgentRuntimeOption.deprecatedHere: Boolean
    get() = admissionReason == "deprecated"

/**
 * Whether an agent's [runtimeId] is deprecated on this server, for its "(deprecated)" label and the
 * profile's warning banner (web AgentProfileInfo `currentRuntimeDeprecated`, botiverse/slock #14584):
 * the agent's own row ([ExistingAgentRuntimeOptions.currentRow], matched on the runtime id) says it;
 * without that row (not loaded, refused, or read before a switch) the server catalog ([catalogDeprecated]:
 * the server's answer, its cache, or the bundled table only when neither answers).
 */
@RaftCoreInternalApi fun runtimeDeprecatedForAgent(
    runtimeId: String,
    rows: ExistingAgentRuntimeOptions?,
    /** The agent's server, whose catalog answers without the row (never another server's). */
    serverId: String?,
    catalogDeprecated: (String) -> Boolean = { runtimeCatalogIsDeprecated(it, serverId) }
): Boolean = rows?.currentRow(runtimeId)?.deprecatedHere ?: catalogDeprecated(runtimeId)

/** Whether the server has a runtime form v2 for a runtime, from the runtime-options rows. */
@RaftCoreInternalApi enum class RuntimeFormV2Availability {
    /**
     * No runtime-options answer (not loaded yet, or the request failed), or an answer with no marked
     * row at all: let the form load decide.
     */
    Unknown,
    Available,
    /** Other rows carry the marker but this one is missing or unmarked: there is no form to load. */
    Unavailable
}

/**
 * Web parity (slock #11812): a runtime whose row has no v2 marker shows "unavailable", no form.
 *
 * The server (slock runtimeAdmissionService) only marks rows when the request carries
 * `X-Raft-Runtime-Form-V2: 1`. A catalog where no row carries the marker at all is therefore
 * not proof that no runtime has a form (an older server, or a proxy that dropped the header):
 * it is [RuntimeFormV2Availability.Unknown], as when the catalog fails to load, and the form
 * load decides. Only a catalog that marks some rows makes an unmarked or missing row Unavailable.
 */
@RaftCoreInternalApi fun SharedCreateAgentRuntimeCatalog?.runtimeFormV2Availability(runtimeId: String): RuntimeFormV2Availability {
    val catalog = this ?: return RuntimeFormV2Availability.Unknown
    if (catalog.options.none { it.runtimeFormV2 }) return RuntimeFormV2Availability.Unknown
    val row = catalog.options.firstOrNull { it.runtimeId == runtimeId.trim() }
    return if (row?.runtimeFormV2 == true) RuntimeFormV2Availability.Available else RuntimeFormV2Availability.Unavailable
}

/**
 * [runtimeFormV2Availability] for an agent's own (saved) runtime, from the new-agent runtime-options
 * rows. The server marks a row only when the runtime has a v2 form AND is available for new use (or
 * is the current runtime), so an unmarked row is proof of "no v2 form" only when it is available for
 * new use or current. A missing row, or one only grandfathered for existing agents, is Unknown: the
 * agent's edit form load decides.
 */
@RaftCoreInternalApi fun SharedCreateAgentRuntimeCatalog?.currentRuntimeFormV2Availability(runtimeId: String): RuntimeFormV2Availability {
    val availability = runtimeFormV2Availability(runtimeId)
    if (availability != RuntimeFormV2Availability.Unavailable) return availability
    val row = this?.options?.firstOrNull { it.runtimeId == runtimeId.trim() }
    return if (row != null && (row.availableForNew || row.current)) {
        RuntimeFormV2Availability.Unavailable
    } else {
        RuntimeFormV2Availability.Unknown
    }
}
