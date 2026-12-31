package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.reportUnknownTypeDropped
import build.raft.app.model.isExternalAgent
import build.raft.app.model.AgentCredentialHoldReason
import build.raft.app.model.AgentDeliveryHold
import build.raft.app.model.AgentLiveWait
import build.raft.app.model.AgentToolStuck
import build.raft.app.model.AgentSpawnFailure
import build.raft.app.model.AgentWakeCrashLoop
import build.raft.app.model.MemberId
import build.raft.app.model.RUNTIME_CONFIG_VERSION
import build.raft.app.model.ServerId
import build.raft.app.model.decodeBrandIcon
import build.raft.app.data.realtime.CredentialHoldDto
import build.raft.app.data.realtime.ToolStuckDto
import build.raft.app.data.realtime.toAgentCredentialHold
import build.raft.app.data.realtime.SpawnFailureDto
import build.raft.app.data.realtime.WakeCrashLoopDto
import build.raft.app.data.realtime.toAgentSpawnFailure
import build.raft.app.data.realtime.toAgentToolStuck
import build.raft.app.data.realtime.toAgentWakeCrashLoop
import build.raft.app.data.runtimeform.v2.RuntimeFormV2SubmitBody
import build.raft.app.data.runtimeform.v2.runtimeFormV2ServerError
import build.raft.app.data.runtimeform.v2.withRuntimeFormV2
import build.raft.app.model.RuntimeProviderConfig
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

private val agentsApiJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
}

/**
 * Typed Agents boundary.
 *
 * Server contracts:
 *  - `packages/server/src/services/agentService.ts` (Agent record shape, with
 *    canonical `name` + nullable `displayName`).
 *  - `packages/server/src/routes/agents.ts` (per-endpoint payload shapes).
 *
 * Field names are exact, camelCase, matching the server payload. No snake_case
 * fallbacks, no speculative aliases.
 */
/**
 * Workspace disposition when archiving an agent (web `AgentArchiveWorkspaceChoice`
 * in `packages/shared/src/agentArchive.ts` — "keep" | "delete"). `Keep` is the
 * server default and matches what mobile delete always did.
 */
enum class AgentArchiveWorkspaceChoice(val wireValue: String) {
    Keep("keep"),
    Delete("delete");

    /**
     * `DELETE /agents/:id` request body, e.g. `{"workspace":"delete"}`. Web sends
     * the field for every archive (default "keep"), so serializing always is the
     * contract, not an optimization.
     */
    fun toRequestBody(): String = "{\"workspace\":\"$wireValue\"}"
}

// task #517 — post-archive state, mirroring `AgentArchiveView` in
// `packages/shared/src/agentArchive.ts`. Field names are the wire names;
// unknown `workspaceState` values collapse to `Unknown` rather than failing.

/** Where the archived agent's workspace still exists (`workspaceState`). */
@RaftCoreInternalApi enum class AgentArchiveWorkspaceState(val wireValue: String) {
    OnComputer("on_computer"),
    Deleted("deleted"),
    Unknown("unknown");

    companion object {
        fun fromWire(raw: String?): AgentArchiveWorkspaceState =
            entries.firstOrNull { it.wireValue == raw } ?: Unknown
    }
}

/** Workspace operation queued/running on the Computer (`pendingOp`). */
@RaftCoreInternalApi enum class AgentArchivePendingOp {
    Delete;

    companion object {
        // Any non-null wire value is a pending workspace op; today only
        // "delete" exists, so unrecognized values still read as pending.
        fun fromWire(raw: String?): AgentArchivePendingOp? = raw?.let { Delete }
    }
}

@RaftCoreInternalApi data class RaftAgentArchive(
    val agentId: String,
    val archivedAt: String?,
    val archivedByUserId: String?,
    val machineId: String?,
    val machineName: String?,
    val workspaceState: AgentArchiveWorkspaceState,
    val pendingOp: AgentArchivePendingOp?,
    val waitingForComputer: Boolean,
    val lastErrorCode: String?,
    val lastErrorAt: String?
)

@Serializable
@RaftCoreInternalApi data class AgentArchiveEnvelopeDto(
    val archive: AgentArchiveWireDto? = null
)

@Serializable
@RaftCoreInternalApi data class AgentArchiveWireDto(
    val agentId: String? = null,
    val archivedAt: String? = null,
    val archivedByUserId: String? = null,
    val machineId: String? = null,
    val machineName: String? = null,
    val workspaceState: String? = null,
    val pendingOp: String? = null,
    val waitingForComputer: Boolean = false,
    val lastErrorCode: String? = null,
    val lastErrorAt: String? = null
) {
    fun toAgentArchive(): RaftAgentArchive? {
        val id = agentId?.takeIf { it.isNotBlank() } ?: return null
        return RaftAgentArchive(
            agentId = id,
            archivedAt = archivedAt?.takeIf { it.isNotBlank() },
            archivedByUserId = archivedByUserId?.takeIf { it.isNotBlank() },
            machineId = machineId?.takeIf { it.isNotBlank() },
            machineName = machineName?.takeIf { it.isNotBlank() },
            workspaceState = AgentArchiveWorkspaceState.fromWire(workspaceState),
            pendingOp = AgentArchivePendingOp.fromWire(pendingOp),
            waitingForComputer = waitingForComputer,
            lastErrorCode = lastErrorCode?.takeIf { it.isNotBlank() },
            lastErrorAt = lastErrorAt?.takeIf { it.isNotBlank() }
        )
    }
}

@Serializable
@RaftCoreInternalApi data class AgentArchiveWorkspaceActionDto(
    val action: String = "delete"
)

@RaftCoreInternalApi interface RaftAgentsApi {
    suspend fun agents(): HomeNetworkResponse
    /** `GET /agents` scoped to [serverId] (default delegates to [agents] for fakes/single-server callers). */
    suspend fun agents(serverId: ServerId): HomeNetworkResponse = agents()
    suspend fun agent(agentId: MemberId): HomeNetworkResponse
    suspend fun createAgent(body: String): HomeNetworkResponse
    suspend fun updateAgent(agentId: MemberId, body: String): HomeNetworkResponse
    /** Runtime form v2 create: `POST /agents` with the advertised runtime form client capabilities. */
    suspend fun createAgentV2(body: String): HomeNetworkResponse = createAgent(body)
    suspend fun startAgent(agentId: MemberId): HomeNetworkResponse
    suspend fun stopAgent(agentId: MemberId): HomeNetworkResponse
    suspend fun resetAgent(agentId: MemberId, body: String): HomeNetworkResponse
    /**
     * `DELETE /agents/:id` — the server's "archive" endpoint (the former delete).
     * Body `{ workspace: "keep" | "delete" }` chooses what happens to the agent's
     * workspace on its Computer; web sends the field unconditionally
     * (`store/agentStore.ts` `deleteAgent`), so the client does the same.
     */
    suspend fun deleteAgent(agentId: MemberId, body: String): HomeNetworkResponse
    /**
     * task #517 (web `archiveApi.ts` parity): `GET /agents/:id/archive` —
     * returns `{ archive: AgentArchiveView | null }`. Defaulted like
     * `issueAgentCredential` so fakes that don't exercise archiving don't
     * need a stub.
     */
    suspend fun agentArchive(agentId: MemberId): HomeNetworkResponse = error("unused")
    /**
     * task #517: `POST /agents/:id/archive/workspace` body
     * `{"action":"delete"}` — queues the post-archive workspace delete and
     * returns the updated archive view.
     */
    suspend fun deleteAgentArchiveWorkspace(agentId: MemberId, body: String): HomeNetworkResponse =
        error("unused")
    suspend fun assignMachine(agentId: MemberId, body: String): HomeNetworkResponse
    suspend fun agentDirectMessages(agentId: MemberId): HomeNetworkResponse
    suspend fun agentActivityLog(agentId: MemberId, limit: Int = 50): HomeNetworkResponse
    suspend fun agentWorkspaceFiles(agentId: MemberId, dirPath: String? = null): HomeNetworkResponse
    suspend fun readAgentWorkspaceFile(agentId: MemberId, path: String): HomeNetworkResponse
    suspend fun agentSkills(agentId: MemberId): HomeNetworkResponse
    /** `GET /agents/:id/external-status` — external agents only (400 otherwise), permission-gated (403). */
    suspend fun agentExternalStatus(agentId: MemberId): HomeNetworkResponse
    /** `POST /agents/:id/external-agent-login/cancel` (slock #18647): no body; the answer is read as a cancel outcome. */
    suspend fun cancelExternalAgentLogin(agentId: MemberId): HomeNetworkResponse =
        error("cancelExternalAgentLogin is not implemented")
    /** `POST /agents/:id/hosted-runtime/retry`: provision a cloud agent again. */
    suspend fun retryHostedRuntime(agentId: MemberId, body: String): HomeNetworkResponse =
        error("retryHostedRuntime is not implemented")
    /** `GET /agents/:id/hosted-runtime/model`: what a cloud agent's next turn runs on (web `AgentHostedRuntimeModel`). */
    suspend fun agentHostedRuntimeModel(agentId: MemberId): HomeNetworkResponse =
        error("agentHostedRuntimeModel is not implemented")
    // #89 React parity: agent permissions (scope grants) per React
    // `AgentScopesPanel.tsx`. Mirrors `GET / PUT /api/agents/:id/scopes`.
    // `updateAgentScopes` body is `{ scopes: AgentGrantableScope[] }`;
    // `resetAgentScopes` sends `{ mode: "default" }` and returns the
    // server's updated `AgentScopeSet` (granted list empty + mode "default").
    suspend fun agentScopes(agentId: MemberId): HomeNetworkResponse
    suspend fun updateAgentScopes(agentId: MemberId, body: String): HomeNetworkResponse
    suspend fun resetAgentScopes(agentId: MemberId): HomeNetworkResponse
    suspend fun issueBootstrapToken(agentId: MemberId, body: String): HomeNetworkResponse
    /** External-agent login credential mint; unlike bootstrap tokens this is the user-facing login surface. */
    suspend fun issueAgentCredential(agentId: MemberId, body: String): HomeNetworkResponse = error("unused")
    /** `GET /agents/:id/credentials`: `{ agentId, credentials }` (web `useExternalAgentCredentials`). */
    suspend fun agentCredentials(agentId: MemberId): HomeNetworkResponse = error("unused")
    /** `DELETE /agents/:id/credentials/:credentialId`: 204 once revoked. */
    suspend fun revokeAgentCredential(agentId: MemberId, credentialId: String): HomeNetworkResponse = error("unused")
    /** `PUT /agents/:id/external-setup-method` body `{ method }` (botiverse/slock #14534). */
    suspend fun setExternalSetupMethod(agentId: MemberId, body: String): HomeNetworkResponse = error("unused")
    /** Runtime form protocol v2 for editing: `GET /agents/:id/runtime-form`, the create form plus `values`. */
    suspend fun agentRuntimeFormV2(agentId: MemberId): HomeNetworkResponse =
        error("agentRuntimeFormV2 is not implemented")
    /** `GET /api/servers/:serverId/agent-usage?from=YYYY-MM-DD&to=YYYY-MM-DD[&agents=<agentId>]`. */
    suspend fun agentUsage(serverId: ServerId, from: String, to: String, agentId: MemberId? = null): HomeNetworkResponse =
        error("agentUsage is not implemented")
    /** `GET /agents/:id/dm-policy` (`agent_dm_policy_v0`, [AgentDmPolicySettingsWireDto]). */
    suspend fun agentDmPolicy(agentId: MemberId): HomeNetworkResponse =
        error("agentDmPolicy is not implemented")
    /** `PATCH /agents/:id/dm-policy` body [buildAgentDmPolicyPatchBody]. */
    suspend fun updateAgentDmPolicy(agentId: MemberId, body: String): HomeNetworkResponse =
        error("updateAgentDmPolicy is not implemented")
}

