package build.raft.app.thread

import build.raft.app.SharedThreadFreshnessGeneration
import build.raft.app.SharedThreadFreshnessLedger
import build.raft.app.SharedThreadOwnedPayloadCacheKey
import build.raft.app.SharedThreadPayloadCacheKey
import build.raft.app.SharedThreadReplyCountFact
import build.raft.app.SharedThreadTimelineCacheMaxConversations
import build.raft.app.SharedThreadTimelineCacheMaxConversationsPerServer
import build.raft.app.data.DataResult
import build.raft.app.data.PrewarmRateLimitPause
import build.raft.app.data.ScreenError
import build.raft.app.data.SharedChannelEntityStore
import build.raft.app.data.SharedForegroundLoadGate
import build.raft.app.data.SharedReferenceResolver
import build.raft.app.data.ThreadSnapshot
import build.raft.app.data.map
import build.raft.app.get
import build.raft.app.messages
import build.raft.app.present
import build.raft.app.requireSharedThreadOwnerScopeId
import build.raft.app.sharedThreadOwnedPayloadCacheKey
import build.raft.app.sharedThreadTimelineAccountScopePrefix
import build.raft.app.data.TaskConversationChannelRef
import build.raft.app.data.realtime.SyncResumeHeldConversation
import build.raft.app.data.realtime.SyncResumeHeldMessage
import build.raft.app.model.Message
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val SharedThreadPrewarmMaxConcurrency = 2

private const val SharedThreadPrewarmStartIntervalMillis = 100L
private const val SharedThreadPrewarmGenerationSupersededCode = "thread_prewarm_generation_superseded"
private const val SharedThreadStaleConversationLimit = 256

/** Conversations whose newest delivered message is remembered (#proj-mobile:#601). */
private const val SharedThreadDeliveredMessageLimit = 1024

/** The newest message realtime or a resume delivered for one conversation (#proj-mobile:#601). */
internal data class ThreadDeliveredMessage(val messageId: String, val seq: Long)

/** Live held messages reported by an open [SharedThreadStore] for `sync:resume` `refreshIds` (`#wg-mobile-sync:#536`). */
internal data class OpenThreadHeldSnapshot(
    val serverId: String,
    val conversationId: String,
    val messages: List<SyncResumeHeldMessage>,
)

/**
 * Whether this payload is known to miss newer messages: it does not hold [delivered] and holds no
 * message with a seq at or above it (a deleted or hidden message is held by seq, not by id). A copy
 * with no server seq at all (only pending sends or seq-less stubs) proves nothing either way, so it
 * is not behind just for that.
 */
internal fun RaftThreadScreenPayload.isBehindDeliveredMessage(delivered: ThreadDeliveredMessage?): Boolean {
    if (delivered == null) return false
    if (delivered.messageId.isNotBlank() && messages.any { it.id == delivered.messageId }) return false
    val newest = newestServerSeqOrNull() ?: return false
    return newest < delivered.seq
}
private const val SharedThreadPrewarmJoinTimeoutMillis = 5_000L

/**
 * artin #111 (prewarm age limit): an open takes a ready prewarm as its final answer only while it is
 * younger than this. An older one still paints the first frame from the cache, but the open fetches
 * its own answer to reconcile, because the freshness generation alone cannot prove a quiet socket.
 */
private const val SharedThreadPrewarmReadyMaxAgeMillis = 120_000L
private data class SharedThreadPayloadEntry(
    val payload: RaftThreadScreenPayload,
    val generation: SharedThreadFreshnessGeneration
)

/** #proj-mobile:#604: where a background prefetch's answer came from ([SharedThreadPayloadStore.prefetchPrewarm]). */
internal enum class SharedThreadPrefetchSource {
    /** The prefetch's own flight fetched it (and the slot is ready again). */
    Fetched,
    /** A ready prewarm inside the open's ready window: nothing was fetched. */
    ReadyFresh,
    /** Another prewarm's flight was already running: its answer, no request of the prefetch's own. */
    JoinedInFlight,
}

internal class SharedThreadPrefetch(
    val result: DataResult<RaftThreadScreenPayload>,
    val source: SharedThreadPrefetchSource,
)

/**
 * App-scope first-frame cache shared by Activity prewarm and visible Thread stores.
 *
 * Route payloads remain identity/intent-only. Background prewarm writes the same
 * canonical payload candidate that [SharedThreadStore] reads on start, so opening
 * a warmed reply thread does not need a second route-owned content model.
 */
