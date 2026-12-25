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
import kotlinx.coroutines.withTimeoutOrNull

@RaftCoreInternalApi interface AgentMigrationDataSource {
    suspend fun migrationStatus(agentId: MemberId, priority: DataRequestPriority): DataResult<AgentMigrationStatusSnapshot>
    suspend fun startMigration(
        agentId: MemberId,
        target: AgentMigrationTarget,
        preflightOverride: Boolean = false,
        leaveOut: List<String> = emptyList(),
    ): DataResult<AgentMigrationStartResult>
    suspend fun cancelMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int): DataResult<Unit>
    suspend fun confirmHostedMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int): DataResult<Unit>
    suspend fun dismissMigration(agentId: MemberId, migrationRef: String, expectedRevision: Int): DataResult<Unit>
    suspend fun billingPlan(): DataResult<RaftBillingPlanSnapshot>
    /** `GET /api/agents/:agentId/migration-targets` (slock #17633/#17635). Content(null) = 404 or unreadable body. */
    suspend fun migrationTargets(agentId: MemberId): DataResult<Map<String, AgentMigrationTargetEligibility>?> =
        DataResult.Content(null)

    /** `GET /api/agents/:agentId/workers` (slock #17536): running Workers snapshot for the Move dialog warning. */
    suspend fun runningWorkers(agentId: MemberId): DataResult<AgentWorkersReadSnapshot?> =
        DataResult.Content(null)
}

/** A refused migration request: the server `code` (when sent), its text, and parsed preflight/disk details. */
@RaftCoreInternalApi data class AgentMigrationActionError(
    val code: String,
    val serverMessage: String? = null,
    val targetRuntimeDetectionIncomplete: MigrationTargetRuntimeDetectionIncomplete? = null,
    val targetRuntimeNotReady: MigrationTargetRuntimeNotReady? = null,
    val targetDiskFull: MigrationTargetDiskShortfall? = null,
    val targetMachineId: String? = null,
)

@RaftCoreInternalApi sealed interface AgentMigrationEffect {
    /** The server says the plan does not include migration: show the upgrade sheet, not the error. */
    data object ProRequired : AgentMigrationEffect
    data object Started : AgentMigrationEffect
    /** A watched migration completed or switched to the cloud: the agent's computer changed. */
    data object AgentPlacementChanged : AgentMigrationEffect
}

@RaftCoreInternalApi data class AgentMigrationState(
    val agentId: MemberId? = null,
    val notice: AgentMigrationNotice? = null,
    val loaded: Boolean = false,
    val statusError: AgentMigrationActionError? = null,
    val starting: Boolean = false,
    val startError: AgentMigrationActionError? = null,
    /**
     * #proj-raft-computer:#135 (slock #16567): the target computer id refused with
     * `TARGET_RUNTIME_NOT_READY`. While selected, the dialog offers "Move anyway" and sends
     * `preflightOverride: true` for this target only.
     */
    val notReadyTargetId: String? = null,
    /** The last accepted `POST /agents/:id/migrate` response (target id and preflight answer). */
    val lastStartResult: AgentMigrationStartResult? = null,
    val canceling: Boolean = false,
    val cancelError: AgentMigrationActionError? = null,
    val confirming: Boolean = false,
    val confirmError: AgentMigrationActionError? = null,
    val dismissing: Boolean = false,
    val dismissError: AgentMigrationActionError? = null,
    val effect: AgentMigrationEffect? = null,
    /** Advisory plan for the Pro gate; null when unknown (not readable by this viewer). */
    val billingPlan: String? = null,
    val billingChecking: Boolean = false,
    /** True once the latest `GET /agents/:id/migration-targets` request has settled. */
    val targetEligibilityLoaded: Boolean = false,
    /** Server-computed per-target eligibility map, or null when unsupported (404) / unavailable. */
    val targetEligibility: Map<String, AgentMigrationTargetEligibility>? = null,
    /** One-line preflight warning naming running Workers for the Move dialog (slock #17536); never blocks. */
    val runningWorkersLine: String? = null,
)

