package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.MemberId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.time.Instant

// Moving an agent to another server on the same Computer (`#wg-mobile-sync:#603`,
// botiverse/slock `#19920` / `#19923`, `docs/contracts/agent-server-move.md`):
// - GET  /api/agents/:id/server-move         -> `{ move: AgentServerMoveView | null }`
// - GET  /api/agents/:id/server-move/targets -> `AgentServerMoveTargets`
// - POST /api/agents/:id/server-move/check   -> `AgentServerMoveCheck`
// - POST /api/agents/:id/server-move         -> 202 `{ move: AgentServerMoveView | null }`
// - POST /api/agents/:id/server-move/cancel  -> `{ move: AgentServerMoveView | null }`

/** How often an active server move is polled while shown (web `POLL_MS = 5_000`). */
@RaftCoreInternalApi const val AGENT_SERVER_MOVE_POLL_MS: Long = 5_000L

/** How long a failed server move stays visible to the person who started it (web `FAILED_SHOWN_MS = 24h`). */
@RaftCoreInternalApi const val AGENT_SERVER_MOVE_FAILED_SHOWN_MS: Long = 24L * 60L * 60_000L

/** Debounce before calling `POST /api/agents/:id/server-move/check` (web `CHECK_DELAY_MS = 400`). */
@RaftCoreInternalApi const val AGENT_SERVER_MOVE_CHECK_DELAY_MS: Long = 400L

/** Lifecycle state of a server move (slock `AGENT_SERVER_MOVE_STATES`). */
@RaftCoreInternalApi enum class AgentServerMoveState(val wireValue: String) {
    Stopping("stopping"),
    Copying("copying"),
    Completed("completed"),
    Failed("failed"),
    Canceled("canceled");

    /** Active states where the move is still running (`ACTIVE_AGENT_SERVER_MOVE_STATES`). */
    val isActive: Boolean
        get() = this == Stopping || this == Copying

    companion object {
        fun fromWire(raw: String?): AgentServerMoveState? {
            val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.wireValue == trimmed }
        }
    }
}

/**
 * Refusal and end codes emitted by the server-move routes and worker
 * (`packages/server/src/routes/agentServerMoveRoutes.ts`, `request.ts`, `eligibility.ts`,
 * and `packages/shared/src/agentServerMove.ts`).
 */
@RaftCoreInternalApi object AgentServerMoveErrorCodes {
    const val FeatureDisabled = "FEATURE_DISABLED"
    const val AgentNotFound = "agent_not_found"
    const val InsufficientRole = "insufficient_role"
    const val MoveRequestInvalid = "move_request_invalid"
    const val AgentKindCannotMove = "agent_kind_cannot_move"
    const val AgentNotOnComputer = "agent_not_on_computer"
    const val AgentModelConnection = "agent_model_connection"
    const val AgentMoving = "agent_moving"
    const val MoveTargetNotFound = "move_target_not_found"
    const val MoveTargetForbidden = "move_target_forbidden"
    const val MovePlanRequired = "move_plan_required"
    const val MoveTargetFull = "move_target_full"
    const val ComputerUpgradeRequired = "computer_upgrade_required"
    const val ComputerOffline = "computer_offline"
    const val ComputerNotAllowed = "computer_not_allowed"
    const val RuntimeUnavailable = "runtime_unavailable"
    const val SameComputerNotFound = "same_computer_not_found"
    const val WorkspaceNotClaimed = "workspace_not_claimed"
    const val NotThisServersAgent = "not_this_servers_agent"
    const val ComputerNotReady = "computer_not_ready"
    const val AgentNameTaken = "agent_name_taken"
    const val EnvVarsChanged = "env_vars_changed"
    const val AgentChanged = "agent_changed"
    const val MoveNotFound = "move_not_found"
    const val MoveEnded = "move_ended"
    const val ArchiveMigrationActive = "archive_migration_active"

    // End / daemon failure codes (AGENT_SERVER_MOVE_END_CODES + AGENT_SERVER_MOVE_FAILURE_CODES)
    const val TimedOut = "timed_out"
    const val NotAllowed = "not_allowed"
    const val AgentLimit = "agent_limit"
    const val NameTaken = "name_taken"
    const val ServerUnavailable = "server_unavailable"
    const val ServerUnknown = "server_unknown"
    const val GrantMissing = "grant_missing"
    const val GrantMismatch = "grant_mismatch"
    const val GrantExpired = "grant_expired"
    const val AgentNotStopped = "agent_not_stopped"
    const val TargetExists = "target_exists"
    const val DiskFull = "disk_full"
    const val MemoryUnreadable = "memory_unreadable"
    const val TooManyFiles = "too_many_files"
    const val CopyFailed = "copy_failed"
}

