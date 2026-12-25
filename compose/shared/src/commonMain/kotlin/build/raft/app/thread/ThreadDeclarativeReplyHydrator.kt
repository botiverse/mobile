@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProvenance
import build.raft.app.ReplyCacheProvenanceStaleCode
import build.raft.app.isCurrentOrSuccessorForLocalSend
import build.raft.app.data.DataResult
import build.raft.app.data.InboxFetchReason
import build.raft.app.data.ProcessRaftHostNetworkState
import build.raft.app.data.ScreenError
import build.raft.app.data.ThreadReplySummariesSnapshot
import build.raft.app.data.raftForegroundGateNowMillis
import build.raft.app.data.toAuthoritativeReplySnapshots
import build.raft.app.network.sync.DEFAULT_REPLY_HYDRATION_BATCH_SIZE
import build.raft.app.network.sync.InlineThreadReplyPreviewLimit
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadReplyHydrationExpectation
import build.raft.app.network.sync.ThreadReplyProjectionAuthority
import build.raft.app.network.sync.ThreadReplyScopeProjection
import build.raft.app.network.sync.nextReplyHydrationBackoffMillis
import build.raft.app.network.sync.planMissingReplyHydration
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Declarative missing/behind thread-reply preview hydrator (`#raft-architecture:#87` Step 3),
 * strictly gated behind `mobile_thread_replies_sync_core_v0` (default OFF).
 *
 * Replaces scattered imperative `hasMissingOrBehindInlineReplies -> launchSecondaryTimelineRefresh`
 * fallbacks across durable jumps, local older/newer paging, and reactive scope updates with a
 * single per-page single-flight drain loop:
 *
 * 1. **Zero-network local hydration first (Step A)**: for visible parent messages missing or
 *    behind in [build.raft.app.network.sync.SyncCoreThreadRepliesStore], reads
 *    `RaftThreadReplyWindowCache.loadParents` and local unified child-thread scopes, seeding hits
 *    into SyncCore. When local previews satisfy every visible parent, issues **0** network calls.
 * 2. **Targeted, chunked, single-flight network hydration (Step B)**: delegates demand planning to
 *    [planMissingReplyHydration] (`maxBatchSize = 50`, prioritizing any active `unreadJumpTargetId`),
 *    requesting ONLY missing/behind `parentMessageIds` via `GET /channels/:id/threads?parentMessageIds=...`
 *    completely decoupled from `enrichSavedStatus`. Never cancels an in-flight batch for the same
 *    `(provenance, page)` when new demand arrives; drains remaining chunks sequentially.
 * 3. **Anti-loop, backoff, concurrency, and safety fences**:
 *    - [lock] is strictly a **leaf lock**: no external locks (`replyCacheProvenanceLock`,
 *      `freshnessLedger.lock`, `SyncCoreThreadRepliesStore.lock`), callbacks, or job cancellations
 *      ever execute while [lock] is held.
 *    - Honors `authoritativeConfirmedReplyCount` for system-only empty threads (`replies = []`)
 *      and retracted / `hiddenForMe` short windows (`replies.size < min(replyCount, limit)`).
 *    - Arbitrates in-flight targeted responses against newer live `ThreadUpdated` facts in the
 *      freshness ledger before committing to SyncCore or patching viewer metadata (never
 *      resurrecting live delete-to-zero threads and never clobbering newer live unread counts).
 *    - Reconciles server-omitted parents on authoritative responses (committing authoritative zero
 *      when `threadChannelId` is known and recording settled-missing count otherwise) so deleted
 *      threads never spin.
 *    - Applies bounded exponential backoff ([nextReplyHydrationBackoffMillis]) on retryable errors
 *      and non-authoritative followed-threads fallbacks, with a single wake-up timer reset on
 *      reconnect/resume ([onReconnectOrResume]).
 *    - Strictly fences offline host network, `durableLastKnown`, `mainLoadFailed`, `NoPermission`
 *      (stops retrying until start/reconnect), `conversationAccessLost`, `ReplyThread`/`task`
 *      surfaces, local-send rows, provenance rotation, and [clear].
 */