@RaftCoreInternalApi sealed interface AgentMigrationIntent {
    /** Begin watching one agent: read now, then poll while a migration is active. */
    data class Watch(val agentId: MemberId, val checkPlan: Boolean = true) : AgentMigrationIntent
    /** Prepare a start-only dialog (such as an `agent:migrate` action card): check plan without status polling. */
    data class PrepareStart(val agentId: MemberId, val checkPlan: Boolean = true) : AgentMigrationIntent
    data object StopWatching : AgentMigrationIntent
    /** The page became visible / hidden (covered or app backgrounded): the poll pauses while hidden. */
    data class SetPageVisible(val visible: Boolean) : AgentMigrationIntent
    data object Refresh : AgentMigrationIntent
    /** Read `GET /agents/:id/migration-targets` for the Move dialog's target picker. */
    data object LoadTargetEligibility : AgentMigrationIntent
    /** Read `GET /agents/:id/workers` once when opening the Move dialog to warn about running Workers (slock #17536). */
    data object LoadRunningWorkers : AgentMigrationIntent
    data class Start(
        val target: AgentMigrationTarget,
        val preflightOverride: Boolean = false,
        val leaveOut: List<String> = emptyList(),
    ) : AgentMigrationIntent
    data object Cancel : AgentMigrationIntent
    data object ConfirmHosted : AgentMigrationIntent
    /** Close the failed last move's card. */
    data object Dismiss : AgentMigrationIntent
    data object ClearStartError : AgentMigrationIntent
    data object ClearCancelError : AgentMigrationIntent
    data object ConsumeEffect : AgentMigrationIntent
}

/**
 * Migration status and actions for the agent detail page. Mirrors web
 * `createAgentMigrationRealtimeSync` (slock#19914): one read on open, then a 2s poll while
 * the latest migration is active (stops when it ends); reads are
 * single-flight with the latest request winning. A read without an answer is
 * given up after [readTimeoutMs] (15 s), and any failed read (other than a
 * 401/403/404 refusal) is retried with exponential backoff (`pollMs`, `2×`,
 * `4×`, ..., up to [maxRetryMs] = 30 s) until one is answered, whatever
 * started it. Actions re-read after they land. Cancel retries on a stale
 * revision like web `AgentMigrationCancelDialog`.
 *
 * The poll only runs while the page and the app host are visible
 * ([isHostVisible], [AgentMigrationIntent.SetPageVisible]); a poll due while
 * hidden is held and replaced by one read when the page shows again. Nothing
 * reads after [AgentMigrationIntent.StopWatching], including action completions.
 */