internal class SharedThreadPayloadStore(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob()),
    maxConcurrentPrewarms: Int = SharedThreadPrewarmMaxConcurrency,
    private val prewarmStartIntervalMillis: Long = SharedThreadPrewarmStartIntervalMillis,
    internal val freshnessLedger: SharedThreadFreshnessLedger = SharedThreadFreshnessLedger(),
    private val replyThreadAccessFlights: SharedReplyThreadAccessFlightStore<ThreadSnapshot> =
        SharedReplyThreadAccessFlightStore(scope),
    /** Tenny rule 3: per-server LRU cap (one server = one env + account + server owner). */
    private val maxConversationsPerServer: Int = SharedThreadTimelineCacheMaxConversationsPerServer,
    /** Tenny rule 3: process-wide LRU cap across every server and account. */
    private val maxConversations: Int = SharedThreadTimelineCacheMaxConversations,
    /**
     * Process-wide "a visible thread page is loading its first content" gate. Owned here because
     * this store is the one object every visible thread page and the Activity reply prewarm share.
     */
    internal val foregroundLoadGate: SharedForegroundLoadGate = SharedForegroundLoadGate(),
    /** #proj-mobile:#743: the wait after a 429 of a prewarm. Owned here for the same reason as [foregroundLoadGate]. */
    internal val prewarmRateLimitPause: PrewarmRateLimitPause = PrewarmRateLimitPause(),
    /** A visible open never waits on an in-flight prewarm longer than this before fetching itself. */
    private val prewarmJoinTimeoutMillis: Long = SharedThreadPrewarmJoinTimeoutMillis,
    // task #41: the clock of the prewarm start rate limit. Its wait is a `delay`, so a virtual-time
    // test hands in the scheduler's time source to keep the elapsed check and the wait on one clock;
    // production keeps the monotonic wall clock.
    private val prewarmStartTimeSource: TimeSource = TimeSource.Monotonic,
    /** artin #111: the age limit of a ready prewarm, see [SharedThreadPrewarmReadyMaxAgeMillis]. */
    private val prewarmReadyMaxAgeMillis: Long = SharedThreadPrewarmReadyMaxAgeMillis,
    /** Process-wide canonical channel entity store overlaid onto cached channel/reply payloads on read. */
    private val channelEntityStore: SharedChannelEntityStore? = null,
    private val prewarmReadyTimeSource: TimeSource = TimeSource.Monotonic,
) {
    /**
     * #proj-mobile:#604: the app's Sync Core background prefetch queue, installed once by the provider
     * (null in tests and when not installed). Lives here for the same reason as [foregroundLoadGate]:
     * this store is the one object every thread page shares.
     */
    internal var syncCorePrefetchQueue: build.raft.app.data.SyncCoreBackgroundPrefetchQueue? = null

    private val payloads = MutableStateFlow<Map<SharedThreadOwnedPayloadCacheKey, SharedThreadPayloadEntry>>(emptyMap())
    // Least recently used first. Guarded by [recencyLock]; lock order is ledger -> recency, never
    // the reverse, because commits run inside `freshnessLedger.runIfCurrent`.
    private val recencyLock = SynchronizedObject()
    private val recency = LinkedHashSet<SharedThreadOwnedPayloadCacheKey>()
    private val prewarmMutex = Mutex()
    private val prewarmPool = Semaphore(maxConcurrentPrewarms.coerceAtLeast(1))
    private val prewarmStartMutex = Mutex()
    private val prewarmInFlight = mutableMapOf<SharedThreadOwnedPayloadCacheKey, Deferred<DataResult<RaftThreadScreenPayload>>>()
    private val prewarmInFlightGenerations =
        mutableMapOf<SharedThreadOwnedPayloadCacheKey, SharedThreadFreshnessGeneration>()
    /** Who waits for each prewarm flight and whether it is sending (guarded by [prewarmMutex]; #proj-mobile:#743). */
    private val prewarmFlightStates = mutableMapOf<Job, SharedThreadPrewarmFlightState>()
    private val prewarmFetchStartedGenerations =
        mutableMapOf<SharedThreadOwnedPayloadCacheKey, SharedThreadFreshnessGeneration>()
    private val prewarmReadyGenerations =
        mutableMapOf<SharedThreadOwnedPayloadCacheKey, SharedThreadFreshnessGeneration>()
    /** When each ready prewarm landed (guarded by [prewarmMutex]); read only by the age limit. */
    private val prewarmReadyAt = mutableMapOf<SharedThreadOwnedPayloadCacheKey, TimeMark>()
    private val prewarmFailureGenerations =
        mutableMapOf<SharedThreadOwnedPayloadCacheKey, SharedThreadFreshnessGeneration>()
    private val prewarmFailures = mutableMapOf<SharedThreadOwnedPayloadCacheKey, DataResult<RaftThreadScreenPayload>>()
    private val failedPrewarmTakeovers =
        mutableMapOf<SharedThreadOwnedPayloadCacheKey, Deferred<DataResult<RaftThreadScreenPayload>>>()
    private val failedPrewarmTakeoverGenerations =
        mutableMapOf<SharedThreadOwnedPayloadCacheKey, SharedThreadFreshnessGeneration>()
    private val failedPrewarmTakeoverResults =
        mutableMapOf<SharedThreadOwnedPayloadCacheKey, DataResult<RaftThreadScreenPayload>>()
    private val failedPrewarmTakeoverResultGenerations =
        mutableMapOf<SharedThreadOwnedPayloadCacheKey, SharedThreadFreshnessGeneration>()
    private var lastPrewarmStartedAt: TimeMark? = null
    /**
     * #proj-mobile:#604: the background prefetch request behind an in-flight prewarm flight (guarded by
     * [prewarmMutex]); an open takes such a flight over only when none of its reads waits unsent.
     */
    private val prewarmPrefetchRequests =
        mutableMapOf<SharedThreadOwnedPayloadCacheKey, Pair<Deferred<DataResult<RaftThreadScreenPayload>>, build.raft.app.data.RaftPrefetchRequestContext>>()
    /** Reference opens (thread, message, task refs): local first, one shared fetch phase, resolutions kept. */
    internal val referenceResolver: SharedReferenceResolver = SharedReferenceResolver()
    // A task conversation's task / parent channel never change: keep every ref this process read
    // (bounded, least recently used first) so a reopen resolves composer access without a request.
    private val taskConversationRefLock = SynchronizedObject()
    private val taskConversationRefs = LinkedHashMap<SharedTaskConversationRefKey, TaskConversationChannelRef>()
    private val taskConversationSeedTasks = LinkedHashMap<SharedTaskConversationRefKey, build.raft.app.model.TaskSummary>()
    private val taskConversationRefFlights =
        mutableMapOf<SharedTaskConversationRefKey, Deferred<DataResult<TaskConversationChannelRef>>>()

    fun cachedTaskConversationRef(key: SharedTaskConversationRefKey): TaskConversationChannelRef? =
        synchronized(taskConversationRefLock) {
            taskConversationRefs.remove(key)?.also { taskConversationRefs[key] = it }
        }

    fun cachedTaskConversationSeedTask(key: SharedTaskConversationRefKey): build.raft.app.model.TaskSummary? =
        synchronized(taskConversationRefLock) {
            taskConversationSeedTasks.remove(key)?.also { taskConversationSeedTasks[key] = it }
        }

    /**
     * #proj-mobile:#638: pre-seeds the known [task] snapshot right before opening from a surface
     * that already holds the [build.raft.app.model.TaskSummary] (such as the app shell's Tasks
     * tab), so the pushed page builds its header in Frame 1 instead of mid-slide. Leaves
     * [taskConversationRefs] untouched so the authoritative ref still comes from the server fetch.
     */
    fun seedTaskConversationHeaderHint(
        key: SharedTaskConversationRefKey,
        task: build.raft.app.model.TaskSummary,
    ) {
        synchronized(taskConversationRefLock) {
            taskConversationSeedTasks.remove(key)
            taskConversationSeedTasks[key] = task
            while (taskConversationSeedTasks.size > SharedThreadTaskConversationRefCacheLimit) {
                taskConversationSeedTasks.remove(taskConversationSeedTasks.keys.first())
            }
        }
    }

    /**
     * The ref of a task conversation: the cached one, else one shared fetch. The fetch runs on this
     * process-wide [scope], so a caller that stops waiting (the thread page's 1 s initial-access
     * deadline) does not cancel it: the ref still lands in the cache and a caller that keeps waiting
     * still gets it.
     */
    suspend fun taskConversationRef(
        key: SharedTaskConversationRefKey,
        load: suspend () -> DataResult<TaskConversationChannelRef>,
    ): DataResult<TaskConversationChannelRef> {
        cachedTaskConversationRef(key)?.let { return DataResult.Content(it) }
        var started = false
        val flight =
            synchronized(taskConversationRefLock) {
                taskConversationRefFlights[key]?.takeUnless { it.isCompleted }
                    ?: scope
                        .async(start = CoroutineStart.LAZY) {
                            val result =
                                try {
                                    load()
                                } catch (cancellation: CancellationException) {
                                    throw cancellation
                                } catch (_: Throwable) {
                                    DataResult.Error(ScreenError(code = "task_conversation_ref_network", retryable = true))
                                }
                            if (result is DataResult.Content) {
                                synchronized(taskConversationRefLock) {
                                    taskConversationRefs.remove(key)
                                    taskConversationRefs[key] = result.data
                                    while (taskConversationRefs.size > SharedThreadTaskConversationRefCacheLimit) {
                                        taskConversationRefs.remove(taskConversationRefs.keys.first())
                                    }
                                }
                            }
                            result
                        }
                        .also { created ->
                            taskConversationRefFlights[key] = created
                            started = true
                        }
            }
        if (started) {
            // Completed, failed or cancelled: the flight leaves the map either way, so the map holds
            // only fetches still running.
            flight.invokeOnCompletion {
                synchronized(taskConversationRefLock) {
                    if (taskConversationRefFlights[key] === flight) taskConversationRefFlights.remove(key)
                }
            }
            flight.start()
        }
        return flight.await()
    }

    /** Session / account boundary: refs and running ref fetches leave with the account. */
    private fun clearTaskConversationRefs(matching: (SharedTaskConversationRefKey) -> Boolean) {
        val cancelled =
            synchronized(taskConversationRefLock) {
                taskConversationRefs.keys.removeAll(matching)
                taskConversationSeedTasks.keys.removeAll(matching)
                val flights = taskConversationRefFlights.filterKeys(matching)
                flights.keys.forEach(taskConversationRefFlights::remove)
                flights.values
            }
        cancelled.forEach { it.cancel() }
    }

    internal fun taskConversationRefFlightCountForTest(): Int =
        synchronized(taskConversationRefLock) { taskConversationRefFlights.size }

    suspend fun joinOrStartReplyThreadAccessFlight(
        key: SharedReplyThreadAccessFlightKey,
        replaceFailure: Boolean = false,
        fetch: suspend () -> DataResult<ThreadSnapshot>
    ): DataResult<ThreadSnapshot> =
        replyThreadAccessFlights.joinOrStart(key, replaceFailure, fetch)

    suspend fun replyThreadAccessFailure(key: SharedReplyThreadAccessFlightKey): ScreenError? =
        replyThreadAccessFlights.failure(key)

    suspend fun clearReplyThreadAccessFailure(key: SharedReplyThreadAccessFlightKey) {
        replyThreadAccessFlights.clearFailure(key)
    }

    /**
     * Hands 7e198cab: conversations whose realtime durable write was refused (`poisoned`), by cause.
     * Later messages may be missing from every local copy (memory frame, durable window), so the
     * next open shows none of them as complete and waits for the network; a canonical refresh that
     * lands clears the mark. Bounded (oldest dropped); leaves with the session.
     */
    private val staleConversationCauses = LinkedHashMap<SharedThreadOwnedPayloadCacheKey, String>()

    fun markConversationStale(serverId: String, threadId: String, ownerScopeId: String, cause: String) {
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank()) return
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        synchronized(recencyLock) {
            staleConversationCauses.remove(key)
            staleConversationCauses[key] = cause
            while (staleConversationCauses.size > SharedThreadStaleConversationLimit) {
                staleConversationCauses.remove(staleConversationCauses.keys.first())
            }
        }
    }

    fun staleConversationCause(serverId: String, threadId: String, ownerScopeId: String): String? {
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank()) return null
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        return synchronized(recencyLock) { staleConversationCauses[key] }
    }

    fun clearConversationStale(serverId: String, threadId: String, ownerScopeId: String) {
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank()) return
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        synchronized(recencyLock) {
            staleConversationCauses.remove(key)
            connectInPlaceGapKeys.remove(key)
            connectInPlaceHeldForResumeByServer[serverId]?.remove(key)
        }
    }

    /**
     * `#wg-mobile-sync:#536` (`slock#19146` `resumeWindowContinuity.ts`): connect in-place gap marks
     * set on loaded non-visible cached conversations when a socket connects/reconnects while
     * `mobile_sync_resume_refresh_v0` is enabled. A mark is lifted only when `sync:resume:response`
     * completes cleanly (`!(hasMore || horizonReset || refreshUnavailable)`) and vouches for every
     * held ID of that conversation (or when a fresh network page of the conversation lands).
     */
    private val connectInPlaceGapKeys = mutableSetOf<SharedThreadOwnedPayloadCacheKey>()
    private val connectInPlaceHeldForResumeByServer =
        mutableMapOf<String, MutableSet<SharedThreadOwnedPayloadCacheKey>>()
    private val openConversationReaders = LinkedHashMap<Any, () -> OpenThreadHeldSnapshot?>()

    fun registerOpenConversation(token: Any, reader: () -> OpenThreadHeldSnapshot?) {
        synchronized(recencyLock) {
            openConversationReaders[token] = reader
        }
    }

    fun unregisterOpenConversation(token: Any) {
        synchronized(recencyLock) {
            openConversationReaders.remove(token)
        }
    }

    fun holdLoadedConversationsForConnect(serverId: String, visibleConversationIds: Set<String>) {
        val cleanServerId = serverId.trim()
        if (cleanServerId.isEmpty()) return
        synchronized(recencyLock) {
            val marked = mutableSetOf<SharedThreadOwnedPayloadCacheKey>()
            for ((key, entry) in payloads.value) {
                if (key.payloadKey.serverId != cleanServerId) continue
                if (key.payloadKey.threadId in visibleConversationIds) continue
                if (entry.payload.messages.isEmpty() && entry.payload.originMessage == null) continue
                connectInPlaceGapKeys += key
                marked += key
            }
            if (marked.isEmpty()) {
                connectInPlaceHeldForResumeByServer.remove(cleanServerId)
            } else {
                connectInPlaceHeldForResumeByServer[cleanServerId] = marked
            }
        }
    }

    fun settleConnectInPlaceGapsAfterResume(
        serverId: String,
        complete: Boolean,
        coveredConversationIds: Set<String>?,
    ) {
        val cleanServerId = serverId.trim()
        if (cleanServerId.isEmpty()) return
        synchronized(recencyLock) {
            val held = connectInPlaceHeldForResumeByServer.remove(cleanServerId) ?: return
            if (!complete || held.isEmpty()) return
            for (key in held) {
                if (coveredConversationIds == null || key.payloadKey.threadId in coveredConversationIds) {
                    connectInPlaceGapKeys.remove(key)
                }
            }
        }
    }

    fun hasConnectInPlaceGap(serverId: String, threadId: String, ownerScopeId: String): Boolean {
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank()) return false
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        return hasConnectInPlaceGapKey(key)
    }

    private fun hasConnectInPlaceGapKey(key: SharedThreadOwnedPayloadCacheKey): Boolean =
        synchronized(recencyLock) { key in connectInPlaceGapKeys }

    fun clearConnectInPlaceGap(serverId: String, threadId: String, ownerScopeId: String) {
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank()) return
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        synchronized(recencyLock) {
            connectInPlaceGapKeys.remove(key)
            connectInPlaceHeldForResumeByServer[serverId]?.remove(key)
        }
    }

    fun clearConnectInPlaceGapsForServer(serverId: String) {
        val cleanServerId = serverId.trim()
        if (cleanServerId.isEmpty()) return
        synchronized(recencyLock) {
            connectInPlaceHeldForResumeByServer.remove(cleanServerId)
            connectInPlaceGapKeys.removeAll { key -> key.payloadKey.serverId == cleanServerId }
        }
    }

    fun clearAllConnectInPlaceGaps() {
        synchronized(recencyLock) {
            connectInPlaceHeldForResumeByServer.clear()
            connectInPlaceGapKeys.clear()
        }
    }

    fun snapshotHeldConversations(
        serverId: String,
        visibleConversationIds: Set<String>,
        ownerScopeId: String? = null,
    ): List<SyncResumeHeldConversation> {
        val cleanServerId = serverId.trim()
        if (cleanServerId.isEmpty()) return emptyList()
        val readers = synchronized(recencyLock) { openConversationReaders.values.toList() }
        val byConversationId = LinkedHashMap<String, SyncResumeHeldConversation>()
        for (reader in readers) {
            val snapshot = runCatching { reader() }.getOrNull() ?: continue
            if (snapshot.serverId.trim() != cleanServerId) continue
            val convId = snapshot.conversationId.trim()
            if (convId.isEmpty() || snapshot.messages.isEmpty()) continue
            val existing = byConversationId[convId]
            val mergedMessages =
                if (existing == null) snapshot.messages else existing.messages + snapshot.messages
            byConversationId[convId] =
                SyncResumeHeldConversation(
                    conversationId = convId,
                    messages = mergedMessages,
                    visible = true,
                )
        }
        val cachedSnapshot = payloads.value
        for ((key, entry) in cachedSnapshot) {
            if (key.payloadKey.serverId != cleanServerId) continue
            if (ownerScopeId != null && key.ownerScopeId != ownerScopeId) continue
            val convId = key.payloadKey.threadId.trim()
            if (convId.isEmpty() || convId in byConversationId) continue
            val heldMessages = entry.payload.toSyncResumeHeldMessages()
            if (heldMessages.isEmpty()) continue
            byConversationId[convId] =
                SyncResumeHeldConversation(
                    conversationId = convId,
                    messages = heldMessages,
                    visible = convId in visibleConversationIds,
                )
        }
        return byConversationId.values.toList()
    }

    fun applyUpdatedRowsToCachedConversations(
        serverId: String,
        updated: List<Message>,
        currentUserId: String?,
        heldFacts: ThreadHeldFactsMerge = ThreadHeldFactsMerge.Legacy,
    ) {
        val cleanServerId = serverId.trim()
        if (cleanServerId.isEmpty() || updated.isEmpty()) return
        val updatedIds = updated.mapTo(HashSet(updated.size)) { it.id.value }
        synchronized(recencyLock) {
            payloads.update { current ->
                var anyChanged = false
                val next =
                    current.mapValues { (key, entry) ->
                        if (key.payloadKey.serverId != cleanServerId) return@mapValues entry
                        val payload = entry.payload
                        val hasMatchingRow =
                            payload.messages.any { it.id in updatedIds } ||
                                payload.originMessage?.id in updatedIds
                        if (!hasMatchingRow) return@mapValues entry
                        val patched =
                            updated.fold(payload) { acc, updatedMessage ->
                                acc.applyRealtimeHeldRowUpdate(
                                    message = updatedMessage,
                                    currentUserId = currentUserId,
                                    heldFacts = heldFacts,
                                )
                            }
                        if (patched === payload) {
                            entry
                        } else {
                            anyChanged = true
                            entry.copy(payload = patched)
                        }
                    }
                if (anyChanged) next else current
            }
        }
    }

    /**
     * Patches cached channel and child reply-thread payloads for ([serverId], [channelId]) when a
     * channel's name, description, or visibility changes so revisiting the channel from memory
     * reflects the latest SSOT metadata on Frame 0.
     */
    fun applyChannelMetadataUpdated(
        serverId: String,
        channelId: String,
        name: String? = null,
        description: String? = null,
        updateDescription: Boolean = false,
        channelType: String? = null,
    ) {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return
        val cleanChannelId = channelId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(recencyLock) {
            payloads.update { current ->
                var anyChanged = false
                val next =
                    current.mapValues { (key, entry) ->
                        if (key.payloadKey.serverId != cleanServerId) return@mapValues entry
                        val patched =
                            entry.payload.withChannelMetadataUpdate(
                                channelId = cleanChannelId,
                                name = name,
                                description = description,
                                updateDescription = updateDescription,
                                channelType = channelType,
                            )
                        if (patched === entry.payload) {
                            entry
                        } else {
                            anyChanged = true
                            entry.copy(payload = patched)
                        }
                    }
                if (anyChanged) next else current
            }
        }
    }

    /**
     * #proj-mobile:#601: the newest message realtime (`message:new`) or a resume delivered for each
     * conversation in this process, whatever its local copies hold. A copy that lacks it (and holds
     * nothing newer) is known to miss newer messages: a retained memory frame is not shown, and a durable
     * frame is marked [RaftThreadScreenPayload.durableTailGapKnown]. A network page of the conversation
     * that lands clears it ([clearDeliveredMessageUpTo]): a delivered message the list never shows (a
     * type it does not render) would otherwise mark every later copy as behind. Bounded (least recently
     * written dropped).
     */
    private val latestDeliveredMessages = LinkedHashMap<SharedThreadOwnedPayloadCacheKey, ThreadDeliveredMessage>()

    fun recordDeliveredMessage(serverId: String, threadId: String, ownerScopeId: String, messageId: String, seq: Long) {
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank() || messageId.isBlank()) return
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        synchronized(recencyLock) {
            val previous = latestDeliveredMessages[key]
            if (previous != null && previous.seq >= seq) return
            latestDeliveredMessages.remove(key)
            latestDeliveredMessages[key] = ThreadDeliveredMessage(messageId, seq)
            while (latestDeliveredMessages.size > SharedThreadDeliveredMessageLimit) {
                latestDeliveredMessages.remove(latestDeliveredMessages.keys.first())
            }
        }
    }

    /**
     * #proj-mobile:#601: a network page of the conversation landed, so the local copies are as current as
     * the server was when it was requested: the delivered record is dropped unless a newer message was
     * delivered after [upToSeq] (the record's seq when the request started, null when there was none).
     */
    fun clearDeliveredMessageUpTo(serverId: String, threadId: String, ownerScopeId: String, upToSeq: Long?) {
        if (upToSeq == null) return
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank()) return
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        synchronized(recencyLock) {
            val current = latestDeliveredMessages[key] ?: return
            if (current.seq <= upToSeq) latestDeliveredMessages.remove(key)
        }
    }

    fun latestDeliveredMessage(serverId: String, threadId: String, ownerScopeId: String): ThreadDeliveredMessage? {
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank()) return null
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        return synchronized(recencyLock) { latestDeliveredMessages[key] }
    }

    /**
     * Hands 4cf4c781: conversations whose canonical access this process resolved (owner + server +
     * thread). A reopen showing the memory frame keeps that resolution instead of hiding the
     * composer until the refresh lands; the refresh still applies its access result. Dropped with
     * the conversation, the server, or the session, and on a terminal access result.
     */
    private val resolvedAccessKeys = mutableSetOf<SharedThreadOwnedPayloadCacheKey>()

    fun setResolvedAccess(serverId: String, threadId: String, ownerScopeId: String, resolved: Boolean) {
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank()) return
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        synchronized(recencyLock) {
            if (resolved) resolvedAccessKeys += key else resolvedAccessKeys -= key
        }
    }

    fun hasResolvedAccess(serverId: String, threadId: String, ownerScopeId: String): Boolean {
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank()) return false
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        return synchronized(recencyLock) { key in resolvedAccessKeys }
    }

    fun retireOwner(ownerScopeId: String) {
        val retired = freshnessLedger.retireOwner(ownerScopeId)
        if (retired.isEmpty()) return
        // Preserve already-committed local-first candidates while changing their generation token;
        // producers holding the retired token can no longer commit after an owner transition.
        payloads.update { current ->
            current.mapValues { (key, entry) ->
                val transition = retired[key]
                if (transition?.first === entry.generation) {
                    SharedThreadPayloadEntry(entry.payload, transition.second)
                } else {
                    entry
                }
            }
        }
    }

    /**
     * Account / environment boundary (Tenny rule 1): fence every in-flight producer of every server
     * owned by this environment + account. Committed entries are re-tokened, not dropped; they
     * stay unreachable for another account because the account is part of the key.
     */
    fun retireAccount(environmentId: String, principalId: String) {
        if (environmentId.isBlank() || principalId.isBlank()) return
        clearTaskConversationRefs { key -> key.environmentId == environmentId && key.principalId == principalId }
        val prefix = sharedThreadTimelineAccountScopePrefix(environmentId, principalId)
        val retired = freshnessLedger.retireOwnersMatching { owner -> owner.startsWith(prefix) }
        if (retired.isEmpty()) return
        payloads.update { current ->
            current.mapValues { (key, entry) ->
                val transition = retired[key]
                if (transition?.first === entry.generation) {
                    SharedThreadPayloadEntry(entry.payload, transition.second)
                } else {
                    entry
                }
            }
        }
    }

    /**
     * Tenny rule 2, server scope: the account was removed from [serverId] (or the server was
     * deleted). Drop that server's whole timeline partition for every owner and fence late
     * producers, so neither a cached first frame nor a late response can bring it back.
     */
    fun dropServer(serverId: String) {
        if (serverId.isBlank()) return
        clearTaskConversationRefs { key -> key.serverId == serverId }
        freshnessLedger.retireOwnersMatching(serverId = serverId) { true }
        synchronized(recencyLock) {
            payloads.update { current -> current.filterKeys { key -> key.payloadKey.serverId != serverId } }
            recency.removeAll { key -> key.payloadKey.serverId == serverId }
            resolvedAccessKeys.removeAll { key -> key.payloadKey.serverId == serverId }
            latestDeliveredMessages.keys.removeAll { key -> key.payloadKey.serverId == serverId }
            connectInPlaceHeldForResumeByServer.remove(serverId)
            connectInPlaceGapKeys.removeAll { key -> key.payloadKey.serverId == serverId }
        }
    }

    /**
     * Tenny rule 2, conversation scope: a background validation proved the account lost access to
     * this conversation (403/404). Remove its cached timeline and fence in-flight producers.
     */
    fun evictConversation(serverId: String, threadId: String, ownerScopeId: String) {
        if (serverId.isBlank() || threadId.isBlank() || ownerScopeId.isBlank()) return
        clearTaskConversationRefs { key -> key.serverId == serverId && key.conversationChannelId == threadId }
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        freshnessLedger.advanceAndRun(serverId, threadId, ownerScopeId, cause = "access_lost") { _, _ ->
            synchronized(recencyLock) {
                payloads.update { current -> current - key }
                recency.remove(key)
                resolvedAccessKeys.remove(key)
                connectInPlaceGapKeys.remove(key)
                connectInPlaceHeldForResumeByServer[serverId]?.remove(key)
            }
        }
    }

    /**
     * Session end (sign-out): cached timelines are message content and leave with the session.
     * Every owner generation is retired so a late producer cannot re-commit afterwards.
     */
    fun clearAll() {
        clearTaskConversationRefs { true }
        freshnessLedger.retireOwnersMatching { true }
        synchronized(recencyLock) {
            payloads.value = emptyMap()
            recency.clear()
            resolvedAccessKeys.clear()
            staleConversationCauses.clear()
            latestDeliveredMessages.clear()
            connectInPlaceGapKeys.clear()
            connectInPlaceHeldForResumeByServer.clear()
        }
        referenceResolver.clear()
    }

    /** Test seam: owner keys currently cached, least recently used first. */
    internal fun cachedKeysForTest(): List<SharedThreadOwnedPayloadCacheKey> =
        synchronized(recencyLock) { recency.filter { key -> key in payloads.value }.toList() }

    /**
     * Read-only lookup for Activity's unlisted-thread handler (#proj-mobile:#163): returns the
     * cached parent message's author/type and whether the parent payload already marked the thread
     * followed. Durable offline stand-ins are skipped so stale cache never suppresses a re-read.
     */
    internal fun cachedParentMessageForActivity(
        serverId: String,
        parentChannelId: String,
        parentMessageId: String,
    ): Pair<build.raft.app.data.ActivityKnownParentMessage, Boolean>? {
        val entry =
            payloads.value.entries.firstOrNull { (key, value) ->
                key.payloadKey.serverId == serverId &&
                    key.payloadKey.threadId == parentChannelId &&
                    !value.payload.durableLastKnown
            }?.value ?: return null
        val msg = entry.payload.messages.firstOrNull { it.id == parentMessageId } ?: return null
        val senderKind =
            when (msg.authorKind.trim().lowercase()) {
                "agent" -> build.raft.app.model.MemberKind.Agent
                "system" -> build.raft.app.model.MemberKind.System
                "external", "external_projection" -> build.raft.app.model.MemberKind.External
                else -> build.raft.app.model.MemberKind.Human
            }
        val messageType =
            if (msg.messageType.equals("system", ignoreCase = true)) {
                build.raft.app.model.MessageType.System
            } else {
                build.raft.app.model.MessageType.Chat
            }
        return build.raft.app.data.ActivityKnownParentMessage(
            senderId = msg.authorId,
            senderKind = senderKind,
            messageType = messageType,
        ) to msg.isThreadFollowed
    }

    private fun commitEntry(key: SharedThreadOwnedPayloadCacheKey, entry: SharedThreadPayloadEntry) {
        synchronized(recencyLock) {
            payloads.update { current -> current + (key to entry) }
            recency.remove(key)
            recency.add(key)
            trimToCapsLocked()
        }
    }

    private fun touch(key: SharedThreadOwnedPayloadCacheKey) {
        synchronized(recencyLock) {
            if (recency.remove(key)) recency.add(key)
        }
    }

    /**
     * Evicts least recently used conversations first: within a server beyond
     * [maxConversationsPerServer], then across all servers beyond [maxConversations]. The entry
     * just written is the most recent one and is never the victim.
     */
    private fun trimToCapsLocked() {
        val present = payloads.value.keys
        recency.retainAll(present)
        present.filterNot(recency::contains).forEach(recency::add)
        val victims = mutableSetOf<SharedThreadOwnedPayloadCacheKey>()
        val perServerCap = maxConversationsPerServer.coerceAtLeast(1)
        recency.groupBy { key -> key.ownerScopeId }.values.forEach { ownerKeys ->
            if (ownerKeys.size > perServerCap) victims += ownerKeys.take(ownerKeys.size - perServerCap)
        }
        val survivors = recency.filterNot(victims::contains)
        val totalCap = maxConversations.coerceAtLeast(1)
        if (survivors.size > totalCap) victims += survivors.take(survivors.size - totalCap)
        if (victims.isEmpty()) return
        recency.removeAll(victims)
        payloads.update { current -> current - victims }
    }

    fun get(
        serverId: String,
        threadId: String,
        environmentId: String,
        principalId: String,
        ownerScopeId: String
    ): RaftThreadScreenPayload? {
        val generation = freshnessLedger.capture(serverId, threadId, ownerScopeId)
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        return payloads.value[key]
            ?.takeIf { entry -> entry.generation === generation }
            ?.also { touch(key) }
            ?.payload
            ?.let { payload ->
                freshnessLedger.applyReplyCountFacts(serverId, threadId, environmentId, principalId, payload)
            }
            ?.let { payload -> overlayCanonicalChannelEntity(serverId, payload) }
    }

    /**
     * Hands 4b6ccb0d: the committed entry whose generation a later content fact (an Activity summary,
     * a message mutation, a resume) has advanced, i.e. exactly what [get] refuses. Owner, account and
     * server boundaries never leave such an entry behind ([retireOwner] / [retireAccount] re-token it,
     * [dropServer] / [evictConversation] / [remove] drop it), so this is still this owner's content,
     * only no longer known to be the newest. It is a first-frame stand-in candidate and nothing else:
     * the caller must compare it with the durable frame and always refresh afterwards. `null` when the
     * entry is missing or current (then [get] answers).
     */
    fun getSuperseded(
        serverId: String,
        threadId: String,
        environmentId: String,
        principalId: String,
        ownerScopeId: String
    ): RaftThreadScreenPayload? {
        val generation = freshnessLedger.capture(serverId, threadId, ownerScopeId)
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        return payloads.value[key]
            ?.takeIf { entry -> entry.generation !== generation }
            ?.payload
            ?.let { payload ->
                freshnessLedger.applyReplyCountFacts(serverId, threadId, environmentId, principalId, payload)
            }
            ?.let { payload -> overlayCanonicalChannelEntity(serverId, payload) }
    }

    private fun overlayCanonicalChannelEntity(
        serverId: String,
        payload: RaftThreadScreenPayload,
    ): RaftThreadScreenPayload {
        val store = channelEntityStore ?: return payload
        val channelId = payload.canonicalChannelEntityIdOrNull() ?: return payload
        val entityState = store.state.value
        val entity = entityState.entityOf(serverId, channelId)
        val pending = if (entity == null) entityState.pendingPatchOf(serverId, channelId) else null
        return payload.withCanonicalChannelEntity(entity, pending)
    }

    fun put(
        serverId: String,
        threadId: String,
        payload: RaftThreadScreenPayload,
        ownerScopeId: String
    ) {
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        val generation = freshnessLedger.capture(serverId, threadId, ownerScopeId)
        commitEntry(key, SharedThreadPayloadEntry(payload, generation))
    }

    fun putIfCurrent(
        generation: SharedThreadFreshnessGeneration,
        payload: RaftThreadScreenPayload,
        ownerScopeId: String
    ): Boolean {
        if (generation.ownerScopeId != ownerScopeId) return false
        return freshnessLedger.runIfCurrent(generation) {
            val key =
                sharedThreadOwnedPayloadCacheKey(
                    ownerScopeId,
                    generation.key.serverId,
                    generation.key.threadId
                )
            commitEntry(key, SharedThreadPayloadEntry(payload, generation))
        }
    }

    fun recordReplyCountFacts(
        serverId: String,
        threadId: String,
        environmentId: String,
        principalId: String,
        facts: List<Pair<String, SharedThreadReplyCountFact>>
    ) {
        freshnessLedger.recordReplyCountFacts(serverId, threadId, environmentId, principalId, facts)
    }

    fun recordReplyCountFactsReturningSuperseded(
        serverId: String,
        threadId: String,
        environmentId: String,
        principalId: String,
        facts: List<Pair<String, SharedThreadReplyCountFact>>
    ): Map<String, Int> =
        freshnessLedger.recordReplyCountFactsReturningSuperseded(serverId, threadId, environmentId, principalId, facts)

    fun applyReplyCountFacts(
        serverId: String,
        threadId: String,
        environmentId: String,
        principalId: String,
        payload: RaftThreadScreenPayload
    ): RaftThreadScreenPayload =
        freshnessLedger.applyReplyCountFacts(serverId, threadId, environmentId, principalId, payload)

    fun captureGeneration(
        serverId: String,
        threadId: String,
        ownerScopeId: String
    ): SharedThreadFreshnessGeneration =
        freshnessLedger.capture(serverId, threadId, ownerScopeId)

    fun remove(
        serverId: String,
        threadId: String,
        ownerScopeId: String
    ) {
        val ownedKey = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        val ownedLegacyKey = sharedThreadOwnedPayloadCacheKey(ownerScopeId, "", threadId)
        freshnessLedger.advanceAndRun(serverId, threadId, ownerScopeId) { _, _ ->
            payloads.update { current ->
                current.filterKeys { candidate ->
                    candidate != ownedLegacyKey && candidate != ownedKey
                }
            }
        }
    }

    fun removeIfCurrent(generation: SharedThreadFreshnessGeneration): Boolean =
        freshnessLedger.advanceIfCurrent(generation) {
            payloads.update { current ->
                current.filterKeys { candidate ->
                    if (
                        candidate.ownerScopeId == generation.ownerScopeId &&
                            candidate.payloadKey == SharedThreadPayloadCacheKey("", generation.key.threadId)
                    ) {
                        return@filterKeys false
                    }
                    candidate.ownerScopeId != generation.ownerScopeId ||
                        candidate.payloadKey != generation.key ||
                        current[candidate]?.generation !== generation
                }
            }
        }

    fun values(
        serverId: String,
        ownerScopeId: String
    ): Collection<RaftThreadScreenPayload> {
        requireSharedThreadOwnerScopeId(ownerScopeId)
        return payloads.value
            .filter { (key, entry) ->
                key.ownerScopeId == ownerScopeId &&
                    key.payloadKey.serverId == serverId &&
                    freshnessLedger.isCurrent(entry.generation)
            }
            .values
            .map { entry -> entry.payload }
    }

    /**
     * Loads [threadId] into the slot its open reads, or joins the load already there.
     *
     * The flight runs on this store's [scope], so an open can join it after the row that asked is gone. It is
     * kept only for someone (#proj-mobile:#743): when the last waiter is cancelled, a flight that sent nothing
     * yet is dropped and never sends. One already sending is left to finish (the server counted it, its answer
     * fills the slot, and a 429 is still noted), and the cancelled caller returns only when it has: a caller's
     * own limit on concurrent loads then counts real requests.
     */
    suspend fun prewarm(
        serverId: String,
        threadId: String,
        ownerScopeId: String,
        /** False for a pressed Activity row (#proj-mobile:#743): it waits for no other prewarm. */
        pooled: Boolean = true,
        fetch: suspend () -> DataResult<RaftThreadScreenPayload>
    ): DataResult<RaftThreadScreenPayload> = coroutineScope {
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        val generation = freshnessLedger.capture(serverId, threadId, ownerScopeId)

        var cached: RaftThreadScreenPayload? = null
        var created: Deferred<DataResult<RaftThreadScreenPayload>>? = null
        val deferred =
            prewarmMutex.withLock {
                if (prewarmReadyGenerations[key] !== generation) {
                    prewarmReadyGenerations.remove(key)
                }
                if (prewarmFailureGenerations[key] !== generation) {
                    prewarmFailures.remove(key)
                    prewarmFailureGenerations.remove(key)
                }
                if (prewarmInFlightGenerations[key] !== generation) {
                    prewarmInFlight.remove(key)
                    prewarmInFlightGenerations.remove(key)
                    prewarmFetchStartedGenerations.remove(key)
                    failedPrewarmTakeovers.remove(key)
                    failedPrewarmTakeoverGenerations.remove(key)
                    failedPrewarmTakeoverResults.remove(key)
                    failedPrewarmTakeoverResultGenerations.remove(key)
                }
                if (prewarmReadyGenerations[key] === generation) {
                    cached = payloads.value[key]
                        ?.takeIf { entry -> entry.generation === generation }
                        ?.payload
                    if (cached != null) return@withLock null
                    prewarmReadyGenerations.remove(key)
                }
                (prewarmInFlight[key]
                    ?.takeIf { prewarmInFlightGenerations[key] === generation }
                    ?: failedPrewarmTakeovers[key]
                        ?.takeIf { failedPrewarmTakeoverGenerations[key] === generation }
                    ?: newPrewarmFlightLocked(key, generation, pooled = pooled, fetch = fetch).also { candidate ->
                        created = candidate
                    })
                    .also(::holdPrewarmFlightLocked)
            }
        cached?.let { return@coroutineScope DataResult.Content(it) }
        val shared = deferred ?: error("prewarm generation lookup missing")
        created?.start()
        try {
            shared.await()
        } catch (cancellation: CancellationException) {
            if (!currentCoroutineContext().isActive) {
                withContext(NonCancellable) {
                    if (leavePrewarmFlight(key, shared)) shared.join()
                }
            }
            throw cancellation
        }
    }

    /** One more caller waits for [flight]; given back with [leavePrewarmFlight] unless it answers. Caller holds [prewarmMutex]. */
    private fun holdPrewarmFlightLocked(flight: Job) {
        prewarmFlightStates[flight]?.let { state -> state.waiters += 1 }
    }

    /**
     * A waiter of [flight] left without its answer. The last one to leave a flight that has not started sending
     * drops it. True when the flight is sending: it goes on.
     */
    private suspend fun leavePrewarmFlight(
        key: SharedThreadOwnedPayloadCacheKey,
        flight: Deferred<DataResult<RaftThreadScreenPayload>>,
    ): Boolean =
        prewarmMutex.withLock {
            val state = prewarmFlightStates[flight] ?: return@withLock false
            state.waiters -= 1
            if (state.sending || state.waiters > 0) return@withLock state.sending
            prewarmFlightStates.remove(flight)
            if (prewarmInFlight[key] === flight) {
                prewarmInFlight.remove(key)
                prewarmInFlightGenerations.remove(key)
                prewarmFetchStartedGenerations.remove(key)
            }
            if (prewarmPrefetchRequests[key]?.first === flight) prewarmPrefetchRequests.remove(key)
            flight.cancel()
            false
        }

    /**
     * A new prewarm flight for [key] under [generation], registered as the in-flight prewarm (not started).
     * Caller holds [prewarmMutex]. [pooled] flights (Activity / unread-pill prewarms) share [prewarmPool]
     * and the start rate limit; the background prefetch (#proj-mobile:#604) is not pooled: its queue has
     * its own concurrency and token bucket, so it never delays those prewarms. Nor is a pressed Activity
     * row's (#proj-mobile:#743), which goes ahead of them.
     */
    private fun newPrewarmFlightLocked(
        key: SharedThreadOwnedPayloadCacheKey,
        generation: SharedThreadFreshnessGeneration,
        pooled: Boolean,
        fetch: suspend () -> DataResult<RaftThreadScreenPayload>,
    ): Deferred<DataResult<RaftThreadScreenPayload>> =
        scope.async(start = CoroutineStart.LAZY) {
            try {
                val result =
                    if (pooled) {
                        prewarmPool.withPermit {
                            awaitPrewarmStartRateLimit()
                            claimPrewarmFetchStart(key, generation)
                            fetch()
                        }
                    } else {
                        claimPrewarmFetchStart(key, generation)
                        fetch()
                    }
                prewarmMutex.withLock {
                    val currentJob = currentCoroutineContext()[Job]
                    if (
                        prewarmInFlightGenerations[key] === generation &&
                        prewarmInFlight[key] === currentJob
                    ) {
                        freshnessLedger.runIfCurrent(generation) {
                            if (result is DataResult.Content) {
                                commitEntry(key, SharedThreadPayloadEntry(result.data, generation))
                                prewarmReadyGenerations[key] = generation
                                prewarmReadyAt[key] = prewarmReadyTimeSource.markNow()
                                prewarmFailures.remove(key)
                                prewarmFailureGenerations.remove(key)
                                failedPrewarmTakeoverResults.remove(key)
                                failedPrewarmTakeoverResultGenerations.remove(key)
                            } else {
                                prewarmFailures[key] = result
                                prewarmFailureGenerations[key] = generation
                            }
                        }
                    }
                }
                result
            } finally {
                val currentJob = currentCoroutineContext()[Job]
                withContext(NonCancellable) {
                    prewarmMutex.withLock {
                        if (currentJob != null) prewarmFlightStates.remove(currentJob)
                        if (prewarmInFlight[key] === currentJob) {
                            prewarmInFlight.remove(key)
                            prewarmInFlightGenerations.remove(key)
                            prewarmFetchStartedGenerations.remove(key)
                        }
                        if (prewarmPrefetchRequests[key]?.first === currentJob) prewarmPrefetchRequests.remove(key)
                    }
                }
            }
        }.also { candidate ->
            prewarmFlightStates[candidate] = SharedThreadPrewarmFlightState()
            prewarmFailures.remove(key)
            failedPrewarmTakeoverResults.remove(key)
            failedPrewarmTakeoverResultGenerations.remove(key)
            prewarmInFlight[key] = candidate
            prewarmInFlightGenerations[key] = generation
        }

    /** The flight is about to send: it can no longer be promoted away (see [promoteQueuedPrewarm]). */
    private suspend fun claimPrewarmFetchStart(
        key: SharedThreadOwnedPayloadCacheKey,
        generation: SharedThreadFreshnessGeneration,
    ) {
        val currentJob = currentCoroutineContext()[Job]
        val stillOwned =
            prewarmMutex.withLock {
                if (
                    prewarmInFlightGenerations[key] === generation &&
                    prewarmInFlight[key] === currentJob
                ) {
                    prewarmFetchStartedGenerations[key] = generation
                    prewarmFlightStates[currentJob]?.sending = true
                    true
                } else {
                    false
                }
            }
        if (!stillOwned) {
            throw CancellationException("queued thread prewarm was promoted")
        }
    }

    /**
     * #proj-mobile:#604: the background prefetch's load of [threadId] into the prewarm slot the open reads.
     * Unlike [prewarm]:
     * - a ready prewarm older than the ready window is not an answer (the open would fetch for itself):
     *   it is fetched again, so the slot turns ready again with a new ready time;
     * - a ready one inside the window answers [SharedThreadPrefetchSource.ReadyFresh] and a flight already
     *   running answers [SharedThreadPrefetchSource.JoinedInFlight] (no request of the prefetch's own);
     * - its flight does not take [prewarmPool] nor the prewarm start rate (the queue has its own limits), so
     *   Activity / unread-pill prewarms never wait for it; and it records [request], so an open joins it
     *   only when none of its reads waits unsent ([promoteQueuedPrewarm]).
     */
    suspend fun prefetchPrewarm(
        serverId: String,
        threadId: String,
        ownerScopeId: String,
        request: build.raft.app.data.RaftPrefetchRequestContext?,
        fetch: suspend () -> DataResult<RaftThreadScreenPayload>,
    ): SharedThreadPrefetch = coroutineScope {
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        val generation = freshnessLedger.capture(serverId, threadId, ownerScopeId)
        var cached: RaftThreadScreenPayload? = null
        var created: Deferred<DataResult<RaftThreadScreenPayload>>? = null
        val deferred =
            prewarmMutex.withLock {
                if (prewarmReadyGenerations[key] !== generation) {
                    prewarmReadyGenerations.remove(key)
                }
                if (prewarmFailureGenerations[key] !== generation) {
                    prewarmFailures.remove(key)
                    prewarmFailureGenerations.remove(key)
                }
                if (prewarmInFlightGenerations[key] !== generation) {
                    prewarmInFlight.remove(key)
                    prewarmInFlightGenerations.remove(key)
                    prewarmFetchStartedGenerations.remove(key)
                    failedPrewarmTakeovers.remove(key)
                    failedPrewarmTakeoverGenerations.remove(key)
                    failedPrewarmTakeoverResults.remove(key)
                    failedPrewarmTakeoverResultGenerations.remove(key)
                }
                if (prewarmReadyGenerations[key] === generation) {
                    // No ready time is not fresh: the prefetch fetches it again (every ready transition sets one).
                    val readyAt = prewarmReadyAt[key]
                    val withinWindow =
                        readyAt != null &&
                            readyAt.elapsedNow().inWholeMilliseconds <= prewarmReadyMaxAgeMillis &&
                            !hasConnectInPlaceGapKey(key)
                    cached = payloads.value[key]
                        ?.takeIf { entry -> entry.generation === generation && withinWindow }
                        ?.payload
                    if (cached != null) return@withLock null
                    // Expired (or gone): the entry stays a first frame; the slot is fetched again.
                    prewarmReadyGenerations.remove(key)
                    prewarmReadyAt.remove(key)
                }
                (prewarmInFlight[key]
                    ?.takeIf { prewarmInFlightGenerations[key] === generation }
                    ?: failedPrewarmTakeovers[key]
                        ?.takeIf { failedPrewarmTakeoverGenerations[key] === generation }
                    ?: newPrewarmFlightLocked(key, generation, pooled = false, fetch = fetch).also { candidate ->
                        created = candidate
                        if (request != null) prewarmPrefetchRequests[key] = candidate to request
                    })
                    // Never given back: the prefetch queue waits for its flights itself.
                    .also(::holdPrewarmFlightLocked)
            }
        cached?.let { return@coroutineScope SharedThreadPrefetch(DataResult.Content(it), SharedThreadPrefetchSource.ReadyFresh) }
        val shared = deferred ?: error("prefetch generation lookup missing")
        val mine = created
        if (mine != null) {
            mine.start()
            SharedThreadPrefetch(mine.await(), SharedThreadPrefetchSource.Fetched)
        } else {
            SharedThreadPrefetch(shared.await(), SharedThreadPrefetchSource.JoinedInFlight)
        }
    }

    /**
     * #proj-mobile:#604: true while an open of [threadId] would take a ready prewarm as its final answer
     * ([joinOrConsumePrewarmWithOutcome]'s [SharedThreadPrewarmJoinOutcome.ConsumedReady]): ready under the
     * current generation and not older than the ready window. A cache entry past that window is a first
     * frame only, so the background prefetch does not count it as fresh.
     */
    suspend fun hasFreshReadyPrewarm(
        serverId: String,
        threadId: String,
        ownerScopeId: String
    ): Boolean {
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        return prewarmMutex.withLock {
            val generation = freshnessLedger.capture(serverId, threadId, ownerScopeId)
            val readyAt = prewarmReadyAt[key]
            prewarmReadyGenerations[key] === generation &&
                payloads.value[key]?.generation === generation &&
                !hasConnectInPlaceGapKey(key) &&
                readyAt != null &&
                readyAt.elapsedNow().inWholeMilliseconds <= prewarmReadyMaxAgeMillis
        }
    }

    /**
     * #proj-mobile:#604: an open of [threadId] decided whether a prewarm answered it ([servedFromPrefetch]:
     * no request of its own). Tells the background prefetch queue, which reports the outcome of a target it
     * fetched (`mobile.prefetch.outcome`).
     */
    internal fun notePrewarmReuse(serverId: String, threadId: String, servedFromPrefetch: Boolean, reuse: String) {
        val queue = syncCorePrefetchQueue ?: return
        runCatching { queue.onOpenReuse(serverId, threadId, servedFromPrefetch, reuse) }
    }

    /**
     * A visible Thread must not inherit the queue delay of a background prewarm that has not
     * reached its network fetch yet. Detach and cancel only that queued generation; an already
     * started request remains single-flight and is joined by [joinOrConsumePrewarm].
     */
    suspend fun promoteQueuedPrewarm(
        serverId: String,
        threadId: String,
        ownerScopeId: String
    ): Boolean {
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        var queued: Deferred<DataResult<RaftThreadScreenPayload>>? = null
        prewarmMutex.withLock {
            val generation = freshnessLedger.capture(serverId, threadId, ownerScopeId)
            val candidate =
                prewarmInFlight[key]
                    ?.takeIf { prewarmInFlightGenerations[key] === generation }
                    ?: return@withLock
            if (prewarmFetchStartedGenerations[key] === generation) {
                // #proj-mobile:#604: a background prefetch's flight is joined only when none of its reads
                // waits unsent (the open then takes it over: its later reads go out as the open's). One
                // still held by the scheduler is detached like a queued prewarm; the open fetches itself.
                // Only a look: the hold is taken by the join that follows ([joinOrConsumePrewarmWithOutcome]),
                // which also gives it back, so one open never holds the prefetch twice.
                val prefetch = prewarmPrefetchRequests[key]?.takeIf { it.first === candidate }?.second
                if (prefetch == null || prefetch.canTakeOverForOpen()) return@withLock
            }
            prewarmInFlight.remove(key)
            prewarmInFlightGenerations.remove(key)
            prewarmFetchStartedGenerations.remove(key)
            prewarmFlightStates.remove(candidate)
            queued = candidate
        }
        queued?.cancel()
        return queued != null
    }

    /**
     * #proj-mobile:#604: an open is about to join [inFlight]. A plain prewarm is joined as it is; a background
     * prefetch's flight only when the open takes it over (none of its reads waits unsent, not aborted). A
     * refused one is detached (not cancelled: the prefetch still ends on its own) and false is returned: the
     * open fetches itself. Caller holds [prewarmMutex].
     */
    private fun takeOverPrefetchFlightLocked(
        key: SharedThreadOwnedPayloadCacheKey,
        inFlight: Deferred<DataResult<RaftThreadScreenPayload>>,
    ): SharedThreadPrefetchFlightTakeover {
        val prefetch = prewarmPrefetchRequests[key]?.takeIf { it.first === inFlight }?.second
            ?: return SharedThreadPrefetchFlightTakeover(joinable = true, held = null)
        if (prefetch.tryTakeOverForOpen()) return SharedThreadPrefetchFlightTakeover(joinable = true, held = prefetch)
        prewarmInFlight.remove(key)
        prewarmInFlightGenerations.remove(key)
        prewarmFetchStartedGenerations.remove(key)
        return SharedThreadPrefetchFlightTakeover(joinable = false, held = null)
    }

    /** Detaches [flight] (not cancelled) from the prewarm and failed-takeover slots it still occupies. */
    private suspend fun detachJoinedFlight(
        key: SharedThreadOwnedPayloadCacheKey,
        flight: Deferred<DataResult<RaftThreadScreenPayload>>,
    ) {
        prewarmMutex.withLock {
            if (prewarmInFlight[key] === flight) {
                prewarmInFlight.remove(key)
                prewarmInFlightGenerations.remove(key)
                prewarmFetchStartedGenerations.remove(key)
            }
            if (failedPrewarmTakeovers[key] === flight) {
                failedPrewarmTakeovers.remove(key)
                failedPrewarmTakeoverGenerations.remove(key)
            }
        }
    }

    suspend fun joinOrConsumePrewarm(
        serverId: String,
        threadId: String,
        ownerScopeId: String
    ): DataResult<RaftThreadScreenPayload>? =
        joinOrConsumePrewarmWithOutcome(serverId, threadId, ownerScopeId).result

    /**
     * Like [joinOrConsumePrewarm] but says which prewarm state answered, and bounds the join of an
     * in-flight prewarm by [prewarmJoinTimeoutMillis]: a stuck background request must never hold
     * a visible open. On [SharedThreadPrewarmJoinOutcome.JoinTimedOut] the in-flight prewarm is
     * detached (not cancelled: callers already awaiting it still get its result, but it can no longer
     * commit into the cache or mark itself ready) and the caller issues its own fetch.
     */
    suspend fun joinOrConsumePrewarmWithOutcome(
        serverId: String,
        threadId: String,
        ownerScopeId: String
    ): SharedThreadPrewarmJoin {
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        val lookup =
            prewarmMutex.withLock {
                val generation = freshnessLedger.capture(serverId, threadId, ownerScopeId)
                val readyAt = prewarmReadyAt.remove(key)
                val cached =
                    if (prewarmReadyGenerations[key] === generation) {
                        prewarmReadyGenerations.remove(key)
                        payloads.value[key]
                            ?.takeIf { entry -> entry.generation === generation }
                            ?.payload
                            // Too old (or no ready time, like [prefetchPrewarm] and [hasFreshReadyPrewarm] read it) to
                            // be the final answer: the open fetches its own (the cache entry stays).
                            ?.takeIf {
                                readyAt != null &&
                                    readyAt.elapsedNow().inWholeMilliseconds <= prewarmReadyMaxAgeMillis &&
                                    !hasConnectInPlaceGapKey(key)
                            }
                    } else {
                        null
                    }
                val inFlight = prewarmInFlight[key]?.takeIf { prewarmInFlightGenerations[key] === generation }
                val flightPrefetch = inFlight?.let { flight -> prewarmPrefetchRequests[key]?.takeIf { it.first === flight }?.second }
                val takeover = if (inFlight != null && cached == null) takeOverPrefetchFlightLocked(key, inFlight) else null
                if (takeover?.joinable == true) inFlight?.let(::holdPrewarmFlightLocked)
                SharedThreadPrewarmLookup(
                    generation = generation,
                    cached = cached,
                    inFlight = inFlight,
                    failure = prewarmFailures[key]
                        ?.takeIf { prewarmFailureGenerations[key] === generation },
                    prefetchHeld = takeover?.joinable == false,
                    heldPrefetch = takeover?.held,
                    flightPrefetch = flightPrefetch,
                )
            }
        lookup.cached?.let {
            return SharedThreadPrewarmJoin(DataResult.Content(it), SharedThreadPrewarmJoinOutcome.ConsumedReady)
        }
        if (lookup.prefetchHeld) {
            // #proj-mobile:#604: a background prefetch's flight (started after this open's promote looked) with
            // a read still waiting unsent, or aborted: it was detached in the lookup; the open fetches itself.
            return SharedThreadPrewarmJoin(null, SharedThreadPrewarmJoinOutcome.PrefetchHeld)
        }
        val inFlight = lookup.inFlight
        val outcome: SharedThreadPrewarmJoinOutcome
        val result =
            if (inFlight != null) {
                // #proj-mobile:#604: the hold this open took on a background prefetch ([takeOverPrefetchFlightLocked])
                // is given back on every way out but its answer: a timeout, a cancelled or aborted flight, and this
                // open's own cancellation. The prefetch is the open's load only while some open waits on it.
                var keepHold = false
                try {
                    var flightCancelled = false
                    val joined =
                        try {
                            withTimeoutOrNull(prewarmJoinTimeoutMillis.coerceAtLeast(1L)) { inFlight.await() }
                        } catch (cancellation: CancellationException) {
                            // This open's own cancellation goes on; a cancelled flight (another open promoted it
                            // away) is not this open's end: it fetches itself, like after a timeout.
                            currentCoroutineContext().ensureActive()
                            flightCancelled = true
                            null
                        }
                    // An aborted prefetch's flight answers the open like a cancelled one: it fetches itself.
                    if (joined == null || joined.isPrefetchAbortedAnswer(lookup.flightPrefetch)) {
                        // The caller now fetches for itself under this same generation. Detach (do not
                        // cancel) the slow prewarm, exactly like [promoteQueuedPrewarm] does, so its late
                        // completion fails the `prewarmInFlight[key] === currentJob` commit guard instead
                        // of overwriting the newer own-fetch entry and marking itself ready.
                        detachJoinedFlight(key, inFlight)
                        return SharedThreadPrewarmJoin(
                            null,
                            if (joined == null && !flightCancelled) {
                                SharedThreadPrewarmJoinOutcome.JoinTimedOut
                            } else {
                                SharedThreadPrewarmJoinOutcome.JoinCancelled
                            },
                        )
                    }
                    keepHold = true
                    outcome = SharedThreadPrewarmJoinOutcome.JoinedInFlight
                    joined
                } finally {
                    if (!keepHold) {
                        lookup.heldPrefetch?.releaseOpenTakeover()
                        withContext(NonCancellable) { leavePrewarmFlight(key, inFlight) }
                    }
                }
            } else if (lookup.failure != null) {
                outcome = SharedThreadPrewarmJoinOutcome.StoredFailure
                lookup.failure
            } else {
                return SharedThreadPrewarmJoin(null, SharedThreadPrewarmJoinOutcome.None)
            }
        if (freshnessLedger.isCurrent(lookup.generation)) return SharedThreadPrewarmJoin(result, outcome)
        return SharedThreadPrewarmJoin(
            DataResult.Error(
                ScreenError(code = SharedThreadPrewarmGenerationSupersededCode, retryable = true)
            ),
            outcome
        )
    }

    suspend fun takeOverFailedPrewarm(
        serverId: String,
        threadId: String,
        ownerScopeId: String,
        fetch: suspend () -> DataResult<RaftThreadScreenPayload>
    ): DataResult<RaftThreadScreenPayload> = coroutineScope {
        val key = sharedThreadOwnedPayloadCacheKey(ownerScopeId, serverId, threadId)
        while (true) {
            var immediate: DataResult<RaftThreadScreenPayload>? = null
            var created: Deferred<DataResult<RaftThreadScreenPayload>>? = null
            // #proj-mobile:#604: the background prefetch whose flight this open joined (it holds it).
            var heldPrefetch: build.raft.app.data.RaftPrefetchRequestContext? = null
            lateinit var generation: SharedThreadFreshnessGeneration
            val deferred =
                prewarmMutex.withLock {
                    generation = freshnessLedger.capture(serverId, threadId, ownerScopeId)
                    if (prewarmReadyGenerations[key] === generation) {
                        val readyPayload = payloads.value[key]
                            ?.takeIf { entry -> entry.generation === generation }
                            ?.payload
                        if (readyPayload != null) {
                            readyPayload.let { payload ->
                                immediate = DataResult.Content(payload)
                                return@withLock null
                            }
                        } else {
                            prewarmReadyGenerations.remove(key)
                        }
                    }
                    if (failedPrewarmTakeoverResultGenerations[key] !== generation) {
                        failedPrewarmTakeoverResults.remove(key)
                        failedPrewarmTakeoverResultGenerations.remove(key)
                    }
                    if (failedPrewarmTakeoverGenerations[key] !== generation) {
                        failedPrewarmTakeovers.remove(key)
                        failedPrewarmTakeoverGenerations.remove(key)
                    }
                    failedPrewarmTakeoverResults[key]?.let { result ->
                        immediate = result
                        return@withLock null
                    }
                    failedPrewarmTakeovers[key]
                        // #proj-mobile:#604: a background prefetch's flight is joined only when the open takes it
                        // over (its reads then go out as the open's); a refused one is detached and the open
                        // fetches itself.
                        ?: prewarmInFlight[key]
                            ?.takeIf { flight ->
                                prewarmInFlightGenerations[key] === generation &&
                                    takeOverPrefetchFlightLocked(key, flight).also { heldPrefetch = it.held }.joinable
                            }
                            ?.also(::holdPrewarmFlightLocked)
                        ?: prewarmMutexTakeover(key, generation, fetch).also { candidate ->
                            failedPrewarmTakeovers[key] = candidate
                            failedPrewarmTakeoverGenerations[key] = generation
                            prewarmReadyGenerations.remove(key)
                            prewarmInFlight.remove(key)
                            prewarmInFlightGenerations.remove(key)
                            created = candidate
                        }
                }
            // Null: the joined flight was cancelled (or its prefetch aborted) under this open; it looks again.
            val result: DataResult<RaftThreadScreenPayload>? =
                immediate
                    ?: run {
                        val shared = deferred ?: error("failed prewarm takeover lookup missing")
                        created?.start()
                        // #proj-mobile:#604: a hold on a background prefetch is given back unless its answer is
                        // taken (a cancelled or aborted flight, this open's own cancellation).
                        var keepHold = false
                        try {
                            val answer =
                                try {
                                    shared.await()
                                } catch (cancellation: CancellationException) {
                                    // This open's own cancellation goes on; a joined flight cancelled under it
                                    // (another open promoted it away) is not this open's end: it looks again
                                    // and fetches itself.
                                    currentCoroutineContext().ensureActive()
                                    null
                                }
                            if (answer == null || answer.isPrefetchAbortedAnswer(heldPrefetch)) {
                                // An aborted prefetch's flight is treated like a cancelled one.
                                detachJoinedFlight(key, shared)
                                null
                            } else {
                                keepHold = true
                                answer
                            }
                        } finally {
                            if (!keepHold) {
                                heldPrefetch?.releaseOpenTakeover()
                                withContext(NonCancellable) { leavePrewarmFlight(key, shared) }
                            }
                        }
                    }
            if (result != null && freshnessLedger.isCurrent(generation)) return@coroutineScope result
        }
        error("failed prewarm takeover loop exited unexpectedly")
    }

    suspend fun recordCanonicalSuccess(
        generation: SharedThreadFreshnessGeneration,
        ownerScopeId: String
    ) {
        if (generation.ownerScopeId != ownerScopeId) return
        val key =
            sharedThreadOwnedPayloadCacheKey(
                ownerScopeId,
                generation.key.serverId,
                generation.key.threadId
            )
        prewarmMutex.withLock {
            freshnessLedger.runIfCurrent(generation) {
                prewarmFailures.remove(key)
                prewarmFailureGenerations.remove(key)
                failedPrewarmTakeoverResults.remove(key)
                failedPrewarmTakeoverResultGenerations.remove(key)
                // An explicit canonical retry is the manual escape from a failed
                // prewarm generation. Detach any older app-scope takeover so its
                // later completion cannot make that terminal failure sticky again.
                failedPrewarmTakeovers.remove(key)
                failedPrewarmTakeoverGenerations.remove(key)
            }
        }
    }

    private fun prewarmMutexTakeover(
        key: SharedThreadOwnedPayloadCacheKey,
        generation: SharedThreadFreshnessGeneration,
        fetch: suspend () -> DataResult<RaftThreadScreenPayload>
    ): Deferred<DataResult<RaftThreadScreenPayload>> =
        failedPrewarmTakeovers[key]
            ?.takeIf { failedPrewarmTakeoverGenerations[key] === generation }
            ?: scope.async(start = CoroutineStart.LAZY) {
                try {
                    val result = fetch()
                    prewarmMutex.withLock {
                        val currentJob = currentCoroutineContext()[Job]
                        if (
                            failedPrewarmTakeovers[key] === currentJob
                        ) {
                            freshnessLedger.runIfCurrent(generation) {
                                if (result is DataResult.Content) {
                                    commitEntry(key, SharedThreadPayloadEntry(result.data, generation))
                                    prewarmReadyGenerations[key] = generation
                                    prewarmReadyAt[key] = prewarmReadyTimeSource.markNow()
                                    prewarmFailures.remove(key)
                                    prewarmFailureGenerations.remove(key)
                                    failedPrewarmTakeoverResults.remove(key)
                                    failedPrewarmTakeoverResultGenerations.remove(key)
                                } else {
                                    failedPrewarmTakeoverResults[key] = result
                                    failedPrewarmTakeoverResultGenerations[key] = generation
                                }
                            }
                        }
                    }
                    result
                } finally {
                    val currentJob = currentCoroutineContext()[Job]
                    prewarmMutex.withLock {
                        if (failedPrewarmTakeovers[key] === currentJob) {
                            failedPrewarmTakeovers.remove(key)
                            failedPrewarmTakeoverGenerations.remove(key)
                        }
                    }
                }
            }

    private suspend fun awaitPrewarmStartRateLimit() {
        if (prewarmStartIntervalMillis <= 0L) return
        prewarmStartMutex.withLock {
            val elapsedMillis = lastPrewarmStartedAt?.elapsedNow()?.inWholeMilliseconds
            val remainingMillis =
                elapsedMillis
                    ?.let { elapsed -> (prewarmStartIntervalMillis - elapsed).coerceAtLeast(0L) }
                    ?: 0L
            if (remainingMillis > 0L) {
                delay(remainingMillis)
            }
            lastPrewarmStartedAt = prewarmStartTimeSource.markNow()
        }
    }

    internal fun clearForTest() {
        prewarmInFlight.values.forEach { it.cancel() }
        failedPrewarmTakeovers.values.forEach { it.cancel() }
        prewarmInFlight.clear()
        prewarmInFlightGenerations.clear()
        prewarmFetchStartedGenerations.clear()
        prewarmPrefetchRequests.clear()
        prewarmReadyGenerations.clear()
        prewarmFailures.clear()
        prewarmFailureGenerations.clear()
        failedPrewarmTakeovers.clear()
        failedPrewarmTakeoverGenerations.clear()
        failedPrewarmTakeoverResults.clear()
        failedPrewarmTakeoverResultGenerations.clear()
        lastPrewarmStartedAt = null
        synchronized(recencyLock) {
            payloads.value = emptyMap()
            recency.clear()
            resolvedAccessKeys.clear()
        }
        freshnessLedger.clearForTest()
    }
}

