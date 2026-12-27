package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

// Agent migration (move an agent to another computer or to the cloud).
// botiverse/slock 7d349b509d6511eb922f7870099017fdda0d3f61:
//  - routes/agents.ts: GET /agents/:id/migration (serializeOwnerMigrationStatus
//    + `hosted` from getHostedMigrationReview), POST /agents/:id/migrate,
//    POST /agents/:id/migration/cancel, POST /agents/:id/migration/confirm-hosted
//  - shared/src/agentMigration.ts: AGENT_MIGRATION_STATES, progress types
//  - web components/agentMigration/{state,realtime,presentation}.ts
// sourceDrain (#14221/#14230) and the agent's own retry (#14275): botiverse/slock staging
// 0e8b4fab7440307f58c64e3448e820f517359194 (routes/agents.ts serializeOwnerMigrationStatus +
// retryComparison, services/agentMigrationRetry.ts, shared/src/agentMigration.ts).
// sourceDrainUntil: botiverse/slock staging 7a631c0ffe9bf219129165049114f193d7098a29 (routes/agents.ts
// serializeOwnerMigrationStatus, services/agentMigrationService.ts `sourceDrainUntil`).
private val migrationJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}
private val migrationRequestJson = Json { explicitNulls = false }

@Serializable
@RaftCoreInternalApi data class AgentMigrationSourceBuildProgress(
    val phase: String? = null,
    val files: Long = 0,
    val bytes: Long = 0
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationTransferProgress(
    val receivedBytes: Long = 0,
    val totalBytes: Long = 0,
    val receivedChunks: Long = 0,
    val totalChunks: Long = 0
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationHostedSkipGroup(
    val reason: String,
    val count: Int = 0,
    val bytes: Long = 0,
    val largestPaths: List<String> = emptyList()
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationHostedImportSummary(
    val importedFileCount: Int = 0,
    val importedBytes: Long = 0,
    val skipped: List<AgentMigrationHostedSkipGroup> = emptyList()
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationHostedReview(
    val provider: String? = null,
    val hostedModel: String? = null,
    val reviewReadyAt: String? = null,
    val reviewConfirmedAt: String? = null,
    val importSummary: AgentMigrationHostedImportSummary? = null
)

/** One migration as `GET /agents/:id/migration` reports it (web `AgentMigrationNotice`). */
@Serializable
@RaftCoreInternalApi data class AgentMigrationNotice(
    val agentId: String,
    val migrationRef: String,
    val state: String,
    val revision: Int = 0,
    val sourceMachineId: String? = null,
    val targetKind: String? = null,
    val targetMachineId: String? = null,
    val failureReason: String? = null,
    val abortReason: String? = null,
    val transportErrorCode: String? = null,
    val transportErrorMessage: String? = null,
    val transportLostAt: String? = null,
    val prepDeadlineAt: String? = null,
    val sourceQuiescedAt: String? = null,
    /**
     * Until when the source waits for the agent to finish its current work before it stops it
     * (ISO; server `sourceDrainUntil(row)`): null once quiesced, or when the source stops at once.
     * REST only: the realtime payload does not carry it.
     */
    val sourceDrainUntil: String? = null,
    val sourceBuildProgress: AgentMigrationSourceBuildProgress? = null,
    val transferProgress: AgentMigrationTransferProgress? = null,
    val transferDeadlineAt: String? = null,
    val transportControlRegisteredAt: String? = null,
    val readyAt: String? = null,
    val flippedAt: String? = null,
    val arrivedAt: String? = null,
    val completedAt: String? = null,
    val abortedAt: String? = null,
    val canceledAt: String? = null,
    val cancelNeedsAttention: Boolean = false,
    val cancelErrorCode: String? = null,
    val createdAt: String? = null,
    val updatedAt: String? = null,
    /** Who started it, while they are still a member of this server (botiverse/slock #10951); null otherwise. */
    val initiatedBy: AgentMigrationInitiator? = null,
    val hosted: AgentMigrationHostedReview? = null,
    /**
     * What a stopping source waits for before it stops the agent, and until when (botiverse/slock
     * #14221 `sourceDrainOf`, shared `AgentMigrationSourceDrain`); null once quiesced or unreported.
     */
    val sourceDrain: AgentMigrationSourceDrain? = null,
    /**
     * Two-pass move (botiverse/slock #17795, `#wg-agent-migration:#32` PR 6): the source has begun
     * pass 1 and it is still running, so the workspace is copied ahead while the agent keeps
     * working. REST only; false for single-pass moves or older servers.
     */
    val precopyCopyingAhead: Boolean = false,
    /** The agent's own retry of a migration that failed for size (`raft migration retry`, #14275): the failed one's id. */
    val retryOfMigrationId: String? = null,
    /** The agent that retried it (#14275). */
    val triggeredByAgentId: String? = null,
    /** For a retry: the failed attempt's size next to this one's (server `agentMigrationRetryComparison`). */
    val retryComparison: AgentMigrationRetryComparison? = null,
    /** When someone closed this failed move's card (`POST agents/:id/migration/dismiss`, #16161); null while it shows. */
    val dismissedAt: String? = null,
    /**
     * #proj-raft-computer:#135 (slock #16567): a completed Computer move whose agent could not
     * answer on the target, and why (`needs_login`, `credential_invalid`, `usage_limit`,
     * `first_turn_failed`, `not_ready`); null or absent otherwise.
     */
    val cannotRespond: String? = null
)

/** Shared `AGENT_MIGRATION_CANNOT_RESPOND_REASONS` (slock #16567). */
@RaftCoreInternalApi enum class AgentMigrationCannotRespondReason(val wire: String) {
    NeedsLogin("needs_login"),
    CredentialInvalid("credential_invalid"),
    UsageLimit("usage_limit"),
    FirstTurnFailed("first_turn_failed"),
    NotReady("not_ready"),
    ;

    companion object {
        fun fromWire(value: String?): AgentMigrationCannotRespondReason? = entries.firstOrNull { it.wire == value }
    }
}

/** Parsed [AgentMigrationNotice.cannotRespond]; null when absent or unrecognized. */
@RaftCoreInternalApi val AgentMigrationNotice.cannotRespondReason: AgentMigrationCannotRespondReason?
    get() = AgentMigrationCannotRespondReason.fromWire(cannotRespond)

/** Shared `AgentMigrationSourceDrain`: `waitingFor` is `turn`, `background_tasks`, `queued_input`, `other` or null. */
@Serializable
@RaftCoreInternalApi data class AgentMigrationSourceDrain(
    val until: String,
    val waitingFor: String? = null,
    val reportedAt: String? = null
)

/** Shared `AGENT_MIGRATION_SOURCE_DRAIN_WAITING_FOR`; a value outside it reads as [Other], as the server folds it. */
@RaftCoreInternalApi enum class AgentMigrationSourceDrainWaitingFor(val wire: String) {
    Turn("turn"),
    BackgroundTasks("background_tasks"),
    QueuedInput("queued_input"),
    Other("other"),
    ;

    companion object {
        /** Web `drain.waitingFor ?? "other"`. */
        fun of(value: String?): AgentMigrationSourceDrainWaitingFor = entries.firstOrNull { it.wire == value } ?: Other
    }
}

/** Server `AgentMigrationRetryComparison` (services/agentMigrationRetry.ts). */
@Serializable
@RaftCoreInternalApi data class AgentMigrationRetryComparison(
    val previousFailure: AgentMigrationRetryPreviousFailure? = null,
    val packed: AgentMigrationRetryPacked? = null
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationRetryPreviousFailure(
    val code: String,
    val entries: Long? = null,
    val bytes: Long? = null,
    val bytesIsLowerBound: Boolean = false
)

@Serializable
@RaftCoreInternalApi data class AgentMigrationRetryPacked(
    val files: Long,
    val bytes: Long,
    val final: Boolean = false
)

/** `GET /agents/:id/migration` `migration.initiatedBy` (routes/agents.ts at botiverse/slock 24873fd5be37). */
@Serializable
@RaftCoreInternalApi data class AgentMigrationInitiator(
    val id: String,
    val name: String,
    val displayName: String? = null
) {
    /** Web `lastMigrationFacts`: the display name, else the name. */
    val label: String
        get() = displayName?.takeIf { it.isNotBlank() } ?: name
}

@Serializable
private data class AgentMigrationStatusResponseDto(val migration: AgentMigrationNotice? = null)

@Serializable
private data class AgentMigrationStartPreflightDto(val kind: String? = null)

@Serializable
private data class AgentMigrationStartResponseDto(
    /** Null when the agent was placed without its source (`outcome: "placed_without_source"`). */
    val migrationRef: String? = null,
    val state: String,
    val outcome: String? = null,
    val targetMachineId: String? = null,
    /** #proj-raft-computer:#135 (slock #16567): target preflight answer, when asked (a move with a source). */
    val preflight: AgentMigrationStartPreflightDto? = null
)

@Serializable
private data class AgentMigrationHostedTargetDto(
    val kind: String,
    val hostedModel: String? = null
)

@Serializable
private data class AgentMigrationStartRequestDto(
    val targetComputer: String? = null,
    val preflight: String? = null,
    val preflightOverride: Boolean? = null,
    val leaveOut: List<String>? = null,
    val target: AgentMigrationHostedTargetDto? = null
)

@Serializable
private data class AgentMigrationRevisionRequestDto(
    val migrationRef: String,
    val expectedRevision: Int
)

/** Where a migration goes: another computer, or the cloud (`target.kind: "hosted"`). */
@RaftCoreInternalApi sealed interface AgentMigrationTarget {
    data class Computer(val machineId: String) : AgentMigrationTarget
    data object Cloud : AgentMigrationTarget
}

/** Parses a 2xx status body; `{ "migration": null }` is a valid "no migration". */
@RaftCoreInternalApi fun parseSharedAgentMigrationStatus(bodyText: String): AgentMigrationStatusSnapshot? =
    runCatching {
        val dto = migrationJson.decodeFromString(AgentMigrationStatusResponseDto.serializer(), bodyText)
        AgentMigrationStatusSnapshot(dto.migration)
    }.getOrNull()

@RaftCoreInternalApi data class AgentMigrationStatusSnapshot(val migration: AgentMigrationNotice?)

/**
 * A `POST /agents/:id/migrate` that went through: a migration to follow ([migrationRef]), or an
 * agent with nothing to bring over (its Computer's access was revoked) already placed on the
 * target ([placedWithoutSource]; web `outcome === "placed_without_source"`, botiverse/slock #13575).
 */
@RaftCoreInternalApi data class AgentMigrationStartResult(
    val migrationRef: String?,
    val placedWithoutSource: Boolean = false,
    val targetMachineId: String? = null,
    val preflightKind: String? = null
)

@RaftCoreInternalApi fun parseSharedAgentMigrationStart(bodyText: String): AgentMigrationStartResult? {
    val dto = runCatching { migrationJson.decodeFromString(AgentMigrationStartResponseDto.serializer(), bodyText) }.getOrNull()
        ?: return null
    val targetMachineId = dto.targetMachineId?.takeIf { it.isNotBlank() }
    val preflightKind = dto.preflight?.kind?.takeIf { it.isNotBlank() }
    if (dto.outcome == "placed_without_source") {
        return AgentMigrationStartResult(
            migrationRef = null,
            placedWithoutSource = true,
            targetMachineId = targetMachineId,
            preflightKind = preflightKind
        )
    }
    val ref = dto.migrationRef?.takeIf { it.isNotBlank() } ?: return null
    return AgentMigrationStartResult(
        migrationRef = ref,
        targetMachineId = targetMachineId,
        preflightKind = preflightKind
    )
}

/**
 * Web AgentMigrationDialog (slock #16567, #17048):
 * `{ targetComputer, preflight: "v1"[, preflightOverride: true][, leaveOut: [...]] }`
 * or `{ target: { kind: "hosted" } }` (server default model; `leaveOut` is never sent for cloud).
 */
@RaftCoreInternalApi fun agentMigrationStartRequestBody(
    target: AgentMigrationTarget,
    preflightOverride: Boolean = false,
    leaveOut: List<String> = emptyList(),
): String =
    migrationRequestJson.encodeToString(
        AgentMigrationStartRequestDto.serializer(),
        when (target) {
            is AgentMigrationTarget.Computer ->
                AgentMigrationStartRequestDto(
                    targetComputer = target.machineId,
                    preflight = "v1",
                    preflightOverride = if (preflightOverride) true else null,
                    leaveOut = leaveOut.takeIf { it.isNotEmpty() },
                )
            AgentMigrationTarget.Cloud -> AgentMigrationStartRequestDto(target = AgentMigrationHostedTargetDto(kind = "hosted"))
        }
    )

@RaftCoreInternalApi fun agentMigrationRevisionRequestBody(migrationRef: String, expectedRevision: Int): String =
    migrationRequestJson.encodeToString(
        AgentMigrationRevisionRequestDto.serializer(),
        AgentMigrationRevisionRequestDto(migrationRef = migrationRef, expectedRevision = expectedRevision)
    )

// ── State machine (web components/agentMigration/state.ts) ──

@RaftCoreInternalApi enum class AgentMigrationPhase { Active, Completed, Failed, Canceled }

private data class AgentMigrationStateInfo(val phase: AgentMigrationPhase, val step: Int, val cancellable: Boolean)

@RaftCoreInternalApi const val AGENT_MIGRATION_STEP_COUNT = 5

private val AGENT_MIGRATION_STATE_INFO: Map<String, AgentMigrationStateInfo> =
    mapOf(
        "provisioning" to AgentMigrationStateInfo(AgentMigrationPhase.Active, 0, true),
        "prep" to AgentMigrationStateInfo(AgentMigrationPhase.Active, 1, true),
        "ready" to AgentMigrationStateInfo(AgentMigrationPhase.Active, 2, true),
        "in_transit" to AgentMigrationStateInfo(AgentMigrationPhase.Active, 2, true),
        "arriving" to AgentMigrationStateInfo(AgentMigrationPhase.Active, 3, true),
        "starting" to AgentMigrationStateInfo(AgentMigrationPhase.Active, 3, true),
        "cancel_requested_pre_flip" to AgentMigrationStateInfo(AgentMigrationPhase.Active, 0, false),
        "cancel_requested_post_flip" to AgentMigrationStateInfo(AgentMigrationPhase.Active, 0, false),
        "canceled_pre_flip" to AgentMigrationStateInfo(AgentMigrationPhase.Canceled, 0, false),
        "canceled_post_flip" to AgentMigrationStateInfo(AgentMigrationPhase.Canceled, 0, false),
        "completed" to AgentMigrationStateInfo(AgentMigrationPhase.Completed, AGENT_MIGRATION_STEP_COUNT, false),
        "aborted" to AgentMigrationStateInfo(AgentMigrationPhase.Failed, 0, false),
        "failed" to AgentMigrationStateInfo(AgentMigrationPhase.Failed, 0, false)
    )

@RaftCoreInternalApi val AgentMigrationNotice.phase: AgentMigrationPhase?
    get() = AGENT_MIGRATION_STATE_INFO[state]?.phase

/** Whether [state] is one of the shared `AGENT_MIGRATION_STATES` enum values. */
@RaftCoreInternalApi fun isKnownAgentMigrationState(state: String): Boolean =
    state in AGENT_MIGRATION_STATE_INFO

/**
 * Web `isMovingMigrationState` (slock#19917): active and not being canceled (its deliveries go on
 * as before from there). Matches the server's `moving` field state for state.
 */
@RaftCoreInternalApi fun isMovingMigrationState(state: String): Boolean =
    AGENT_MIGRATION_STATE_INFO[state]?.cancellable == true

@RaftCoreInternalApi val AgentMigrationNotice.isActive: Boolean get() = phase == AgentMigrationPhase.Active
@RaftCoreInternalApi val AgentMigrationNotice.isCompleted: Boolean get() = phase == AgentMigrationPhase.Completed
@RaftCoreInternalApi val AgentMigrationNotice.isFailed: Boolean get() = phase == AgentMigrationPhase.Failed
@RaftCoreInternalApi val AgentMigrationNotice.isAborted: Boolean get() = state == "aborted"
@RaftCoreInternalApi val AgentMigrationNotice.isCanceled: Boolean get() = phase == AgentMigrationPhase.Canceled
@RaftCoreInternalApi val AgentMigrationNotice.isHosted: Boolean get() = targetKind == "hosted"
@RaftCoreInternalApi val AgentMigrationNotice.isCancelRequested: Boolean get() = state.startsWith("cancel_requested_")

/** Web `canCancelMigration`: a hosted move can't be canceled once it switched. */
@RaftCoreInternalApi fun AgentMigrationNotice.canCancel(): Boolean {
    if (isHosted && (flippedAt != null || state == "arriving" || state == "starting")) return false
    return AGENT_MIGRATION_STATE_INFO[state]?.cancellable == true && revision > 0
}

/** Web `isHostedReviewPending`: the review is built and waits for confirm or cancel. */
@RaftCoreInternalApi fun AgentMigrationNotice.isHostedReviewPending(): Boolean =
    isHosted && state == "in_transit" && hosted?.reviewReadyAt != null && hosted.reviewConfirmedAt == null

/** 0-based step; [AGENT_MIGRATION_STEP_COUNT] once completed (web migrationProgressStep / hostedMigrationProgressStep). */
@RaftCoreInternalApi fun AgentMigrationNotice.progressStep(): Int {
    if (isHosted) {
        if (isCompleted) return AGENT_MIGRATION_STEP_COUNT
        if (flippedAt != null || state == "arriving" || state == "starting") return 3
        if (hosted?.reviewReadyAt != null) return 2
        if (readyAt != null || state == "ready" || state == "in_transit") return 1
        return 0
    }
    val step = AGENT_MIGRATION_STATE_INFO[state]?.step ?: 0
    if (step == AGENT_MIGRATION_STEP_COUNT) return step
    val observed =
        when {
            arrivedAt != null || flippedAt != null -> 3
            readyAt != null || transportControlRegisteredAt != null -> 2
            sourceQuiescedAt != null -> 1
            else -> 0
        }
    return maxOf(step, observed)
}

/** Web `endedComputerMigration`: a finished move between computers collapses to one line. */
@RaftCoreInternalApi enum class AgentMigrationEnding { Completed, Failed, Canceled }

@RaftCoreInternalApi fun AgentMigrationNotice.endedComputerMigration(): AgentMigrationEnding? {
    if (isHosted || cancelNeedsAttention) return null
    return when {
        isCompleted -> AgentMigrationEnding.Completed
        isFailed -> AgentMigrationEnding.Failed
        isCanceled -> AgentMigrationEnding.Canceled
        else -> null
    }
}

/** Web: a failed move between computers that someone closed reads as no last migration (the log keeps it). */
@RaftCoreInternalApi fun AgentMigrationNotice.isDismissed(): Boolean =
    dismissedAt != null && endedComputerMigration() == AgentMigrationEnding.Failed

/** Hosted arrival stalls that keep `arriving`/`starting` but need attention (web R5). */
@RaftCoreInternalApi val HOSTED_ARRIVAL_ATTENTION_REASONS =
    setOf(
        "HOSTED_IMPORT_FAILED",
        "HOSTED_IMPORT_STALLED",
        "HOSTED_PROVIDER_FAILED",
        "HOSTED_AGENT_DELETED",
        "HOSTED_PROVIDER_MISMATCH"
    )

/** The progress panel paints its error look (web MigrationProgressPanel `failed`). */
@RaftCoreInternalApi fun AgentMigrationNotice.needsAttention(): Boolean =
    isFailed ||
        (state == "starting" && failureReason == "auto_start_failed") ||
        (isHosted && (state == "arriving" || state == "starting") && failureReason in HOSTED_ARRIVAL_ATTENTION_REASONS) ||
        cancelNeedsAttention

// ── Errors and Pro gate ──

@RaftCoreInternalApi object AgentMigrationErrorCodes {
    const val ProPlanRequired = "MIGRATION_PRO_PLAN_REQUIRED"
    const val RevisionStale = "MIGRATION_REVISION_STALE"
    const val ConcurrentUpdate = "MIGRATION_CONCURRENT_UPDATE"
    const val TargetRuntimeDetectionPending = "TARGET_RUNTIME_DETECTION_PENDING"
    const val TargetRuntimeNotReady = "TARGET_RUNTIME_NOT_READY"
    const val TargetComputerNotAllowed = "TARGET_COMPUTER_NOT_ALLOWED"
    const val TargetDiskFull = "MIGRATION_TARGET_DISK_FULL"
    const val TargetWorkspacePlaceFailed = "MIGRATION_TARGET_WORKSPACE_PLACE_FAILED"
    const val UiDisabled = "agent_migration_ui_disabled"
}