@RaftCoreInternalApi class RaftAgentsNetworkApi(
    /** Also the step-up's client ([RaftAgentsApiClient.secondFactorStepUpRepository]): the same session. */
    @RaftCoreInternalApi val networkClient: RaftNetworkClient,
    private val runtimeFormLanguageTag: () -> String? = { runtimeFormRequestLanguageTag() }
) : RaftAgentsApi {
    override suspend fun agents(): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents"
        )

    override suspend fun agents(serverId: ServerId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents",
            serverIdOverride = serverId
        )

    override suspend fun agent(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents/${agentId.value}"
        )

    override suspend fun createAgent(body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents",
            method = "POST",
            bodyText = body
        )

    override suspend fun createAgentV2(body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents",
            method = "POST",
            bodyText = body,
            query = runtimeFormV2ClientCapabilityQuery()
        )

    override suspend fun updateAgent(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}",
            method = "PATCH",
            bodyText = body
        )

    override suspend fun startAgent(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/start",
            method = "POST"
        )

    override suspend fun stopAgent(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/stop",
            method = "POST"
        )

    override suspend fun resetAgent(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/reset",
            method = "POST",
            bodyText = body
        )

    override suspend fun deleteAgent(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}",
            method = "DELETE",
            bodyText = body
        )

    override suspend fun agentArchive(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/archive"
        )

    override suspend fun deleteAgentArchiveWorkspace(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/archive/workspace",
            method = "POST",
            bodyText = body
        )

    override suspend fun assignMachine(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/assign-machine",
            method = "POST",
            bodyText = body
        )

    override suspend fun agentDirectMessages(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents/${agentId.value}/agent-dms"
        )

    override suspend fun agentActivityLog(agentId: MemberId, limit: Int): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents/${agentId.value}/activity-log",
            query = listOf("limit" to limit.toString())
        )

    override suspend fun agentWorkspaceFiles(agentId: MemberId, dirPath: String?): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents/${agentId.value}/workspace-files",
            query = listOfNotNull(dirPath?.let { "dirPath" to it })
        )

    override suspend fun readAgentWorkspaceFile(agentId: MemberId, path: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents/${agentId.value}/workspace-files/read",
            query = listOf("path" to path)
        )

    override suspend fun agentRuntimeFormV2(agentId: MemberId): HomeNetworkResponse =
        networkClient.requestWithHeaders(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/runtime-form",
            headers = runtimeFormLanguageHeaders(runtimeFormLanguageTag()),
            query = runtimeFormV2ClientCapabilityQuery()
        )

    override suspend fun agentSkills(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents/${agentId.value}/skills"
        )

    override suspend fun retryHostedRuntime(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/hosted-runtime/retry",
            method = "POST",
            bodyText = body
        )

    override suspend fun agentHostedRuntimeModel(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents/${agentId.value}/hosted-runtime/model"
        )

    override suspend fun agentExternalStatus(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents/${agentId.value}/external-status"
        )

    override suspend fun cancelExternalAgentLogin(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/external-agent-login/cancel",
            method = "POST"
        )

    // #89 React parity: agent scope grants endpoints.
    override suspend fun agentScopes(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/scopes"
        )

    override suspend fun updateAgentScopes(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/scopes",
            method = "PUT",
            bodyText = body
        )

    override suspend fun resetAgentScopes(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/scopes",
            method = "PUT",
            bodyText = """{"mode":"default"}"""
        )

    override suspend fun issueBootstrapToken(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/bootstrap-tokens",
            method = "POST",
            bodyText = body
        )

    override suspend fun issueAgentCredential(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/credentials",
            method = "POST",
            bodyText = body
        )

    override suspend fun agentCredentials(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents/${agentId.value}/credentials"
        )

    override suspend fun revokeAgentCredential(agentId: MemberId, credentialId: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/credentials/$credentialId",
            method = "DELETE"
        )

    override suspend fun setExternalSetupMethod(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/external-setup-method",
            method = "PUT",
            bodyText = body
        )

    override suspend fun agentUsage(serverId: ServerId, from: String, to: String, agentId: MemberId?): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "servers/${serverId.value}/agent-usage",
            query = buildList {
                add("from" to from)
                add("to" to to)
                agentId?.value?.trim()?.takeIf { it.isNotEmpty() }?.let { add("agents" to it) }
            },
            serverIdOverride = serverId,
        )

    override suspend fun agentDmPolicy(agentId: MemberId): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Visible,
            path = "agents/${agentId.value}/dm-policy"
        )

    override suspend fun updateAgentDmPolicy(agentId: MemberId, body: String): HomeNetworkResponse =
        networkClient.request(
            priority = DataRequestPriority.Foreground,
            path = "agents/${agentId.value}/dm-policy",
            method = "PATCH",
            bodyText = body
        )
}

