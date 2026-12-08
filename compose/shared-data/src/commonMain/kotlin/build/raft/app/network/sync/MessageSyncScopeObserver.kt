package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi
import build.raft.app.canonical.message.MessageAggregateField
import build.raft.messagesync.core.ScopeCoverageSummary
import build.raft.messagesync.core.SyncMessageSegment
import build.raft.messagesync.core.deriveScopeCoverageSummary
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Unified Message Sync Engine Phase 2a (RFC v9): why a scope's durable state changed.
 *
 * [ScopeEvicted] is strictly reserved for authoritative access revocation or server-confirmed scope
 * removal (`clearScope` / `reconcileServerVisibleScopes`). Local LRU/TTL/cap cache pruning emits
 * [RetentionPruned] so open conversation UIs never mistake cache eviction for lost access.
 */
@RaftCoreInternalApi
enum class MessageSyncScopeChangeReason {
    CanonicalWrite,
    PreviewWrite,
    ViewerOverlayWrite,
    ScopeEvicted,
    RetentionPruned,
    PartitionCleared,
}

/**
 * Targeted invalidation event emitted by the SQLite canonical message store whenever a scope or
 * partition mutates. Strictly scoped by [partition] so cross-account / cross-server observers
 * never wake on unrelated writes.
 */
@RaftCoreInternalApi
data class MessageSyncScopeChangeEvent(
    val partition: DurablePartitionKey,
    val scopeKind: String?,
    val scopeId: SyncScopeId?,
    val reason: MessageSyncScopeChangeReason,
    val revision: Long,
    /** Message IDs touched by this write (used by reply threads observing their parent message). */
    val touchedMessageIds: Set<String> = emptySet(),
)

/**
 * Lightweight, thread-safe, in-process reactive invalidation bus backed by a generously buffered
 * [MutableSharedFlow] and a monotonic revision counter so collectors never miss invalidations
 * even under burst writes.
 */
@RaftCoreInternalApi
class MessageSyncScopeInvalidationBus {
    private data class ActiveScopeRegistration(
        val id: Long,
        val partition: DurablePartitionKey,
        val scopeId: SyncScopeId,
        val scopeKinds: Set<String>?,
    )

    private val lock = SynchronizedObject()
    private var revisionCounter: Long = 0L
    private var nextRegistrationId: Long = 0L
    private val activeRegistrations = LinkedHashMap<Long, ActiveScopeRegistration>()
    private val _events =
        MutableSharedFlow<MessageSyncScopeChangeEvent>(
            replay = 0,
            extraBufferCapacity = 256,
            onBufferOverflow = BufferOverflow.DROP_OLDEST,
        )
    val events: SharedFlow<MessageSyncScopeChangeEvent> = _events.asSharedFlow()

    fun currentRevision(): Long = synchronized(lock) { revisionCounter }

    /**
     * Pins an actively observed scope (or its watched parent channel/DM) against local LRU/TTL/cap
     * cache retention while a UI surface is viewing it. Returns an idempotent release handle.
     */
    fun registerActiveObservation(
        partition: DurablePartitionKey,
        scopeId: SyncScopeId,
        scopeKinds: Set<String>?,
    ): () -> Unit {
        val cleanId = scopeId.trim()
        if (cleanId.isEmpty()) return {}
        val normalizedKinds = scopeKinds?.mapNotNull { it.trim().takeIf(String::isNotEmpty) }?.toSet()?.takeIf { it.isNotEmpty() }
        val registrationId =
            synchronized(lock) {
                nextRegistrationId += 1L
                val id = nextRegistrationId
                activeRegistrations[id] =
                    ActiveScopeRegistration(
                        id = id,
                        partition = partition,
                        scopeId = cleanId,
                        scopeKinds = normalizedKinds,
                    )
                id
            }
        return {
            synchronized(lock) {
                activeRegistrations.remove(registrationId)
            }
        }
    }

    /** Returns whether [scope] currently has at least one active observer in this process. */
    fun isScopeActivelyObserved(scope: SyncScopeKey): Boolean =
        synchronized(lock) {
            activeRegistrations.values.any { reg ->
                reg.partition == scope.partition &&
                    reg.scopeId == scope.scopeId &&
                    (reg.scopeKinds == null || scope.scopeKind in reg.scopeKinds)
            }
        }