internal class ThreadDeclarativeReplyHydrator(
    private val dataSource: SharedThreadDataSource,
    private val scope: CoroutineScope,
    private val currentState: () -> SharedThreadState,
    private val captureThreadRepliesPageIdentity: (
        payload: RaftThreadScreenPayload,
        provenance: ReplyCacheProvenance,
    ) -> ThreadRepliesPageIdentity?,
    private val routeStillCurrent: (
        routePayload: RaftThreadScreenPayload,
        source: String,
        stage: String,
        currentPayload: RaftThreadScreenPayload,
    ) -> Boolean,
    private val reducePayloadPatch: (
        cachePayload: Boolean,
        patch: (RaftThreadScreenPayload) -> RaftThreadScreenPayload,
    ) -> Boolean,
    private val isNetworkAvailable: () -> Boolean = { ProcessRaftHostNetworkState.online.value },
    private val nowMillis: () -> Long = ::raftForegroundGateNowMillis,
    private val maxBatchSize: Int = DEFAULT_REPLY_HYDRATION_BATCH_SIZE,
    private val diagnosticsLogger: ((String) -> Unit)? = null,
) {
    private data class PageBinding(
        val provenance: ReplyCacheProvenance,
        val page: ThreadRepliesPageIdentity,
    ) {
        fun sameTransparentSessionAs(other: PageBinding): Boolean =
            page == other.page &&
                (
                    provenance.isCurrentOrSuccessorForLocalSend(other.provenance) ||
                        other.provenance.isCurrentOrSuccessorForLocalSend(provenance)
                    )
    }

    private data class BackoffState(
        val consecutiveFailures: Int,
        val retryAfterMillis: Long,
    )

    private enum class SeqlockCheck {
        Clean,
        EpochChanged,
        Deferred,
        Stale,
    }

    // Strictly a LEAF lock: never call dataSource, currentState, nowMillis, isNetworkAvailable,
    // reducePayloadPatch, or Job.cancel() while holding this lock.
    private val lock = SynchronizedObject()
    private var epoch: Long = 0L
    private var cleared: Boolean = false
    private var activeBinding: PageBinding? = null
    private var workerJob: Job? = null
    private var wakeTimerJob: Job? = null
    private var wakeTimerDeadlineMillis: Long? = null
    private var pendingEvaluation: Boolean = false
    private var inFlightParentIds: Set<String> = emptySet()
    private val localCheckedCountByParentId = mutableMapOf<String, Int>()
    private val backoffByParentId = mutableMapOf<String, BackoffState>()
    private val settledMissingAtCountByParentId = mutableMapOf<String, Int>()
    private var permissionDenied: Boolean = false
    private var unreadJumpTargetId: String? = null
    private var hydrationDeferDepth: Int = 0
    private var hydrationDeferEpoch: Long = 0L
    private var deferredEvaluationPending: Boolean = false

    /**
     * Defers declarative hydration evaluation while a multi-step atomic mutation (such as folding
     * a live `ThreadUpdated` / `ThreadReplyUpdated` into both `SyncCoreThreadRepliesStore` and
     * `payload.messages`) updates both sides so [onStateChanged] and [runDrainLoop] never observe
     * a transient mismatch between `expectedReplyCount` and `authoritativeConfirmedReplyCount`.
     *
     * Must always be paired with [endDeferHydration] in a `finally` block (ideally outside outer
     * mutexes, because [endDeferHydration] may invoke [onStateChanged] synchronously once depth
     * returns to zero).
     */
    internal fun beginDeferHydration() {
        synchronized(lock) {
            hydrationDeferDepth += 1
            hydrationDeferEpoch += 1L
        }
    }

    internal fun endDeferHydration() {
        val shouldEvaluate =
            synchronized(lock) {
                if (hydrationDeferDepth > 0) {
                    hydrationDeferDepth -= 1
                }
                hydrationDeferEpoch += 1L
                if (hydrationDeferDepth == 0 && deferredEvaluationPending && !cleared) {
                    deferredEvaluationPending = false
                    true
                } else {
                    false
                }
            }
        if (shouldEvaluate) {
            onStateChanged()
        }
    }

    /** Resets lifecycle state for a new [SharedThreadIntent.Start] (re-arming after any prior [clear]). */
    fun resetForStart() {
        val jobsToCancel =
            synchronized(lock) {
                epoch += 1L
                cleared = false
                resetBindingStateLocked()
                takeActiveJobsLocked()
            }
        jobsToCancel.forEach { it.cancel() }
    }

    /** Permanently cancels all active hydration and backoff timers when [SharedThreadStore.clear] runs. */
    fun clear() {
        val jobsToCancel =
            synchronized(lock) {
                epoch += 1L
                cleared = true
                deferredEvaluationPending = false
                resetBindingStateLocked()
                takeActiveJobsLocked()
            }
        jobsToCancel.forEach { it.cancel() }
    }

    /**
     * Records an unread-pill jump target BEFORE its timeline payload commits so the subsequent
     * [onStateChanged] prioritizes [parentMessageId] into the first batch without racing.
     */
    fun primeUnreadJumpTarget(parentMessageId: String?) {
        val clean = parentMessageId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            if (cleared) return
            unreadJumpTargetId = clean
            backoffByParentId.remove(clean)
            settledMissingAtCountByParentId.remove(clean)
        }
    }

    /** Clears a primed unread target if the jump island failed to apply. */
    fun clearPrimedUnreadJumpTargetIfMatches(parentMessageId: String?) {
        val clean = parentMessageId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            if (unreadJumpTargetId == clean) {
                unreadJumpTargetId = null
            }
        }
    }

    /** Records an unread-pill jump target for an already-visible message and nudges hydration immediately. */
    fun noteUnreadJumpTarget(parentMessageId: String?) {
        val clean = parentMessageId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        primeUnreadJumpTarget(clean)
        onStateChanged()
    }

    /**
     * Resets failure backoff, settled-missing latches, and permission latch on reconnect /
     * network-restored / foreground resume, then re-evaluates the current visible page.
     */
    fun onReconnectOrResume() {
        val timerToCancel =
            synchronized(lock) {
                if (cleared) return
                backoffByParentId.clear()
                settledMissingAtCountByParentId.clear()
                permissionDenied = false
                wakeTimerDeadlineMillis = null
                wakeTimerJob.also { wakeTimerJob = null }
            }
        timerToCancel?.cancel()
        onStateChanged()
    }

    /**
     * Evaluates the current visible timeline against SyncCore projections and starts (or nudges)
     * the single-flight drain loop for `(provenance, page)` when `mobile_thread_replies_sync_core_v0`
     * is active. Fast no-op with zero allocations when the flag is OFF, and launches zero
     * coroutines while fenced (offline / durableLastKnown / NoPermission / active backoff timer).
     */
    fun onStateChanged(
        payloadOverride: RaftThreadScreenPayload? = null,
        provenanceOverride: ReplyCacheProvenance? = null,
    ) {
        var currentPayloadOverride = payloadOverride
        var currentProvenanceOverride = provenanceOverride
        while (true) {
            val deferEpochAtEntry =
                synchronized(lock) {
                    when {
                        cleared -> -2L
                        hydrationDeferDepth > 0 -> {
                            deferredEvaluationPending = true
                            -1L
                        }
                        else -> hydrationDeferEpoch
                    }
                }
            if (deferEpochAtEntry < 0L) return

            val state = currentState()
            val payload = currentPayloadOverride ?: state.payload
            val effectiveState =
                if (payload === state.payload) state else state.copy(payload = payload)
            val provenance = currentProvenanceOverride ?: dataSource.currentReplyCacheProvenance()
            val syncCoreActive =
                provenance != null &&
                    dataSource.hasThreadRepliesSyncStore &&
                    dataSource.isThreadRepliesSyncCoreEnabledFor(provenance.serverId) &&
                    RaftThreadSurfaceKind.allowsReplyInThread(payload.surfaceKind, payload.channelKind)
            val page =
                if (syncCoreActive && provenance != null) {
                    captureThreadRepliesPageIdentity(payload, provenance)
                } else {
                    null
                }
            if (!syncCoreActive || provenance == null || page == null) {
                val cancelStatus = cancelActiveBindingIfDeferEpoch(deferEpochAtEntry)
                if (cancelStatus == SeqlockCheck.EpochChanged) {
                    currentPayloadOverride = null
                    currentProvenanceOverride = null
                    continue
                }
                return
            }
            val desiredBinding = PageBinding(provenance = provenance, page = page)
            // Gather all external state BEFORE acquiring leaf lock (prevents AB-BA with replyCacheProvenanceLock).
            val projections = dataSource.peekSyncCoreReplyProjectionsIfCurrent(page, provenance)
            val now = nowMillis()
            val networkAllowedWithoutLock = isNetworkHydrationAllowedWithoutLock(effectiveState, desiredBinding)

            val jobsToCancel = mutableListOf<Job>()
            var capturedEpoch = 0L
            var effectiveBinding = desiredBinding
            var launchNeeded = false
            val lock2Status =
                synchronized(lock) {
                    val check = checkSeqlockLocked(deferEpochAtEntry)
                    if (check != SeqlockCheck.Clean) {
                        check
                    } else {
                        val currentActive = activeBinding
                        if (currentActive != null && currentActive.sameTransparentSessionAs(desiredBinding)) {
                            // Preserve activeBinding across transparent token rotations so an in-flight
                            // drain loop or wake timer is neither cancelled nor loses backoff/local-check state.
                            effectiveBinding = currentActive
                        } else {
                            epoch += 1L
                            val preservedUnreadTarget =
                                unreadJumpTargetId?.takeIf { targetId ->
                                    currentActive == null &&
                                        payload.messages.any { it.id == targetId && !it.hasLocalSendState() }
                                }
                            resetBindingStateLocked()
                            unreadJumpTargetId = preservedUnreadTarget
                            activeBinding = desiredBinding
                            effectiveBinding = desiredBinding
                            jobsToCancel += takeActiveJobsLocked()
                        }
                        reconcileUnreadJumpTargetLocked(payload, projections)
                        capturedEpoch = epoch
                        if (workerJob?.isActive == true) {
                            pendingEvaluation = true
                        } else if (hasActionableHydrationWorkLocked(payload, projections, now, networkAllowedWithoutLock)) {
                            launchNeeded = true
                        }
                        SeqlockCheck.Clean
                    }
                }
            jobsToCancel.forEach { it.cancel() }
            when (lock2Status) {
                SeqlockCheck.Stale, SeqlockCheck.Deferred -> return
                SeqlockCheck.EpochChanged -> {
                    currentPayloadOverride = null
                    currentProvenanceOverride = null
                    continue
                }
                SeqlockCheck.Clean -> Unit
            }
            if (!launchNeeded) return
            val workerEpoch = capturedEpoch
            val bindingForWorker = effectiveBinding

            val newWorker =
                scope.launch(start = CoroutineStart.LAZY) {
                    try {
                        runDrainLoop(bindingForWorker, workerEpoch)
                    } finally {
                        val shouldRestart =
                            synchronized(lock) {
                                if (epoch == workerEpoch && activeBinding == bindingForWorker) {
                                    workerJob = null
                                    val restart = pendingEvaluation && !cleared && hydrationDeferDepth == 0
                                    pendingEvaluation = false
                                    if (hydrationDeferDepth > 0 && !cleared) {
                                        deferredEvaluationPending = true
                                    }
                                    restart
                                } else {
                                    false
                                }
                            }
                        if (shouldRestart) {
                            onStateChanged()
                        }
                    }
                }
            val lock3Status =
                synchronized(lock) {
                    val check = checkSeqlockLocked(deferEpochAtEntry, bindingForWorker, workerEpoch)
                    if (check == SeqlockCheck.Clean) {
                        if (workerJob?.isActive != true) {
                            workerJob = newWorker
                            SeqlockCheck.Clean
                        } else {
                            pendingEvaluation = true
                            SeqlockCheck.Stale
                        }
                    } else {
                        check
                    }
                }
            when (lock3Status) {
                SeqlockCheck.Clean -> {
                    newWorker.start()
                    return
                }
                SeqlockCheck.EpochChanged -> {
                    newWorker.cancel()
                    currentPayloadOverride = null
                    currentProvenanceOverride = null
                    continue
                }
                SeqlockCheck.Deferred, SeqlockCheck.Stale -> {
                    newWorker.cancel()
                    return
                }
            }
        }
    }

    private fun checkSeqlockLocked(
        expectedDeferEpoch: Long,
        binding: PageBinding? = null,
        bindingEpoch: Long = 0L,
    ): SeqlockCheck =
        when {
            cleared -> SeqlockCheck.Stale
            binding != null && !isBindingCurrentLocked(binding, bindingEpoch) -> SeqlockCheck.Stale
            hydrationDeferDepth > 0 -> {
                deferredEvaluationPending = true
                SeqlockCheck.Deferred
            }
            hydrationDeferEpoch != expectedDeferEpoch -> SeqlockCheck.EpochChanged
            else -> SeqlockCheck.Clean
        }

    private fun cancelActiveBindingIfDeferEpoch(expectedDeferEpoch: Long): SeqlockCheck {
        var jobsToCancel: List<Job> = emptyList()
        val status =
            synchronized(lock) {
                val check = checkSeqlockLocked(expectedDeferEpoch)
                if (check != SeqlockCheck.Clean) {
                    check
                } else {
                    if (activeBinding != null || workerJob != null || wakeTimerJob != null) {
                        epoch += 1L
                        resetBindingStateLocked()
                        jobsToCancel = takeActiveJobsLocked()
                    }
                    SeqlockCheck.Clean
                }
            }
        jobsToCancel.forEach { it.cancel() }
        return status
    }

    private fun cancelActiveBinding() {
        val jobsToCancel =
            synchronized(lock) {
                if (activeBinding == null && workerJob == null && wakeTimerJob == null) {
                    return
                }
                epoch += 1L
                resetBindingStateLocked()
                takeActiveJobsLocked()
            }
        jobsToCancel.forEach { it.cancel() }
    }

    private fun cancelWakeTimerIfCurrent(
        binding: PageBinding,
        bindingEpoch: Long,
        expectedDeferEpoch: Long,
    ): SeqlockCheck {
        var timerToCancel: Job? = null
        val status =
            synchronized(lock) {
                val check = checkSeqlockLocked(expectedDeferEpoch, binding, bindingEpoch)
                if (check == SeqlockCheck.Clean && wakeTimerJob != null) {
                    wakeTimerDeadlineMillis = null
                    timerToCancel = wakeTimerJob
                    wakeTimerJob = null
                }
                check
            }
        timerToCancel?.cancel()
        return status
    }

    private fun resetBindingStateLocked() {
        activeBinding = null
        pendingEvaluation = false
        inFlightParentIds = emptySet()
        localCheckedCountByParentId.clear()
        backoffByParentId.clear()
        settledMissingAtCountByParentId.clear()
        permissionDenied = false
        unreadJumpTargetId = null
        wakeTimerDeadlineMillis = null
    }

    private fun takeActiveJobsLocked(): List<Job> {
        val jobs = mutableListOf<Job>()
        workerJob?.let { jobs += it }
        workerJob = null
        wakeTimerJob?.let { jobs += it }
        wakeTimerJob = null
        wakeTimerDeadlineMillis = null
        return jobs
    }

    /**
     * Auto-clears [unreadJumpTargetId] when the target is no longer in the visible timeline or
     * has already achieved an [ThreadReplyProjectionAuthority.Authoritative] projection confirming
     * at least `maxOf(expectedReplyCount, 1)`. Prevents stale unread targets from sticking across
     * later live delete-to-zero events or tail jumps.
     */
    private fun reconcileUnreadJumpTargetLocked(
        payload: RaftThreadScreenPayload,
        projections: Map<String, ThreadReplyScopeProjection>,
    ) {
        val targetId = unreadJumpTargetId ?: return
        val message = payload.messages.firstOrNull { !it.hasLocalSendState() && it.id == targetId }
        if (message == null) {
            unreadJumpTargetId = null
            return
        }
        val projection = projections[targetId] ?: return
        val requiredConfirmed = maxOf(message.replyCount.coerceAtLeast(0), 1)
        if (
            projection.authority == ThreadReplyProjectionAuthority.Authoritative &&
            (projection.authoritativeConfirmedReplyCount ?: -1) >= requiredConfirmed
        ) {
            unreadJumpTargetId = null
        }
    }

    private fun hasActionableHydrationWorkLocked(
        payload: RaftThreadScreenPayload,
        projections: Map<String, ThreadReplyScopeProjection>,
        nowMillisValue: Long,
        networkAllowedWithoutLock: Boolean,
    ): Boolean {
        val expectations = collectExpectations(payload, unreadJumpTargetId)
        if (expectations.isEmpty()) return false
        val rawNeeded =
            planMissingReplyHydration(
                parents = expectations,
                projections = projections,
                inFlightParentIds = emptySet(),
                cooldownParentIds = emptySet(),
                limit = InlineThreadReplyPreviewLimit,
                maxBatchSize = Int.MAX_VALUE,
            )
        if (rawNeeded.isEmpty()) return false
        val rawNeededSet = rawNeeded.toHashSet()
        // Step A: any missing/behind candidate that has not been locally checked at its current count.
        val hasUncheckedLocal =
            expectations.any { exp ->
                exp.parentMessageId in rawNeededSet &&
                    localCheckedCountByParentId[exp.parentMessageId] != exp.expectedReplyCount
            }
        if (hasUncheckedLocal) return true
        // Step B: network hydration only when allowed & not permission-denied.
        if (!networkAllowedWithoutLock || permissionDenied) return false
        var minCooldownWakeAt: Long? = null
        for (exp in expectations) {
            val id = exp.parentMessageId
            if (id !in rawNeededSet) continue
            val settledCount = settledMissingAtCountByParentId[id]
            if (settledCount != null && exp.expectedReplyCount <= settledCount && !exp.isUnreadJumpTarget) {
                continue
            }
            val retryAfter = backoffByParentId[id]?.retryAfterMillis
            if (retryAfter == null || retryAfter <= nowMillisValue) {
                return true
            }
            minCooldownWakeAt = minCooldownWakeAt?.let { minOf(it, retryAfter) } ?: retryAfter
        }
        if (minCooldownWakeAt == null) return false
        val existingDeadline = wakeTimerDeadlineMillis
        return !(wakeTimerJob?.isActive == true && existingDeadline != null && existingDeadline <= minCooldownWakeAt)
    }

    private fun isBindingCurrentLocked(binding: PageBinding, bindingEpoch: Long): Boolean =
        !cleared && epoch == bindingEpoch && activeBinding == binding

    private fun isBindingCurrent(binding: PageBinding, bindingEpoch: Long): Boolean =
        synchronized(lock) { isBindingCurrentLocked(binding, bindingEpoch) }

    private fun consumePendingEvaluation(binding: PageBinding, bindingEpoch: Long): Boolean =
        synchronized(lock) {
            when {
                !isBindingCurrentLocked(binding, bindingEpoch) -> false
                hydrationDeferDepth > 0 -> {
                    if (!cleared) deferredEvaluationPending = true
                    false
                }
                !pendingEvaluation -> false
                else -> {
                    pendingEvaluation = false
                    true
                }
            }
        }

    private fun isSurfaceAndProvenanceEligible(
        payload: RaftThreadScreenPayload,
        binding: PageBinding,
    ): Boolean {
        if (!dataSource.hasThreadRepliesSyncStore) return false
        if (!dataSource.isCurrentReplyCacheProvenanceForLocalSend(binding.provenance)) return false
        if (!dataSource.isThreadRepliesSyncCoreEnabledFor(binding.provenance.serverId)) return false
        if (!RaftThreadSurfaceKind.allowsReplyInThread(payload.surfaceKind, payload.channelKind)) return false
        return captureThreadRepliesPageIdentity(payload, binding.provenance) == binding.page
    }

    private fun isNetworkHydrationAllowedWithoutLock(
        state: SharedThreadState,
        binding: PageBinding,
    ): Boolean {
        if (!isNetworkAvailable()) return false
        if (!isSurfaceAndProvenanceEligible(state.payload, binding)) return false
        if (state.conversationAccessLost || state.channelAccessDenied) return false
        if (
            state.accessResolution == ThreadAccessResolution.NoPermission ||
            state.accessResolution == ThreadAccessResolution.Error
        ) {
            return false
        }
        val payload = state.payload
        if (!payload.hasRenderableThreadContent()) return false
        if (payload.durableLastKnown || payload.mainLoadFailed) return false
        if (payload.status == "no_permission" || payload.status == "error") return false
        if (isConversationUnavailableErrorCode(payload.errorCode)) return false
        return true
    }

    private fun isNetworkHydrationAllowed(
        state: SharedThreadState,
        binding: PageBinding,
    ): Boolean {
        if (synchronized(lock) { permissionDenied }) return false
        return isNetworkHydrationAllowedWithoutLock(state, binding)
    }

    private fun collectExpectations(
        payload: RaftThreadScreenPayload,
        currentUnreadTarget: String?,
    ): List<ThreadReplyHydrationExpectation> {
        val expectations = ArrayList<ThreadReplyHydrationExpectation>()
        var unreadTargetExpectation: ThreadReplyHydrationExpectation? = null
        for (message in payload.messages) {
            if (message.hasLocalSendState()) continue
            val id = message.id.trim()
            if (id.isEmpty() || id.startsWith(ThreadTransientLocalSendIdPrefix)) continue
            val isUnreadTarget = currentUnreadTarget != null && id == currentUnreadTarget
            val expectedCount = message.replyCount.coerceAtLeast(0)
            if (expectedCount <= 0 && !isUnreadTarget) continue
            val expectation =
                ThreadReplyHydrationExpectation(
                    parentMessageId = id,
                    expectedReplyCount = expectedCount,
                    hasLocalSendState = false,
                    unreadReplyCount = message.unreadReplyCount.coerceAtLeast(0),
                    isUnreadJumpTarget = isUnreadTarget,
                )
            if (isUnreadTarget && unreadTargetExpectation == null) {
                unreadTargetExpectation = expectation
            } else {
                expectations += expectation
            }
        }
        return if (unreadTargetExpectation != null) {
            buildList(expectations.size + 1) {
                add(unreadTargetExpectation)
                addAll(expectations)
            }
        } else {
            expectations
        }
    }

    private suspend fun runDrainLoop(binding: PageBinding, bindingEpoch: Long) {
        while (isBindingCurrent(binding, bindingEpoch)) {
            val deferEpochBeforeStepA =
                synchronized(lock) {
                    when {
                        !isBindingCurrentLocked(binding, bindingEpoch) -> -2L
                        hydrationDeferDepth > 0 -> {
                            if (!cleared) deferredEvaluationPending = true
                            -1L
                        }
                        else -> {
                            pendingEvaluation = false
                            hydrationDeferEpoch
                        }
                    }
                }
            if (deferEpochBeforeStepA < 0L) return
            val state = currentState()
            val payload = state.payload
            if (!isSurfaceAndProvenanceEligible(payload, binding)) return

            val initialProjections = dataSource.peekSyncCoreReplyProjectionsIfCurrent(binding.page, binding.provenance)
            var currentUnreadTarget: String? = null
            val stepAReconcile =
                synchronized(lock) {
                    val check = checkSeqlockLocked(deferEpochBeforeStepA, binding, bindingEpoch)
                    if (check == SeqlockCheck.Clean) {
                        reconcileUnreadJumpTargetLocked(payload, initialProjections)
                        currentUnreadTarget = unreadJumpTargetId
                    }
                    check
                }
            when (stepAReconcile) {
                SeqlockCheck.Stale, SeqlockCheck.Deferred -> return
                SeqlockCheck.EpochChanged -> continue
                SeqlockCheck.Clean -> Unit
            }
            val allExpectations = collectExpectations(payload, currentUnreadTarget)
            if (allExpectations.isEmpty()) {
                when (cancelWakeTimerIfCurrent(binding, bindingEpoch, deferEpochBeforeStepA)) {
                    SeqlockCheck.Stale, SeqlockCheck.Deferred -> return
                    SeqlockCheck.EpochChanged -> continue
                    SeqlockCheck.Clean -> {
                        if (!consumePendingEvaluation(binding, bindingEpoch)) return
                        continue
                    }
                }
            }

            // Step A: Zero-network local hydration (disk reply window cache + local unified child
            // threads). Allowed even when offline or durableLastKnown == true.
            val localCandidatesResult =
                findUncheckedLocalCandidates(
                    expectations = allExpectations,
                    projections = initialProjections,
                    binding = binding,
                    bindingEpoch = bindingEpoch,
                    expectedDeferEpoch = deferEpochBeforeStepA,
                )
            when (localCandidatesResult.status) {
                SeqlockCheck.Stale, SeqlockCheck.Deferred -> return
                SeqlockCheck.EpochChanged -> continue
                SeqlockCheck.Clean -> Unit
            }
            if (localCandidatesResult.candidates.isNotEmpty()) {
                hydrateLocallyIfCurrent(
                    binding = binding,
                    bindingEpoch = bindingEpoch,
                    state = state,
                    candidates = localCandidatesResult.candidates,
                )
                if (!isBindingCurrent(binding, bindingEpoch)) return
            }

            // Step B: Targeted missing/behind network hydration behind all fences.
            val deferEpochBeforeStepB =
                synchronized(lock) {
                    when {
                        !isBindingCurrentLocked(binding, bindingEpoch) -> -2L
                        hydrationDeferDepth > 0 -> {
                            if (!cleared) deferredEvaluationPending = true
                            -1L
                        }
                        else -> hydrationDeferEpoch
                    }
                }
            if (deferEpochBeforeStepB < 0L) return
            val latestState = currentState()
            val latestPayload = latestState.payload
            if (!isBindingCurrent(binding, bindingEpoch)) return
            if (!isNetworkHydrationAllowed(latestState, binding)) {
                return
            }

            val latestProjections = dataSource.peekSyncCoreReplyProjectionsIfCurrent(binding.page, binding.provenance)
            var refreshedUnreadTarget: String? = null
            val stepBReconcile =
                synchronized(lock) {
                    val check = checkSeqlockLocked(deferEpochBeforeStepB, binding, bindingEpoch)
                    if (check == SeqlockCheck.Clean) {
                        reconcileUnreadJumpTargetLocked(latestPayload, latestProjections)
                        refreshedUnreadTarget = unreadJumpTargetId
                    }
                    check
                }
            when (stepBReconcile) {
                SeqlockCheck.Stale, SeqlockCheck.Deferred -> return
                SeqlockCheck.EpochChanged -> continue
                SeqlockCheck.Clean -> Unit
            }
            val refreshedExpectations = collectExpectations(latestPayload, refreshedUnreadTarget)

            val now = nowMillis()
            val plannedBatch =
                selectNextNetworkBatch(
                    expectations = refreshedExpectations,
                    projections = latestProjections,
                    nowMillisValue = now,
                    binding = binding,
                    bindingEpoch = bindingEpoch,
                    expectedDeferEpoch = deferEpochBeforeStepB,
                )
            when (plannedBatch.status) {
                SeqlockCheck.Stale, SeqlockCheck.Deferred -> return
                SeqlockCheck.EpochChanged -> continue
                SeqlockCheck.Clean -> Unit
            }
            val batch = plannedBatch.batch
            val nextWakeAtMillis = plannedBatch.nextWakeAtMillis
            val expectedCountByParentId = plannedBatch.expectedCountByParentId

            if (batch.isEmpty()) {
                val timerStatus =
                    if (nextWakeAtMillis != null) {
                        scheduleWakeTimer(binding, bindingEpoch, nextWakeAtMillis, now, deferEpochBeforeStepB)
                    } else {
                        cancelWakeTimerIfCurrent(binding, bindingEpoch, deferEpochBeforeStepB)
                    }
                when (timerStatus) {
                    SeqlockCheck.Stale, SeqlockCheck.Deferred -> return
                    SeqlockCheck.EpochChanged -> continue
                    SeqlockCheck.Clean -> {
                        if (!consumePendingEvaluation(binding, bindingEpoch)) return
                        continue
                    }
                }
            }

            val producerContext =
                dataSource.captureReplyCacheProducerContext()
                    ?.takeIf { it.provenance.isCurrentOrSuccessorForLocalSend(binding.provenance) }
                    ?: return
            val inFlightStatus =
                synchronized(lock) {
                    val check = checkSeqlockLocked(deferEpochBeforeStepB, binding, bindingEpoch)
                    if (check == SeqlockCheck.Clean) {
                        inFlightParentIds = batch.toSet()
                    }
                    check
                }
            when (inFlightStatus) {
                SeqlockCheck.Stale, SeqlockCheck.Deferred -> return
                SeqlockCheck.EpochChanged -> continue
                SeqlockCheck.Clean -> Unit
            }

            try {
                diagnosticsLogger?.invoke(
                    "thread_declarative_reply_hydration_start threadId=${binding.page.parentScopeId} " +
                        "batchSize=${batch.size} unreadTarget=${refreshedUnreadTarget?.take(8) ?: "none"}"
                )
                val fetchResult =
                    try {
                        dataSource.fetchTargetedReplySummariesForParents(
                            basePayload = latestPayload,
                            expectedContext = producerContext,
                            parentMessageIds = batch,
                            fetchReason = InboxFetchReason.Manual,
                        )
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        DataResult.Error(
                            ScreenError(
                                code = "thread_declarative_reply_hydration_exception",
                                retryable = true,
                            )
                        )
                    }
                if (!isBindingCurrent(binding, bindingEpoch)) return
                handleTargetedFetchResult(
                    binding = binding,
                    bindingEpoch = bindingEpoch,
                    routePayload = latestPayload,
                    batch = batch,
                    expectedCountByParentId = expectedCountByParentId,
                    result = fetchResult,
                )
            } finally {
                synchronized(lock) {
                    if (epoch == bindingEpoch) {
                        inFlightParentIds = emptySet()
                    }
                }
            }
        }
    }

    private data class LocalCandidatesResult(
        val status: SeqlockCheck,
        val candidates: List<ThreadReplyHydrationExpectation>,
    )

    private fun findUncheckedLocalCandidates(
        expectations: List<ThreadReplyHydrationExpectation>,
        projections: Map<String, ThreadReplyScopeProjection>,
        binding: PageBinding,
        bindingEpoch: Long,
        expectedDeferEpoch: Long,
    ): LocalCandidatesResult {
        val rawNeeded =
            planMissingReplyHydration(
                parents = expectations,
                projections = projections,
                inFlightParentIds = emptySet(),
                cooldownParentIds = emptySet(),
                limit = InlineThreadReplyPreviewLimit,
                maxBatchSize = Int.MAX_VALUE,
            ).toHashSet()
        if (rawNeeded.isEmpty()) {
            val status =
                synchronized(lock) {
                    checkSeqlockLocked(expectedDeferEpoch, binding, bindingEpoch)
                }
            return LocalCandidatesResult(status = status, candidates = emptyList())
        }
        return synchronized(lock) {
            val check = checkSeqlockLocked(expectedDeferEpoch, binding, bindingEpoch)
            if (check != SeqlockCheck.Clean) {
                LocalCandidatesResult(status = check, candidates = emptyList())
            } else {
                LocalCandidatesResult(
                    status = SeqlockCheck.Clean,
                    candidates =
                        expectations.filter { expectation ->
                            expectation.parentMessageId in rawNeeded &&
                                localCheckedCountByParentId[expectation.parentMessageId] != expectation.expectedReplyCount
                        },
                )
            }
        }
    }

    private suspend fun hydrateLocallyIfCurrent(
        binding: PageBinding,
        bindingEpoch: Long,
        state: SharedThreadState,
        candidates: List<ThreadReplyHydrationExpectation>,
    ): Boolean {
        val producerContext =
            dataSource.captureReplyCacheProducerContext()
                ?.takeIf { it.provenance.isCurrentOrSuccessorForLocalSend(binding.provenance) }
                ?: return false
        val candidateIds = candidates.map { it.parentMessageId }
        val expectedById = candidates.associate { it.parentMessageId to it.expectedReplyCount }
        var seededAny = false

        // Step A1: Disk RaftThreadReplyWindowCache.loadParents
        val diskWindows =
            dataSource.storedReplyWindowsForParentsIfCurrent(
                page = binding.page,
                context = producerContext,
                parentMessageIds = candidateIds,
            )
        if (!isBindingCurrent(binding, bindingEpoch)) return false
        if (diskWindows.isNotEmpty()) {
            dataSource.seedLocalCacheReplyWindowsIfCurrent(
                page = binding.page,
                expectedProvenance = binding.provenance,
                windows = diskWindows,
            )
            seededAny = true
        }

        // Step A2: Local unified child-thread synthesis (when enabled and any candidate is still
        // missing or behind after Step A1).
        if (dataSource.isUnifiedMessageStoreEnabledFor(binding.provenance.serverId)) {
            val projectionsAfterDisk =
                dataSource.peekSyncCoreReplyProjectionsIfCurrent(binding.page, binding.provenance)
            val stillMissingForChild =
                planMissingReplyHydration(
                    parents = candidates,
                    projections = projectionsAfterDisk,
                    inFlightParentIds = emptySet(),
                    cooldownParentIds = emptySet(),
                    limit = InlineThreadReplyPreviewLimit,
                    maxBatchSize = Int.MAX_VALUE,
                ).toHashSet()
            if (stillMissingForChild.isNotEmpty()) {
                val payload = state.payload
                val timelineChannelId = payload.resolveThreadRouteIdentity().timelineChannelId
                val knownThreadIdsByParent =
                    buildMap<String, String> {
                        if (timelineChannelId != null) {
                            state.unreadThreadParents.forEach { (threadChannelId, parent) ->
                                if (
                                    parent.parentChannelId == timelineChannelId &&
                                    parent.parentMessageId.isNotBlank() &&
                                    threadChannelId.isNotBlank()
                                ) {
                                    put(parent.parentMessageId, threadChannelId)
                                }
                            }
                        }
                        projectionsAfterDisk.forEach { (parentId, projection) ->
                            val tid = projection.identity.threadChannelId.trim()
                            if (tid.isNotEmpty()) put(parentId, tid)
                        }
                    }
                val sliceMessages =
                    payload.messages.mapNotNull { message ->
                        if (message.hasLocalSendState() || message.id !in stillMissingForChild) {
                            return@mapNotNull null
                        }
                        val resolvedThreadId =
                            message.threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
                                ?: knownThreadIdsByParent[message.id]
                        message.copy(
                            threadChannelId = resolvedThreadId ?: message.threadChannelId,
                            inlineReplies = null,
                        )
                    }
                if (sliceMessages.isNotEmpty()) {
                    val tinySlice = payload.copy(messages = sliceMessages, originMessage = null)
                    val enriched = dataSource.enrichUnifiedInlineRepliesIfCurrent(tinySlice, producerContext)
                    if (!isBindingCurrent(binding, bindingEpoch)) return false
                    for (message in enriched.messages) {
                        val inline = message.inlineReplies ?: continue
                        if (inline.replies.isEmpty()) continue
                        val threadId =
                            message.threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
                                ?: knownThreadIdsByParent[message.id]
                                ?: continue
                        dataSource.seedLocalChildSynthesizedRepliesIfCurrent(
                            page = binding.page,
                            expectedProvenance = binding.provenance,
                            parentMessageId = message.id,
                            threadChannelId = threadId,
                            model = inline,
                        )
                        seededAny = true
                    }
                }
            }
        }

        synchronized(lock) {
            if (isBindingCurrentLocked(binding, bindingEpoch)) {
                expectedById.forEach { (parentId, expectedCount) ->
                    localCheckedCountByParentId[parentId] = expectedCount
                }
            }
        }
        return seededAny
    }

    private data class PlannedNetworkBatch(
        val status: SeqlockCheck,
        val batch: List<String>,
        val nextWakeAtMillis: Long?,
        val expectedCountByParentId: Map<String, Int>,
    )

    private fun selectNextNetworkBatch(
        expectations: List<ThreadReplyHydrationExpectation>,
        projections: Map<String, ThreadReplyScopeProjection>,
        nowMillisValue: Long,
        binding: PageBinding,
        bindingEpoch: Long,
        expectedDeferEpoch: Long,
    ): PlannedNetworkBatch {
        var currentInFlight: Set<String> = emptySet()
        var filteredExpectations: List<ThreadReplyHydrationExpectation> = emptyList()
        val lock1Status =
            synchronized(lock) {
                val check = checkSeqlockLocked(expectedDeferEpoch, binding, bindingEpoch)
                if (check == SeqlockCheck.Clean) {
                    filteredExpectations =
                        expectations.filter { expectation ->
                            val settledCount = settledMissingAtCountByParentId[expectation.parentMessageId]
                            if (settledCount == null) {
                                true
                            } else if (expectation.expectedReplyCount > settledCount || expectation.isUnreadJumpTarget) {
                                settledMissingAtCountByParentId.remove(expectation.parentMessageId)
                                true
                            } else {
                                false
                            }
                        }
                    currentInFlight = inFlightParentIds
                }
                check
            }
        if (lock1Status != SeqlockCheck.Clean) {
            return PlannedNetworkBatch(lock1Status, emptyList(), null, emptyMap())
        }
        if (filteredExpectations.isEmpty()) {
            return PlannedNetworkBatch(SeqlockCheck.Clean, emptyList(), null, emptyMap())
        }
        val allNeededIds =
            planMissingReplyHydration(
                parents = filteredExpectations,
                projections = projections,
                inFlightParentIds = currentInFlight,
                cooldownParentIds = emptySet(),
                limit = InlineThreadReplyPreviewLimit,
                maxBatchSize = Int.MAX_VALUE,
            )
        val allNeededSet = allNeededIds.toHashSet()
        val cooldownParentIds = HashSet<String>()
        var nextWakeAtMillis: Long? = null
        val lock2Status =
            synchronized(lock) {
                val check = checkSeqlockLocked(expectedDeferEpoch, binding, bindingEpoch)
                if (check == SeqlockCheck.Clean) {
                    // Prune backoff entries for parents already satisfied by SyncCore (e.g. via live
                    // realtime event or concurrent refresh) so stale timers are never armed.
                    val iterator = backoffByParentId.entries.iterator()
                    while (iterator.hasNext()) {
                        val (parentId, backoff) = iterator.next()
                        if (parentId !in allNeededSet && parentId !in currentInFlight) {
                            iterator.remove()
                        } else if (parentId in allNeededSet && backoff.retryAfterMillis > nowMillisValue) {
                            cooldownParentIds += parentId
                            nextWakeAtMillis =
                                nextWakeAtMillis?.let { minOf(it, backoff.retryAfterMillis) } ?: backoff.retryAfterMillis
                        }
                    }
                }
                check
            }
        if (lock2Status != SeqlockCheck.Clean) {
            return PlannedNetworkBatch(lock2Status, emptyList(), null, emptyMap())
        }
        val batch =
            planMissingReplyHydration(
                parents = filteredExpectations,
                projections = projections,
                inFlightParentIds = currentInFlight,
                cooldownParentIds = cooldownParentIds,
                limit = InlineThreadReplyPreviewLimit,
                maxBatchSize = maxBatchSize,
            )
        val expectedCountByParentId =
            filteredExpectations.associate { it.parentMessageId to it.expectedReplyCount }
        return PlannedNetworkBatch(
            status = SeqlockCheck.Clean,
            batch = batch,
            nextWakeAtMillis = nextWakeAtMillis,
            expectedCountByParentId = expectedCountByParentId,
        )
    }

    private fun handleTargetedFetchResult(
        binding: PageBinding,
        bindingEpoch: Long,
        routePayload: RaftThreadScreenPayload,
        batch: List<String>,
        expectedCountByParentId: Map<String, Int>,
        result: DataResult<ThreadTargetedReplySummariesResult>,
    ) {
        when (result) {
            is DataResult.NoPermission -> {
                val timerToCancel =
                    synchronized(lock) {
                        if (!isBindingCurrentLocked(binding, bindingEpoch)) return
                        permissionDenied = true
                        backoffByParentId.clear()
                        wakeTimerDeadlineMillis = null
                        wakeTimerJob.also { wakeTimerJob = null }
                    }
                timerToCancel?.cancel()
                diagnosticsLogger?.invoke(
                    "thread_declarative_reply_hydration_result threadId=${binding.page.parentScopeId} " +
                        "result=no_permission batchSize=${batch.size}"
                )
            }
            is DataResult.Empty -> {
                synchronized(lock) {
                    if (!isBindingCurrentLocked(binding, bindingEpoch)) return
                    for (parentId in batch) {
                        settledMissingAtCountByParentId[parentId] = expectedCountByParentId[parentId] ?: 0
                        backoffByParentId.remove(parentId)
                        if (unreadJumpTargetId == parentId) unreadJumpTargetId = null
                    }
                }
            }
            is DataResult.Error -> {
                if (result.error.code == ReplyCacheProvenanceStaleCode) {
                    cancelActiveBinding()
                    return
                }
                if (result.isChannelAccessDenial()) {
                    val timerToCancel =
                        synchronized(lock) {
                            if (!isBindingCurrentLocked(binding, bindingEpoch)) return
                            permissionDenied = true
                            backoffByParentId.clear()
                            wakeTimerDeadlineMillis = null
                            wakeTimerJob.also { wakeTimerJob = null }
                        }
                    timerToCancel?.cancel()
                    return
                }
                if (!result.error.retryable) {
                    synchronized(lock) {
                        if (!isBindingCurrentLocked(binding, bindingEpoch)) return
                        for (parentId in batch) {
                            settledMissingAtCountByParentId[parentId] = expectedCountByParentId[parentId] ?: 0
                            backoffByParentId.remove(parentId)
                            if (unreadJumpTargetId == parentId) unreadJumpTargetId = null
                        }
                    }
                    diagnosticsLogger?.invoke(
                        "thread_declarative_reply_hydration_result threadId=${binding.page.parentScopeId} " +
                            "result=non_retryable_error code=${result.error.code} batchSize=${batch.size}"
                    )
                    return
                }
                recordRetryableBackoff(binding, bindingEpoch, batch, reason = result.error.code)
            }
            is DataResult.Content -> {
                val targeted = result.data
                val snapshot = targeted.snapshot
                if (!snapshot.channelSummariesAuthoritative) {
                    // Channel summaries request failed and repository returned followed-threads
                    // fallback: NEVER commit fallback rows to SyncCore as Authoritative. Still
                    // fold viewer follow/unread metadata if present and apply bounded backoff.
                    foldViewerMetadataPatch(
                        binding = binding,
                        bindingEpoch = bindingEpoch,
                        routePayload = routePayload,
                        batch = batch,
                        snapshot = snapshot,
                        authoritativeOmissionAllowed = false,
                        supersededByNewerReplyCount = emptyMap(),
                    )
                    recordRetryableBackoff(binding, bindingEpoch, batch, reason = "non_authoritative_fallback")
                    return
                }

                val latestPayload = currentState().payload
                val existingProjections =
                    dataSource.peekSyncCoreReplyProjectionsIfCurrent(binding.page, binding.provenance)
                val messagesById = latestPayload.messages.associateBy { it.id }
                val zeroReplyParentsForSyncCore = mutableListOf<Pair<String, String>>()
                val omittedZeroParentsForFacts = mutableListOf<Pair<String, String?>>()
                for (parentId in batch) {
                    if (parentId in snapshot.channelSummaryParentIds) continue
                    val knownThreadChannelId =
                        messagesById[parentId]?.threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
                            ?: existingProjections[parentId]?.identity?.threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
                    omittedZeroParentsForFacts += parentId to knownThreadChannelId
                    if (knownThreadChannelId != null) {
                        zeroReplyParentsForSyncCore += parentId to knownThreadChannelId
                    }
                }

                // Arbitrate against newer live realtime reply-count facts BEFORE ingesting into
                // SyncCore or patching viewer metadata so an in-flight pre-delete response never
                // resurrects a live delete-to-zero thread and an omitted response never clobbers a
                // newer live reply's unread count.
                val cacheThreadId = routePayload.cacheThreadId() ?: binding.page.parentScopeId
                val factsOutcome =
                    dataSource.recordAuthoritativeReplyCountFactsIfCurrent(
                        threadId = cacheThreadId,
                        snapshot = snapshot,
                        omittedZeroReplyParents = omittedZeroParentsForFacts,
                        observedAt = targeted.requestedAt,
                        expectedProvenance = binding.provenance,
                    )
                if (!factsOutcome.provenanceCurrent) return
                val supersededByNewerReplyCount = factsOutcome.supersededByNewerReplyCount

                val filteredZeroReplyParents =
                    zeroReplyParentsForSyncCore.filter { (parentId, _) ->
                        parentId !in supersededByNewerReplyCount
                    }
                val syncCoreSnapshots =
                    snapshot.toAuthoritativeReplySnapshots(
                        page = binding.page,
                        zeroReplyParents = filteredZeroReplyParents,
                    ).filter { snap ->
                        supersededByNewerReplyCount[snap.identity.parentMessageId] != 0
                    }

                synchronized(lock) {
                    if (!isBindingCurrentLocked(binding, bindingEpoch)) return
                    for (parentId in batch) {
                        backoffByParentId.remove(parentId)
                        if (parentId in snapshot.channelSummaryParentIds || parentId in supersededByNewerReplyCount) {
                            settledMissingAtCountByParentId.remove(parentId)
                        } else {
                            settledMissingAtCountByParentId[parentId] = expectedCountByParentId[parentId] ?: 0
                        }
                        if (unreadJumpTargetId == parentId) {
                            unreadJumpTargetId = null
                        }
                    }
                }

                if (syncCoreSnapshots.isNotEmpty()) {
                    dataSource.ingestAuthoritativeReplySummariesIfCurrent(
                        page = binding.page,
                        expectedProvenance = binding.provenance,
                        snapshots = syncCoreSnapshots,
                    )
                }

                foldViewerMetadataPatch(
                    binding = binding,
                    bindingEpoch = bindingEpoch,
                    routePayload = routePayload,
                    batch = batch,
                    snapshot = snapshot,
                    authoritativeOmissionAllowed = true,
                    supersededByNewerReplyCount = supersededByNewerReplyCount,
                )
                diagnosticsLogger?.invoke(
                    "thread_declarative_reply_hydration_result threadId=${binding.page.parentScopeId} " +
                        "result=ok batchSize=${batch.size} authoritativeSummaries=${snapshot.channelSummaryParentIds.size} " +
                        "omitted=${omittedZeroParentsForFacts.size} superseded=${supersededByNewerReplyCount.size}"
                )
            }
        }
    }

    private fun recordRetryableBackoff(
        binding: PageBinding,
        bindingEpoch: Long,
        batch: List<String>,
        reason: String,
    ) {
        val now = nowMillis()
        var maxDelayMs = 0L
        synchronized(lock) {
            if (!isBindingCurrentLocked(binding, bindingEpoch)) return
            for (parentId in batch) {
                val nextFailures = (backoffByParentId[parentId]?.consecutiveFailures ?: 0) + 1
                val delayMs = nextReplyHydrationBackoffMillis(nextFailures)
                if (delayMs > maxDelayMs) maxDelayMs = delayMs
                backoffByParentId[parentId] =
                    BackoffState(
                        consecutiveFailures = nextFailures,
                        retryAfterMillis = now + delayMs,
                    )
            }
        }
        diagnosticsLogger?.invoke(
            "thread_declarative_reply_hydration_result threadId=${binding.page.parentScopeId} " +
                "result=retry_backoff reason=$reason batchSize=${batch.size} delayMs=$maxDelayMs"
        )
    }

    private fun foldViewerMetadataPatch(
        binding: PageBinding,
        bindingEpoch: Long,
        routePayload: RaftThreadScreenPayload,
        batch: List<String>,
        snapshot: ThreadReplySummariesSnapshot,
        authoritativeOmissionAllowed: Boolean,
        supersededByNewerReplyCount: Map<String, Int>,
    ) {
        val batchSet = batch.toHashSet()
        // When channel summaries are authoritative, never let a stale followed-threads row
        // masquerade as a summary for a parent omitted by GET /channels/:id/threads.
        val eligibleSummaries =
            if (authoritativeOmissionAllowed) {
                snapshot.threads.filter { summary ->
                    summary.parentMessageId?.value?.trim() in snapshot.channelSummaryParentIds
                }
            } else {
                snapshot.threads
            }
        val summariesByParentMessageId =
            eligibleSummaries
                .mapNotNull { summary -> summary.parentMessageId?.value?.let { it to summary } }
                .toMap()
        val summariesByThreadChannelId =
            eligibleSummaries
                .flatMap { summary ->
                    listOfNotNull(
                        summary.threadChannelId?.value?.let { it to summary },
                        summary.channelId.value.let { it to summary },
                    )
                }
                .toMap()
        val cacheThreadId = routePayload.cacheThreadId()
        dataSource.withCurrentReplyCacheProvenanceForLocalSend(binding.provenance) {
            if (!isBindingCurrent(binding, bindingEpoch)) return@withCurrentReplyCacheProvenanceForLocalSend
            reducePayloadPatch(false) { applyingPayload ->
                if (
                    !isBindingCurrent(binding, bindingEpoch) ||
                    !routeStillCurrent(routePayload, "thread_declarative_reply_hydration", "apply", applyingPayload)
                ) {
                    return@reducePayloadPatch applyingPayload
                }
                var anyChanged = false
                val updatedMessages =
                    applyingPayload.messages.map { message ->
                        if (message.id !in batchSet || message.hasLocalSendState()) {
                            return@map message
                        }
                        val newerReplyCount = supersededByNewerReplyCount[message.id]
                        val summary =
                            summariesByParentMessageId[message.id]
                                ?: message.threadChannelId?.let(summariesByThreadChannelId::get)
                        if (summary != null) {
                            val summaryThreadChannelId = (summary.threadChannelId ?: summary.channelId).value
                            val nextThreadChannelId = message.threadChannelId ?: summaryThreadChannelId
                            val nextReplyCount =
                                when {
                                    newerReplyCount != null -> message.replyCount
                                    authoritativeOmissionAllowed -> summary.replyCount.coerceAtLeast(0)
                                    else -> maxOf(message.replyCount, summary.replyCount.coerceAtLeast(0))
                                }
                            val nextUnreadReplyCount =
                                if (newerReplyCount == 0) {
                                    message.unreadReplyCount
                                } else {
                                    maxOf(message.unreadReplyCount, summary.unreadCount)
                                }
                            val nextFirstUnread =
                                if (newerReplyCount == 0) {
                                    message.firstUnreadReplyMessageId
                                } else {
                                    message.firstUnreadReplyMessageId ?: summary.firstUnreadMessageId?.value
                                }
                            val nextFollowed =
                                message.isThreadFollowed ||
                                    summary.isFollowing == true ||
                                    summary.key in snapshot.followedThreadKeys
                            if (
                                nextThreadChannelId == message.threadChannelId &&
                                nextReplyCount == message.replyCount &&
                                nextUnreadReplyCount == message.unreadReplyCount &&
                                nextFirstUnread == message.firstUnreadReplyMessageId &&
                                nextFollowed == message.isThreadFollowed
                            ) {
                                message
                            } else {
                                anyChanged = true
                                message.copy(
                                    threadChannelId = nextThreadChannelId,
                                    replyCount = nextReplyCount,
                                    unreadReplyCount = nextUnreadReplyCount,
                                    firstUnreadReplyMessageId = nextFirstUnread,
                                    isThreadFollowed = nextFollowed,
                                )
                            }
                        } else if (authoritativeOmissionAllowed && message.id !in snapshot.channelSummaryParentIds) {
                            if (newerReplyCount != null) {
                                // A newer live ThreadUpdated arrived while this targeted fetch was in flight;
                                // never clobber its live replyCount / unreadReplyCount / firstUnread.
                                message
                            } else if (
                                message.replyCount == 0 &&
                                message.unreadReplyCount == 0 &&
                                message.firstUnreadReplyMessageId == null
                            ) {
                                message
                            } else {
                                anyChanged = true
                                message.copy(
                                    replyCount = 0,
                                    unreadReplyCount = 0,
                                    firstUnreadReplyMessageId = null,
                                )
                            }
                        } else {
                            message
                        }
                    }
                val patched = if (!anyChanged) applyingPayload else applyingPayload.copy(messages = updatedMessages)
                if (cacheThreadId != null) {
                    dataSource.applyReplyCountFacts(
                        threadId = cacheThreadId,
                        expected = binding.provenance,
                        payload = patched,
                    ) ?: applyingPayload
                } else {
                    patched
                }
            }
        }
    }

    private fun scheduleWakeTimer(
        binding: PageBinding,
        bindingEpoch: Long,
        wakeAtMillis: Long,
        nowMillisValue: Long,
        expectedDeferEpoch: Long,
    ): SeqlockCheck {
        val delayMs = (wakeAtMillis - nowMillisValue).coerceAtLeast(1L)
        var jobToCancel: Job? = null
        val newTimer =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    delay(delayMs)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                }
                val shouldWake =
                    synchronized(lock) {
                        if (!isBindingCurrentLocked(binding, bindingEpoch)) {
                            false
                        } else {
                            if (wakeTimerDeadlineMillis == wakeAtMillis) {
                                wakeTimerJob = null
                                wakeTimerDeadlineMillis = null
                            }
                            true
                        }
                    }
                if (shouldWake) {
                    onStateChanged()
                }
            }
        var installed = false
        val status =
            synchronized(lock) {
                val check = checkSeqlockLocked(expectedDeferEpoch, binding, bindingEpoch)
                if (check == SeqlockCheck.Clean) {
                    val existingDeadline = wakeTimerDeadlineMillis
                    if (wakeTimerJob?.isActive == true && existingDeadline != null && existingDeadline <= wakeAtMillis) {
                        installed = false
                    } else {
                        jobToCancel = wakeTimerJob
                        wakeTimerJob = newTimer
                        wakeTimerDeadlineMillis = wakeAtMillis
                        installed = true
                    }
                }
                check
            }
        jobToCancel?.cancel()
        if (installed) {
            newTimer.start()
        } else {
            newTimer.cancel()
        }
        return status
    }
}