internal enum class SharedThreadPrewarmJoinOutcome(val diagnosticsName: String) {
    ConsumedReady("consumed_ready"),
    JoinedInFlight("joined_in_flight"),
    JoinTimedOut("join_timeout"),
    /** The in-flight prewarm the open joined was cancelled under it (another open promoted it away). */
    JoinCancelled("join_cancelled"),
    /** #proj-mobile:#604: a background prefetch's flight the open could not take over (a read unsent, or aborted). */
    PrefetchHeld("prefetch_held"),
    StoredFailure("stored_failure"),
    None("no_prewarm"),
}

internal data class SharedThreadPrewarmJoin(
    val result: DataResult<RaftThreadScreenPayload>?,
    val outcome: SharedThreadPrewarmJoinOutcome,
)

/** See [SharedThreadPayloadStore.prewarm]: a flight nobody waits for any more is dropped unless it is sending. */
private class SharedThreadPrewarmFlightState {
    var waiters = 0
    var sending = false
}

private data class SharedThreadPrewarmLookup(
    val generation: SharedThreadFreshnessGeneration,
    val cached: RaftThreadScreenPayload?,
    val inFlight: Deferred<DataResult<RaftThreadScreenPayload>>?,
    val failure: DataResult<RaftThreadScreenPayload>?,
    /** The in-flight prewarm is a background prefetch the open could not take over (it was detached). */
    val prefetchHeld: Boolean = false,
    /** The background prefetch this open took a hold on (it gives it back unless it takes the answer). */
    val heldPrefetch: build.raft.app.data.RaftPrefetchRequestContext? = null,
    /** The background prefetch [inFlight] belongs to, if any. */
    val flightPrefetch: build.raft.app.data.RaftPrefetchRequestContext? = null,
)