    /**
     * Captures a point-in-time matcher for actively observed scopes inside [partition] so SQLite
     * retention transactions never hold the bus lock while running queries.
     */
    internal fun activeObservedMatcher(partition: DurablePartitionKey): (SyncScopeKey) -> Boolean {
        val snapshot =
            synchronized(lock) {
                activeRegistrations.values.filter { it.partition == partition }
            }
        if (snapshot.isEmpty()) return { false }
        return { scope ->
            snapshot.any { reg ->
                reg.scopeId == scope.scopeId &&
                    (reg.scopeKinds == null || scope.scopeKind in reg.scopeKinds)
            }
        }
    }

    fun emit(
        partition: DurablePartitionKey,
        scopeKind: String?,
        scopeId: SyncScopeId?,
        reason: MessageSyncScopeChangeReason,
        touchedMessageIds: Set<String> = emptySet(),
    ): MessageSyncScopeChangeEvent {
        val event =
            synchronized(lock) {
                revisionCounter += 1L
                MessageSyncScopeChangeEvent(
                    partition = partition,
                    scopeKind = scopeKind,
                    scopeId = scopeId,
                    reason = reason,
                    revision = revisionCounter,
                    touchedMessageIds = touchedMessageIds,
                )
            }
        _events.tryEmit(event)
        return event
    }
}

/** Optional watch target for a reply thread observing edits/deletes/overlays on its parent message. */
@RaftCoreInternalApi
data class MessageSyncParentWatch(
    val parentChannelId: SyncScopeId,
    val parentMessageId: String,
    val parentScopeKind: String? = null,
)

/**
 * Reactive snapshot emitted by [MessageSyncScopeObserver.observeScopeProjection] for a single
 * conversation scope.
 */
@RaftCoreInternalApi
data class UnifiedScopeProjection(
    val scope: SyncScopeKey,
    val canonicalEnvelopes: List<CanonicalMessageEnvelopeV2>,
    val unknownFieldsByFactId: Map<String, Set<MessageAggregateField>> = emptyMap(),
    val previews: List<MessagePreviewRecord> = emptyList(),
    val segments: List<SyncMessageSegment> = emptyList(),
    val hiddenForMeMessageIds: Set<String> = emptySet(),
    val knownReplyCount: Int? = null,
    val coverageSummary: ScopeCoverageSummary,
    /** Latest canonical parent fact when [MessageSyncParentWatch] is active. */
    val parentCanonicalFact: CanonicalMessageV2SingleFact? = null,
    /** Latest isolated preview parent stub when canonical parent is absent and flag is ON. */
    val parentPreview: ScopedMessagePreviewCandidate? = null,
    /** True when the watched parent message has a viewer-private `hiddenForMe` overlay. */
    val parentHiddenForMe: Boolean = false,
    /** True when the scope, its parent channel, or its partition was evicted or cleared. */
    val evicted: Boolean = false,
    /** Null on the initial baseline snapshot; non-null on every reactive update. */
    val lastChangeReason: MessageSyncScopeChangeReason? = null,
    val revision: Long = 0L,
)

/**
 * Reactive local scope observer (Unified Message Sync Engine RFC v9 Phase 2a).
 *
 * - Immediately emits the current local snapshot, then re-emits whenever a matching
 *   [MessageSyncScopeChangeEvent] arrives (conflating burst writes into a single DB read).
 * - Strictly enforces `(environmentId, serverId, principalId, consumerId)` partition isolation and
 *   drops/stops emissions as soon as [isSessionCurrent] returns false.
 * - Strictly gated on `mobile_unified_message_store_v0`: returns [emptyFlow] when disabled.
 */
