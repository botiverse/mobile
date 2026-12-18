package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.model.ChannelId
import build.raft.app.model.ServerId
import build.raft.app.model.TaskId
import build.raft.app.model.TaskSummary
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/** Server cap per `GET /api/tasks/channel/:channelId/reply-counts` request (slock#19439). */
@RaftCoreInternalApi const val TASK_REPLY_COUNTS_MAX_IDS: Int = 100

/** Result of `GET /api/tasks/channel/:channelId/reply-counts?taskIds=...` (slock#19439). */
sealed interface ChannelTaskReplyCountsResult {
    data class Counts(val counts: Map<TaskId, Int>) : ChannelTaskReplyCountsResult

    /**
     * Older server without `/reply-counts` (route `404`/`405`) or unsupported fake transport (`501`):
     * callers degrade silently without retrying in a loop for the remainder of the session.
     */
    data object Unsupported : ChannelTaskReplyCountsResult

    /**
     * Structured `404` (`code = "task_channel_not_found"`): channel missing or currently not visible
     * to the viewer (`canView == false`). Silenced for the current live snapshot epoch, and
     * automatically re-enabled if the channel subsequently reloads live (e.g. after joining).
     */
    data object ChannelNotFound : ChannelTaskReplyCountsResult

    data class Error(
        val code: String,
        val retryable: Boolean = true,
        val traceId: String? = null,
    ) : ChannelTaskReplyCountsResult
}

@RaftCoreInternalApi fun HomeNetworkResponse.toChannelTaskReplyCountsResult(): ChannelTaskReplyCountsResult {
    if (code == 404) {
        return if (isTaskChannelNotFoundErrorBody(errorBodyText ?: bodyText)) {
            ChannelTaskReplyCountsResult.ChannelNotFound
        } else {
            ChannelTaskReplyCountsResult.Unsupported
        }
    }
    if (code == 405 || code == 501) {
        return ChannelTaskReplyCountsResult.Unsupported
    }
    if (!isSuccessful) {
        val retryable = code != 400 && code != 401 && code != 403
        return ChannelTaskReplyCountsResult.Error(
            code = "tasks_reply_counts_http_$code",
            retryable = retryable,
            traceId = traceId,
        )
    }
    val body = bodyText ?: return ChannelTaskReplyCountsResult.Error(
        code = "tasks_reply_counts_empty_body",
        retryable = false,
        traceId = traceId,
    )
    val counts = parseSharedChannelTaskReplyCountsPayload(body)
        ?: return ChannelTaskReplyCountsResult.Error(
            code = "tasks_reply_counts_contract_mismatch",
            retryable = false,
            traceId = traceId,
        )
    return ChannelTaskReplyCountsResult.Counts(counts)
}

/**
 * Whether this task row needs a `/reply-counts` lookup (slock#19439): `conversationReplyCount` was
 * omitted (`null`) AND the task can actually show a conversation reply count (a Task v2 task that
 * already has a `conversationChannelId`, or a non-legacy `detail=summary` row). Pre-v2 tasks,
 * legacy tasks, and v2 tasks with no conversation created yet always show no count.
 */
@RaftCoreInternalApi fun TaskSummary.needsConversationReplyCount(): Boolean =
    conversationReplyCount == null &&
        (conversationChannelId != null || (!conversationDetailsLoaded && !isLegacy))

/**
 * Micro-batched, deduplicated reply-count loader for visible channel tasks (web
 * `taskReplyCountLoader.ts`, slock#19439).
 *
 * `GET /api/tasks/channel/:channelId` omits `conversationReplyCount` so large channel boards do
 * not pay a full reply-count scan on every open. Visible task rows request their missing count
 * through [request]; requests arriving within [batchDelayMillis] are coalesced per `(serverId,
 * channelId)`, chunked into batches of at most [TASK_REPLY_COUNTS_MAX_IDS] (100), deduplicated
 * while queued/in-flight, and applied to [SharedTasksDataStore] with owner/generation fencing.
 *
 * Route-level `404`/`405`/`501` (older servers) is remembered per `(serverId, channelId)` until
 * [clearServer]/[reset] so it degrades silently without poisoning other channels. Structured
 * `task_channel_not_found` `404` is scoped to the channel's live refresh epoch so joining a
 * private channel and reloading tasks re-enables reply counts automatically.
 */