/** Target server metadata (`AgentServerMoveServer`). */
@RaftCoreInternalApi data class AgentServerMoveServer(
    val id: String,
    val name: String,
    val slug: String,
)

/** Destination details revealed ONLY to the person who initiated the move (`AgentServerMoveView.to`). */
@RaftCoreInternalApi data class AgentServerMoveDestinationView(
    val server: AgentServerMoveServer,
    val agentId: String,
    val agentName: String,
)

/** Latest server-move projection for an agent (`AgentServerMoveView`). */
@RaftCoreInternalApi data class AgentServerMoveView(
    val id: String,
    val state: AgentServerMoveState,
    val startedAt: String,
    val deadlineAt: String,
    val endedAt: String? = null,
    val failureCode: String? = null,
    val to: AgentServerMoveDestinationView? = null,
)

/** Wrapper allowing `{ "move": null }` to be distinguished from malformed JSON. */
@RaftCoreInternalApi data class AgentServerMoveEnvelope(
    val move: AgentServerMoveView?,
)

/** Eligible destination servers and agent env var names (`AgentServerMoveTargets`). */
@RaftCoreInternalApi data class AgentServerMoveTargets(
    val servers: List<AgentServerMoveServer>,
    val envVarNames: List<String>,
)

/** Pre-flight check result (`AgentServerMoveCheck`). */
@RaftCoreInternalApi data class AgentServerMoveCheck(
    val server: AgentServerMoveServer,
    val computerName: String,
    val nameAvailable: Boolean,
)

/** Whether [move] is currently running (`stopping` or `copying`, web `isActiveServerMove`). */
@RaftCoreInternalApi fun isActiveServerMove(move: AgentServerMoveView?): Boolean =
    move?.state?.isActive == true

/**
 * Whether the Computer panel has something to say of [move] (web `serverMoveShown`):
 * either it is running, or it failed within the last 24 hours for the person who started it
 * (`to != null` — other managers do not learn which server it was headed to).
 */
@RaftCoreInternalApi fun isAgentServerMoveShown(
    move: AgentServerMoveView?,
    nowEpochMillis: Long,
): Boolean {
    if (move == null) return false
    if (isActiveServerMove(move)) return true
    if (move.state != AgentServerMoveState.Failed || move.to == null) return false
    val endedAt = move.endedAt?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    val endedMs = runCatching { Instant.parse(endedAt).toEpochMilliseconds() }.getOrNull() ?: return false
    return nowEpochMillis - endedMs < AGENT_SERVER_MOVE_FAILED_SHOWN_MS
}

/**
 * Builds the Raft web URL for the moved agent on its destination server
 * (`/s/<slug>/agent/<agentId>`), or null when [webBaseUrl] is unavailable.
 */
@RaftCoreInternalApi fun agentServerMoveTargetUrl(
    webBaseUrl: String?,
    to: AgentServerMoveDestinationView,
): String? {
    val base = webBaseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
    val slug = to.server.slug.trim().takeIf { it.isNotEmpty() } ?: return null
    val agentId = to.agentId.trim().takeIf { it.isNotEmpty() } ?: return null
    return "$base/s/${slug.percentEncode()}/agent/${agentId.percentEncode()}"
}

/**
 * Mirrors `showableRefusalSentence` in `botiverse/slock` `packages/shared/src/refusal.ts`
 * (delegating to the KMP-safe implementation in [showableRefusalSentence]).
 */
@RaftCoreInternalApi fun showableServerMoveRefusalSentence(raw: String?): String? =
    showableRefusalSentence(raw)

/**
 * Mirrors web `refusalSentenceOf` (`packages/web/src/utils/apiErrorResponse.ts`):
 * returns the server's 4xx refusal sentence when showable, else null so the caller shows its
 * short localized fallback (or stays silent on a failed `/check`).
 * Never surfaces 401, 5xx, transport errors, or bare error codes.
 */
@RaftCoreInternalApi fun agentServerMoveRefusalSentence(result: DataResult<*>): String? =
    when (result) {
        is DataResult.Error -> {
            val status = result.error.httpStatus
            if (status != null && status in 400..499 && status != 401) {
                showableServerMoveRefusalSentence(result.error.serverMessage)
            } else {
                null
            }
        }
        is DataResult.NoPermission -> {
            val code = result.blocker.code.trim().lowercase()
            if (code == "auth_required" || code == "http_401" || code.isAuthSessionErrorCode()) {
                null
            } else {
                showableServerMoveRefusalSentence(result.blocker.serverMessage)
            }
        }
        is DataResult.Content,
        is DataResult.Empty -> null
    }

// ── Wire DTOs & JSON serialization ──

private val agentServerMoveJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