@RaftCoreInternalApi
class MessageSyncScopeObserver(
    private val store: CanonicalMessageV2Store,
    private val invalidationBus: MessageSyncScopeInvalidationBus,
    private val previewKnownReplyCountFallback: ((SyncScopeKey) -> Int?)? = null,
    private val defaultDbDispatcher: CoroutineDispatcher? = null,
) {
    fun observeScopeProjection(
        scope: SyncScopeKey,
        unifiedMessageStoreEnabled: Boolean,
        parentWatch: MessageSyncParentWatch? = null,
        historyLimited: Boolean = false,
        dbDispatcher: CoroutineDispatcher? = defaultDbDispatcher,
        isSessionCurrent: () -> Boolean = { true },
        emitInitialSnapshot: Boolean = true,
    ): Flow<UnifiedScopeProjection> {
        if (!unifiedMessageStoreEnabled) return emptyFlow()
        requireV2Scope(scope)
        return observeConversationProjection(
            partition = scope.partition,
            scopeId = scope.scopeId,
            allowedScopeKinds = setOf(scope.scopeKind),
            fallbackScopeKind = scope.scopeKind,
            unifiedMessageStoreEnabled = true,
            parentWatch = parentWatch,
            historyLimited = historyLimited,
            dbDispatcher = dbDispatcher,
            isSessionCurrent = isSessionCurrent,
            emitInitialSnapshot = emitInitialSnapshot,
        )
    }

    fun observeConversationProjection(
        partition: DurablePartitionKey,
        scopeId: SyncScopeId,
        allowedScopeKinds: Set<String>,
        fallbackScopeKind: String,
        unifiedMessageStoreEnabled: Boolean,
        parentWatch: MessageSyncParentWatch? = null,
        historyLimited: Boolean = false,
        dbDispatcher: CoroutineDispatcher? = defaultDbDispatcher,
        isSessionCurrent: () -> Boolean = { true },
        emitInitialSnapshot: Boolean = true,
    ): Flow<UnifiedScopeProjection> {
        if (!unifiedMessageStoreEnabled) return emptyFlow()
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        val cleanScopeId = scopeId.trim()
        if (cleanScopeId.isEmpty() || allowedScopeKinds.isEmpty()) return emptyFlow()
        val normalizedParentWatch =
            parentWatch
                ?.takeIf { it.parentChannelId.isNotBlank() && it.parentMessageId.isNotBlank() }
                ?.copy(
                    parentChannelId = parentWatch.parentChannelId.trim(),
                    parentMessageId = parentWatch.parentMessageId.trim(),
                    parentScopeKind = parentWatch.parentScopeKind?.trim()?.takeIf { it.isNotEmpty() },
                )

        return flow {
            if (!isSessionCurrent()) return@flow

            // Pin the actively observed scope (and its parent channel/DM for reply threads)
            // synchronously on collection start before any suspension so concurrent background
            // resume/retention writes never evict a conversation currently on screen.
            val releaseObservedScope =
                invalidationBus.registerActiveObservation(
                    partition = partition,
                    scopeId = cleanScopeId,
                    scopeKinds = allowedScopeKinds,
                )
            val releaseObservedParent =
                normalizedParentWatch?.let { watch ->
                    invalidationBus.registerActiveObservation(
                        partition = partition,
                        scopeId = watch.parentChannelId,
                        scopeKinds = watch.parentScopeKind?.let(::setOf),
                    )
                }

            try {
                emitAll(
                    channelFlow {
                        if (!isSessionCurrent()) return@channelFlow

                        val pendingLock = SynchronizedObject()
                        var pendingEvicted = false
                        var pendingReason: MessageSyncScopeChangeReason? = null
                        var pendingRevision = 0L
                        val trigger = Channel<Unit>(Channel.CONFLATED)

                        fun matches(event: MessageSyncScopeChangeEvent): Boolean {
                            // Strict (environmentId, serverId, principalId, consumerId) partition isolation.
                            if (event.partition != partition) return false
                            if (event.reason == MessageSyncScopeChangeReason.PartitionCleared) return true
                            if (
                                event.scopeId == cleanScopeId &&
                                (event.scopeKind == null || event.scopeKind in allowedScopeKinds)
                            ) {
                                return true
                            }
                            if (normalizedParentWatch != null) {
                                val matchesParentChannel =
                                    event.scopeId == normalizedParentWatch.parentChannelId &&
                                        (
                                            normalizedParentWatch.parentScopeKind == null ||
                                                event.scopeKind == null ||
                                                event.scopeKind == normalizedParentWatch.parentScopeKind
                                            )
                                if (matchesParentChannel) {
                                    if (
                                        event.reason == MessageSyncScopeChangeReason.ScopeEvicted ||
                                        event.reason == MessageSyncScopeChangeReason.RetentionPruned
                                    ) {
                                        return true
                                    }
                                    if (event.touchedMessageIds.isEmpty() || normalizedParentWatch.parentMessageId in event.touchedMessageIds) {
                                        return true
                                    }
                                } else if (normalizedParentWatch.parentMessageId in event.touchedMessageIds) {
                                    return true
                                }
                            }
                            return false
                        }

                        // Subscribe BEFORE reading the initial snapshot so zero invalidations can slip in between.
                        val listenerJob =
                            launch(start = CoroutineStart.UNDISPATCHED) {
                                invalidationBus.events.collect { event ->
                                    if (!isSessionCurrent()) {
                                        trigger.close()
                                        return@collect
                                    }
                                    if (!matches(event)) return@collect
                                    val isEviction =
                                        event.reason == MessageSyncScopeChangeReason.ScopeEvicted ||
                                            event.reason == MessageSyncScopeChangeReason.RetentionPruned ||
                                            event.reason == MessageSyncScopeChangeReason.PartitionCleared
                                    synchronized(pendingLock) {
                                        val preserveAuthoritativeEviction =
                                            pendingEvicted &&
                                                pendingReason == MessageSyncScopeChangeReason.ScopeEvicted &&
                                                event.reason == MessageSyncScopeChangeReason.RetentionPruned
                                        if (!preserveAuthoritativeEviction) {
                                            pendingEvicted = isEviction
                                            pendingReason = event.reason
                                        }
                                        pendingRevision = maxOf(pendingRevision, event.revision)
                                    }
                                    trigger.trySend(Unit)
                                }
                            }

                        try {
                            if (emitInitialSnapshot) {
                                val initialRevision = invalidationBus.currentRevision()
                                val initialSnapshot =
                                    readProjectionSnapshot(
                                        partition = partition,
                                        scopeId = cleanScopeId,
                                        allowedScopeKinds = allowedScopeKinds,
                                        fallbackScopeKind = fallbackScopeKind,
                                        unifiedMessageStoreEnabled = true,
                                        parentWatch = normalizedParentWatch,
                                        historyLimited = historyLimited,
                                        lastChangeReason = null,
                                        revision = initialRevision,
                                        dbDispatcher = dbDispatcher,
                                    )
                                if (!isSessionCurrent()) return@channelFlow
                                send(initialSnapshot)
                            }

                            for (signal in trigger) {
                                @Suppress("UNUSED_EXPRESSION")
                                signal
                                if (!isSessionCurrent()) break
                                val (isEvicted, reason, revision) =
                                    synchronized(pendingLock) {
                                        val snapshot = Triple(pendingEvicted, pendingReason, pendingRevision)
                                        pendingEvicted = false
                                        pendingReason = null
                                        snapshot
                                    }
                                if (!isEvicted && reason == null) continue
                                if (!isSessionCurrent()) break
                                if (isEvicted) {
                                    val evictedScope =
                                        SyncScopeKey(
                                            partition = partition,
                                            scopeId = cleanScopeId,
                                            scopeKind = fallbackScopeKind,
                                        )
                                    send(
                                        UnifiedScopeProjection(
                                            scope = evictedScope,
                                            canonicalEnvelopes = emptyList(),
                                            unknownFieldsByFactId = emptyMap(),
                                            previews = emptyList(),
                                            segments = emptyList(),
                                            hiddenForMeMessageIds = emptySet(),
                                            knownReplyCount = null,
                                            coverageSummary =
                                                deriveScopeCoverageSummary(
                                                    segments = emptyList(),
                                                    localCanonicalCount = 0,
                                                    localPreviewCount = 0,
                                                    knownReplyCount = null,
                                                    historyLimited = historyLimited,
                                                ),
                                            parentCanonicalFact = null,
                                            parentPreview = null,
                                            parentHiddenForMe = false,
                                            evicted = true,
                                            lastChangeReason = reason,
                                            revision = revision,
                                        ),
                                    )
                                } else {
                                    val refreshed =
                                        readProjectionSnapshot(
                                            partition = partition,
                                            scopeId = cleanScopeId,
                                            allowedScopeKinds = allowedScopeKinds,
                                            fallbackScopeKind = fallbackScopeKind,
                                            unifiedMessageStoreEnabled = true,
                                            parentWatch = normalizedParentWatch,
                                            historyLimited = historyLimited,
                                            lastChangeReason = reason,
                                            revision = revision,
                                            dbDispatcher = dbDispatcher,
                                        )
                                    if (!isSessionCurrent()) break
                                    send(refreshed)
                                }
                            }
                        } finally {
                            listenerJob.cancel()
                            trigger.close()
                        }
                    },
                )
            } finally {
                releaseObservedParent?.invoke()
                releaseObservedScope()
            }
        }
    }

    private suspend fun readProjectionSnapshot(
        partition: DurablePartitionKey,
        scopeId: SyncScopeId,
        allowedScopeKinds: Set<String>,
        fallbackScopeKind: String,
        unifiedMessageStoreEnabled: Boolean,
        parentWatch: MessageSyncParentWatch?,
        historyLimited: Boolean,
        lastChangeReason: MessageSyncScopeChangeReason?,
        revision: Long,
        dbDispatcher: CoroutineDispatcher?,
    ): UnifiedScopeProjection {
        val block: suspend () -> UnifiedScopeProjection = {
            val resolvedKind =
                store.baselinedScopeKinds(partition, scopeId)
                    .firstOrNull { it in allowedScopeKinds }
                    ?: fallbackScopeKind
            val effectiveScope =
                SyncScopeKey(
                    partition = partition,
                    scopeId = scopeId,
                    scopeKind = resolvedKind,
                )

            val restored =
                try {
                    store.restore(effectiveScope)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: CanonicalMessageV2ScopePoisoned) {
                    RestoredCanonicalMessageV2Scope(envelopes = emptyList(), cursor = null)
                }

            val rawSegments =
                try {
                    store.readSegments(effectiveScope)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: CanonicalMessageV2ScopePoisoned) {
                    emptyList()
                }
            val syncSegments =
                rawSegments
                    .map { segment ->
                        SyncMessageSegment(
                            lowSeq = segment.lowSeq,
                            highSeq = segment.highSeq,
                            reachesOldest = segment.reachesOldest,
                            headAtVerify = segment.headAtVerify,
                        )
                    }
                    .sortedBy { it.lowSeq }

            val previews =
                if (unifiedMessageStoreEnabled) {
                    store.readPreviews(effectiveScope)
                } else {
                    emptyList()
                }

            val hiddenForMeIds = store.readHiddenForMeMessageIds(effectiveScope)

            val knownReplyCount =
                if (unifiedMessageStoreEnabled) {
                    store.readKnownReplyCount(effectiveScope)
                        ?: previewKnownReplyCountFallback?.invoke(effectiveScope)
                } else {
                    null
                }

            var parentCanonicalFact: CanonicalMessageV2SingleFact? = null
            var parentPreview: ScopedMessagePreviewCandidate? = null
            var parentHiddenForMe = false
            if (parentWatch != null) {
                parentHiddenForMe = store.isMessageHiddenForMeInPartition(partition, parentWatch.parentMessageId)
                val locations = store.locateFact(partition, parentWatch.parentMessageId)
                if (locations.isNotEmpty()) {
                    val preferredLocation =
                        locations.firstOrNull { it.scopeId == parentWatch.parentChannelId }
                            ?: locations.first()
                    val parentScope =
                        SyncScopeKey(
                            partition = partition,
                            scopeId = preferredLocation.scopeId,
                            scopeKind = preferredLocation.scopeKind,
                        )
                    parentCanonicalFact = store.readFactById(parentScope, parentWatch.parentMessageId)
                }
                if (parentCanonicalFact == null && unifiedMessageStoreEnabled) {
                    val previewHits = store.readPreviewById(partition, parentWatch.parentMessageId)
                    parentPreview =
                        previewHits.firstOrNull { it.scopeId == parentWatch.parentChannelId }
                            ?: previewHits.firstOrNull()
                }
            }

            val summary =
                deriveScopeCoverageSummary(
                    segments = syncSegments,
                    localCanonicalCount = restored.envelopes.size,
                    localPreviewCount = previews.size,
                    knownReplyCount = knownReplyCount,
                    historyLimited = historyLimited,
                )

            UnifiedScopeProjection(
                scope = effectiveScope,
                canonicalEnvelopes = restored.envelopes,
                unknownFieldsByFactId = restored.unknownFieldsByFactId,
                previews = previews,
                segments = syncSegments,
                hiddenForMeMessageIds = hiddenForMeIds,
                knownReplyCount = knownReplyCount,
                coverageSummary = summary,
                parentCanonicalFact = parentCanonicalFact,
                parentPreview = parentPreview,
                parentHiddenForMe = parentHiddenForMe,
                evicted = false,
                lastChangeReason = lastChangeReason,
                revision = revision,
            )
        }
        return if (dbDispatcher != null) {
            withContext(dbDispatcher) { block() }
        } else {
            block()
        }
    }
}