@RaftCoreInternalApi class SharedTaskReplyCountLoader(
    private val scope: CoroutineScope,
    private val fetchCounts: suspend (serverId: ServerId, channelId: ChannelId, taskIds: List<TaskId>) -> ChannelTaskReplyCountsResult,
    private val applyCounts: suspend (serverId: String, counts: Map<TaskId, Int>, expectedOwnerIdentity: String?) -> Boolean,
    private val ownerIdentityProvider: suspend () -> String? = { null },
    private val batchDelayMillis: Long = DefaultBatchDelayMillis,
) {
    private data class ChannelKey(val serverId: String, val channelId: String)
    private data class TaskKey(val serverId: String, val channelId: String, val taskId: String)

    private val lock = SynchronizedObject()
    private val queued = LinkedHashMap<ChannelKey, LinkedHashSet<TaskId>>()
    private val queuedChannelEpochs = mutableMapOf<ChannelKey, Long>()
    private val inFlightOrQueued = LinkedHashSet<TaskKey>()
    private val unsupportedChannels = LinkedHashSet<ChannelKey>()
    private val channelAccessBlockedAtEpoch = mutableMapOf<ChannelKey, Long>()
    private val serverGenerations = mutableMapOf<String, Long>()
    private val activeJobs = LinkedHashMap<Job, String>()
    private var flushJob: Job? = null
    private var resetGeneration: Long = 0L

    /** Enqueue one task whose `conversationReplyCount` is unknown. */
    fun request(serverId: String, channelId: ChannelId, taskId: TaskId, channelLiveEpoch: Long = 0L) {
        request(serverId, channelId, listOf(taskId), channelLiveEpoch = channelLiveEpoch)
    }

    /** Enqueue visible tasks in [channelId] whose `conversationReplyCount` is unknown. */
    fun requestForTasks(
        serverId: String,
        channelId: ChannelId,
        tasks: Collection<TaskSummary>,
        channelLiveEpoch: Long = 0L,
    ) {
        val missing = tasks.mapNotNull { task -> if (task.needsConversationReplyCount()) task.id else null }
        if (missing.isNotEmpty()) request(serverId, channelId, missing, channelLiveEpoch = channelLiveEpoch)
    }

    /** Enqueue a batch of task ids in [channelId] on [serverId] (supports cross-server ids). */
    fun request(
        serverId: String,
        channelId: ChannelId,
        taskIds: Collection<TaskId>,
        channelLiveEpoch: Long = 0L,
    ) {
        val cleanServerId = serverId.trim()
        val cleanChannelId = channelId.value.trim()
        if (cleanServerId.isEmpty() || cleanChannelId.isEmpty() || taskIds.isEmpty()) return
        val channelKey = ChannelKey(cleanServerId, cleanChannelId)
        var jobToStart: Job? = null
        synchronized(lock) {
            if (channelKey in unsupportedChannels) return
            val blockedEpoch = channelAccessBlockedAtEpoch[channelKey]
            if (blockedEpoch != null) {
                if (channelLiveEpoch <= blockedEpoch) return
                channelAccessBlockedAtEpoch.remove(channelKey)
            }
            var bucket: LinkedHashSet<TaskId>? = null
            var shouldSchedule = false
            for (rawTaskId in taskIds) {
                val cleanTaskId = rawTaskId.value.trim()
                if (cleanTaskId.isEmpty()) continue
                val taskKey = TaskKey(cleanServerId, cleanChannelId, cleanTaskId)
                if (!inFlightOrQueued.add(taskKey)) continue
                if (bucket == null) {
                    bucket = queued.getOrPut(channelKey) { LinkedHashSet() }
                }
                bucket.add(TaskId(cleanTaskId))
                shouldSchedule = true
            }
            if (shouldSchedule) {
                val prevEpoch = queuedChannelEpochs[channelKey] ?: Long.MIN_VALUE
                if (channelLiveEpoch > prevEpoch) queuedChannelEpochs[channelKey] = channelLiveEpoch
            }
            if ((shouldSchedule || queued.isNotEmpty()) && flushJob == null) {
                val expectedReset = resetGeneration
                val candidate =
                    scope.launch(start = CoroutineStart.LAZY) {
                        val selfJob = coroutineContext[Job]
                        try {
                            if (batchDelayMillis > 0L) delay(batchDelayMillis)
                            drainAndDispatch(expectedReset, callerFlushJob = selfJob)
                        } finally {
                            synchronized(lock) {
                                if (selfJob != null && flushJob === selfJob) flushJob = null
                            }
                        }
                    }
                flushJob = candidate
                candidate.invokeOnCompletion {
                    synchronized(lock) {
                        if (flushJob === candidate) flushJob = null
                    }
                }
                jobToStart = candidate
            }
        }
        jobToStart?.start()
    }

    /** Immediately flushes queued ids and waits for all dispatched batches (intended for tests). */
    suspend fun flushAndJoin() {
        val pendingFlush: Job? =
            synchronized(lock) {
                val current = flushJob
                flushJob = null
                current
            }
        if (pendingFlush != null) {
            pendingFlush.cancel()
            pendingFlush.join()
        }
        val expectedReset = synchronized(lock) { resetGeneration }
        drainAndDispatch(expectedReset, callerFlushJob = null)
        val jobsSnapshot = synchronized(lock) { activeJobs.keys.toList() }
        jobsSnapshot.joinAll()
    }

    /** Cancels pending/in-flight reads for [serverId] (lost server access) and forgets its state. */
    fun clearServer(serverId: String) {
        val cleanServerId = serverId.trim()
        if (cleanServerId.isEmpty()) return
        val jobsToCancel =
            synchronized(lock) {
                serverGenerations[cleanServerId] = (serverGenerations[cleanServerId] ?: 0L) + 1L
                queued.keys.removeAll { it.serverId == cleanServerId }
                queuedChannelEpochs.keys.removeAll { it.serverId == cleanServerId }
                inFlightOrQueued.removeAll { it.serverId == cleanServerId }
                unsupportedChannels.removeAll { it.serverId == cleanServerId }
                channelAccessBlockedAtEpoch.keys.removeAll { it.serverId == cleanServerId }
                val matching =
                    activeJobs.entries.mapNotNull { (job, jobServerId) -> if (jobServerId == cleanServerId) job else null }
                matching.forEach { activeJobs.remove(it) }
                matching
            }
        jobsToCancel.forEach { it.cancel() }
    }

    /** Resets all queued, in-flight, and unsupported-channel state (sign-out / account switch). */
    fun reset() {
        val jobsToCancel =
            synchronized(lock) {
                resetGeneration += 1L
                serverGenerations.clear()
                queued.clear()
                queuedChannelEpochs.clear()
                inFlightOrQueued.clear()
                unsupportedChannels.clear()
                channelAccessBlockedAtEpoch.clear()
                val pending =
                    buildList {
                        flushJob?.let(::add)
                        addAll(activeJobs.keys)
                    }
                flushJob = null
                activeJobs.clear()
                pending
            }
        jobsToCancel.forEach { it.cancel() }
    }

    private suspend fun drainAndDispatch(expectedReset: Long, callerFlushJob: Job?) {
        val ownerSnapshot =
            try {
                ownerIdentityProvider()
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Throwable) {
                return
            }
        val jobsToStart = mutableListOf<Job>()
        synchronized(lock) {
            if (callerFlushJob != null && flushJob === callerFlushJob) {
                flushJob = null
            }
            if (resetGeneration != expectedReset || queued.isEmpty()) return
            val drained = queued.entries.map { (key, ids) -> Triple(key, ids.toList(), queuedChannelEpochs[key] ?: 0L) }
            queued.clear()
            queuedChannelEpochs.clear()
            // Construct and register every LAZY channel job atomically under [lock] alongside
            // clearing [queued] so flushAndJoin() can never observe queued empty + activeJobs empty.
            for ((channelKey, allIds, batchEpoch) in drained) {
                val expectedServerGen = serverGenerations[channelKey.serverId] ?: 0L
                val job =
                    scope.launch(start = CoroutineStart.LAZY) {
                        fetchAndApplyChannel(
                            channelKey = channelKey,
                            allIds = allIds,
                            batchEpoch = batchEpoch,
                            expectedReset = expectedReset,
                            expectedServerGen = expectedServerGen,
                            expectedOwnerIdentity = ownerSnapshot,
                        )
                    }
                activeJobs[job] = channelKey.serverId
                job.invokeOnCompletion {
                    synchronized(lock) {
                        activeJobs.remove(job)
                        if (resetGeneration == expectedReset && (serverGenerations[channelKey.serverId] ?: 0L) == expectedServerGen) {
                            allIds.forEach { id ->
                                inFlightOrQueued.remove(TaskKey(channelKey.serverId, channelKey.channelId, id.value))
                            }
                        }
                    }
                }
                jobsToStart += job
            }
        }
        jobsToStart.forEach { it.start() }
    }

    private suspend fun fetchAndApplyChannel(
        channelKey: ChannelKey,
        allIds: List<TaskId>,
        batchEpoch: Long,
        expectedReset: Long,
        expectedServerGen: Long,
        expectedOwnerIdentity: String?,
    ) {
        val serverId = ServerId(channelKey.serverId)
        val channelId = ChannelId(channelKey.channelId)
        for (batch in allIds.chunked(TASK_REPLY_COUNTS_MAX_IDS)) {
            if (!isStillCurrent(channelKey, batchEpoch, expectedReset, expectedServerGen)) return
            val result =
                try {
                    fetchCounts(serverId, channelId, batch)
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    ChannelTaskReplyCountsResult.Error(code = "tasks_reply_counts_network", retryable = true)
                }
            if (!isStillCurrent(channelKey, batchEpoch, expectedReset, expectedServerGen)) return
            when (result) {
                is ChannelTaskReplyCountsResult.Counts -> {
                    if (
                        result.counts.isNotEmpty() &&
                        applyCounts(channelKey.serverId, result.counts, expectedOwnerIdentity)
                    ) {
                        Unit
                    }
                }
                ChannelTaskReplyCountsResult.Unsupported -> {
                    synchronized(lock) {
                        if (resetGeneration == expectedReset && (serverGenerations[channelKey.serverId] ?: 0L) == expectedServerGen) {
                            unsupportedChannels.add(channelKey)
                        }
                    }
                    return
                }
                ChannelTaskReplyCountsResult.ChannelNotFound -> {
                    synchronized(lock) {
                        if (resetGeneration == expectedReset && (serverGenerations[channelKey.serverId] ?: 0L) == expectedServerGen) {
                            val currentBlocked = channelAccessBlockedAtEpoch[channelKey] ?: Long.MIN_VALUE
                            if (batchEpoch > currentBlocked) {
                                channelAccessBlockedAtEpoch[channelKey] = batchEpoch
                            }
                        }
                    }
                    return
                }
                is ChannelTaskReplyCountsResult.Error -> return
            }
        }
    }

    private fun isStillCurrent(
        channelKey: ChannelKey,
        batchEpoch: Long,
        expectedReset: Long,
        expectedServerGen: Long,
    ): Boolean =
        synchronized(lock) {
            if (resetGeneration != expectedReset || (serverGenerations[channelKey.serverId] ?: 0L) != expectedServerGen) {
                return@synchronized false
            }
            if (channelKey in unsupportedChannels) return@synchronized false
            val blockedEpoch = channelAccessBlockedAtEpoch[channelKey]
            blockedEpoch == null || batchEpoch > blockedEpoch
        }

    private companion object {
        const val DefaultBatchDelayMillis: Long = 16L
    }
}