@Serializable
private data class AgentServerMoveServerWireDto(
    val id: String? = null,
    val name: String? = null,
    val slug: String? = null,
) {
    fun toModel(): AgentServerMoveServer? {
        val cleanId = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanName = name?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanSlug = slug?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return AgentServerMoveServer(id = cleanId, name = cleanName, slug = cleanSlug)
    }
}

@Serializable
private data class AgentServerMoveDestinationWireDto(
    val server: AgentServerMoveServerWireDto? = null,
    val agentId: String? = null,
    val agentName: String? = null,
) {
    fun toModel(): AgentServerMoveDestinationView? {
        val resolvedServer = server?.toModel() ?: return null
        val cleanAgentId = agentId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanAgentName = agentName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return AgentServerMoveDestinationView(
            server = resolvedServer,
            agentId = cleanAgentId,
            agentName = cleanAgentName,
        )
    }
}

@Serializable
private data class AgentServerMoveViewWireDto(
    val id: String? = null,
    val state: String? = null,
    val startedAt: String? = null,
    val deadlineAt: String? = null,
    val endedAt: String? = null,
    val failureCode: String? = null,
    val to: AgentServerMoveDestinationWireDto? = null,
) {
    fun toModel(): AgentServerMoveView? {
        val cleanId = id?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val parsedState = AgentServerMoveState.fromWire(state) ?: return null
        val cleanStartedAt = startedAt?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cleanDeadlineAt = deadlineAt?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return AgentServerMoveView(
            id = cleanId,
            state = parsedState,
            startedAt = cleanStartedAt,
            deadlineAt = cleanDeadlineAt,
            endedAt = endedAt?.trim()?.takeIf { it.isNotEmpty() },
            failureCode = failureCode?.trim()?.takeIf { it.isNotEmpty() },
            to = to?.toModel(),
        )
    }
}

@Serializable
private data class AgentServerMoveEnvelopeWireDto(
    val move: AgentServerMoveViewWireDto? = null,
)

@Serializable
private data class AgentServerMoveTargetsWireDto(
    val servers: List<AgentServerMoveServerWireDto>? = null,
    val envVarNames: List<String>? = null,
)

@Serializable
private data class AgentServerMoveCheckWireDto(
    val server: AgentServerMoveServerWireDto? = null,
    val computerName: String? = null,
    val nameAvailable: Boolean? = null,
)

@Serializable
private data class AgentServerMoveCheckRequestDto(
    val serverId: String,
    val name: String,
)

@Serializable
private data class AgentServerMoveStartRequestDto(
    val serverId: String,
    val name: String,
    val envVarNames: List<String>,
)

@Serializable
private data class AgentServerMoveCancelRequestDto(
    val moveId: String,
)

@RaftCoreInternalApi fun parseSharedAgentServerMoveEnvelope(bodyText: String): AgentServerMoveEnvelope? =
    runCatching {
        val dto = agentServerMoveJson.decodeFromString(AgentServerMoveEnvelopeWireDto.serializer(), bodyText)
        val rawMove = dto.move
        if (rawMove == null) {
            AgentServerMoveEnvelope(move = null)
        } else {
            val parsed = rawMove.toModel() ?: return@runCatching null
            AgentServerMoveEnvelope(move = parsed)
        }
    }.getOrNull()

@RaftCoreInternalApi fun parseSharedAgentServerMoveTargets(bodyText: String): AgentServerMoveTargets? =
    runCatching {
        val dto = agentServerMoveJson.decodeFromString(AgentServerMoveTargetsWireDto.serializer(), bodyText)
        val servers = dto.servers?.mapNotNull { it.toModel() } ?: return@runCatching null
        val envVarNames = dto.envVarNames?.mapNotNull { it.trim().takeIf(String::isNotEmpty) } ?: emptyList()
        AgentServerMoveTargets(servers = servers, envVarNames = envVarNames)
    }.getOrNull()

@RaftCoreInternalApi fun parseSharedAgentServerMoveCheck(bodyText: String): AgentServerMoveCheck? =
    runCatching {
        val dto = agentServerMoveJson.decodeFromString(AgentServerMoveCheckWireDto.serializer(), bodyText)
        val server = dto.server?.toModel() ?: return@runCatching null
        val computerName = dto.computerName?.trim()?.takeIf { it.isNotEmpty() } ?: return@runCatching null
        val nameAvailable = dto.nameAvailable ?: return@runCatching null
        AgentServerMoveCheck(server = server, computerName = computerName, nameAvailable = nameAvailable)
    }.getOrNull()

@RaftCoreInternalApi fun agentServerMoveCheckRequestBody(serverId: String, name: String): String =
    agentServerMoveJson.encodeToString(AgentServerMoveCheckRequestDto(serverId = serverId, name = name))