/** #proj-mobile:#604: whether an open may join a prewarm flight, and the prefetch hold it took to do so. */
private class SharedThreadPrefetchFlightTakeover(
    val joinable: Boolean,
    val held: build.raft.app.data.RaftPrefetchRequestContext?,
)

/** The code a background prefetch's refused read ends its flight with (see [build.raft.app.data.RaftPrefetchAbortedBody]). */
internal const val SharedThreadPrefetchAbortedCode = "prefetch_aborted"

/**
 * #proj-mobile:#604: a joined flight's answer that only says its background prefetch was aborted (its reads were
 * refused before they were sent): not an answer for an open, which fetches itself as after a cancelled flight.
 */
private fun DataResult<RaftThreadScreenPayload>.isPrefetchAbortedAnswer(
    prefetch: build.raft.app.data.RaftPrefetchRequestContext?,
): Boolean =
    this !is DataResult.Content &&
        (prefetch?.aborted == true ||
            (this is DataResult.Error && SharedThreadPrefetchAbortedCode in error.code))

private const val SharedThreadTaskConversationRefCacheLimit = 256

/** A task conversation ref, per environment, account, server and conversation. */
internal data class SharedTaskConversationRefKey(
    val environmentId: String,
    val principalId: String,
    val serverId: String,
    val conversationChannelId: String,
)

internal fun RaftThreadScreenPayload.toSyncResumeHeldMessages(): List<SyncResumeHeldMessage> {
    val origin = originMessage
    if (messages.isEmpty() && origin == null) return emptyList()
    val out = ArrayList<SyncResumeHeldMessage>(messages.size + if (origin != null) 1 else 0)
    for (message in messages) {
        out +=
            SyncResumeHeldMessage(
                id = message.id,
                seq = message.seq ?: 0L,
                isLocalOnly = message.pendingSendContext != null || message.isTransientLocalSendingMessage(),
            )
    }
    if (origin != null) {
        out +=
            SyncResumeHeldMessage(
                id = origin.id,
                seq = origin.seq ?: 0L,
                isLocalOnly = origin.pendingSendContext != null || origin.isTransientLocalSendingMessage(),
            )
    }
    return out
}