@RaftCoreInternalApi class RaftAgentsApiClient(
    private val transport: RaftAgentsApi,
    private val diagnosticsLogger: (String) -> Unit = {}
) {
    suspend fun agents(): DataResult<AgentsPage> =
        transport.agents().mapAgentsBody(
            "agents_list_contract_mismatch",
            ListSerializer(AgentWireDto.serializer()),
            diagnosticsLogger = diagnosticsLogger
        ) { wire -> AgentsPage(agents = wire.mapNotNull { it.toSummary() }) }

    suspend fun agents(serverId: ServerId): DataResult<AgentsPage> =
        transport.agents(serverId).mapAgentsBody(
            "agents_list_contract_mismatch",
            ListSerializer(AgentWireDto.serializer()),
            diagnosticsLogger = diagnosticsLogger
        ) { wire -> AgentsPage(agents = wire.mapNotNull { it.toSummary() }) }

    suspend fun agent(agentId: MemberId): DataResult<AgentSummary> =
        transport.agent(agentId).mapAgentsBody(
            "agent_detail_contract_mismatch",
            AgentWireDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { it.toSummary() }

    /** Public/profile-only projection; intentionally does not load private agent satellites. */
    suspend fun publicAgentDetail(agentId: MemberId): DataResult<AgentDetailSnapshot> =
        agent(agentId).map { summary ->
            AgentDetailSnapshot(
                agentId = agentId,
                summary = summary.toAgentDetailSummary(),
                directMessages = emptyList(),
                reminders = emptyList(),
                activity = emptyList(),
                privateSectionsOmitted = true,
            )
        }

    suspend fun createAgent(body: String): DataResult<AgentSummary> =
        transport.createAgent(body).mapAgentsBody(
            "agent_create_contract_mismatch",
            AgentWireDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { it.toSummary() }

    suspend fun createAgentV2(body: String): DataResult<AgentSummary> =
        transport.createAgentV2(body).mapAgentsBody(
            "agent_create_contract_mismatch",
            AgentWireDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { it.toSummary() }

    suspend fun updateAgent(agentId: MemberId, body: String): DataResult<AgentSummary> =
        transport.updateAgent(agentId, body).mapAgentsBody(
            "agent_update_contract_mismatch",
            AgentWireDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { it.toSummary() }

    /**
     * `POST agents/:id/start`. A refusal keeps the server's machine `code` as
     * [ScreenError.serverCode] (409 `machine_unassigned` / `computer_access_revoked` /
     * `machine_offline`), so a caller can say why; [ScreenError.code] stays the generic mapping.
     * On `409 machine_offline` with `startPending: true` (slock #20235), carries
     * [AGENT_START_PENDING_SERVER_FIELD] in [ScreenError.serverFields] so callers treat it as
     * a remembered Start while the Cloud Computer wakes instead of an error.
     */
    suspend fun startAgent(agentId: MemberId): DataResult<AgentCommandResult> {
        val response = transport.startAgent(agentId)
        val mapped = response.mapAgentsCommand("agent_start_contract_mismatch", diagnosticsLogger)
        val serverCode = response.serverErrorCodeOrNull()
        val startPending =
            response.code == 409 &&
                serverCode?.trim()?.lowercase() == AGENT_SKILLS_MACHINE_OFFLINE_ERROR_CODE &&
                response.serverStartPending()
        return if (mapped is DataResult.Error && (serverCode != null || startPending)) {
            val nextFields =
                if (startPending) {
                    mapped.error.serverFields + (AGENT_START_PENDING_SERVER_FIELD to "true")
                } else {
                    mapped.error.serverFields
                }
            DataResult.Error(
                mapped.error.copy(
                    serverCode = serverCode ?: mapped.error.serverCode,
                    serverFields = nextFields,
                )
            )
        } else {
            mapped
        }
    }

    suspend fun stopAgent(agentId: MemberId): DataResult<AgentCommandResult> {
        val response = transport.stopAgent(agentId)
        val mapped = response.mapAgentsCommand("agent_stop_contract_mismatch", diagnosticsLogger)
        val serverCode = response.serverErrorCodeOrNull()
        return if (mapped is DataResult.Error && serverCode != null) {
            DataResult.Error(mapped.error.copy(serverCode = serverCode))
        } else {
            mapped
        }
    }

    suspend fun resetAgent(agentId: MemberId, body: String): DataResult<AgentCommandResult> =
        transport.resetAgent(agentId, body).mapAgentsCommand("agent_reset_contract_mismatch", diagnosticsLogger)

    suspend fun deleteAgent(agentId: MemberId, body: String): DataResult<AgentCommandResult> {
        val response = transport.deleteAgent(agentId, body)
        val mapped = response.mapAgentsCommand("agent_delete_contract_mismatch", diagnosticsLogger)
        val serverCode = response.serverErrorCodeOrNull()
        return if (mapped is DataResult.Error && serverCode != null) {
            DataResult.Error(mapped.error.copy(serverCode = serverCode))
        } else {
            mapped
        }
    }

    /**
     * task #517 (web `fetchAgentArchive` parity): `GET /agents/:id/archive`.
     * `Content(null)` = the agent has no archive record; non-archived agents
     * are expected to land here.
     */
    suspend fun agentArchive(agentId: MemberId): DataResult<RaftAgentArchive?> {
        val response = transport.agentArchive(agentId)
        if (!response.isSuccessful) return response.toAgentsDataError()
        val body = response.bodyText?.takeIf { it.isNotBlank() }
            ?: return DataResult.Error(ScreenError(code = "agent_archive_contract_mismatch", retryable = false))
        // `{archive:null}` is a valid Content — not a contract mismatch — so
        // this endpoint decodes by hand instead of through mapAgentsBody
        // (whose transform-null-equals-mismatch convention can't carry it).
        return try {
            val wire = agentsApiJson.decodeFromString(AgentArchiveEnvelopeDto.serializer(), body)
            val archive = wire.archive
            if (archive != null && archive.toAgentArchive() == null) {
                return DataResult.Error(ScreenError(code = "agent_archive_contract_mismatch", retryable = false))
            }
            DataResult.Content(archive?.toAgentArchive())
        } catch (_: SerializationException) {
            DataResult.Error(ScreenError(code = "agent_archive_contract_mismatch", retryable = false))
        }
    }

    /**
     * task #517 (web `requestAgentArchiveWorkspaceDelete` parity):
     * `POST /agents/:id/archive/workspace` `{"action":"delete"}` returns the
     * updated archive view (usually `pendingOp=delete` until the Computer
     * confirms). Refusals surface the server `code` (`archive_migration_active`
     * etc.) on the `ScreenError` so the UI can pick a localized reason instead
     * of raw server text.
     */
    suspend fun deleteAgentArchiveWorkspace(agentId: MemberId): DataResult<RaftAgentArchive> {
        val response = transport.deleteAgentArchiveWorkspace(
            agentId,
            agentsApiJson.encodeToString(AgentArchiveWorkspaceActionDto.serializer(), AgentArchiveWorkspaceActionDto())
        )
        val serverCode = response.serverErrorCodeOrNull()
        val mapped = response.mapAgentsBody<AgentArchiveEnvelopeDto, RaftAgentArchive>(
            "agent_archive_workspace_delete_contract_mismatch",
            AgentArchiveEnvelopeDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { wire -> wire.archive?.toAgentArchive() }
        return if (mapped is DataResult.Error && serverCode != null) {
            DataResult.Error(mapped.error.copy(code = serverCode))
        } else {
            mapped
        }
    }

    // #89 React parity: agent scope grants typed accessors. Mirror React
    // `AgentScopesPanel.tsx` load / save / reset flows.
    suspend fun agentScopes(agentId: MemberId): DataResult<AgentScopeSet> =
        transport.agentScopes(agentId).mapAgentsBody(
            "agent_scopes_contract_mismatch",
            AgentScopesWireDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { wire -> wire.toScopeSet(agentId) }

    suspend fun updateAgentScopes(agentId: MemberId, scopes: List<String>): DataResult<AgentScopeSet> {
        val body = agentsApiJson.encodeToString(AgentScopesUpdateDto.serializer(), AgentScopesUpdateDto(scopes = scopes))
        return transport.updateAgentScopes(agentId, body).mapAgentsBody(
            "agent_scopes_update_contract_mismatch",
            AgentScopesWireDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { wire -> wire.toScopeSet(agentId) }
    }

    suspend fun resetAgentScopes(agentId: MemberId): DataResult<AgentScopeSet> =
        transport.resetAgentScopes(agentId).mapAgentsBody(
            "agent_scopes_reset_contract_mismatch",
            AgentScopesWireDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { wire -> wire.toScopeSet(agentId) }

    suspend fun assignMachine(agentId: MemberId, body: String): DataResult<AgentCommandResult> =
        transport.assignMachine(agentId, body).mapAgentsCommand("agent_assign_machine_contract_mismatch", diagnosticsLogger)

    suspend fun agentDirectMessages(agentId: MemberId): DataResult<AgentDmPage> =
        transport.agentDirectMessages(agentId).mapAgentsBody(
            "agent_dms_contract_mismatch",
            ListSerializer(AgentDmWireDto.serializer()),
            diagnosticsLogger = diagnosticsLogger
        ) { wire -> AgentDmPage(itemCount = wire.size) }

    suspend fun agentActivityLog(agentId: MemberId, limit: Int = 50): DataResult<AgentActivityPage> =
        transport.agentActivityLog(agentId, limit).mapAgentsBody(
            "agent_activity_log_contract_mismatch",
            ListSerializer(AgentActivityWireDto.serializer()),
            diagnosticsLogger = diagnosticsLogger
        ) { wire -> AgentActivityPage(entryCount = wire.size) }

    /** `GET /api/servers/:serverId/agent-usage` (web `useAgentUsage`). */
    suspend fun agentUsage(serverId: ServerId, from: String, to: String, agentId: MemberId? = null): DataResult<AgentUsageResponse> {
        val response = transport.agentUsage(serverId, from, to, agentId)
        if (!response.isSuccessful) return response.toAgentsDataError()
        val body = response.bodyText?.takeIf { it.isNotBlank() }
            ?: return DataResult.Error(ScreenError(code = "agent_usage_contract_mismatch", retryable = true))
        val parsed = decodeAgentUsageResponse(body)
            ?: return DataResult.Error(ScreenError(code = "agent_usage_contract_mismatch", retryable = true))
        return DataResult.Content(parsed)
    }

    suspend fun agentWorkspaceFiles(agentId: MemberId, dirPath: String? = null): DataResult<AgentWorkspaceFilePage> =
        transport.agentWorkspaceFiles(agentId, dirPath).mapAgentsBody(
            "agent_workspace_files_contract_mismatch",
            AgentWorkspaceFilesResponseDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { AgentWorkspaceFilePage(fileCount = it.files.size) }

    suspend fun readAgentWorkspaceFile(agentId: MemberId, path: String): DataResult<AgentWorkspaceFileRead> =
        transport.readAgentWorkspaceFile(agentId, path).mapAgentsBody(
            "agent_workspace_file_read_contract_mismatch",
            AgentWorkspaceFileReadDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { wire ->
            val resolvedPath = wire.path.takeIf { it.isNotBlank() } ?: return@mapAgentsBody null
            AgentWorkspaceFileRead(
                path = resolvedPath,
                content = wire.content ?: "",
                binary = wire.binary ?: false,
                size = wire.size,
            )
        }

    /** `GET /agents/:id/dm-policy`; 403/404 are [AgentDmPolicyResult.Unavailable] (web `isAgentDmPolicyUnavailableError`). */
    suspend fun agentDmPolicy(agentId: MemberId): AgentDmPolicyResult =
        transport.agentDmPolicy(agentId).toAgentDmPolicyResult("agent_dm_policy_contract_mismatch", diagnosticsLogger)

    /** `PATCH /agents/:id/dm-policy` with one select's [choice]; answers the agent's settings after it. */
    suspend fun updateAgentDmPolicy(
        agentId: MemberId,
        direction: AgentDmPolicyDirection,
        choice: AgentDmPolicyChoice,
    ): AgentDmPolicyResult =
        transport.updateAgentDmPolicy(agentId, buildAgentDmPolicyPatchBody(direction, choice))
            .toAgentDmPolicyResult("agent_dm_policy_update_contract_mismatch", diagnosticsLogger)

    suspend fun agentSkills(agentId: MemberId): DataResult<AgentSkillsSummary> =
        transport.agentSkills(agentId).mapAgentsBody(
            "agent_skills_contract_mismatch",
            AgentSkillsResponseDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { AgentSkillsSummary(globalCount = it.global.size, workspaceCount = it.workspace.size) }

    suspend fun agentSkillsSnapshot(agentId: MemberId): DataResult<AgentSkillsSnapshot> {
        val response = transport.agentSkills(agentId)
        if (!response.isSuccessful) {
            return DataResult.Error(
                ScreenError(
                    code =
                        if (response.isMachineOfflineError()) {
                            AGENT_SKILLS_MACHINE_OFFLINE_ERROR_CODE
                        } else {
                            "agent_skills_load_failed"
                        },
                    traceId = response.traceId,
                )
            )
        }
        val parsed = response.bodyText?.let { parseSharedAgentSkillsSnapshot(it, agentId) }
        return if (parsed != null) {
            DataResult.Content(parsed)
        } else {
            DataResult.Error(
                ScreenError(
                    code = "agent_skills_contract_mismatch",
                    traceId = response.traceId,
                )
            )
        }
    }

    /** Cancel the login handed to the agent that runs it, from the agent's own page (web `cancelExternalAgentLogin({ agentId })`). */
    suspend fun cancelExternalAgentLogin(agentId: MemberId): ExternalAgentLoginCancelOutcome =
        transport.cancelExternalAgentLogin(agentId).toExternalAgentLoginCancelOutcome()

    /**
     * React AgentDetailPanel parity (`fetchExternalAgentStatus`). Non-external
     * agents answer 400 and callers without `editAgents`/creator authority
     * answer 403; both surface as non-Content results, never as a status.
     */
    suspend fun agentExternalStatus(agentId: MemberId): DataResult<ExternalAgentStatusSnapshot> =
        transport.agentExternalStatus(agentId).mapAgentsBody(
            "agent_external_status_contract_mismatch",
            ExternalAgentStatusWireDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { wire ->
            ExternalAgentStatusSnapshot(
                setupState = ExternalAgentSetupState.fromWireValue(wire.setupState),
                credentialLastUsedAt = wire.credentialLastUsedAt?.takeIf { it.isNotBlank() },
                lastActivityAt = wire.lastActivityAt?.takeIf { it.isNotBlank() },
                hostedRuntime = wire.hostedRuntime?.toSnapshot(),
                externalSetupMethod = wire.externalSetupMethod?.takeIf { it.isNotBlank() }
            )
        }

    /** Web `useExternalAgentCredentials`'s list: every credential of [agentId], revoked ones included. */
    suspend fun agentCredentials(agentId: MemberId): DataResult<List<AgentCredentialRow>> =
        transport.agentCredentials(agentId).mapAgentsBody(
            "agent_credentials_contract_mismatch",
            AgentCredentialListResponseDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { wire ->
            if (wire.agentId != agentId.value) return@mapAgentsBody null
            wire.credentials.map { row ->
                AgentCredentialRow(
                    id = row.id,
                    name = row.name?.takeIf { it.isNotBlank() },
                    createdAt = row.createdAt,
                    lastUsedAt = row.lastUsedAt?.takeIf { it.isNotBlank() },
                    revokedAt = row.revokedAt?.takeIf { it.isNotBlank() }
                )
            }
        }

    /**
     * A credential made from the agent's page or the create dialog, named [name]; with
     * [replacesCredentialId] it replaces that one (web `useExternalAgentCredentials.create`).
     */
    suspend fun createAgentCredential(
        agentId: MemberId,
        name: String,
        replacesCredentialId: String? = null
    ): DataResult<AgentLoginTokenSummary> =
        issueAgentLoginToken(
            agentId,
            agentsApiJson.encodeToString(
                AgentCredentialCreateRequestDto.serializer(),
                AgentCredentialCreateRequestDto(name = name, replacesCredentialId = replacesCredentialId)
            )
        )

    /** `DELETE /agents/:id/credentials/:credentialId`; an ambiguous failure is not a revocation. */
    suspend fun revokeAgentCredential(agentId: MemberId, credentialId: String): DataResult<Unit> {
        val response = transport.revokeAgentCredential(agentId, credentialId)
        return if (response.isSuccessful) DataResult.Content(Unit) else response.toAgentsDataError()
    }

    /** `PUT /agents/:id/external-setup-method`: only which instructions its page shows first. */
    suspend fun setExternalSetupMethod(agentId: MemberId, method: String): DataResult<Unit> {
        val response =
            transport.setExternalSetupMethod(
                agentId,
                agentsApiJson.encodeToString(ExternalSetupMethodRequestDto.serializer(), ExternalSetupMethodRequestDto(method))
            )
        return if (response.isSuccessful) DataResult.Content(Unit) else response.toAgentsDataError()
    }

    /** "Verify it's you" for a credential mint refused for a fresh second step, on the same session. */
    fun secondFactorStepUpRepository(): SecondFactorStepUpRepository? =
        (transport as? RaftAgentsNetworkApi)?.let { SecondFactorStepUpRepository(it.networkClient) }

    /** [namesDefaultModel]: a retry after a refused model, on the provider's default. */
    suspend fun retryHostedRuntime(agentId: MemberId, namesDefaultModel: Boolean): DataResult<Unit> =
        transport.retryHostedRuntime(agentId, if (namesDefaultModel) """{"model":null}""" else "{}").mapAgentsBody(
            "agent_hosted_runtime_retry_contract_mismatch",
            HostedRuntimeRetryWireDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { Unit }

    /**
     * Web `AgentHostedRuntimeModel`'s load. A 4xx (not hosted, not provisioned yet, no permission)
     * is a non-Content result: the profile shows no Model row then, as on the web.
     */
    suspend fun agentHostedRuntimeModel(agentId: MemberId): DataResult<HostedAgentModelView> =
        transport.agentHostedRuntimeModel(agentId).mapAgentsBody(
            "agent_hosted_runtime_model_contract_mismatch",
            HostedAgentModelWireDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { wire ->
            HostedAgentModelView(
                models = wire.models.map { HostedRuntimeModelOption(it.id, it.label, decodeBrandIcon(it.icon)) },
                defaultLabel = wire.defaultLabel?.takeIf { it.isNotBlank() },
                model = wire.model?.takeIf { it.isNotBlank() },
                label = wire.label?.takeIf { it.isNotBlank() },
                source = wire.source,
                locked = wire.locked,
                picker = wire.picker,
                icon = decodeBrandIcon(wire.modelIcon ?: wire.icon)
            )
        }

    suspend fun issueAgentLoginToken(agentId: MemberId, body: String = "{}"): DataResult<AgentLoginTokenSummary> =
        transport.issueAgentCredential(agentId, body).mapAgentsBody(
            "agent_login_token_contract_mismatch",
            AgentLoginTokenResponseDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { wire ->
            val credentialId = wire.credentialId?.takeIf { it.isNotBlank() } ?: return@mapAgentsBody null
            val apiKey = wire.apiKey?.takeIf { it.isNotBlank() && it.startsWith("sk_agent_") }
                ?: return@mapAgentsBody null
            AgentLoginTokenSummary(
                credentialId = credentialId,
                apiKey = apiKey,
                scopeCount = wire.scopes.size,
            )
        }

    suspend fun issueBootstrapToken(agentId: MemberId, body: String): DataResult<AgentBootstrapTokenSummary> =
        transport.issueBootstrapToken(agentId, body).mapAgentsBody(
            "agent_bootstrap_token_contract_mismatch",
            AgentBootstrapTokenResponseDto.serializer(),
            diagnosticsLogger = diagnosticsLogger
        ) { wire ->
            val tokenId = wire.tokenId?.takeIf { it.isNotBlank() } ?: return@mapAgentsBody null
            val prefix = wire.tokenPrefix?.takeIf { it.isNotBlank() } ?: return@mapAgentsBody null
            AgentBootstrapTokenSummary(
                tokenId = tokenId,
                tokenPrefix = prefix,
                bootstrapToken = wire.bootstrapToken?.takeIf { it.isNotBlank() },
                bootstrapTokenPresent = !wire.bootstrapToken.isNullOrBlank(),
                scopeCount = wire.scopes.size,
            )
        }
}

@RaftCoreInternalApi data class AgentsPage(val agents: List<AgentSummary>) {
    val agentCount: Int
        get() = agents.size
}
@RaftCoreInternalApi data class AgentSummary(
    val id: String,
    val name: String,
    val displayName: String?,
    val description: String?,
    val serverRole: String?,
    val status: String?,
    val model: String?,
    val runtimeModelKind: String?,
    val runtimeProvider: RuntimeProviderConfig?,
    val runtime: String?,
    val reasoning: String?,
    /**
     * The saved fast mode, shared `RuntimeConfig.mode.kind` (`fast` / `default`); null when the read
     * carries no runtime config (or no mode). Never [executionMode]: that is where the agent runs.
     */
    val runtimeMode: String? = null,
    val executionMode: String?,
    val machineId: String?,
    val machineName: String?,
    /** `GET /api/agents/:id` `computerHidden` (slock #20326): true when on a Computer hidden from this viewer. */
    val computerHidden: Boolean = false,
    val daemonVersion: String?,
    /** The workspace path the agent's runtime reported (`runtimeProfile.current.workspacePathRef`). */
    val workspacePath: String? = null,
    val avatarUrl: String?,
    val creatorId: String?,
    val creatorType: String?,
    val creator: AgentCreatorSummary?,
    val createdAt: String?,
    val envVarNames: List<String>,
    val envVars: Map<String, String>,
    val createdAgents: List<AgentCreatedSummary>,
    val activity: String?,
    val activityDetail: String?,
    val deletedAt: String?,
    /** A personal assistant's owner (`assistantOwnerUserId`); null for a shared agent. */
    val assistantOwnerUserId: String? = null,
    /** Personal assistant pause timestamp (`assistantPausedAt`, ISO-8601) from `GET /agents/:id`. */
    val assistantPausedAt: String? = null,
    /** Who paused this personal assistant (`assistantPausedBy.name`), sent to owner and server owners/admins. */
    val assistantPausedByName: String? = null,
    /** Raftbench service agent (`raftbenchService`); false for ordinary agents. */
    val raftbenchService: Boolean = false,
    /** App Bots only (`agents.managedByAppInstallId`); null for ordinary agents and guest projections. */
    val managedByAppInstallId: String? = null,
    /** App Bots only: owning App row id (`managedByApp.clientId` = `oauth_clients.id`, slock #14286). */
    val managedByAppClientId: String? = null,
    /** App Bots only: owning App display name (`managedByApp.name`). */
    val managedByAppName: String? = null,
    /** App Bots only: owning App logo URL (`managedByApp.logoUrl`). */
    val managedByAppLogoUrl: String? = null,
    /** App Bots only: app-published status line (`managedByApp.botStatusText`). */
    val managedByAppBotStatusText: String? = null,
    /** Bounded public profile projection marker (`"channel_summary"`, `routes/agents.ts`). */
    val profileProjection: String? = null,
    /** Web parity: `agent.external === true || runtime === "external"`. */
    val isExternal: Boolean = false,
    /** External agents only: `lastSeenAt` from `GET /agents*` (`agent:seen` updates it in the store). */
    val lastSeenAt: String? = null,
    /** `GET /agents/:id` only (the list leaves it out): where an agent made from an `agent:create_external` card came from. */
    val cardOrigin: AgentCardOrigin? = null,
    /** The typed kind behind [activityDetail] (`activityDetailKind`); null from older servers. */
    val activityDetailKind: String? = null,
    /** Why automatic wakes are paused, with [activityDetailKind] `wake_crash_loop_blocked`. */
    val wakeCrashLoop: AgentWakeCrashLoop? = null,
    /** Why the last start failed, with [activityDetailKind] `runtime_unavailable`. */
    val spawnFailure: AgentSpawnFailure? = null,
    /** `lastRuntimeError.message`: the runtime error the server kept for the agent; null when none. */
    val lastRuntimeErrorMessage: String? = null,
    /** `lastRuntimeError.errorClass` / `errorReason`: the kept error's typed diagnostic, when it has one. */
    val lastRuntimeErrorClass: String? = null,
    val lastRuntimeErrorReason: String? = null,
    /** `lastRuntimeError.requiredAction`: what the owner must do about the kept error (botiverse/slock #13276). */
    val lastRuntimeErrorRequiredAction: AgentCredentialHoldReason? = null,
    /** `lastRuntimeError.code` (web #13985): the kept error's code, for every viewer; null when none or unknown. */
    val lastRuntimeErrorCode: AgentRuntimeErrorCode? = null,
    /** `lastRuntimeError.spawnFailureReason` (slock #15273): the failed start's reason kept with the error. */
    val lastRuntimeErrorSpawnFailureReason: String? = null,
    /** `activityErrorCode` (web #13985): the code of the error [activity] shows; only while it is `error`. */
    val activityErrorCode: AgentRuntimeErrorCode? = null,
    /** The agent is stuck on one tool call (`toolStuck`, served with any activity); null when not. */
    val toolStuck: AgentToolStuck? = null,
    /** What the agent waits on (`liveWait`, slock #19834); null when nothing or from an older server. */
    val liveWait: AgentLiveWait? = null,
    /** Why the daemon holds the agent for an unusable sign-in, with [activityDetailKind] `idle`. */
    val credentialHold: AgentCredentialHoldReason? = null,
    /** The server refuses the agent's Raft credential and its Computer could not renew it (`raftCredentialHold`, idle only, slock #18895). */
    val raftCredentialRefused: Boolean = false,
    /** The daemon holds the agent's deliveries (`deliveryHold`, served with any activity, slock #16333). */
    val deliveryHold: AgentDeliveryHold? = null,
    /** Positive count of running Workers on its current Computer (`runningWorkers`, slock #16819). */
    val runningWorkers: Int? = null,
    /** Live service tier reported by the agent's active session (`serviceTier`, slock #16868). */
    val serviceTier: String? = null,
    /** Live applied reasoning effort reported by the agent's active session (`appliedReasoningEffort`, slock #18001). */
    val appliedReasoningEffort: String? = null,
    /** `GET /agents*` `moving: true` (botiverse/slock #19915/#19917): only for viewers who may read its move. */
    val moving: Boolean = false,
    /** `modelLimits.defaultsReported`: true only when the server says so; false, null or absent is false. */
    val modelLimitsDefaultsReported: Boolean = false,
    val hostedRuntime: AgentHostedRuntimeSnapshot? = null,
    /** What the running process reports it runs: `runtimeProfile.current.runtime` / `.model`, raw. */
    val runningRuntime: String? = null,
    val runningModel: String? = null,
    /**
     * Saved `runtimeConfig` version & `runtimeConfig.envVars` plus insertion-ordered legacy `envVars`
     * from `GET /agents` (in-memory only, never persisted to disk cache) for same-Computer env-var
     * copying (botiverse/slock #16606).
     */
    val runtimeConfigVersion: Int? = null,
    val runtimeConfigEnvVars: Map<String, String>? = null,
    val orderedEnvVars: Map<String, String> = emptyMap(),
    /** `GET /agents/:id` `notTakenBy` (slock #19904/#19911, `computer_allowed_users_v0`); empty when absent. */
    val notTakenBy: List<AgentNotTakenBy> = emptyList()
)

@RaftCoreInternalApi fun AgentSummary.toAgentDetailSummary(): AgentDetailSummary =
    AgentDetailSummary(
        hostedRuntime = hostedRuntime,
        id = id,
        name = name,
        displayName = displayName,
        description = description,
        serverRole = serverRole,
        status = status,
        runtime = runtime,
        isExternal = isExternal,
        model = model,
        runtimeModelKind = runtimeModelKind,
        runtimeProvider = runtimeProvider,
        reasoning = reasoning,
        runtimeMode = runtimeMode,
        executionMode = executionMode,
        machineId = machineId,
        machineName = machineName,
        computerHidden = computerHidden,
        daemonVersion = daemonVersion,
        workspacePath = workspacePath,
        avatarUrl = avatarUrl,
        creatorId = creatorId,
        creatorType = creatorType,
        creator = creator,
        createdAt = createdAt,
        envVarNames = envVarNames,
        envVars = envVars,
        createdAgents = createdAgents,
        activity = activity,
        activityDetail = activityDetail,
        deletedAt = deletedAt,
        assistantOwnerUserId = assistantOwnerUserId,
        assistantPausedAt = assistantPausedAt,
        assistantPausedByName = assistantPausedByName,
        raftbenchService = raftbenchService,
        managedByAppInstallId = managedByAppInstallId,
        managedByAppClientId = managedByAppClientId,
        managedByAppName = managedByAppName,
        managedByAppLogoUrl = managedByAppLogoUrl,
        managedByAppBotStatusText = managedByAppBotStatusText,
        profileProjection = profileProjection,
        lastSeenAt = lastSeenAt,
        cardOrigin = cardOrigin,
        activityDetailKind = activityDetailKind,
        wakeCrashLoop = wakeCrashLoop,
        spawnFailure = spawnFailure,
        lastRuntimeErrorMessage = lastRuntimeErrorMessage,
        lastRuntimeErrorClass = lastRuntimeErrorClass,
        lastRuntimeErrorReason = lastRuntimeErrorReason,
        lastRuntimeErrorRequiredAction = lastRuntimeErrorRequiredAction,
        lastRuntimeErrorCode = lastRuntimeErrorCode,
        lastRuntimeErrorSpawnFailureReason = lastRuntimeErrorSpawnFailureReason,
        activityErrorCode = activityErrorCode,
        toolStuck = toolStuck,
        liveWait = liveWait,
        credentialHold = credentialHold,
        raftCredentialRefused = raftCredentialRefused,
        deliveryHold = deliveryHold,
        runningWorkers = runningWorkers,
        serviceTier = serviceTier,
        appliedReasoningEffort = appliedReasoningEffort,
        moving = moving,
        modelLimitsDefaultsReported = modelLimitsDefaultsReported,
        runningRuntime = runningRuntime,
        runningModel = runningModel,
        notTakenBy = notTakenBy
    )
@RaftCoreInternalApi fun parseAgentMovingFromDetailBody(
    bodyText: String,
    expectedAgentId: String? = null,
): Boolean? =
    runCatching {
        val wire = agentsApiJson.decodeFromString(AgentWireDto.serializer(), bodyText)
        val wireId = wire.id?.trim()?.takeIf { it.isNotEmpty() } ?: return@runCatching null
        val expected = expectedAgentId?.trim()?.takeIf { it.isNotEmpty() }
        if (expected != null && wireId != expected) null else wire.moving
    }.getOrNull()

@RaftCoreInternalApi data class AgentCommandResult(val ok: Boolean)
@RaftCoreInternalApi data class AgentDmPage(val itemCount: Int)
@RaftCoreInternalApi data class AgentActivityPage(val entryCount: Int)
@RaftCoreInternalApi data class AgentWorkspaceFilePage(val fileCount: Int)
@RaftCoreInternalApi data class AgentWorkspaceFileRead(val path: String, val content: String, val binary: Boolean, val size: Long?)
@RaftCoreInternalApi data class AgentSkillsSummary(val globalCount: Int, val workspaceCount: Int)
/** One row of `GET /agents/:id/credentials` (web `AgentCredentialRow`). */
@RaftCoreInternalApi data class AgentCredentialRow(
    val id: String,
    val name: String?,
    val createdAt: String,
    val lastUsedAt: String?,
    val revokedAt: String?
)

@RaftCoreInternalApi data class AgentLoginTokenSummary(
    val credentialId: String,
    /** Raw login token is returned once and must remain in UI-local state. */
    val apiKey: String,
    val scopeCount: Int
)

@RaftCoreInternalApi data class AgentBootstrapTokenSummary(
    val tokenId: String,
    val tokenPrefix: String,
    /** Raw token is returned once by the server and must remain in UI-local state. */
    val bootstrapToken: String? = null,
    val bootstrapTokenPresent: Boolean,
    val scopeCount: Int
)

private suspend inline fun <Wire, T> HomeNetworkResponse.mapAgentsBody(
    contractCode: String,
    serializer: KSerializer<Wire>,
    diagnosticsLogger: (String) -> Unit = {},
    crossinline transform: (Wire) -> T?,
): DataResult<T> {
    if (!isSuccessful) {
        // A card's create-agent refused 409 CONFIRMATION_VERSION_MISMATCH: the card as it is now (slock #18929).
        return toAgentsDataError<T>().withActionCardVersionMismatchOf(this)
    }
    val body = bodyText?.takeIf { it.isNotBlank() }
        ?: return DataResult.Error(ScreenError(code = contractCode, retryable = false))
    val value = try {
        parseResponseBodyWithTrace(
            source = contractCode.removeSuffix("_contract_mismatch"),
            markerPrefix = "agents",
            body = body,
            code = code,
            hasBody = true,
            diagnosticsLogger = diagnosticsLogger,
            parser = {
                val wire = agentsApiJson.decodeFromString(serializer, body)
                transform(wire) ?: throw AgentsContractMismatchException()
            }
        )
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: SerializationException) {
        return DataResult.Error(ScreenError(code = contractCode, retryable = false))
    } catch (_: AgentsContractMismatchException) {
        return DataResult.Error(ScreenError(code = contractCode, retryable = false))
    }
    return DataResult.Content(value)
}

private class AgentsContractMismatchException : IllegalStateException()

private suspend fun HomeNetworkResponse.toAgentDmPolicyResult(
    contractCode: String,
    diagnosticsLogger: (String) -> Unit,
): AgentDmPolicyResult {
    if (code == 403 || code == 404) return AgentDmPolicyResult.Unavailable
    return when (
        val mapped =
            mapAgentsBody(contractCode, AgentDmPolicySettingsWireDto.serializer(), diagnosticsLogger) { it.toSettings() }
    ) {
        is DataResult.Content -> AgentDmPolicyResult.Ready(mapped.data)
        is DataResult.Error -> AgentDmPolicyResult.Failed(mapped.error)
        is DataResult.NoPermission ->
            AgentDmPolicyResult.Failed(
                ScreenError(code = mapped.blocker.code, retryable = false, serverMessage = mapped.blocker.serverMessage)
            )
        is DataResult.Empty -> AgentDmPolicyResult.Failed(ScreenError(code = contractCode, retryable = false))
    }
}

private fun <T> HomeNetworkResponse.toAgentsDataError(): DataResult<T> {
    val serverMessage = serverErrorTextOrNull()
    val httpStatus = code.takeIf { it > 0 }
    // Two-step verification on: a credential mint answers with the step-up challenge
    // (SecondFactorStepUpCoordinator runs "Verify it's you", then the request once more).
    secondFactorStepUpChallengeOrNull()?.let { challenge ->
        return DataResult.Error(
            ScreenError(
                code = "second_factor_required",
                retryable = false,
                serverMessage = serverMessage,
                secondFactorStepUp = challenge,
                httpStatus = httpStatus,
            )
        )
    }
    return when (code) {
        401 ->
            DataResult.NoPermission(
                PermissionBlocker(
                    code = "auth_required",
                    requiredCapability = "auth_session",
                    serverMessage = serverMessage
                )
            )
        403 -> {
            // Computer allowed-users refusal (slock #19904/#19911, docs/contracts/computer-placement.md):
            // `computer_not_allowed` has no client copy of its own; Create shows the server's sentence.
            val serverCode = serverErrorCodeOrNull()
            if (serverCode == "computer_not_allowed") {
                DataResult.Error(
                    ScreenError(
                        code = serverCode,
                        retryable = false,
                        serverMessage = serverMessage,
                        serverCode = serverCode,
                        httpStatus = httpStatus,
                    )
                )
            } else {
                DataResult.NoPermission(
                    PermissionBlocker(
                        code = "server_forbidden",
                        requiredCapability = "server_access",
                        serverMessage = serverMessage,
                        serverCode = serverCode,
                    )
                )
            }
        }
        in 500..599 ->
            DataResult.Error(
                ScreenError(
                    code = "server_unavailable",
                    retryable = true,
                    serverMessage = serverMessage,
                    httpStatus = httpStatus,
                )
            )
        else ->
            DataResult.Error(
                ScreenError(
                    code = runtimeFormIssueCodeOrNull() ?: agentNameConflictCodeOrNull() ?: "http_$code",
                    retryable = code != 404,
                    serverMessage = serverMessage,
                    formFieldKeys = runtimeFormV2ServerError(bodyText ?: errorBodyText)?.fieldKeys.orEmpty(),
                    httpStatus = httpStatus,
                )
            )
    }
}

private fun HomeNetworkResponse.runtimeFormIssueCodeOrNull(): String? {
    if (code != 409) return null
    // task #186: the production transport (KtorRaftHttpExecutor) delivers
    // every non-2xx body in errorBodyText and leaves bodyText null, so the 409
    // issues envelope must be read from both fields or the runtime-form
    // recovery never triggers on device.
    val body = (bodyText ?: errorBodyText)?.takeIf { it.isNotBlank() } ?: return null
    return runCatching {
        agentsApiJson.decodeFromString(AgentErrorEnvelopeDto.serializer(), body)
            .issues
            .firstOrNull { it.code in CREATE_AGENT_RUNTIME_FORM_REJECTION_CODES }
            ?.code
    }.getOrNull()
}

// task #193: the raw server `error` text travels with every mapped agents
// error so displays can fall back to the real reason (honest-states
// contract) instead of a bare http code.
private fun HomeNetworkResponse.serverErrorTextOrNull(): String? {
    val body = (bodyText ?: errorBodyText)?.takeIf { it.isNotBlank() } ?: return null
    return runCatching {
        agentsApiJson.decodeFromString(AgentErrorTextEnvelopeDto.serializer(), body).error
    }.getOrNull()?.takeIf { it.isNotBlank() }
}

/** task #517 / refusal P3 (#16898): the top-level machine `code` / `errorCode` some refused agent requests carry
 * (`archive_migration_active`, `machine_offline`, `computer_access_revoked`, `agent_name_taken`, …). */
private fun HomeNetworkResponse.serverErrorCodeOrNull(): String? {
    if (isSuccessful) return null
    val body = (bodyText ?: errorBodyText)?.takeIf { it.isNotBlank() } ?: return null
    val dto =
        runCatching {
            agentsApiJson.decodeFromString(AgentErrorTextEnvelopeDto.serializer(), body)
        }.getOrNull() ?: return null
    return looseRefusalCode(code = dto.code, errorCode = dto.errorCode)
}

/** True when a refused `POST /agents/:id/start` body carries `startPending: true` (slock #20235). */
private fun HomeNetworkResponse.serverStartPending(): Boolean {
    if (isSuccessful) return false
    val body = (bodyText ?: errorBodyText)?.takeIf { it.isNotBlank() } ?: return false
    return runCatching {
        agentsApiJson.decodeFromString(AgentErrorTextEnvelopeDto.serializer(), body).startPending == true
    }.getOrDefault(false)
}

/** Web `isMachineOfflineError` (slock #17612): server refused because the agent's Computer is offline (`machine_offline`). */
internal fun HomeNetworkResponse.isMachineOfflineError(): Boolean =
    !isSuccessful && serverErrorCodeOrNull() == AGENT_SKILLS_MACHINE_OFFLINE_ERROR_CODE

private fun HomeNetworkResponse.agentNameConflictCodeOrNull(): String? {
    if (code != 409) return null
    // Refusal P3 B4 (slock #16912/#16913) & confusable handles (slock #17291): prefer listed machine codes.
    when (serverErrorCodeOrNull()) {
        "agent_name_taken" -> return AGENT_CREATE_NAME_TAKEN
        "handle_confusable" -> return AGENT_CREATE_NAME_CONFUSABLE
    }
    val body = (bodyText ?: errorBodyText)?.takeIf { it.isNotBlank() } ?: return null
    // task #191: legacy principal-handle conflicts carry only a human-readable
    // `error` string, no issues codes ("Agent name X is already taken" /
    // "Cindy agent already exists in this server"). Keep as fallback for older servers;
    // these conflicts stay outside the runtime-form recovery allowlist so they are never auto-retried.
    val errorText =
        runCatching {
            agentsApiJson.decodeFromString(AgentErrorTextEnvelopeDto.serializer(), body).error
        }.getOrNull() ?: return null
    val normalized = errorText.lowercase()
    return AGENT_CREATE_NAME_TAKEN.takeIf {
        "already taken" in normalized || "already exists" in normalized
    }
}

private suspend fun HomeNetworkResponse.mapAgentsCommand(
    contractCode: String,
    diagnosticsLogger: (String) -> Unit = {}
): DataResult<AgentCommandResult> =
    mapAgentsBody(contractCode, AgentCommandResponseDto.serializer(), diagnosticsLogger) { wire ->
        if (!wire.ok) null else AgentCommandResult(ok = true)
    }

// ── Wire DTOs ──
// Source of truth: packages/server/src/services/agentService.ts and the
// routes/agents.ts handlers. `name` is required; `displayName` may be null but
// is not used as a fallback for `name` — the server always emits `name`.

@Serializable
private data class AgentErrorTextEnvelopeDto(
    val error: String? = null,
    // task #517: machine-readable refusal code (e.g. `archive_migration_active`)
    // rides next to the human text on the agents error envelope.
    val code: String? = null,
    val errorCode: String? = null,
    // slock #20235: true on 409 `machine_offline` when the server remembered Start for an asleep/waking Cloud Computer.
    val startPending: Boolean? = null,
)

@Serializable
private data class AgentErrorEnvelopeDto(
    val issues: List<AgentErrorIssueDto> = emptyList()
)

@Serializable
private data class AgentErrorIssueDto(
    val code: String,
    val pointer: String? = null
)

@Serializable
private data class AgentWireDto(
    val id: String,
    val name: String,
    val displayName: String? = null,
    val description: String? = null,
    val serverRole: String? = null,
    val status: String? = null,
    val model: String? = null,
    val runtime: String? = null,
    val external: Boolean? = null,
    val runtimeConfig: AgentRuntimeConfigWireDto? = null,
    val reasoningEffort: String? = null,
    val executionMode: String? = null,
    val machineId: String? = null,
    val computerHidden: Boolean? = null,
    val avatarUrl: String? = null,
    val creatorId: String? = null,
    val creatorType: String? = null,
    val creator: AgentCreatorWireDto? = null,
    val createdAt: String? = null,
    val daemonVersion: String? = null,
    val envVars: Map<String, JsonElement> = emptyMap(),
    val createdAgents: List<AgentCreatedWireDto> = emptyList(),
    val activity: String? = null,
    val activityKind: String? = null,
    val activityDetail: String? = null,
    val deletedAt: String? = null,
    /** Personal assistant (botiverse/slock packages/shared agent `assistantOwnerUserId`): its owner, else null. */
    val assistantOwnerUserId: String? = null,
    /** Personal assistant pause timestamp (`assistantPausedAt`, ISO-8601) from `projectAssistantPause`. */
    val assistantPausedAt: String? = null,
    /** Who paused this personal assistant (`assistantPausedBy`: `{ id, name }`), sent to owner and server admins. */
    val assistantPausedBy: AgentAssistantPausedByWireDto? = null,
    /** Raftbench service agent (`routes/agents.ts` `raftbenchService`); false for ordinary agents. */
    val raftbenchService: Boolean = false,
    /** App Bots only (`routes/agents.ts` `managedByAppInstallId`). */
    val managedByAppInstallId: String? = null,
    /** App Bots only (`routes/agents.ts` `managedByApp`: `{ clientId, name, logoUrl, description, botStatusText }`). */
    val managedByApp: AgentManagedByAppWireDto? = null,
    /** Bounded public projection marker (`routes/agents.ts` `"channel_summary"`). */
    val profileProjection: String? = null,
    /**
     * External agents only: ISO-8601 `lastSeenAt` from `GET /agents*` — last
     * credential use; presence derives from it (`agent:seen` supersedes).
     */
    val lastSeenAt: String? = null,
    val cardOrigin: AgentCardOriginWireDto? = null,
    val runtimeProfile: AgentRuntimeProfileDto? = null,
    /** `GET /agents*` typed kind of [activityDetail] (shared `AgentActivityDetailKind`). */
    val activityDetailKind: String? = null,
    /** Shared `WakeCrashLoopActivityDiagnostic`, sent with `activityDetailKind` `wake_crash_loop_blocked`. */
    val wakeCrashLoop: WakeCrashLoopDto? = null,
    /** Shared `SpawnFailureActivityDiagnostic`, sent with `activityDetailKind` `runtime_unavailable`. */
    val spawnFailure: SpawnFailureDto? = null,
    /** Shared `AgentRuntimeErrorState`: the runtime error the server kept (web `agent.lastRuntimeError`). */
    val lastRuntimeError: AgentLastRuntimeErrorWireDto? = null,
    /**
     * #wg-rbac:#57 (server #13949 `withRuntimeErrorProjection`): the code of the runtime error the
     * activity detail shows, sent to every viewer; a member's detail is only the code's sentence.
     */
    val activityErrorCode: String? = null,
    /** Shared `ToolStuckActivityDiagnostic`, served with any activity while the agent is stuck. */
    val toolStuck: ToolStuckDto? = null,
    /** Shared `AgentLiveWaitSnapshot` (botiverse/slock #19834): parsed via [parseAgentLiveWait]. */
    val liveWait: JsonElement? = null,
    /** Shared `CredentialHoldActivityDiagnostic`, sent with `activityDetailKind` `idle` (botiverse/slock #13276). */
    val credentialHold: CredentialHoldDto? = null,
    /** Shared `RaftCredentialHoldActivityDiagnostic`, sent with `activityDetailKind` `idle` (botiverse/slock #18895). */
    val raftCredentialHold: JsonElement? = null,
    /** Shared `DeliveryHoldActivityDiagnostic`, served with any activity (botiverse/slock #16333). */
    val deliveryHold: JsonElement? = null,
    /** Positive count of running Workers on its current Computer (joint peer: 1 or absent, #16819). */
    val runningWorkers: JsonElement? = null,
    /** Live service tier reported by the session (e.g. `default`, `priority`, `fast`, `flex`, #16868). */
    val serviceTier: JsonElement? = null,
    /** Live applied reasoning effort reported by the session (e.g. `medium`, `high`, #18001). */
    val appliedReasoningEffort: JsonElement? = null,
    /**
     * botiverse/slock #13492 (`routes/agents.ts`): `{ defaultsReported }` on the detail, the list and the
     * PATCH answer of a Built-in custom gateway agent; absent elsewhere and from older servers, null in a
     * PATCH answer with nothing to report.
     */
    /** `GET /agents/:id` `moving: true` (botiverse/slock #19915/#19917): only for viewers who may read its move. */
    val moving: Boolean = false,
    val modelLimits: AgentModelLimitsWireDto? = null,
    val hostedRuntime: AgentHostedRuntimeWireDto? = null,
    /** `GET /agents/:id` `notTakenBy` (slock #19904/#19911, `agentNotTakenBySchema`): leniently parsed. */
    val notTakenBy: JsonElement? = null
)

/** `cardOrigin` of `GET /agents/:id` (shared `ExternalAgentCardOriginView`); an unknown `loginState` reads as none. */
@Serializable
private data class AgentCardOriginWireDto(
    val proposedByAgentId: String? = null,
    val runByAgentId: String? = null,
    val confirmedByUserId: String? = null,
    val loginState: String? = null,
    val loginClaimExpiresAt: String? = null,
    val canCancelLogin: Boolean? = null,
)

private fun AgentCardOriginWireDto.toDomain(): AgentCardOrigin =
    AgentCardOrigin(
        proposedByAgentId = proposedByAgentId?.trim()?.takeIf { it.isNotEmpty() },
        runByAgentId = runByAgentId?.trim()?.takeIf { it.isNotEmpty() },
        confirmedByUserId = confirmedByUserId?.trim()?.takeIf { it.isNotEmpty() },
        loginState = AgentCardOriginLoginState.fromWire(loginState),
        loginClaimExpiresAt = loginClaimExpiresAt?.trim()?.takeIf { it.isNotEmpty() },
        canCancelLogin = canCancelLogin == true,
    )

@Serializable
private data class AgentAssistantPausedByWireDto(
    val id: String? = null,
    val name: String? = null,
)

@Serializable
private data class AgentManagedByAppWireDto(
    val clientId: String? = null,
    val name: String? = null,
    val logoUrl: String? = null,
    val description: String? = null,
    val botStatusText: String? = null,
)

@Serializable
private data class AgentModelLimitsWireDto(
    val defaultsReported: Boolean? = null,
)

/** The fields of shared `AgentRuntimeErrorState` the client reads. */
@Serializable
private data class AgentLastRuntimeErrorWireDto(
    val message: String? = null,
    /** #688(c) typed diagnostic (`RuntimeErrorClass` / `RuntimeErrorReason`); absent for an untyped error. */
    val errorClass: String? = null,
    val errorReason: String? = null,
    /**
     * Shared `RuntimeErrorRequiredAction` (`user_reauth` / `user_model_access`, botiverse/slock
     * #13276): what the owner must do; absent for errors that need no action and older servers.
     */
    val requiredAction: String? = null,
    /** #wg-rbac:#57: the error's code (shared `RuntimeErrorCode`), sent to every viewer; absent without one. */
    val code: String? = null,
    /** slock #15273: a failed start's reason (shared `SpawnFailureReason`) kept with the error; absent without one. */
    val spawnFailureReason: String? = null,
)

/** Shared `RUNTIME_ERROR_REQUIRED_ACTIONS`: only `user_reauth` and `user_model_access`; anything else is none. */
private fun String?.toRuntimeErrorRequiredAction(): AgentCredentialHoldReason? =
    AgentCredentialHoldReason.fromWireValue(this)?.takeIf { it != AgentCredentialHoldReason.Billing }

@Serializable
private data class AgentCreatorWireDto(
    val type: String,
    val id: String,
    val name: String,
    val displayName: String? = null,
    val avatarUrl: String? = null,
)

private fun AgentWireDto.toSummary(): AgentSummary? {
    if (id.isBlank() || name.isBlank()) return null
    val currentProfile = runtimeProfile?.current
    val configuredModel = runtimeConfig?.model?.valueOrNull()
    val resolvedActivity = activityKind?.takeIf { it.isNotBlank() } ?: activity
    return AgentSummary(
        hostedRuntime = hostedRuntime?.toSnapshot(),
        id = id,
        name = name,
        displayName = displayName,
        description = description,
        serverRole = serverRole?.trim()?.lowercase()?.takeIf { it.isNotBlank() },
        status = status,
        model = configuredModel ?: model ?: currentProfile?.model,
        runtimeModelKind = runtimeConfig?.model?.normalizedKindOrNull(),
        runtimeProvider = runtimeConfig?.provider?.toReadProjection(runtimeConfig.runtime),
        runtime = runtimeConfig?.runtime?.takeIf { it.isNotBlank() } ?: runtime ?: currentProfile?.runtime,
        isExternal =
            isExternalAgent(
                external = external,
                runtime = runtimeConfig?.runtime?.takeIf { it.isNotBlank() } ?: runtime ?: currentProfile?.runtime
            ),
        // Web profile shows the saved effort only (`hydrateRuntimeConfigForm`: the saved config's
        // level, else the agent's column), never `runtimeProfile.current`: a saved Default (null)
        // must not read back as the last run's effort. The Members list reads it the same way.
        reasoning =
            hydrateAgentReasoningSetting(
                config = runtimeConfig?.let { AgentRuntimeConfigReasoningFields(it.version, it.runtime, it.reasoningEffort) },
                runtime = runtime,
                reasoningEffort = reasoningEffort,
            ).reasoningEffort,
        // Web profile Mode row (`hydrateRuntimeConfigForm`): the saved config's mode, at the current
        // version only; the edit form's Fast mode / Speed start from the same value.
        runtimeMode = runtimeConfig?.takeIf { it.version == RUNTIME_CONFIG_VERSION }?.mode?.toReadKind(),
        executionMode = executionMode ?: currentProfile?.executionMode,
        // Top-level `agents.machineId` is the source of truth (slock #17612): when a Raft agent is
        // unbound/released, the server clears `machineId` to null while leaving `runtimeProfile.current`.
        machineId = machineId?.takeIf { it.isNotBlank() },
        machineName = currentProfile?.machineName,
        computerHidden = computerHidden == true && machineId.isNullOrBlank(),
        daemonVersion = daemonVersion ?: currentProfile?.daemonVersion,
        workspacePath = currentProfile?.workspacePathRef.runtimeProfileRefPath(),
        avatarUrl = avatarUrl,
        creatorId = creatorId,
        creatorType = creatorType,
        creator = creator?.toDomain(),
        createdAt = createdAt,
        envVarNames = envVars.keys.filter { it.isNotBlank() }.sorted(),
        envVars = envVars.toAgentEnvVars(),
        createdAgents = createdAgents.mapNotNull { it.toDomain() },
        activity = resolvedActivity,
        activityDetail = activityDetail,
        deletedAt = deletedAt,
        assistantOwnerUserId = assistantOwnerUserId?.takeIf { it.isNotBlank() },
        assistantPausedAt = assistantPausedAt?.trim()?.takeIf { it.isNotEmpty() },
        assistantPausedByName =
            assistantPausedBy?.name?.trim()?.takeIf { it.isNotEmpty() && !assistantPausedAt.isNullOrBlank() },
        raftbenchService = raftbenchService,
        managedByAppInstallId = managedByAppInstallId?.trim()?.takeIf { it.isNotBlank() },
        managedByAppClientId = managedByApp?.clientId?.trim()?.takeIf { it.isNotBlank() },
        managedByAppName = managedByApp?.name?.trim()?.takeIf { it.isNotBlank() },
        managedByAppLogoUrl = managedByApp?.logoUrl?.trim()?.takeIf { it.isNotBlank() },
        managedByAppBotStatusText = managedByApp?.botStatusText?.trim()?.takeIf { it.isNotBlank() },
        profileProjection = profileProjection?.trim()?.takeIf { it.isNotBlank() },
        lastSeenAt = lastSeenAt?.takeIf { it.isNotBlank() },
        cardOrigin = cardOrigin?.toDomain(),
        activityDetailKind = activityDetailKind?.trim()?.takeIf { it.isNotEmpty() },
        wakeCrashLoop = wakeCrashLoop.toAgentWakeCrashLoop(activityDetailKind),
        spawnFailure = spawnFailure.toAgentSpawnFailure(activityDetailKind),
        lastRuntimeErrorMessage = lastRuntimeError?.message?.trim()?.takeIf { it.isNotEmpty() },
        lastRuntimeErrorClass = lastRuntimeError?.errorClass?.trim()?.takeIf { it.isNotEmpty() },
        lastRuntimeErrorReason = lastRuntimeError?.errorReason?.trim()?.takeIf { it.isNotEmpty() },
        lastRuntimeErrorRequiredAction = lastRuntimeError?.requiredAction.toRuntimeErrorRequiredAction(),
        lastRuntimeErrorCode = AgentRuntimeErrorCode.fromWire(lastRuntimeError?.code),
        lastRuntimeErrorSpawnFailureReason = lastRuntimeError?.spawnFailureReason?.trim()?.takeIf { it.isNotEmpty() },
        // Web activityTypedCarriers: the code rides only an error.
        activityErrorCode = AgentRuntimeErrorCode.fromWire(activityErrorCode).takeIf { resolvedActivity?.trim() == "error" },
        toolStuck = toolStuck.toAgentToolStuck(),
        liveWait = parseAgentLiveWait(liveWait, activity = resolvedActivity, detailKind = activityDetailKind),
        credentialHold = credentialHold.toAgentCredentialHold(activityDetailKind),
        raftCredentialRefused = parseRaftCredentialRefused(raftCredentialHold, activityDetailKind),
        deliveryHold = parseAgentDeliveryHold(deliveryHold),
        runningWorkers = parseAgentRunningWorkers(runningWorkers),
        serviceTier = parseAgentServiceTier(serviceTier),
        appliedReasoningEffort = parseAgentAppliedReasoningEffort(appliedReasoningEffort),
        moving = moving,
        modelLimitsDefaultsReported = modelLimits?.defaultsReported == true,
        runningRuntime = currentProfile?.runtime?.trim()?.takeIf { it.isNotEmpty() },
        runningModel = currentProfile?.model?.trim()?.takeIf { it.isNotEmpty() },
        runtimeConfigVersion = runtimeConfig?.version,
        runtimeConfigEnvVars = runtimeConfig?.envVars?.toOrderedAgentEnvVars(),
        orderedEnvVars = envVars.toOrderedAgentEnvVars(),
        notTakenBy = parseAgentNotTakenByList(notTakenBy)
    )
}

@Serializable
private data class ExternalAgentStatusWireDto(
    val setupState: String? = null,
    val credentialLastUsedAt: String? = null,
    val externalSetupMethod: String? = null,
    val lastActivityAt: String? = null,
    val hostedRuntime: AgentHostedRuntimeWireDto? = null
)

@Serializable
private data class HostedAgentModelOptionWireDto(
    val id: String,
    val label: String,
    val icon: JsonElement? = null
)

/** Web shared `HostedAgentModelView`. */
@Serializable
private data class HostedAgentModelWireDto(
    val models: List<HostedAgentModelOptionWireDto> = emptyList(),
    val defaultLabel: String? = null,
    val model: String? = null,
    val label: String? = null,
    val source: String? = null,
    val locked: Boolean = false,
    val picker: Boolean? = null,
    val modelIcon: JsonElement? = null,
    val icon: JsonElement? = null
)

@Serializable
private data class HostedRuntimeRetryWireDto(val hostedRuntime: AgentHostedRuntimeWireDto? = null)

@Serializable
private data class AgentHostedRuntimeWireDto(
    val state: String? = null,
    val syncPending: Boolean = false,
    val push: AgentHostedRuntimePushWireDto? = null,
    val lastError: AgentHostedRuntimeErrorWireDto? = null,
    val retryNeedsModel: Boolean = false
) {
    fun toSnapshot(): AgentHostedRuntimeSnapshot? =
        state?.takeIf { it.isNotBlank() }?.let {
            AgentHostedRuntimeSnapshot(
                state = it,
                syncPending = syncPending,
                pushRegistered = push?.registered,
                pushError = push?.error?.takeIf { text -> text.isNotBlank() },
                lastErrorCode = lastError?.code,
                lastErrorMessage = lastError?.message?.takeIf { text -> text.isNotBlank() },
                retryNeedsModel = retryNeedsModel
            )
        }
}

@Serializable
private data class AgentHostedRuntimePushWireDto(val registered: Boolean = false, val error: String? = null)

@Serializable
private data class AgentHostedRuntimeErrorWireDto(val code: String? = null, val message: String? = null)

@Serializable
private data class AgentRuntimeConfigWireDto(
    val version: Int? = null,
    val runtime: String? = null,
    val provider: AgentRuntimeProviderWireDto? = null,
    val model: AgentRuntimeModelWireDto? = null,
    /** The saved level (shared `RuntimeConfig.reasoningEffort`); Pi's `off` / `minimal` and Kimi Code's live only here. */
    val reasoningEffort: String? = null,
    /** The saved fast mode (shared `RuntimeConfig.mode`). */
    val mode: AgentRuntimeModeWireDto? = null,
    /** The saved Advanced env vars (`RuntimeConfig.envVars`, slock #16606). */
    val envVars: Map<String, JsonElement>? = null
)

/**
 * Shared `RuntimeModeConfig`: `{kind:"default"}` or `{kind:"fast", serviceTier?}`. Only the kind is
 * read: a Codex speed tier (`serviceTier`) is fast mode too, as the web profile shows it.
 */
@Serializable
private data class AgentRuntimeModeWireDto(
    val kind: String? = null
) {
    /**
     * `fast` or `default`, as the server's hydration reads a saved mode (shared `parseModeConfig`):
     * any other kind is Default there, so it is here, and it is reported, never dropped silently.
     */
    fun toReadKind(): String =
        when (kind) {
            "fast" -> "fast"
            "default" -> "default"
            else -> {
                reportUnknownTypeDropped("agent_runtime_config", "mode_kind", kind, fallback = "default")
                "default"
            }
        }
}

@Serializable
private data class AgentRuntimeProviderWireDto(
    val kind: String? = null,
    val providerId: String? = null,
    val apiUrl: String? = null,
    val apiKey: String? = null,
    val baseUrl: String? = null,
    val connectionId: String? = null,
    val supportsImageInput: Boolean = false
) {
    /**
     * Agent reads are projections, not secret-recovery surfaces. Built-in keys are
     * write-only on the server; even if a malformed/legacy response contains bytes,
     * retain only the non-secret provider identity and replace the key with blank.
     */
    fun toReadProjection(runtime: String?): RuntimeProviderConfig? {
        return when (kind?.trim()?.lowercase()) {
            "default" -> RuntimeProviderConfig.Default
            "custom" -> {
                val cleanUrl = apiUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
                RuntimeProviderConfig.Custom(cleanUrl, apiKey.orEmpty())
            }
            "preset" -> {
                if (runtime != "builtin") return null
                val cleanProviderId = providerId?.trim()?.takeIf { it.isNotBlank() } ?: return null
                RuntimeProviderConfig.Preset(cleanProviderId, apiKey = "")
            }
            "gateway" -> {
                if (runtime != "builtin") return null
                val cleanProviderId = providerId?.trim()?.takeIf { it.isNotBlank() } ?: return null
                val cleanBaseUrl = baseUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
                RuntimeProviderConfig.Gateway(
                    providerId = cleanProviderId,
                    baseUrl = cleanBaseUrl,
                    apiKey = "",
                    supportsImageInput = supportsImageInput
                )
            }
            "pi-builtin" -> {
                if (runtime != "pi" && runtime != "pi-sdk") return null
                val cleanProviderId = providerId?.trim()?.takeIf { it.isNotBlank() } ?: return null
                RuntimeProviderConfig.PiBuiltin(cleanProviderId, apiKey.orEmpty())
            }
            "connection" -> {
                if (runtime != "builtin") return null
                val cleanConnectionId = connectionId?.trim()?.takeIf { it.isNotBlank() } ?: return null
                RuntimeProviderConfig.Connection(cleanConnectionId)
            }
            else -> {
                reportUnknownTypeDropped("agent_runtime_provider", "provider_kind", kind)
                null
            }
        }
    }
}

@Serializable
private data class AgentRuntimeModelWireDto(
    val kind: String? = null,
    val id: String? = null,
    val name: String? = null
) {
    fun normalizedKindOrNull(): String? =
        kind?.trim()?.lowercase()?.takeIf { it == "preset" || it == "custom" }

    fun valueOrNull(): String? =
        when (normalizedKindOrNull()) {
            "preset" -> id?.trim()?.takeIf { it.isNotBlank() }
            "custom" -> name?.trim()?.takeIf { it.isNotBlank() }
            else -> null
        }
}

private fun Map<String, JsonElement>.toAgentEnvVars(): Map<String, String> =
    entries
        .mapNotNull { (key, value) ->
            val cleanKey = key.trim().takeIf { it.isNotBlank() } ?: return@mapNotNull null
            cleanKey to ((value as? JsonPrimitive)?.contentOrNull ?: value.toString())
        }
        .sortedBy { it.first }
        .toMap()

private fun Map<String, JsonElement>.toOrderedAgentEnvVars(): Map<String, String> {
    val ordered = LinkedHashMap<String, String>()
    for ((key, value) in entries) {
        val cleanKey = key.trim().takeIf { it.isNotBlank() } ?: continue
        ordered[cleanKey] = (value as? JsonPrimitive)?.contentOrNull ?: value.toString()
    }
    return ordered
}

private fun AgentCreatorWireDto.toDomain(): AgentCreatorSummary? {
    if (id.isBlank() || name.isBlank()) return null
    return AgentCreatorSummary(
        type = type,
        id = id,
        name = name,
        displayName = displayName,
        avatarUrl = avatarUrl
    )
}

@Serializable
private data class AgentCreatedWireDto(
    val id: String,
    val name: String? = null,
    val displayName: String? = null,
    val avatarUrl: String? = null,
    val runtime: String? = null,
    val external: Boolean? = null,
    val status: String? = null
) {
    fun toDomain(): AgentCreatedSummary? {
        val resolvedName = displayName?.takeIf { it.isNotBlank() } ?: name?.takeIf { it.isNotBlank() }
        if (id.isBlank() || resolvedName.isNullOrBlank()) return null
        return AgentCreatedSummary(
            id = id,
            name = name ?: resolvedName,
            displayName = displayName,
            avatarUrl = avatarUrl,
            runtime = runtime,
            status = status,
            isExternal = isExternalAgent(external, runtime)
        )
    }
}

@Serializable
private data class AgentRuntimeProfileDto(
    val current: AgentRuntimeProfileCurrentDto? = null
)

@Serializable
private data class AgentRuntimeProfileCurrentDto(
    val machineId: String? = null,
    val machineName: String? = null,
    val runtime: String? = null,
    val model: String? = null,
    val reasoningEffort: String? = null,
    val executionMode: String? = null,
    val daemonVersion: String? = null,
    /** Shared `AgentRuntimeProfileReport.workspacePathRef`: `AgentRuntimeProfileRef | string | null`. */
    val workspacePathRef: JsonElement? = null
)

/** Web `runtimeProfileRefPath`: the ref's `path` (or the ref itself when it is a string), trimmed. */
private fun JsonElement?.runtimeProfileRefPath(): String? {
    val ref = this ?: return null
    val raw =
        when (ref) {
            is JsonPrimitive -> ref.contentOrNull
            is kotlinx.serialization.json.JsonObject -> (ref["path"] as? JsonPrimitive)?.contentOrNull
            else -> null
        }
    return raw?.trim()?.takeIf { it.isNotEmpty() }
}

@Serializable
private data class AgentCommandResponseDto(val ok: Boolean)

@Serializable
private data class AgentScopesWireDto(
    val agentId: String,
    val granted: List<String>,
    val mode: String = "default",
    val revision: Long = 0L,
    val updatedAt: String? = null
)

@Serializable
private data class AgentScopesUpdateDto(
    val scopes: List<String> = emptyList()
)

private fun AgentScopesWireDto.toScopeSet(agentId: MemberId): AgentScopeSet =
    AgentScopeSet(
        agentId = agentId,
        granted = granted,
        mode = mode,
        revision = revision,
        updatedAt = updatedAt
    )

@Serializable
private data class AgentDmWireDto(val id: String)

@Serializable
private data class AgentActivityWireDto(val id: String)

@Serializable
private data class AgentWorkspaceFilesResponseDto(
    val files: List<AgentWorkspaceFileEntryDto>,
)

@Serializable
private data class AgentWorkspaceFileEntryDto(val path: String)

@Serializable
private data class AgentWorkspaceFileReadDto(
    val path: String,
    val content: String? = null,
    val binary: Boolean? = null,
    val size: Long? = null,
)

@Serializable
private data class AgentSkillsResponseDto(
    val global: List<AgentSkillEntryDto>,
    val workspace: List<AgentSkillEntryDto>,
)

@Serializable
private data class AgentSkillEntryDto(val name: String? = null)

@Serializable
private data class AgentScopesResponseDto(
    val agentId: String? = null,
    val granted: List<String>,
    val revision: Long? = null,
)

@Serializable
private data class AgentLoginTokenResponseDto(
    val credentialId: String? = null,
    val apiKey: String? = null,
    val scopes: List<String> = emptyList(),
)

@Serializable
private data class AgentCredentialRowDto(
    val id: String,
    val name: String? = null,
    val createdAt: String,
    val lastUsedAt: String? = null,
    val revokedAt: String? = null,
)

@Serializable
private data class AgentCredentialListResponseDto(
    val agentId: String,
    val credentials: List<AgentCredentialRowDto>,
)

@Serializable
private data class AgentCredentialCreateRequestDto(
    val name: String,
    val replacesCredentialId: String? = null,
)

@Serializable
private data class ExternalSetupMethodRequestDto(val method: String)

@Serializable
private data class AgentBootstrapTokenResponseDto(
    val tokenId: String? = null,
    val tokenPrefix: String? = null,
    val bootstrapToken: String? = null,
    val scopes: List<String> = emptyList(),
)

// ── Request bodies ──

@Serializable
@RaftCoreInternalApi data class CreateAgentBody(
    val name: String,
    val description: String? = null,
    val runtime: String? = null,
    val machineId: String? = null,
    val avatarUrl: String? = null,
    /**
     * Indicates this create call comes from the external-agent flow (no Computer).
     * Mirrors React `CreateAgentDialog` `external` flag.
     */
    val external: Boolean? = null,
    /** Cloud agent: the provider runs it, with [external] true (web `provider`, `hostedModel`). */
    val provider: String? = null,
    val hostedModel: String? = null,
    val actionCardMessageId: String? = null,
    val actionCardConfirmationVersion: Int? = null,
)

@Serializable
@RaftCoreInternalApi data class UpdateAgentBody(
    val displayName: String? = null,
    val description: String? = null,
    val avatarUrl: String? = null,
    val model: String? = null,
    val runtime: String? = null,
    val reasoningEffort: String? = null,
    val envVars: Map<String, String>? = null,
    val restartMode: String? = null
)

@Serializable
@RaftCoreInternalApi data class ResetAgentBody(val mode: String)

@Serializable
@RaftCoreInternalApi data class AssignAgentMachineBody(val machineId: String?)

@Serializable
@RaftCoreInternalApi data class UpdateAgentScopesBody(val scopes: List<String>? = null, val mode: String? = null)

@Serializable
@RaftCoreInternalApi data class IssueAgentBootstrapTokenBody(val scopes: List<String>? = null, val ttlMs: Long? = null)

// task #186: create requests must match the web wire shape — absent optional
// fields are OMITTED, never serialized as explicit `null`. The server treats an
// explicit `"formDefinitionRef":null` as present-but-invalid (routes/agents.ts
// validates any non-undefined value), which 409s every non-Built-in create and
// 400s external creates. Encoding-only; response decoding stays on agentsApiJson.
private val agentsApiCreateBodyJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    coerceInputValues = true
    explicitNulls = false
}

@RaftCoreInternalApi fun buildCreateAgentBody(body: CreateAgentBody): String = agentsApiCreateBodyJson.encodeToString(body)

/** Runtime form v2 create: the create body plus `formDefinitionRef {protocolVersion:2}` and `formValues`. */
@RaftCoreInternalApi fun buildCreateAgentV2Body(body: CreateAgentBody, submit: RuntimeFormV2SubmitBody): String =
    agentsApiCreateBodyJson.encodeToJsonElement(CreateAgentBody.serializer(), body)
        .jsonObject
        .withRuntimeFormV2(submit)
        .toString()
@RaftCoreInternalApi fun buildUpdateAgentBody(body: UpdateAgentBody): String = agentsApiJson.encodeToString(body)
@RaftCoreInternalApi fun buildResetAgentBody(mode: String): String = agentsApiJson.encodeToString(ResetAgentBody(mode))
@RaftCoreInternalApi fun buildAssignAgentMachineBody(machineId: String?): String =
    agentsApiJson.encodeToString(AssignAgentMachineBody(machineId = machineId))
@RaftCoreInternalApi fun buildUpdateAgentScopesBody(body: UpdateAgentScopesBody): String = agentsApiJson.encodeToString(body)
@RaftCoreInternalApi fun buildIssueAgentBootstrapTokenBody(body: IssueAgentBootstrapTokenBody): String =
    agentsApiJson.encodeToString(body)