@RaftCoreInternalApi fun agentServerMoveStartRequestBody(
    serverId: String,
    name: String,
    envVarNames: List<String>,
): String =
    agentServerMoveJson.encodeToString(
        AgentServerMoveStartRequestDto(serverId = serverId, name = name, envVarNames = envVarNames)
    )

@RaftCoreInternalApi fun agentServerMoveCancelRequestBody(moveId: String): String =
    agentServerMoveJson.encodeToString(AgentServerMoveCancelRequestDto(moveId = moveId))

/** Network boundary for moving an agent to another server on the same Computer. */
@RaftCoreInternalApi interface AgentServerMoveDataSource {
    suspend fun fetchServerMove(
        agentId: MemberId,
        priority: DataRequestPriority = DataRequestPriority.Background,
    ): DataResult<AgentServerMoveView?>

    suspend fun fetchServerMoveTargets(agentId: MemberId): DataResult<AgentServerMoveTargets>

    suspend fun checkServerMove(
        agentId: MemberId,
        serverId: String,
        name: String,
    ): DataResult<AgentServerMoveCheck>

    suspend fun startServerMove(
        agentId: MemberId,
        serverId: String,
        name: String,
        envVarNames: List<String>,
    ): DataResult<AgentServerMoveView?>

    suspend fun cancelServerMove(
        agentId: MemberId,
        moveId: String,
    ): DataResult<AgentServerMoveView?>

    suspend fun runningWorkers(agentId: MemberId): DataResult<AgentWorkersReadSnapshot?> =
        DataResult.Content(null)
}

/** Snapshot exposed by [AgentServerMoveWatcher] for one watched agent. */
@RaftCoreInternalApi data class AgentServerMoveWatchSnapshot(
    val agentId: MemberId? = null,
    val move: AgentServerMoveView? = null,
)

/**
 * Watches an agent's latest server move (`useAgentServerMove.ts` parity):
 * - Reads immediately while [enabled] is true, and again whenever [rowMoving] flips or [refresh] is called.
 * - Polls every [pollMs] (default 5 s) while the move is active, or after a failed read if a move
 *   may still be running (`rowMoving` or the last successful read for this agent was active).
 * - Never clears an already-shown running move on a transient read error.
 * - Exposes `null` immediately when [enabled] turns false or when bound to a different agent.
 */
@RaftCoreInternalApi class AgentServerMoveWatcher(
    private val dataSource: AgentServerMoveDataSource,
    private val scope: CoroutineScope,
    private val pollMs: Long = AGENT_SERVER_MOVE_POLL_MS,
) {
    private val _state = MutableStateFlow(AgentServerMoveWatchSnapshot())
    val state: StateFlow<AgentServerMoveWatchSnapshot> = _state.asStateFlow()

    private var runningForAgentId: MemberId? = null
    private var currentAgentId: MemberId? = null
    private var currentEnabled: Boolean = false
    private var currentRowMoving: Boolean = false
    private var watchJob: Job? = null

    fun bind(
        agentId: MemberId,
        enabled: Boolean,
        rowMoving: Boolean = false,
    ) {
        val changed =
            currentAgentId != agentId ||
                currentEnabled != enabled ||
                currentRowMoving != rowMoving
        if (!changed && (watchJob?.isActive == true || !enabled)) return
        currentAgentId = agentId
        currentEnabled = enabled
        currentRowMoving = rowMoving
        restartLoop()
    }

    fun refresh() {
        if (!currentEnabled || currentAgentId == null) return
        restartLoop()
    }

    fun stop() {
        watchJob?.cancel()
        watchJob = null
        currentEnabled = false
    }

    private fun restartLoop() {
        watchJob?.cancel()
        watchJob = null
        val agentId = currentAgentId
        if (!currentEnabled || agentId == null) {
            if (_state.value.move != null || _state.value.agentId != null) {
                _state.value = AgentServerMoveWatchSnapshot()
            }
            return
        }
        if (_state.value.agentId != agentId) {
            _state.value = AgentServerMoveWatchSnapshot(agentId = agentId, move = null)
        }
        val initialRowMoving = currentRowMoving
        watchJob =
            scope.launch {
                var mayRun = initialRowMoving || runningForAgentId == agentId
                while (true) {
                    val result =
                        try {
                            dataSource.fetchServerMove(agentId)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (_: Throwable) {
                            DataResult.Error(ScreenError(AgentControlErrorCodes.NetworkError))
                        }
                    if (result is DataResult.Content) {
                        val move = result.data
                        mayRun = isActiveServerMove(move)
                        runningForAgentId = if (mayRun) agentId else null
                        _state.value = AgentServerMoveWatchSnapshot(agentId = agentId, move = move)
                    }
                    // On failure, preserve existing state and keep polling if a move may be running.
                    if (!mayRun) break
                    delay(pollMs)
                }
            }
    }
}