@RaftCoreInternalApi class AgentMigrationStore(
    private val dataSource: AgentMigrationDataSource,
    private val scope: CoroutineScope,
    private val pollMs: Long = AGENT_MIGRATION_POLL_MS,
    private val readTimeoutMs: Long = AGENT_MIGRATION_READ_TIMEOUT_MS,
    private val maxRetryMs: Long = AGENT_MIGRATION_MAX_RETRY_MS,
    /** The app host's visibility (e.g. `isRaftHostVisible(shellInstanceId)`). */
    private val isHostVisible: () -> Boolean = { true }
) {
    private val mutableState = MutableStateFlow(AgentMigrationState())
    val state: StateFlow<AgentMigrationState> = mutableState.asStateFlow()

    private var readJob: Job? = null
    private var pollJob: Job? = null
    private var eligibilityJob: Job? = null
    private var runningWorkersJob: Job? = null
    private var readGeneration = 0L
    private var eligibilityGeneration = 0L
    private var runningWorkersGeneration = 0L
    private var failedReads = 0
    private var watchedActiveRef: String? = null
    private var watchedHostedSwitchRef: String? = null
    private var watching = false
    private var pageVisible = true
    private var pollHeldWhileHidden = false

    fun dispatch(intent: AgentMigrationIntent) {
        when (intent) {
            is AgentMigrationIntent.Watch -> watch(intent.agentId, intent.checkPlan)
            is AgentMigrationIntent.PrepareStart -> prepareStart(intent.agentId, intent.checkPlan)
            AgentMigrationIntent.StopWatching -> stopWatching()
            is AgentMigrationIntent.SetPageVisible -> setPageVisible(intent.visible)
            AgentMigrationIntent.Refresh -> refresh(DataRequestPriority.Visible)
            AgentMigrationIntent.LoadTargetEligibility -> loadTargetEligibility()
            AgentMigrationIntent.LoadRunningWorkers -> loadRunningWorkers()
            is AgentMigrationIntent.Start -> start(intent.target, intent.preflightOverride, intent.leaveOut)
            AgentMigrationIntent.Cancel -> cancel()
            AgentMigrationIntent.ConfirmHosted -> confirmHosted()
            AgentMigrationIntent.Dismiss -> dismissFailed()
            AgentMigrationIntent.ClearStartError -> update { it.copy(startError = null, notReadyTargetId = null) }
            AgentMigrationIntent.ClearCancelError -> update { it.copy(cancelError = null) }
            AgentMigrationIntent.ConsumeEffect -> update { it.copy(effect = null, lastStartResult = null) }
        }
    }

    private fun update(transform: (AgentMigrationState) -> AgentMigrationState) {
        val next = transform(mutableState.value)
        if (next != mutableState.value) mutableState.value = next
    }

    private fun watch(agentId: MemberId, checkPlan: Boolean) {
        if (watching && mutableState.value.agentId == agentId) return
        stopWatching()
        watching = true
        mutableState.value = AgentMigrationState(agentId = agentId, billingChecking = checkPlan)
        watchedActiveRef = null
        watchedHostedSwitchRef = null
        refresh(DataRequestPriority.Visible)
        if (checkPlan) {
            scope.launch {
                val plan = (guarded { dataSource.billingPlan() } as? DataResult.Content)?.data?.plan
                if (mutableState.value.agentId == agentId) {
                    update { it.copy(billingPlan = plan, billingChecking = false) }
                }
            }
        }
    }

    private fun prepareStart(agentId: MemberId, checkPlan: Boolean) {
        stopWatching()
        mutableState.value = AgentMigrationState(agentId = agentId, loaded = true, billingChecking = checkPlan)
        watchedActiveRef = null
        watchedHostedSwitchRef = null
        if (checkPlan) {
            scope.launch {
                val plan = (guarded { dataSource.billingPlan() } as? DataResult.Content)?.data?.plan
                if (mutableState.value.agentId == agentId) {
                    update { it.copy(billingPlan = plan, billingChecking = false) }
                }
            }
        }
    }

    private fun stopWatching() {
        watching = false
        pollHeldWhileHidden = false
        failedReads = 0
        readGeneration += 1
        eligibilityGeneration += 1
        runningWorkersGeneration += 1
        readJob?.cancel()
        pollJob?.cancel()
        eligibilityJob?.cancel()
        runningWorkersJob?.cancel()
        readJob = null
        pollJob = null
        eligibilityJob = null
        runningWorkersJob = null
    }

    private fun loadRunningWorkers() {
        val agentId = mutableState.value.agentId ?: return
        runningWorkersJob?.cancel()
        runningWorkersGeneration += 1
        val generation = runningWorkersGeneration
        // Mirror web `useMigrationRunningWorkersLine`: start fresh on each dialog open so a
        // subsequent failed read never keeps an earlier open's warning on screen.
        update { it.copy(runningWorkersLine = null) }
        runningWorkersJob =
            scope.launch {
                val result = guarded { dataSource.runningWorkers(agentId) }
                if (generation != runningWorkersGeneration || mutableState.value.agentId != agentId) return@launch
                if (result is DataResult.Content) {
                    val line = migrationRunningWorkersLine(agentId.value, result.data)
                    update { it.copy(runningWorkersLine = line) }
                }
            }
    }

    private fun loadTargetEligibility() {
        val agentId = mutableState.value.agentId ?: return
        eligibilityJob?.cancel()
        eligibilityGeneration += 1
        val generation = eligibilityGeneration
        update { it.copy(targetEligibilityLoaded = false) }
        eligibilityJob =
            scope.launch {
                val result = guarded { dataSource.migrationTargets(agentId) }
                if (generation != eligibilityGeneration || mutableState.value.agentId != agentId) return@launch
                when (result) {
                    is DataResult.Content ->
                        update { it.copy(targetEligibilityLoaded = true, targetEligibility = result.data) }
                    else ->
                        // Keep any prior answer for this agent on transient failures (web AgentMigrationDialog).
                        update { it.copy(targetEligibilityLoaded = true) }
                }
            }
    }

    private fun setPageVisible(visible: Boolean) {
        pageVisible = visible
        if (!visible) return
        // Also covers the host coming back while the page stayed "visible": the page
        // re-sends SetPageVisible(true) on every resume tick.
        if (watching && pollHeldWhileHidden && isHostVisible()) {
            pollHeldWhileHidden = false
            refresh(DataRequestPriority.Visible)
        }
    }

    private fun visibleNow(): Boolean = pageVisible && isHostVisible()

    private fun refresh(priority: DataRequestPriority) {
        if (!watching) return
        val agentId = mutableState.value.agentId ?: return
        pollHeldWhileHidden = false
        pollJob?.cancel()
        readJob?.cancel()
        readGeneration += 1
        val generation = readGeneration
        readJob =
            scope.launch {
                val timedResult =
                    if (readTimeoutMs > 0L) {
                        withTimeoutOrNull(readTimeoutMs) {
                            guarded { dataSource.migrationStatus(agentId, priority) }
                        } ?: DataResult.Error(ScreenError(AgentControlErrorCodes.NetworkError))
                    } else {
                        guarded { dataSource.migrationStatus(agentId, priority) }
                    }
                if (generation != readGeneration || !watching || mutableState.value.agentId != agentId) return@launch
                when (timedResult) {
                    is DataResult.Content -> {
                        failedReads = 0
                        applySnapshot(timedResult.data.migration?.takeIf { it.agentId == agentId.value })
                        if (mutableState.value.notice?.isActive == true) {
                            schedulePoll(generation, pollMs)
                        }
                    }
                    else -> {
                        update { it.copy(loaded = true, statusError = timedResult.toMigrationActionError()) }
                        if (!timedResult.isRefusedMigrationStatusRead()) {
                            val retryDelayMs = migrationStatusRetryDelayMs(pollMs, failedReads, maxRetryMs)
                            failedReads += 1
                            schedulePoll(generation, retryDelayMs)
                        }
                    }
                }
            }
    }

    private fun schedulePoll(generation: Long, delayMs: Long) {
        pollJob =
            scope.launch {
                delay(delayMs)
                if (generation != readGeneration || !watching) return@launch
                if (visibleNow()) {
                    refresh(DataRequestPriority.Background)
                } else {
                    // Hidden: hold the poll; the page's next SetPageVisible(true) reads once.
                    pollHeldWhileHidden = true
                }
            }
    }

    private fun applySnapshot(notice: AgentMigrationNotice?) {
        var placementChanged = false
        if (notice != null) {
            if (
                notice.isHosted && notice.flippedAt != null &&
                watchedActiveRef == notice.migrationRef && watchedHostedSwitchRef != notice.migrationRef
            ) {
                watchedHostedSwitchRef = notice.migrationRef
                placementChanged = true
            }
            if (notice.isActive) {
                watchedActiveRef = notice.migrationRef
            } else if (notice.isCompleted && watchedActiveRef == notice.migrationRef) {
                watchedActiveRef = null
                placementChanged = true
            }
        }
        update {
            it.copy(
                notice = notice,
                loaded = true,
                statusError = null,
                effect = if (placementChanged) AgentMigrationEffect.AgentPlacementChanged else it.effect
            )
        }
    }

    private fun start(
        target: AgentMigrationTarget,
        preflightOverride: Boolean,
        leaveOut: List<String>,
    ) {
        val current = mutableState.value
        val agentId = current.agentId ?: return
        if (current.starting || current.notice?.isActive == true) return
        update { it.copy(starting = true, startError = null, lastStartResult = null) }
        scope.launch {
            val result =
                guarded {
                    dataSource.startMigration(
                        agentId = agentId,
                        target = target,
                        preflightOverride = preflightOverride,
                        leaveOut = leaveOut,
                    )
                }
            if (mutableState.value.agentId != agentId) return@launch
            when {
                result is DataResult.Content && result.data.placedWithoutSource -> {
                    val startResult =
                        result.data.copy(
                            targetMachineId = result.data.targetMachineId ?: (target as? AgentMigrationTarget.Computer)?.machineId
                        )
                    // Placed on the target at once, nothing to follow: the agent moved (web reloads agents).
                    update {
                        it.copy(
                            starting = false,
                            notReadyTargetId = null,
                            lastStartResult = startResult,
                            effect = AgentMigrationEffect.AgentPlacementChanged
                        )
                    }
                    if (watching) refresh(DataRequestPriority.Foreground)
                }
                result is DataResult.Content -> {
                    val startResult =
                        result.data.copy(
                            targetMachineId = result.data.targetMachineId ?: (target as? AgentMigrationTarget.Computer)?.machineId
                        )
                    update {
                        it.copy(
                            starting = false,
                            notReadyTargetId = null,
                            lastStartResult = startResult,
                            effect = AgentMigrationEffect.Started
                        )
                    }
                    if (watching) refresh(DataRequestPriority.Foreground)
                }
                result.isProPlanRequired() -> {
                    update { it.copy(starting = false, notReadyTargetId = null, effect = AgentMigrationEffect.ProRequired) }
                    // The plan changed under us (web reloads billing): re-read it for the gate.
                    scope.launch {
                        val plan = (guarded { dataSource.billingPlan() } as? DataResult.Content)?.data?.plan
                        if (plan != null && mutableState.value.agentId == agentId) update { it.copy(billingPlan = plan) }
                    }
                }
                else -> {
                    val targetMachineId = (target as? AgentMigrationTarget.Computer)?.machineId
                    val actionError = result.toMigrationActionError().copy(targetMachineId = targetMachineId)
                    val refusedTargetId =
                        if (actionError.code == AgentMigrationErrorCodes.TargetRuntimeNotReady &&
                            actionError.targetRuntimeNotReady != null &&
                            targetMachineId != null
                        ) {
                            targetMachineId
                        } else {
                            null
                        }
                    update { it.copy(starting = false, startError = actionError, notReadyTargetId = refusedTargetId) }
                }
            }
        }
    }

    private fun cancel() {
        val current = mutableState.value
        val agentId = current.agentId ?: return
        val notice = current.notice ?: return
        if (current.canceling || !notice.canCancel()) return
        update { it.copy(canceling = true, cancelError = null) }
        scope.launch {
            var revision = notice.revision
            var attempt = 1
            var failure: AgentMigrationActionError? = null
            while (true) {
                val result = guarded { dataSource.cancelMigration(agentId, notice.migrationRef, revision) }
                if (result is DataResult.Content) break
                val error = result.toMigrationActionError()
                if (error.code == AgentMigrationErrorCodes.RevisionStale && attempt < MAX_CANCEL_ATTEMPTS) {
                    val latest =
                        (guarded { dataSource.migrationStatus(agentId, DataRequestPriority.Foreground) } as? DataResult.Content)
                            ?.data?.migration
                    if (latest != null && latest.migrationRef == notice.migrationRef && latest.canCancel()) {
                        revision = latest.revision
                        attempt += 1
                        continue
                    }
                }
                failure = error
                break
            }
            if (mutableState.value.agentId != agentId) return@launch
            update { it.copy(canceling = false, cancelError = failure) }
            refresh(DataRequestPriority.Foreground)
        }
    }

    private fun confirmHosted() {
        val current = mutableState.value
        val agentId = current.agentId ?: return
        val notice = current.notice ?: return
        if (current.confirming || !notice.isHostedReviewPending()) return
        update { it.copy(confirming = true, confirmError = null) }
        scope.launch {
            val result = guarded { dataSource.confirmHostedMigration(agentId, notice.migrationRef, notice.revision) }
            if (mutableState.value.agentId != agentId) return@launch
            update {
                it.copy(
                    confirming = false,
                    confirmError = if (result is DataResult.Content) null else result.toMigrationActionError()
                )
            }
            refresh(DataRequestPriority.Foreground)
        }
    }

    /**
     * The ref and revision the card shows go with the request, so a stale tap cannot close a newer
     * migration; whatever it answers, what is current is read again.
     */
    private fun dismissFailed() {
        val current = mutableState.value
        val agentId = current.agentId ?: return
        val notice = current.notice ?: return
        if (current.dismissing || notice.dismissedAt != null || notice.endedComputerMigration() != AgentMigrationEnding.Failed) return
        update { it.copy(dismissing = true, dismissError = null) }
        scope.launch {
            val result = guarded { dataSource.dismissMigration(agentId, notice.migrationRef, notice.revision) }
            if (mutableState.value.agentId != agentId) return@launch
            update {
                it.copy(
                    dismissing = false,
                    dismissError = if (result is DataResult.Content) null else result.toMigrationActionError()
                )
            }
            refresh(DataRequestPriority.Foreground)
        }
    }

    private suspend fun <T> guarded(block: suspend () -> DataResult<T>): DataResult<T> =
        try {
            block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (_: Throwable) {
            DataResult.Error(ScreenError(AgentControlErrorCodes.NetworkError))
        }

    companion object {
        const val AGENT_MIGRATION_POLL_MS = 2_000L
        /** A migration status read with no answer is given up after 15 s (web `slock#19914`). */
        const val AGENT_MIGRATION_READ_TIMEOUT_MS = 15_000L
        /** Longest wait before a failed migration status read is repeated (web `slock#19914`). */
        const val AGENT_MIGRATION_MAX_RETRY_MS = 30_000L
        private const val MAX_CANCEL_ATTEMPTS = 3
    }
}

/**
 * Exponential backoff for failed migration status reads: `pollMs`, `2 * pollMs`, ..., capped at
 * [maxRetryMs] (web `slock#19914` `Math.min(pollMs * 2 ** failedReads++, MAX_RETRY_MS)`).
 */
internal fun migrationStatusRetryDelayMs(pollMs: Long, failedReads: Int, maxRetryMs: Long): Long {
    val base = pollMs.coerceAtLeast(1L)
    val cap = maxOf(base, maxRetryMs)
    var delay = base
    val steps = failedReads.coerceAtLeast(0)
    for (i in 0 until steps) {
        if (delay >= cap) return cap
        delay = if (delay > cap / 2L) cap else delay * 2L
    }
    return minOf(delay, cap)
}

/** No such agent, or not for this person to see: asking again gives the same answer (web `slock#19914`). */
private fun DataResult<*>.isRefusedMigrationStatusRead(): Boolean =
    when (this) {
        is DataResult.NoPermission -> true
        is DataResult.Error ->
            error.httpStatus == 401 ||
                error.httpStatus == 403 ||
                error.httpStatus == 404 ||
                error.code == "http_401" ||
                error.code == "http_403" ||
                error.code == "http_404"
        else -> false
    }

private fun DataResult<*>.isProPlanRequired(): Boolean =
    this is DataResult.Error && error.serverCode == AgentMigrationErrorCodes.ProPlanRequired

@RaftCoreInternalApi fun DataResult<*>.toMigrationActionError(): AgentMigrationActionError =
    when (this) {
        is DataResult.Error ->
            AgentMigrationActionError(
                code = error.serverCode ?: error.code,
                serverMessage = error.serverMessage,
                targetRuntimeDetectionIncomplete = parseMigrationTargetRuntimeDetectionIncompleteFromFields(error.serverFields),
                targetRuntimeNotReady = parseMigrationTargetRuntimeNotReadyFromFields(error.serverFields),
                targetDiskFull = parseMigrationTargetDiskShortfallFromFields(error.serverFields),
            )
        is DataResult.NoPermission -> AgentMigrationActionError(blocker.code, blocker.serverMessage)
        is DataResult.Empty -> AgentMigrationActionError(reason.name)
        is DataResult.Content -> AgentMigrationActionError("unexpected_content")
    }
