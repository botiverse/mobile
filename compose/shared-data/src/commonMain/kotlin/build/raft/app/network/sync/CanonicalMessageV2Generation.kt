package build.raft.app.network.sync

import build.raft.app.RaftCoreInternalApi

import build.raft.app.canonical.message.MessageAggregateField
import build.raft.app.data.MESSAGE_CARD_KIND
import build.raft.app.data.RaftImageCacheHooks
import build.raft.app.data.RaftSqlDatabase
import build.raft.app.data.RaftStoreThreading
import build.raft.app.data.runCatchingPreservingCancellation
import build.raft.app.shared.data.local.MessageEntity
import build.raft.app.shared.data.local.MessagePreviewEntity
import build.raft.app.shared.data.local.SelectCanonicalFactInScope
import build.raft.app.shared.data.local.SyncCursorEntity
import build.raft.messagesync.core.MessageVersionMergeDecision
import build.raft.messagesync.core.isRegressingActionCardState
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

sealed interface CanonicalMessageV2IncrementalDecision {
    data object Apply : CanonicalMessageV2IncrementalDecision
    data class Hold(
        val diagnostic: String = CANONICAL_MESSAGE_V2_BASELINE_REQUIRED,
        val requestRebaseline: Boolean,
    ) : CanonicalMessageV2IncrementalDecision
}

/** Per-scope V2 generation gate. V1 state is neither consulted nor accepted as a baseline. */
class CanonicalMessageV2BaselineCoordinator {
    private data class ScopeState(
        val baselined: Boolean = false,
        val rebaselineInFlight: Boolean = false,
    )

    private val states = mutableMapOf<SyncScopeKey, ScopeState>()
    private val lock = SynchronizedObject()

    fun onIncremental(scope: SyncScopeKey): CanonicalMessageV2IncrementalDecision = synchronized(lock) {
        requireV2Scope(scope)
        val state = states[scope] ?: ScopeState()
        if (state.baselined) return@synchronized CanonicalMessageV2IncrementalDecision.Apply
        states[scope] = state.copy(rebaselineInFlight = true)
        CanonicalMessageV2IncrementalDecision.Hold(requestRebaseline = !state.rebaselineInFlight)
    }

    fun onSnapshotCommitted(scope: SyncScopeKey): Unit = synchronized(lock) {
        requireV2Scope(scope)
        states[scope] = ScopeState(baselined = true, rebaselineInFlight = false)
        Unit
    }

    fun onRebaselineFailed(scope: SyncScopeKey): Unit = synchronized(lock) {
        requireV2Scope(scope)
        states[scope] = ScopeState(baselined = false, rebaselineInFlight = false)
        Unit
    }

    fun invalidate(scope: SyncScopeKey): Unit = synchronized(lock) {
        requireV2Scope(scope)
        states.remove(scope)
        Unit
    }

    fun invalidate(partition: DurablePartitionKey): Unit = synchronized(lock) {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        states.keys.removeAll { it.partition == partition }
        Unit
    }

    fun isBaselined(scope: SyncScopeKey): Boolean = synchronized(lock) {
        states[scope]?.baselined == true
    }
}

data class CanonicalMessageV2SnapshotFrame(
    val scope: SyncScopeKey,
    val envelopes: List<CanonicalMessageEnvelopeV2>,
    val cursor: PersistedCursor,
)

data class CanonicalMessageV2IncrementalFrame(
    val scope: SyncScopeKey,
    val envelopes: List<CanonicalMessageEnvelopeV2>,
    val cursor: PersistedCursor,
    /**
     * Task #168: a realtime `New` only adds a fact that is not stored yet. A stored fact may already be
     * newer (edited / reacted, from a snapshot or a later frame), so a late `New` never overwrites it.
     */
    val insertOnly: Boolean = false,
    /**
     * Task #168: a realtime write keeps the scope's stored `updatedAtMs`, so retention ranks scopes by the last
     * USER-driven write (enter / paging / catch-up): a busy channel nobody opens never pushes out a quiet
     * channel the user reads. A scope without a stored cursor gets `now` as before.
     */
    val preserveUpdatedAt: Boolean = false,
    /**
     * Task #14a: per fact id, the aggregates this frame does not know (a subset of
     * [CANONICAL_MESSAGE_V2_ALLOWED_UNKNOWN_FRAME_AGGREGATES]; absent = all known). The envelope holds neutral
     * placeholders for them. The store merges so that a known value is never replaced by an unknown one.
     */
    val unknownFieldsByFactId: Map<String, Set<MessageAggregateField>> = emptyMap(),
)

data class RestoredCanonicalMessageV2Scope(
    val envelopes: List<CanonicalMessageEnvelopeV2>,
    val cursor: PersistedCursor?,
    /** Task #14a: the partial facts' unknown aggregates (the stored marker); absent id = every aggregate known. */
    val unknownFieldsByFactId: Map<String, Set<MessageAggregateField>> = emptyMap(),
)

/**
 * Message storage design 2026-10-27 (Phase 2d): one bounded fact page returned by
 * [CanonicalMessageV2Store.readFactsBefore] or [CanonicalMessageV2Store.readFactsAfter], in ascending
 * `(seq, id)` order. [hasMoreStored] reports whether at least one additional stored fact exists in the
 * queried direction beyond this page.
 */
data class CanonicalMessageV2BoundedFactsPage(
    val envelopes: List<CanonicalMessageEnvelopeV2>,
    val hasMoreStored: Boolean,
    val unknownFieldsByFactId: Map<String, Set<MessageAggregateField>> = emptyMap(),
)

/** Phase 2d: location of a stored fact inside a partition ([CanonicalMessageV2Store.locateFact]). */
data class CanonicalMessageV2FactLocation(
    val scopeKind: String,
    val scopeId: SyncScopeId,
    val seq: Long,
)

/**
 * Unified Message Sync Engine Phase 1b: a single decoded canonical fact looked up directly by ID
 * via [CanonicalMessageV2Store.readFactById] (used for cross-scope reply parent resolution).
 */
@RaftCoreInternalApi data class CanonicalMessageV2SingleFact(
    val scope: SyncScopeKey,
    val envelope: CanonicalMessageEnvelopeV2,
    val unknownFields: Set<MessageAggregateField> = emptySet(),
)

interface CanonicalMessageV2Store {
    suspend fun applySnapshot(frame: CanonicalMessageV2SnapshotFrame): CanonicalMessageV2StoreWriteResult
    suspend fun applyIncremental(frame: CanonicalMessageV2IncrementalFrame): CanonicalMessageV2StoreWriteResult
    suspend fun restore(scope: SyncScopeKey): RestoredCanonicalMessageV2Scope
    suspend fun clearScope(scope: SyncScopeKey): Set<SyncScopeKey>
    suspend fun clearPartition(partition: DurablePartitionKey)
    suspend fun knownPartitions(): List<DurablePartitionKey> = emptyList()

    /**
     * Scope kinds that hold a committed baseline cursor for `scopeId` inside `partition`, in
     * deterministic order. The thread screen enters by channel id alone and needs this to name the
     * [SyncScopeKey] it may restore. Empty means "no baseline", never "unknown".
     */
    suspend fun baselinedScopeKinds(partition: DurablePartitionKey, scopeId: SyncScopeId): List<String> = emptyList()

    /**
     * The committed cursor of [scope] alone, without decoding its facts (task #168 step 3: a reply
     * thread page needs its stored parent before it can be converted). `null` = no baseline.
     */
    suspend fun readCursor(scope: SyncScopeKey): PersistedCursor? = restore(scope).cursor

    /** Task #168: whether fact [factId] is stored in [scope], without decoding the scope's facts. */
    suspend fun containsFact(scope: SyncScopeKey, factId: String): Boolean =
        restore(scope).envelopes.any { it.fact.id == factId }

    /**
     * Message storage design 2026-10-27 §4.1 (Phase 1, no production caller yet): store [envelopes] and union
     * [coverage] into the scope's segments, in ONE transaction:
     * 1. upsert every fact with the existing merge rules (known beats unknown, one-way retraction and
     *    action-card keys, [insertOnly] for a realtime `New`), except a fact rewritten after the request
     *    started (stored `localRev` > [revAtRequest]: it is newer and stays). Written facts get the scope's
     *    next revision. A stored fact the page does not carry is NEVER deleted (the server has no message
     *    delete; a plan history cutoff is a display concern);
     * 2. union [coverage] (`null` = loose facts only) into the normalized segments;
     * 3. segment-aware retention (scope, then partition);
     * 4. the header: created when missing ([threadParent] names a reply thread's parent), its window
     *    columns mirror the head segment, and [userDriven] moves `lastUserAccessAtMs`.
     * [revAtRequest] is [maxLocalRev] read before the request was sent.
     */
    suspend fun applyCoverage(
        scope: SyncScopeKey,
        envelopes: List<CanonicalMessageEnvelopeV2>,
        coverage: CanonicalMessageV2Coverage?,
        revAtRequest: Long,
        userDriven: Boolean,
        threadParent: CanonicalMessageV2ThreadParent? = null,
        insertOnly: Boolean = false,
        unknownFieldsByFactId: Map<String, Set<MessageAggregateField>> = emptyMap(),
        /**
         * Phase 3a: `false` skips step 3's PARTITION retention (scope retention still runs). A realtime loose
         * writer runs it only every few writes, so one frame never scans the whole partition.
         */
        runPartitionRetention: Boolean = true,
        /**
         * Phase 2b: seqs inside [coverage] this write proves are NOT stored (page rows that could not be
         * converted): the claim is split around them ([CanonicalMessageV2Coverage.excluding]).
         */
        excludedSeqs: Set<Long> = emptySet(),
    ): CanonicalMessageV2StoreWriteResult = throw UnsupportedOperationException("applyCoverage")

    /** The scope's stored segments, normalized, by lowSeq. */
    suspend fun readSegments(scope: SyncScopeKey): List<CanonicalMessageV2Segment> = emptyList()

    /**
     * Design I7 (a `sync:resume` horizonReset: late messages were dropped): every segment of [partition] stops
     * claiming it reached the server head (`headAtVerify`), and every header's `hasLoadedNewest` mirror with it.
     * Ranges and facts stay. One transaction.
     */
    suspend fun clearHeadVerification(partition: DurablePartitionKey) {}

    /**
     * The current fact write revision of [partition] (0 = none yet). It only grows: no prune and
     * no clear — scope or whole partition (server-access loss, revoke) — lowers or resets it. Read it before a
     * request and pass it as revAtRequest.
     */
    suspend fun maxLocalRev(partition: DurablePartitionKey): Long = 0L

    /**
     * Phase 2d: bounded read of the newest [limit] stored facts of [scope] strictly below [beforeSeq],
     * returned in ascending `(seq, id)` order. Never scans the whole scope in SQLite.
     */
    suspend fun readFactsBefore(
        scope: SyncScopeKey,
        beforeSeq: Long,
        limit: Int,
    ): CanonicalMessageV2BoundedFactsPage {
        require(limit > 0) { "limit must be positive" }
        val restored = restore(scope)
        val older = restored.envelopes
            .filter { it.fact.seq < beforeSeq }
            .sortedWith(compareBy<CanonicalMessageEnvelopeV2> { it.fact.seq }.thenBy { it.fact.id })
        val page = older.takeLast(limit)
        val pageIds = page.mapTo(HashSet()) { it.fact.id }
        return CanonicalMessageV2BoundedFactsPage(
            envelopes = page,
            hasMoreStored = older.size > page.size,
            unknownFieldsByFactId = restored.unknownFieldsByFactId.filterKeys { it in pageIds },
        )
    }

    /**
     * Phase 2d: bounded read of the oldest [limit] stored facts of [scope] strictly above [afterSeq],
     * returned in ascending `(seq, id)` order. Never scans the whole scope in SQLite.
     */
    suspend fun readFactsAfter(
        scope: SyncScopeKey,
        afterSeq: Long,
        limit: Int,
    ): CanonicalMessageV2BoundedFactsPage {
        require(limit > 0) { "limit must be positive" }
        val restored = restore(scope)
        val newer = restored.envelopes
            .filter { it.fact.seq > afterSeq }
            .sortedWith(compareBy<CanonicalMessageEnvelopeV2> { it.fact.seq }.thenBy { it.fact.id })
        val page = newer.take(limit)
        val pageIds = page.mapTo(HashSet()) { it.fact.id }
        return CanonicalMessageV2BoundedFactsPage(
            envelopes = page,
            hasMoreStored = newer.size > page.size,
            unknownFieldsByFactId = restored.unknownFieldsByFactId.filterKeys { it in pageIds },
        )
    }

    /**
     * Phase 2d: non-decoding existence check for any stored fact of [scope] strictly below [beforeSeq].
     * Avoids decoding out-of-window payloads so unrelated poisoned rows never fail closed a boundary probe.
     */
    suspend fun hasFactBefore(
        scope: SyncScopeKey,
        beforeSeq: Long,
    ): Boolean = restore(scope).envelopes.any { it.fact.seq < beforeSeq }

    /**
     * Phase 2d: non-decoding existence check for any stored fact of [scope] strictly above [afterSeq].
     * Avoids decoding out-of-window payloads so unrelated poisoned rows never fail closed a boundary probe.
     */
    suspend fun hasFactAfter(
        scope: SyncScopeKey,
        afterSeq: Long,
    ): Boolean = restore(scope).envelopes.any { it.fact.seq > afterSeq }

    /**
     * Phase 2d: non-decoding probe for the highest stored fact seq of [scope] strictly below [beforeSeq],
     * or `null` when none exists. Avoids decoding out-of-window or skipped-segment payloads.
     */
    suspend fun highestFactSeqBefore(
        scope: SyncScopeKey,
        beforeSeq: Long,
    ): Long? = restore(scope).envelopes
        .asSequence()
        .map { it.fact.seq }
        .filter { it < beforeSeq }
        .maxOrNull()

    /**
     * Phase 2d: non-decoding probe for the lowest stored fact seq of [scope] strictly above [afterSeq],
     * or `null` when none exists. Avoids decoding out-of-window or skipped-segment payloads.
     */
    suspend fun lowestFactSeqAfter(
        scope: SyncScopeKey,
        afterSeq: Long,
    ): Long? = restore(scope).envelopes
        .asSequence()
        .map { it.fact.seq }
        .filter { it > afterSeq }
        .minOrNull()

    /**
     * Phase 2d: locate every stored copy of [factId] inside [partition] without scanning scopes.
     * Used by anchored opens (`anchor = MessageId`) to read around a cached island directly.
     */
    suspend fun locateFact(
        partition: DurablePartitionKey,
        factId: String,
    ): List<CanonicalMessageV2FactLocation> = emptyList()

    /**
     * Unified Message Sync Engine Phase 1b: read a single stored canonical fact by primary key
     * inside [scope] without scanning the full scope. Returns null when absent or undecodable.
     */
    suspend fun readFactById(
        scope: SyncScopeKey,
        factId: String,
    ): CanonicalMessageV2SingleFact? = null

    /**
     * Phase 2d (design §5): move [scope]'s `lastUserAccessAtMs` (and `updatedAtMs`) when read.
     * Best-effort: a scope without a header row is a no-op.
     */
    suspend fun touchUserAccess(scope: SyncScopeKey) {}

    /**
     * Unified Message Sync Engine Phase 1a: upsert isolated preview stubs into `messagePreviewEntity`
     * using [evaluateVersionFirstMerge]. NEVER writes into canonical-only `messageEntity` and NEVER
     * sets `messageSegmentEntity.reachesOldest`.
     */
    suspend fun upsertPreviews(
        scope: SyncScopeKey,
        previews: List<MessagePreviewRecord>,
        knownReplyCount: Int? = null,
    ): CanonicalMessageV2PreviewWriteResult = CanonicalMessageV2PreviewWriteResult()

    /** Reads isolated preview stubs for [scope]. Callers MUST gate reads behind `mobile_unified_message_store_v0`. */
    suspend fun readPreviews(scope: SyncScopeKey): List<MessagePreviewRecord> = emptyList()

    /** Looks up isolated preview stubs for [messageId] across [partition]. */
    suspend fun readPreviewById(
        partition: DurablePartitionKey,
        messageId: String,
    ): List<ScopedMessagePreviewCandidate> = emptyList()

    /** Reads the nullable soft `knownReplyCount` hint on `syncCursorEntity` for [scope]. */
    suspend fun readKnownReplyCount(scope: SyncScopeKey): Int? = null

    /**
     * Long-offline full-resync access reconciliation (RFC v2 §1.2): diffs stored top-level channel/DM
     * scopes (and orphaned thread scopes) in [partition] against [authoritativeVisibleScopeIds] and
     * cascade-evicts every absent scope and its dependent replies in a single transaction.
     */
    suspend fun reconcileServerVisibleScopes(
        partition: DurablePartitionKey,
        authoritativeVisibleScopeIds: Set<SyncScopeId>,
    ): Set<SyncScopeKey> = emptySet()

    /**
     * Joint Channel §7.1: when a reply thread resolves to its materialized `localThreadChannelId`
     * ([newThreadScopeId]) on this server, delete any stale preview rows stored under an older
     * canonical fallback `threadId` ([oldThreadScopeId]) in a single SQLite transaction so no
     * orphan previews remain.
     */
    suspend fun clearStaleThreadPreviewsOnMaterializedId(
        partition: DurablePartitionKey,
        oldThreadScopeId: SyncScopeId,
        newThreadScopeId: SyncScopeId,
    ): Int = 0

    /**
     * Unified Message Sync Engine Phase 2a: in-process reactive invalidation bus emitted on every
     * canonical write, preview write, viewer-overlay write, scope eviction, or partition clear.
     */
    val scopeInvalidationBus: MessageSyncScopeInvalidationBus?
        get() = null

    /**
     * Unified Message Sync Engine Phase 2a (RFC v9 §1.2): records a one-way viewer-private
     * `hiddenForMe` overlay for [messageId] inside [scope] in `messageViewerOverlayEntity`.
     * Returns true when newly inserted, false if already hidden or blank.
     */
    suspend fun recordHiddenForMeOverlay(
        scope: SyncScopeKey,
        messageId: String,
    ): Boolean = false

    /** Reads all `hiddenForMe` message IDs persisted in `messageViewerOverlayEntity` for [scope]. */
    suspend fun readHiddenForMeMessageIds(scope: SyncScopeKey): Set<String> = emptySet()

    /** Checks whether [messageId] carries a viewer-private `hiddenForMe` overlay anywhere in [partition]. */
    suspend fun isMessageHiddenForMeInPartition(
        partition: DurablePartitionKey,
        messageId: String,
    ): Boolean = false
}

/** Outcome of writing preview stubs into isolated `messagePreviewEntity`. */
@RaftCoreInternalApi data class CanonicalMessageV2PreviewWriteResult(
    val writtenIds: Set<String> = emptySet(),
    val hydrationNeededIds: Set<String> = emptySet(),
    val evictedScopes: Set<SyncScopeKey> = emptySet(),
)

/** Engine-level result for provenance-fenced preview writes. */
@RaftCoreInternalApi sealed interface CanonicalMessageV2PreviewCommitResult {
    data class Committed(val write: CanonicalMessageV2PreviewWriteResult) : CanonicalMessageV2PreviewCommitResult
    data object PartitionRevoked : CanonicalMessageV2PreviewCommitResult
}

/** The parent a reply-thread scope's header names (its cursor's parent columns). */
data class CanonicalMessageV2ThreadParent(
    val parentScopeKind: String,
    val parentScopeId: String,
    val rootMessageId: String,
)

data class CanonicalMessageV2StoreWriteResult(
    val evictedScopes: Set<SyncScopeKey> = emptySet(),
    /**
     * Task #168: the cursor the store actually committed, when it differs from the frame's (the per-scope
     * cap pruned the oldest end, so the oldest edge moved and `hasLoadedOldest` was cleared). `null` = the
     * frame's cursor was committed unchanged.
     */
    val committedCursor: PersistedCursor? = null,
)

fun interface CanonicalMessageV2SnapshotCommitObserver {
    fun onSnapshotCommitted(scope: SyncScopeKey)
}

sealed interface CanonicalMessageV2CommitResult {
    data object Committed : CanonicalMessageV2CommitResult
    data object PartitionRevoked : CanonicalMessageV2CommitResult
    data object ScopeEvicted : CanonicalMessageV2CommitResult
    data class BaselineRequired(val requestRebaseline: Boolean) : CanonicalMessageV2CommitResult
}

/**
 * Phase 2b: [CanonicalMessageV2GenerationEngine.applyCoverageReportingBaseline]'s answer. [baselineAdmitted] = the write
 * committed AND was admitted as the scope's realtime baseline: it asked to be one and its head claim was not voided by
 * a horizonReset since its head epoch was read. A page writer hands the canary its baseline only then.
 */
data class CanonicalMessageV2CoverageCommit(
    val result: CanonicalMessageV2CommitResult,
    val baselineAdmitted: Boolean,
)

/** Integrates the baseline gate with the disjoint V2 store while remaining unbound to production routing. */
class CanonicalMessageV2GenerationEngine(
    private val coordinator: CanonicalMessageV2BaselineCoordinator,
    private val store: CanonicalMessageV2Store,
    private val snapshotCommitObserver: CanonicalMessageV2SnapshotCommitObserver,
) {
    private data class MutexEntry(
        val mutex: Mutex = Mutex(),
        var users: Int = 0,
    )

    private val writerRegistryMutex = Mutex()
    private val writerMutexByScope = mutableMapOf<SyncScopeKey, MutexEntry>()
    private val partitionRegistryMutex = Mutex()
    private val partitionMutexByKey = mutableMapOf<DurablePartitionKey, MutexEntry>()
    private val partitionGenerationByKey = mutableMapOf<DurablePartitionKey, Long>()
    private val stateLock = SynchronizedObject()
    private val cursorByScope = mutableMapOf<SyncScopeKey, PersistedCursor>()
    /**
     * Phase 1b: soft `knownReplyCount` hints observed via [upsertPreviews] for scopes that may not
     * yet have a committed `syncCursorEntity` baseline row (cleared on scope/partition eviction or
     * when cleared for the principal). Never mutates `messageSegmentEntity.reachesOldest`.
     */
    private val previewKnownReplyCountByScope = mutableMapOf<SyncScopeKey, Int>()
    /**
     * Task #14b: per-scope commit generation, bumped (under [stateLock]) by every store write of the scope —
     * snapshot, incremental (enter, paging, gap catch-up, realtime, prewarm) and scope clear. Monotonic for
     * the life of the process; never reset. A writer whose page was fetched before a commit it did not see
     * compares it to refuse a stale page (see [scopeCommitGeneration]).
     */
    private val commitGenerationByScope = mutableMapOf<SyncScopeKey, Long>()

    /**
     * Phase 3b (design I7), guarded by [stateLock]: bumped by every [clearHeadVerification] of the partition. A page
     * writer reads [partitionHeadEpoch] before it requests its page and passes it with the write: a page fetched
     * before a horizonReset still stores its facts and range, but never claims the server head again.
     */
    private val headEpochByPartition = mutableMapOf<DurablePartitionKey, Long>()
    private val partitionRevocationObservers = mutableListOf<suspend (DurablePartitionKey) -> Unit>()
    private val scopeInvalidationObservers = mutableListOf<suspend (Set<SyncScopeKey>) -> Unit>()

    /**
     * Unified Message Sync Engine Phase 2a: reactive invalidation bus shared with [store] when
     * supported (or owned by this engine for test fakes).
     */
    @RaftCoreInternalApi val scopeInvalidationBus: MessageSyncScopeInvalidationBus =
        store.scopeInvalidationBus ?: MessageSyncScopeInvalidationBus()

    @RaftCoreInternalApi fun createScopeObserver(
        defaultDbDispatcher: CoroutineDispatcher? = null,
    ): MessageSyncScopeObserver =
        MessageSyncScopeObserver(
            store = store,
            invalidationBus = scopeInvalidationBus,
            previewKnownReplyCountFallback = ::cachedPreviewKnownReplyCount,
            defaultDbDispatcher = defaultDbDispatcher,
        )

    suspend fun <T> withScopeWriter(scope: SyncScopeKey, block: suspend () -> T): T {
        requireV2Scope(scope)
        val entry = writerRegistryMutex.withLock {
            writerMutexByScope.getOrPut(scope) { MutexEntry() }.also { it.users += 1 }
        }
        return try {
            entry.mutex.withLock { block() }
        } finally {
            // A cancelled writer must still release its entry, or the scope's registry leaks a user.
            withContext(NonCancellable) {
                writerRegistryMutex.withLock {
                    entry.users -= 1
                    if (entry.users == 0 && writerMutexByScope[scope] === entry) {
                        writerMutexByScope.remove(scope)
                    }
                }
            }
        }
    }

    fun addPartitionRevocationObserver(observer: suspend (DurablePartitionKey) -> Unit) {
        synchronized(stateLock) { partitionRevocationObservers.add(observer) }
    }

    fun addScopeInvalidationObserver(observer: suspend (Set<SyncScopeKey>) -> Unit) {
        synchronized(stateLock) { scopeInvalidationObservers.add(observer) }
    }

    suspend fun partitionGeneration(partition: DurablePartitionKey): Long =
        partitionRegistryMutex.withLock { partitionGenerationByKey[partition] ?: 0L }

    fun currentCursor(scope: SyncScopeKey): PersistedCursor? =
        synchronized(stateLock) { cursorByScope[scope] }

    /**
     * Task #14b: the [scope]'s commit generation (0 before its first write in this process). Read it before
     * fetching a page and compare under the scope writer: a different value means some write landed on the
     * scope after the fetch started, so the page may be older than what is on disk.
     */
    fun scopeCommitGeneration(scope: SyncScopeKey): Long =
        synchronized(stateLock) { commitGenerationByScope[scope] ?: 0L }

    private fun bumpScopeCommitGeneration(scope: SyncScopeKey) {
        synchronized(stateLock) { commitGenerationByScope[scope] = (commitGenerationByScope[scope] ?: 0L) + 1L }
    }

    suspend fun applySnapshot(
        frame: CanonicalMessageV2SnapshotFrame,
        expectedPartitionGeneration: Long? = null,
        /** [partitionHeadEpoch] read before the page was requested (`null` = not a page writer). */
        expectedHeadEpoch: Long? = null,
    ): CanonicalMessageV2CommitResult = withPartitionMutation(frame.scope.partition) {
        if (!isCurrentGeneration(frame.scope.partition, expectedPartitionGeneration)) {
            return@withPartitionMutation CanonicalMessageV2CommitResult.PartitionRevoked
        }
        val admitted = if (headClaimIsStale(frame.scope.partition, expectedHeadEpoch)) {
            frame.copy(cursor = frame.cursor.copy(hasLoadedNewest = false))
        } else {
            frame
        }
        val write = store.applySnapshot(admitted)
        bumpScopeCommitGeneration(admitted.scope)
        invalidateEvictedScopes(write.evictedScopes)
        if (admitted.scope in write.evictedScopes) {
            return@withPartitionMutation CanonicalMessageV2CommitResult.ScopeEvicted
        }
        coordinator.onSnapshotCommitted(admitted.scope)
        synchronized(stateLock) { cursorByScope[admitted.scope] = write.committedCursor ?: admitted.cursor }
        snapshotCommitObserver.onSnapshotCommitted(admitted.scope)
        CanonicalMessageV2CommitResult.Committed
    }

    suspend fun applyIncremental(
        frame: CanonicalMessageV2IncrementalFrame,
        expectedPartitionGeneration: Long? = null,
        /** [partitionHeadEpoch] read before the page was requested (`null` = not a page writer). */
        expectedHeadEpoch: Long? = null,
    ): CanonicalMessageV2CommitResult = withPartitionMutation(frame.scope.partition) {
        if (!isCurrentGeneration(frame.scope.partition, expectedPartitionGeneration)) {
            return@withPartitionMutation CanonicalMessageV2CommitResult.PartitionRevoked
        }
        val admitted = if (headClaimIsStale(frame.scope.partition, expectedHeadEpoch)) {
            frame.copy(cursor = frame.cursor.copy(hasLoadedNewest = false))
        } else {
            frame
        }
        when (val decision = coordinator.onIncremental(admitted.scope)) {
            CanonicalMessageV2IncrementalDecision.Apply -> {
                val write = store.applyIncremental(admitted)
                bumpScopeCommitGeneration(admitted.scope)
                invalidateEvictedScopes(write.evictedScopes)
                if (admitted.scope in write.evictedScopes) {
                    return@withPartitionMutation CanonicalMessageV2CommitResult.ScopeEvicted
                }
                synchronized(stateLock) { cursorByScope[admitted.scope] = write.committedCursor ?: admitted.cursor }
                CanonicalMessageV2CommitResult.Committed
            }
            is CanonicalMessageV2IncrementalDecision.Hold ->
                CanonicalMessageV2CommitResult.BaselineRequired(decision.requestRebaseline)
        }
    }

    /**
     * [CanonicalMessageV2Store.applyCoverage] as a partition mutation, like every other write: refused
     * ([CanonicalMessageV2CommitResult.PartitionRevoked]) when the partition was cleared since the writer read
     * [expectedPartitionGeneration] (required: a coverage writer always fences against a partition clear);
     * bumps the scope's commit generation and invalidates evicted scopes. With [establishesBaseline] a
     * committed write is the scope's realtime baseline exactly like [applySnapshot] (the latest page of an
     * enter / catch-up): the coordinator marks the scope baselined and the snapshot observer is told. Without
     * it the scope's baseline state is untouched (a loose or older write never makes realtime writable).
     */
    suspend fun applyCoverage(
        scope: SyncScopeKey,
        envelopes: List<CanonicalMessageEnvelopeV2>,
        coverage: CanonicalMessageV2Coverage?,
        revAtRequest: Long,
        userDriven: Boolean,
        expectedPartitionGeneration: Long,
        threadParent: CanonicalMessageV2ThreadParent? = null,
        insertOnly: Boolean = false,
        unknownFieldsByFactId: Map<String, Set<MessageAggregateField>> = emptyMap(),
        /** Phase 3a: see [CanonicalMessageV2Store.applyCoverage]. */
        runPartitionRetention: Boolean = true,
        /**
         * Phase 3a: `false` for a realtime loose fact. It only adds or refreshes facts and claims nothing, so it
         * never makes a page fetched before it stale ([scopeCommitGeneration] stays).
         */
        countsAsScopeCommit: Boolean = true,
        establishesBaseline: Boolean = false,
        /**
         * Phase 3b: [partitionHeadEpoch] read before the page was requested (`null` = not a page writer). A
         * horizonReset since then voids the page's head claim and with it its baseline: facts and range still land.
         */
        expectedHeadEpoch: Long? = null,
        /** Phase 2b: see [CanonicalMessageV2Store.applyCoverage]. */
        excludedSeqs: Set<Long> = emptySet(),
    ): CanonicalMessageV2CommitResult =
        applyCoverageReportingBaseline(
            scope = scope,
            envelopes = envelopes,
            coverage = coverage,
            revAtRequest = revAtRequest,
            userDriven = userDriven,
            expectedPartitionGeneration = expectedPartitionGeneration,
            threadParent = threadParent,
            insertOnly = insertOnly,
            unknownFieldsByFactId = unknownFieldsByFactId,
            runPartitionRetention = runPartitionRetention,
            countsAsScopeCommit = countsAsScopeCommit,
            establishesBaseline = establishesBaseline,
            expectedHeadEpoch = expectedHeadEpoch,
            excludedSeqs = excludedSeqs,
        ).result

    /**
     * Phase 2b: [applyCoverage] (same parameters), also telling whether the write was admitted as the scope's realtime baseline
     * ([CanonicalMessageV2CoverageCommit.baselineAdmitted]). A page writer holding a canary baseline commits it only
     * then: a head claim voided by a horizonReset ([expectedHeadEpoch] stale) stores the page's facts and range, but
     * is no baseline.
     */
    suspend fun applyCoverageReportingBaseline(
        scope: SyncScopeKey,
        envelopes: List<CanonicalMessageEnvelopeV2>,
        coverage: CanonicalMessageV2Coverage?,
        revAtRequest: Long,
        userDriven: Boolean,
        expectedPartitionGeneration: Long,
        threadParent: CanonicalMessageV2ThreadParent? = null,
        insertOnly: Boolean = false,
        unknownFieldsByFactId: Map<String, Set<MessageAggregateField>> = emptyMap(),
        runPartitionRetention: Boolean = true,
        countsAsScopeCommit: Boolean = true,
        establishesBaseline: Boolean = false,
        expectedHeadEpoch: Long? = null,
        excludedSeqs: Set<Long> = emptySet(),
    ): CanonicalMessageV2CoverageCommit = withPartitionMutation(scope.partition) {
        requireV2Scope(scope)
        val headStale = headClaimIsStale(scope.partition, expectedHeadEpoch)
        val admittedCoverage = if (headStale) coverage?.copy(headAtVerify = false) else coverage
        val admittedBaseline = establishesBaseline && !headStale
        // Only a page proven to reach the scope's newest message can be the realtime baseline: anything else would
        // let realtime appends extend a claim over messages between the page and the head. A split claim
        // (excluded rows) keeps the head only when its top piece still reaches it.
        require(!admittedBaseline || admittedCoverage?.excluding(excludedSeqs)?.lastOrNull()?.headAtVerify == true) {
            "a realtime baseline needs a head coverage"
        }
        if (!isCurrentGeneration(scope.partition, expectedPartitionGeneration)) {
            return@withPartitionMutation CanonicalMessageV2CoverageCommit(
                CanonicalMessageV2CommitResult.PartitionRevoked,
                baselineAdmitted = false,
            )
        }
        val write = store.applyCoverage(
            scope, envelopes, admittedCoverage, revAtRequest, userDriven, threadParent, insertOnly, unknownFieldsByFactId,
            runPartitionRetention, excludedSeqs,
        )
        if (countsAsScopeCommit) bumpScopeCommitGeneration(scope)
        invalidateEvictedScopes(write.evictedScopes)
        if (scope in write.evictedScopes) {
            return@withPartitionMutation CanonicalMessageV2CoverageCommit(
                CanonicalMessageV2CommitResult.ScopeEvicted,
                baselineAdmitted = false,
            )
        }
        if (admittedBaseline) coordinator.onSnapshotCommitted(scope)
        write.committedCursor?.let { committed -> synchronized(stateLock) { cursorByScope[scope] = committed } }
        if (admittedBaseline) snapshotCommitObserver.onSnapshotCommitted(scope)
        CanonicalMessageV2CoverageCommit(CanonicalMessageV2CommitResult.Committed, baselineAdmitted = admittedBaseline)
    }

    /**
     * [CanonicalMessageV2Store.clearHeadVerification] as a partition mutation, refused
     * ([CanonicalMessageV2CommitResult.PartitionRevoked]) when the partition was cleared since the caller read
     * [expectedPartitionGeneration]. The in-memory cursors of the partition lose `hasLoadedNewest` too.
     */
    suspend fun clearHeadVerification(
        partition: DurablePartitionKey,
        expectedPartitionGeneration: Long?,
    ): CanonicalMessageV2CommitResult = withPartitionMutation(partition) {
        if (!isCurrentGeneration(partition, expectedPartitionGeneration)) {
            return@withPartitionMutation CanonicalMessageV2CommitResult.PartitionRevoked
        }
        // First: a page requested before this point may still commit after it; it must not claim the head again.
        synchronized(stateLock) { headEpochByPartition[partition] = (headEpochByPartition[partition] ?: 0L) + 1L }
        store.clearHeadVerification(partition)
        synchronized(stateLock) {
            cursorByScope.entries.filter { it.key.partition == partition }.forEach { entry ->
                entry.setValue(entry.value.copy(hasLoadedNewest = false))
            }
        }
        CanonicalMessageV2CommitResult.Committed
    }

    /** The partition's head epoch (0 until its first [clearHeadVerification] in this process). */
    fun partitionHeadEpoch(partition: DurablePartitionKey): Long =
        synchronized(stateLock) { headEpochByPartition[partition] ?: 0L }

    private fun headClaimIsStale(partition: DurablePartitionKey, expectedHeadEpoch: Long?): Boolean =
        expectedHeadEpoch != null && expectedHeadEpoch != partitionHeadEpoch(partition)

    /** Pass-through of [CanonicalMessageV2Store.maxLocalRev]: read it before a request (revAtRequest). */
    suspend fun storedLocalRev(partition: DurablePartitionKey): Long {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        return store.maxLocalRev(partition)
    }

    /** Pass-through of [CanonicalMessageV2Store.readSegments]; reads only, no coordinator effect. */
    suspend fun storedSegments(scope: SyncScopeKey): List<CanonicalMessageV2Segment> {
        requireV2Scope(scope)
        return store.readSegments(scope)
    }

    suspend fun restore(scope: SyncScopeKey): RestoredCanonicalMessageV2Scope =
        withPartitionMutation(scope.partition) {
            val restored = store.restore(scope)
            if (restored.cursor != null) {
                coordinator.onSnapshotCommitted(scope)
                synchronized(stateLock) { cursorByScope[scope] = restored.cursor }
                snapshotCommitObserver.onSnapshotCommitted(scope)
            } else {
                synchronized(stateLock) { cursorByScope.remove(scope) }
            }
            restored
        }

    fun rebaselineFailed(scope: SyncScopeKey) {
        coordinator.onRebaselineFailed(scope)
    }

    fun invalidate(scope: SyncScopeKey) {
        coordinator.invalidate(scope)
    }

    suspend fun clearScope(scope: SyncScopeKey) {
        withPartitionMutation(scope.partition) {
            val cleared = store.clearScope(scope)
            bumpScopeCommitGeneration(scope)
            invalidateEvictedScopes(cleared)
        }
    }

    suspend fun clearPartition(partition: DurablePartitionKey) {
        withPartitionMutation(partition) {
            partitionRegistryMutex.withLock {
                partitionGenerationByKey[partition] = (partitionGenerationByKey[partition] ?: 0L) + 1L
            }
            store.clearPartition(partition)
            coordinator.invalidate(partition)
            val observers = synchronized(stateLock) {
                cursorByScope.keys.removeAll { it.partition == partition }
                previewKnownReplyCountByScope.keys.removeAll { it.partition == partition }
                partitionRevocationObservers.toList()
            }
            observers.forEach { observer -> observer(partition) }
        }
    }

    /**
     * Unified Message Sync Engine Phase 1b (§6.3 Guardrails 1 & 2): clears every SQLite cache
     * partition belonging to `(environmentId, principalId)` across all servers (including
     * `messageEntity`, `messagePreviewEntity`, `messageSegmentEntity`, `syncCursorEntity`, and
     * `messageViewerOverlayEntity`), bumping every partition generation so in-flight responses for
     * the cleared account cannot repopulate it. NEVER touches other accounts or MMKV `slockPendingOutbox`.
     */
    @RaftCoreInternalApi suspend fun clearPrincipalPartitions(
        environmentId: String,
        principalId: String,
        extraServerIds: Collection<String> = emptyList(),
    ): Int {
        val cleanEnv = environmentId.trim()
        val cleanPrincipal = principalId.trim()
        if (cleanEnv.isEmpty() || cleanPrincipal.isEmpty()) return 0
        val matchingPartitions = LinkedHashSet<DurablePartitionKey>()
        store.knownPartitions()
            .filter { it.environmentId == cleanEnv && it.principalId == cleanPrincipal && it.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID }
            .forEach { matchingPartitions += it }
        synchronized(stateLock) {
            cursorByScope.keys
                .asSequence()
                .map { it.partition }
                .filter { it.environmentId == cleanEnv && it.principalId == cleanPrincipal }
                .forEach { matchingPartitions += it }
            previewKnownReplyCountByScope.keys
                .asSequence()
                .map { it.partition }
                .filter { it.environmentId == cleanEnv && it.principalId == cleanPrincipal }
                .forEach { matchingPartitions += it }
        }
        extraServerIds
            .asSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .forEach { serverId ->
                matchingPartitions += DurablePartitionKey(
                    environmentId = cleanEnv,
                    serverId = serverId,
                    principalId = cleanPrincipal,
                    consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
                )
            }
        matchingPartitions.forEach { partition -> clearPartition(partition) }
        return matchingPartitions.size
    }

    /**
     * Unified Message Sync Engine Phase 1b (§6.3 Guardrail 1): bumps partition generations and
     * clears in-memory state for `(environmentId, principalId)` on sign-out WITHOUT deleting
     * on-disk SQLite rows, guaranteeing zero post-logout writes to that account's partition.
     */
    @RaftCoreInternalApi suspend fun fencePrincipalPartitionsOnSignOut(
        environmentId: String? = null,
        principalId: String? = null,
    ) {
        val cleanEnv = environmentId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPrincipal = principalId?.trim()?.takeIf { it.isNotEmpty() }
        val targetPartitions = LinkedHashSet<DurablePartitionKey>()
        partitionRegistryMutex.withLock {
            partitionGenerationByKey.keys
                .filter { key ->
                    (cleanEnv == null || key.environmentId == cleanEnv) &&
                        (cleanPrincipal == null || key.principalId == cleanPrincipal)
                }
                .forEach { targetPartitions += it }
            synchronized(stateLock) {
                cursorByScope.keys
                    .asSequence()
                    .map { it.partition }
                    .filter { key ->
                        (cleanEnv == null || key.environmentId == cleanEnv) &&
                            (cleanPrincipal == null || key.principalId == cleanPrincipal)
                    }
                    .forEach { targetPartitions += it }
                previewKnownReplyCountByScope.keys
                    .asSequence()
                    .map { it.partition }
                    .filter { key ->
                        (cleanEnv == null || key.environmentId == cleanEnv) &&
                            (cleanPrincipal == null || key.principalId == cleanPrincipal)
                    }
                    .forEach { targetPartitions += it }
            }
            targetPartitions.forEach { partition ->
                partitionGenerationByKey[partition] = (partitionGenerationByKey[partition] ?: 0L) + 1L
            }
        }
        val observers = synchronized(stateLock) {
            targetPartitions.forEach { partition ->
                cursorByScope.keys.removeAll { it.partition == partition }
                previewKnownReplyCountByScope.keys.removeAll { it.partition == partition }
            }
            partitionRevocationObservers.toList()
        }
        targetPartitions.forEach { partition ->
            coordinator.invalidate(partition)
            scopeInvalidationBus.emit(
                partition = partition,
                scopeKind = null,
                scopeId = null,
                reason = MessageSyncScopeChangeReason.PartitionCleared,
            )
            observers.forEach { observer -> observer(partition) }
        }
    }

    suspend fun knownPartitions(): List<DurablePartitionKey> = store.knownPartitions()

    /** Pass-through of [CanonicalMessageV2Store.baselinedScopeKinds]; reads only, no coordinator effect. */
    suspend fun baselinedScopeKinds(partition: DurablePartitionKey, scopeId: SyncScopeId): List<String> =
        store.baselinedScopeKinds(partition, scopeId)

    /** Pass-through of [CanonicalMessageV2Store.containsFact]; reads only, no coordinator effect. */
    suspend fun storedFactExists(scope: SyncScopeKey, factId: String): Boolean {
        requireV2Scope(scope)
        return store.containsFact(scope, factId)
    }

    /** Pass-through of [CanonicalMessageV2Store.readCursor]; reads only, no coordinator effect. */
    suspend fun storedCursor(scope: SyncScopeKey): PersistedCursor? {
        requireV2Scope(scope)
        return store.readCursor(scope)
    }

    /**
     * Unified Message Sync Engine Phase 1a: provenance-fenced write of preview stubs into isolated
     * `messagePreviewEntity`. Refused ([CanonicalMessageV2PreviewCommitResult.PartitionRevoked]) if
     * the partition generation changed while the request was in flight (account/server switch).
     */
    @RaftCoreInternalApi suspend fun upsertPreviews(
        scope: SyncScopeKey,
        previews: List<MessagePreviewRecord>,
        expectedPartitionGeneration: Long,
        knownReplyCount: Int? = null,
    ): CanonicalMessageV2PreviewCommitResult = withPartitionMutation(scope.partition) {
        requireV2Scope(scope)
        if (!isCurrentGeneration(scope.partition, expectedPartitionGeneration)) {
            return@withPartitionMutation CanonicalMessageV2PreviewCommitResult.PartitionRevoked
        }
        val write = store.upsertPreviews(scope, previews, knownReplyCount)
        if (knownReplyCount != null && knownReplyCount >= 0) {
            synchronized(stateLock) {
                previewKnownReplyCountByScope[scope] = knownReplyCount
            }
        }
        invalidateEvictedScopes(write.evictedScopes)
        CanonicalMessageV2PreviewCommitResult.Committed(write)
    }

    /**
     * Reads isolated preview rows for [scope]. Strictly gated on `mobile_unified_message_store_v0`:
     * returns empty without touching SQLite when [unifiedMessageStoreEnabled] is false.
     */
    @RaftCoreInternalApi suspend fun readPreviews(
        scope: SyncScopeKey,
        unifiedMessageStoreEnabled: Boolean,
    ): List<MessagePreviewRecord> {
        requireV2Scope(scope)
        if (!unifiedMessageStoreEnabled) return emptyList()
        return store.readPreviews(scope)
    }

    /**
     * Looks up isolated preview rows for [messageId] across [partition]. Strictly gated on
     * `mobile_unified_message_store_v0`: returns empty without touching SQLite when disabled.
     */
    @RaftCoreInternalApi suspend fun readPreviewById(
        partition: DurablePartitionKey,
        messageId: String,
        unifiedMessageStoreEnabled: Boolean,
    ): List<ScopedMessagePreviewCandidate> {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        if (!unifiedMessageStoreEnabled) return emptyList()
        return store.readPreviewById(partition, messageId)
    }

    /** Reads the nullable soft `knownReplyCount` hint; returns null when unified store flag is OFF. */
    @RaftCoreInternalApi suspend fun readKnownReplyCount(
        scope: SyncScopeKey,
        unifiedMessageStoreEnabled: Boolean,
    ): Int? {
        requireV2Scope(scope)
        if (!unifiedMessageStoreEnabled) return null
        return store.readKnownReplyCount(scope) ?: cachedPreviewKnownReplyCount(scope)
    }

    /** In-memory soft `knownReplyCount` hint observed via [upsertPreviews] for unbaselined scopes. */
    @RaftCoreInternalApi fun cachedPreviewKnownReplyCount(scope: SyncScopeKey): Int? =
        synchronized(stateLock) { previewKnownReplyCountByScope[scope] }

    /** Pass-through of [CanonicalMessageV2Store.readFactById]; reads only, no coordinator effect. */
    @RaftCoreInternalApi suspend fun readFactById(
        scope: SyncScopeKey,
        factId: String,
    ): CanonicalMessageV2SingleFact? {
        requireV2Scope(scope)
        return store.readFactById(scope, factId)
    }

    /**
     * Long-offline full-resync access reconciliation (RFC v2 §1.2): evicts every stored top-level
     * channel/DM scope (plus dependent reply threads) absent from [authoritativeVisibleScopeIds].
     * Serialized with partition mutations and fenced by [expectedPartitionGeneration].
     */
    @RaftCoreInternalApi suspend fun reconcileServerVisibleScopes(
        partition: DurablePartitionKey,
        authoritativeVisibleScopeIds: Set<SyncScopeId>,
        expectedPartitionGeneration: Long? = null,
    ): Set<SyncScopeKey> = withPartitionMutation(partition) {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        if (!isCurrentGeneration(partition, expectedPartitionGeneration)) {
            return@withPartitionMutation emptySet()
        }
        val evicted = store.reconcileServerVisibleScopes(partition, authoritativeVisibleScopeIds)
        evicted.forEach(::bumpScopeCommitGeneration)
        invalidateEvictedScopes(evicted)
        evicted
    }

    /**
     * Joint Channel §7.1: atomically removes stale `messagePreviewEntity` rows stored under an old
     * canonical fallback [oldThreadScopeId] once the server returns the materialized local
     * [newThreadScopeId]. Provenance-fenced by [expectedPartitionGeneration].
     */
    @RaftCoreInternalApi suspend fun clearStaleThreadPreviewsOnMaterializedId(
        partition: DurablePartitionKey,
        oldThreadScopeId: SyncScopeId,
        newThreadScopeId: SyncScopeId,
        expectedPartitionGeneration: Long? = null,
    ): Int = withPartitionMutation(partition) {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        val cleanOld = oldThreadScopeId.trim()
        val cleanNew = newThreadScopeId.trim()
        if (cleanOld.isEmpty() || cleanNew.isEmpty() || cleanOld == cleanNew) return@withPartitionMutation 0
        if (!isCurrentGeneration(partition, expectedPartitionGeneration)) return@withPartitionMutation 0
        val removed = store.clearStaleThreadPreviewsOnMaterializedId(partition, cleanOld, cleanNew)
        val oldScope = SyncScopeKey(partition = partition, scopeId = cleanOld, scopeKind = "thread")
        synchronized(stateLock) {
            previewKnownReplyCountByScope.remove(oldScope)
        }
        removed
    }

    /**
     * Unified Message Sync Engine Phase 2a (RFC v9 §1.2): provenance-fenced write of a viewer-private
     * `hiddenForMe` overlay into `messageViewerOverlayEntity`, emitting a targeted reactive
     * [MessageSyncScopeChangeReason.ViewerOverlayWrite] event for [scope] and [messageId].
     */
    @RaftCoreInternalApi suspend fun recordHiddenForMeOverlay(
        scope: SyncScopeKey,
        messageId: String,
        expectedPartitionGeneration: Long? = null,
    ): Boolean = withPartitionMutation(scope.partition) {
        requireV2Scope(scope)
        val cleanId = messageId.trim().takeIf { it.isNotEmpty() } ?: return@withPartitionMutation false
        if (!isCurrentGeneration(scope.partition, expectedPartitionGeneration)) {
            return@withPartitionMutation false
        }
        val inserted = store.recordHiddenForMeOverlay(scope, cleanId)
        if (inserted && store.scopeInvalidationBus == null) {
            scopeInvalidationBus.emit(
                partition = scope.partition,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
                reason = MessageSyncScopeChangeReason.ViewerOverlayWrite,
                touchedMessageIds = setOf(cleanId),
            )
        }
        inserted
    }

    /** Reads all `hiddenForMe` viewer-overlay message IDs for [scope]. */
    @RaftCoreInternalApi suspend fun readHiddenForMeMessageIds(scope: SyncScopeKey): Set<String> {
        requireV2Scope(scope)
        return store.readHiddenForMeMessageIds(scope)
    }

    private suspend fun <T> withPartitionMutation(
        partition: DurablePartitionKey,
        block: suspend () -> T,
    ): T {
        val entry = partitionRegistryMutex.withLock {
            partitionMutexByKey.getOrPut(partition) { MutexEntry() }.also { it.users += 1 }
        }
        return try {
            entry.mutex.withLock { block() }
        } finally {
            withContext(NonCancellable) {
                partitionRegistryMutex.withLock {
                    entry.users -= 1
                    if (entry.users == 0 && partitionMutexByKey[partition] === entry) {
                        partitionMutexByKey.remove(partition)
                    }
                }
            }
        }
    }

    private suspend fun isCurrentGeneration(
        partition: DurablePartitionKey,
        expected: Long?,
    ): Boolean = expected == null || partitionGeneration(partition) == expected

    private suspend fun invalidateEvictedScopes(scopes: Set<SyncScopeKey>) {
        if (scopes.isEmpty()) return
        scopes.forEach(coordinator::invalidate)
        val observers = synchronized(stateLock) {
            scopes.forEach(cursorByScope::remove)
            scopes.forEach(previewKnownReplyCountByScope::remove)
            scopeInvalidationObservers.toList()
        }
        observers.forEach { observer -> observer(scopes) }
    }
}

class CanonicalMessageV2ScopePoisoned(
    val scope: SyncScopeKey,
    val factId: String? = null,
    /**
     * Which check refused the scope (Hands 7e198cab: a realtime write logged only `reason=poisoned`, so nobody
     * could tell a stored row it cannot merge with from a frame naming another scope). A stable snake_case code.
     */
    val poisonCause: String = "unspecified",
) : RuntimeException("$CANONICAL_MESSAGE_V2_SCOPE_POISONED at $scope cause=$poisonCause fact=${factId.orEmpty()}")

/** `fact=<id> cause=<code>`: what every `poisoned` diagnostics line names. */
fun CanonicalMessageV2ScopePoisoned.diagnosticsLabel(): String = "fact=${factId.orEmpty()} cause=$poisonCause"

/**
 * Existing message/cursor tables, but a disjoint V2 consumer partition and a strict full-v6 row codec.
 *
 * Task #14a partial facts: a fact may be stored with some aggregates unknown (`unknownFields`, only ever a
 * subset of [CANONICAL_MESSAGE_V2_ALLOWED_UNKNOWN_FRAME_AGGREGATES]). Every write merges with the stored fact
 * of the same id so a known value always beats an unknown one: a full write (snapshot, page, catch-up, full
 * `message:updated`) completes a partial fact and clears its marker (`canonical_v2_partial_completed`); a
 * partial write never erases what the stored fact knows; an insert-only `New` keeps the stored fact and
 * only fills in what it did not know.
 */
@RaftCoreInternalApi class SqlDelightCanonicalMessageV2Store(
    private val database: RaftSqlDatabase,
    private val now: () -> Long,
    private val faultHook: PersistFaultHook = PersistFaultHook.Never,
    private val retention: CanonicalMessageV2RetentionPolicy = CanonicalMessageV2RetentionPolicy(),
    /** One `scope_evicted` line per retention eviction (scope, scopeKind, reason). */
    private val logger: (String) -> Unit = {},
    /** Task #14a: one self-tagged `canonical_v2_partial_completed` line per completed partial fact. */
    private val factLogger: (String) -> Unit = {},
    /** Unified Message Sync Engine Phase 2a: reactive invalidation bus emitted after committed writes. */
    override val scopeInvalidationBus: MessageSyncScopeInvalidationBus = MessageSyncScopeInvalidationBus(),
) : CanonicalMessageV2Store {
    override suspend fun applySnapshot(frame: CanonicalMessageV2SnapshotFrame) =
        applyFrame(frame.scope, frame.envelopes, frame.cursor, rebaseline = true, insertOnly = false, preserveUpdatedAt = false)

    override suspend fun applyIncremental(frame: CanonicalMessageV2IncrementalFrame) =
        applyFrame(
            frame.scope,
            frame.envelopes,
            frame.cursor,
            rebaseline = false,
            insertOnly = frame.insertOnly,
            preserveUpdatedAt = frame.preserveUpdatedAt,
            unknownFieldsByFactId = frame.unknownFieldsByFactId,
        )

    override suspend fun applyCoverage(
        scope: SyncScopeKey,
        envelopes: List<CanonicalMessageEnvelopeV2>,
        coverage: CanonicalMessageV2Coverage?,
        revAtRequest: Long,
        userDriven: Boolean,
        threadParent: CanonicalMessageV2ThreadParent?,
        insertOnly: Boolean,
        unknownFieldsByFactId: Map<String, Set<MessageAggregateField>>,
        runPartitionRetention: Boolean,
        excludedSeqs: Set<Long>,
    ): CanonicalMessageV2StoreWriteResult {
        requireV2Scope(scope)
        require(revAtRequest >= 0L) { "revAtRequest must be a stored revision" }
        require(envelopes.map { it.fact.id }.distinct().size == envelopes.size) { "duplicate V2 fact id in frame" }
        envelopes.forEach { envelope -> requireEnvelopeMatchesScope(scope, envelope) }
        requireUnknownFieldsInFrame(envelopes, unknownFieldsByFactId)
        val evictedScopes = mutableSetOf<SyncScopeKey>()
        val evictedAttachmentIds = LinkedHashSet<String>()
        var committedCursor: PersistedCursor? = null
        database.transaction {
            val header = selectHeader(scope)
            val storedHeader = header?.toPersistedCursor()
            val storedParent = storedHeader?.threadParent()
            if (
                storedParent != null && threadParent != null &&
                (storedParent.parentScopeId != threadParent.parentScopeId || storedParent.rootMessageId != threadParent.rootMessageId)
            ) {
                // Never re-parented: a thread under another parent channel or root is another thread.
                throw CanonicalMessageV2ScopePoisoned(scope, poisonCause = "thread_reparented")
            }
            // The same parent whose kind changed on the server (e.g. a channel made private): a user-driven page
            // writer's server-confirmed kind wins, as a snapshot's cursor used to. A realtime (not user-driven)
            // writer only names the kind its frame claimed — possibly stale — so it never changes the stored kind
            // (the canary decides a reply thread's continuity from it); its fact is still stored.
            val stored = if (userDriven && storedParent != null && threadParent != null && storedParent != threadParent) {
                storedHeader.copy(parentScopeKind = threadParent.parentScopeKind)
            } else {
                storedHeader
            }
            val base = stored ?: PersistedCursor(
                latestSeq = null,
                oldestLoadedSeq = null,
                newestLoadedSeq = null,
                hasLoadedOldest = false,
                hasLoadedNewest = false,
                epoch = null,
                parentScopeKind = threadParent?.parentScopeKind,
                parentScopeId = threadParent?.parentScopeId,
                rootMessageId = threadParent?.rootMessageId,
            )
            requireCursorMatchesScope(scope, base, envelopes, checkParentKind = userDriven)
            // 1. Facts. A fact rewritten after the request started is newer than the page: it stays.
            val localRev = if (envelopes.isEmpty()) 0L else nextLocalRevInsideTransaction(scope.partition)
            envelopes.forEach { incoming ->
                val storedRow = selectStoredFactInsideTransaction(scope, incoming.fact.id)
                if (storedRow != null && storedRow.localRev > revAtRequest) return@forEach
                writeFactInsideTransaction(
                    scope = scope,
                    incoming = incoming,
                    storedRow = storedRow,
                    insertOnly = insertOnly,
                    incomingUnknown = unknownFieldsByFactId[incoming.fact.id].orEmpty(),
                    localRev = localRev,
                    evictedAttachmentIds = evictedAttachmentIds,
                )
            }
            // 2. Claims, 3. scope retention.
            val nowMs = now()
            val before = selectSegmentsInsideTransaction(scope)
            val unioned = coverage?.excluding(excludedSeqs).orEmpty()
                .fold(before) { segments, piece -> CanonicalMessageV2SegmentAlgebra.union(segments, piece.toSegment(nowMs)) }
            val segments = pruneScopeBySegmentsInsideTransaction(scope, unioned)
            replaceSegmentsInsideTransaction(scope, before, segments)
            // 4. Header: the window columns mirror the head segment.
            val head = CanonicalMessageV2SegmentAlgebra.head(segments)
            val written = base.mirroring(head, selectHeadFactBoundsInsideTransaction(scope, head)).copy(
                // Phase 2c: a fact in another range (an island above the head) does not move the mirror.
                latestSeq = (
                    listOfNotNull(base.latestSeq) + envelopes.map { it.fact.seq }.filter { seq ->
                        CanonicalMessageV2SegmentAlgebra.memberOf(segments, seq).let { it == null || it == head }
                    }
                ).maxOrNull(),
            )
            queries.upsertSyncCursor(
                scopeId = scope.scopeId,
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                latestSeq = written.latestSeq,
                oldestLoadedSeq = written.oldestLoadedSeq,
                newestLoadedSeq = written.newestLoadedSeq,
                hasLoadedOldest = if (written.hasLoadedOldest) 1L else 0L,
                hasLoadedNewest = if (written.hasLoadedNewest) 1L else 0L,
                updatedAtMs = nowMs,
                epoch = written.epoch,
                parentScopeKind = written.parentScopeKind,
                parentScopeId = written.parentScopeId,
                rootMessageId = written.rootMessageId,
                lastUserAccessAtMs = if (userDriven) nowMs else header?.lastUserAccessAtMs,
                knownReplyCount = header?.knownReplyCount,
            )
            if (userDriven) touchParentScopeInsideTransaction(scope, written)
            if (runPartitionRetention) evictedScopes += prunePartitionInsideTransaction(scope.partition)
            committedCursor = written
            if (faultHook.shouldKillAt(PersistFaultPoint.BeforeCommit)) {
                throw PersistKilled(PersistFaultPoint.BeforeCommit)
            }
        }
        if (faultHook.shouldKillAt(PersistFaultPoint.AfterCommit)) {
            throw PersistKilled(PersistFaultPoint.AfterCommit)
        }
        if (envelopes.isNotEmpty() || coverage != null) {
            scopeInvalidationBus.emit(
                partition = scope.partition,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
                reason = MessageSyncScopeChangeReason.CanonicalWrite,
                touchedMessageIds = envelopes.mapTo(LinkedHashSet()) { it.fact.id },
            )
        }
        evictedScopes.forEach { evicted ->
            scopeInvalidationBus.emit(
                partition = evicted.partition,
                scopeKind = evicted.scopeKind,
                scopeId = evicted.scopeId,
                reason = MessageSyncScopeChangeReason.RetentionPruned,
            )
        }
        if (evictedAttachmentIds.isNotEmpty()) {
            runCatchingPreservingCancellation {
                RaftImageCacheHooks.evictAttachmentImageCaches(evictedAttachmentIds)
            }
        }
        return CanonicalMessageV2StoreWriteResult(evictedScopes, committedCursor)
    }

    private suspend fun applyFrame(
        scope: SyncScopeKey,
        envelopes: List<CanonicalMessageEnvelopeV2>,
        cursor: PersistedCursor,
        rebaseline: Boolean,
        insertOnly: Boolean,
        preserveUpdatedAt: Boolean,
        unknownFieldsByFactId: Map<String, Set<MessageAggregateField>> = emptyMap(),
    ): CanonicalMessageV2StoreWriteResult {
        requireV2Scope(scope)
        require(envelopes.map { it.fact.id }.distinct().size == envelopes.size) { "duplicate V2 fact id in frame" }
        envelopes.forEach { envelope -> requireEnvelopeMatchesScope(scope, envelope) }
        requireCursorMatchesScope(scope, cursor, envelopes)
        requireUnknownFieldsInFrame(envelopes, unknownFieldsByFactId)
        val evictedScopes = mutableSetOf<SyncScopeKey>()
        val evictedAttachmentIds = LinkedHashSet<String>()
        var committedCursor: PersistedCursor? = null
        database.transaction {
            // Read before anything is written in this transaction (task #168 retention rank + v12 knownReplyCount).
            val existingHeader = selectHeader(scope)
            val storedHeader = if (preserveUpdatedAt) existingHeader else null
            val keptUpdatedAtMs = storedHeader?.updatedAtMs
            // Task #14a: the stored facts of the frame's ids, read before a snapshot clears the scope.
            val storedBefore = envelopes.associate { it.fact.id to selectStoredFactInsideTransaction(scope, it.fact.id) }
            val localRev = if (envelopes.isEmpty()) 0L else nextLocalRevInsideTransaction(scope.partition)
            if (rebaseline) {
                queries.clearUnpinnedCanonicalFactsForScope(
                    environmentId = scope.environmentId,
                    serverId = scope.serverId,
                    principalId = scope.principalId,
                    consumerId = scope.consumerId,
                    scopeKind = scope.scopeKind,
                    channelId = scope.scopeId,
                )
            }
            envelopes.forEach { incoming ->
                writeFactInsideTransaction(
                    scope = scope,
                    incoming = incoming,
                    storedRow = storedBefore[incoming.fact.id],
                    insertOnly = insertOnly,
                    incomingUnknown = unknownFieldsByFactId[incoming.fact.id].orEmpty(),
                    localRev = localRev,
                    evictedAttachmentIds = evictedAttachmentIds,
                )
            }
            // Phase 2c: islands make room first, so they never cost the window users see its oldest facts.
            dropIslandsOverScopeCapInsideTransaction(scope)
            // The per-scope cap runs before the cursor is written, so the cursor that lands on disk
            // never claims a window edge the cap just pruned away.
            val prune = pruneScopeInsideTransaction(scope, cursor)
            committedCursor = prune?.cursor
            val written = committedCursor ?: cursor
            val updatedAtMs = keptUpdatedAtMs ?: now()
            queries.upsertSyncCursor(
                scopeId = scope.scopeId,
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                latestSeq = written.latestSeq,
                oldestLoadedSeq = written.oldestLoadedSeq,
                newestLoadedSeq = written.newestLoadedSeq,
                hasLoadedOldest = if (written.hasLoadedOldest) 1L else 0L,
                hasLoadedNewest = if (written.hasLoadedNewest) 1L else 0L,
                updatedAtMs = updatedAtMs,
                epoch = written.epoch,
                parentScopeKind = written.parentScopeKind,
                parentScopeId = written.parentScopeId,
                rootMessageId = written.rootMessageId,
                // A legacy write is user-driven unless it keeps the stored rank (realtime): then the stored
                // access stays too. Until v10 both columns are the same value, so retention ranks as before.
                lastUserAccessAtMs = if (storedHeader != null) storedHeader.lastUserAccessAtMs else updatedAtMs,
                knownReplyCount = existingHeader?.knownReplyCount,
            )
            // Segments stay consistent with the legacy window (Phase 1): the window is the head segment.
            syncLegacyWindowSegmentsInsideTransaction(scope, written, rebaseline, prune?.prunedThroughSeq)
            touchParentScopeInsideTransaction(scope, cursor)
            evictedScopes += prunePartitionInsideTransaction(scope.partition)
            if (faultHook.shouldKillAt(PersistFaultPoint.BeforeCommit)) {
                throw PersistKilled(PersistFaultPoint.BeforeCommit)
            }
        }
        if (faultHook.shouldKillAt(PersistFaultPoint.AfterCommit)) {
            throw PersistKilled(PersistFaultPoint.AfterCommit)
        }
        scopeInvalidationBus.emit(
            partition = scope.partition,
            scopeKind = scope.scopeKind,
            scopeId = scope.scopeId,
            reason = MessageSyncScopeChangeReason.CanonicalWrite,
            touchedMessageIds = envelopes.mapTo(LinkedHashSet()) { it.fact.id },
        )
        evictedScopes.forEach { evicted ->
            scopeInvalidationBus.emit(
                partition = evicted.partition,
                scopeKind = evicted.scopeKind,
                scopeId = evicted.scopeId,
                reason = MessageSyncScopeChangeReason.RetentionPruned,
            )
        }
        if (evictedAttachmentIds.isNotEmpty()) {
            runCatchingPreservingCancellation {
                RaftImageCacheHooks.evictAttachmentImageCaches(evictedAttachmentIds)
            }
        }
        return CanonicalMessageV2StoreWriteResult(evictedScopes, committedCursor)
    }

    /**
     * One fact of a write, merged with its stored copy ([storedRow], read before the write) under the
     * task #14a / RFC 077 / manifest v8 rules. A fact this write inserts or rewrites gets [localRev]; an
     * insert-only `New` that leaves the stored fact as it is keeps the stored revision.
     */
    private fun writeFactInsideTransaction(
        scope: SyncScopeKey,
        incoming: CanonicalMessageEnvelopeV2,
        storedRow: SelectCanonicalFactInScope?,
        insertOnly: Boolean,
        incomingUnknown: Set<MessageAggregateField>,
        localRev: Long,
        evictedAttachmentIds: MutableSet<String> = LinkedHashSet(),
    ) {
        val storedUnknown = storedRow?.let { decodeUnknownFields(scope, incoming.fact.id, it.unknownFields) }.orEmpty()
        // Decode the stored envelope when either side is partial OR carries version-first metadata
        // (bodyRevision / editedAt / updatedAt) so older revisions never regress newer canonical bodies.
        val needsStoredForVersionCheck =
            storedRow != null && (
                storedUnknown.isNotEmpty() ||
                    incomingUnknown.isNotEmpty() ||
                    incoming.fact.bodyRevision != null ||
                    incoming.fact.editedAt != null ||
                    incoming.fact.updatedAt != null ||
                    VERSION_METADATA_BYTES_MARKERS.any(storedRow.canonicalFactJson::contains)
                )
        val stored = storedRow?.takeIf { needsStoredForVersionCheck }?.let {
            StoredFact(decodeStoredFact(scope, incoming.fact.id, it.canonicalFactJson), storedUnknown)
        }
        val versionDecision = stored?.let { existing ->
            evaluateVersionFirstMerge(
                stored = existing.envelope.fact.toVersionSnapshot(
                    completeness = if (existing.unknown.isEmpty()) {
                        MessageFactCompleteness.CanonicalFull
                    } else {
                        MessageFactCompleteness.PartialRealtime
                    },
                ),
                incoming = incoming.fact.toVersionSnapshot(
                    completeness = if (incomingUnknown.isEmpty()) {
                        MessageFactCompleteness.CanonicalFull
                    } else {
                        MessageFactCompleteness.PartialRealtime
                    },
                ),
            )
        }
        val hasAuthoritativeVersionComparison =
            stored != null && (
                (stored.envelope.fact.bodyRevision != null && incoming.fact.bodyRevision != null) ||
                    (stored.envelope.fact.editedAt != null && incoming.fact.editedAt != null) ||
                    stored.envelope.fact.deletedAt != null
                )
        val incomingBodyRejectedAsStale =
            stored != null &&
                hasAuthoritativeVersionComparison &&
                versionDecision is MessageVersionMergeDecision.KeepStored &&
                stored.envelope.fact.deletedAt == null
        val (merged, unknown) = when {
            stored == null -> incoming to incomingUnknown
            // An older bodyRevision / editedAt never regresses the stored body; still fill any unknown aggregates.
            incomingBodyRejectedAsStale ->
                stored.envelope.withAggregatesFrom(incoming, stored.unknown - incomingUnknown) to
                    (stored.unknown intersect incomingUnknown)
            // The stored fact stays as it is; only what it did not know is filled in.
            insertOnly -> stored.envelope.withAggregatesFrom(incoming, stored.unknown - incomingUnknown) to
                (stored.unknown intersect incomingUnknown)
            // The frame replaces the fact, except for what it does not know and the stored fact does.
            else -> incoming.withAggregatesFrom(stored.envelope, incomingUnknown - stored.unknown) to
                (incomingUnknown intersect stored.unknown)
        }
        // Preserve monotonic version metadata when a narrower canonical update omits bodyRevision / editedAt / updatedAt.
        val versionPreserved = if (stored != null && !incomingBodyRejectedAsStale) {
            merged.withMonotonicVersionMetadataFrom(stored.envelope.fact)
        } else {
            merged
        }
        // RFC 077: retraction is one-way. A frame without `deletedAt` for a fact stored as
        // retracted is an older copy: it keeps the retraction and never brings back the words,
        // attachments or reactions (web `keepDelegationFacts`). The key is only in a retracted
        // fact's bytes, so a live fact is never decoded for this.
        val storedRetraction = storedRow
            ?.takeIf { versionPreserved.fact.deletedAt == null && it.canonicalFactJson.contains(RETRACTION_BYTES_MARKER) }
            ?.let { stored?.envelope ?: decodeStoredFact(scope, incoming.fact.id, it.canonicalFactJson) }
            ?.fact?.takeIf { it.deletedAt != null }
        // A system row's subtype is immutable once written; keep a stored one if a narrower update omits it.
        val storedSystemSubtype = storedRow
            ?.takeIf { versionPreserved.fact.systemSubtype == null && it.canonicalFactJson.contains(SYSTEM_SUBTYPE_BYTES_MARKER) }
            ?.let { stored?.envelope ?: decodeStoredFact(scope, incoming.fact.id, it.canonicalFactJson) }
            ?.fact?.systemSubtype
        // Action-card optional keys and terminal state are one-way: a narrower or stale open frame
        // never strips stored keys or regresses a terminal card unless confirmationVersion strictly increases.
        val incomingActionKind = versionPreserved.fact.actionMetadata?.canonicalActionMetadataKindOrNull()
        val storedCard = storedRow
            ?.takeIf {
                incomingActionKind == "action-card" &&
                    ACTION_CARD_ONE_WAY_BYTES_MARKERS.any(it.canonicalFactJson::contains)
            }
            ?.let { stored?.envelope ?: decodeStoredFact(scope, incoming.fact.id, it.canonicalFactJson) }
            ?.fact?.actionMetadata
            ?.takeIf { it.canonicalActionMetadataKindOrNull() == "action-card" }
        // Message-card revisions are monotonic: an older card revision never replaces a newer one.
        val storedMessageCard = storedRow
            ?.takeIf {
                incomingActionKind == MESSAGE_CARD_KIND &&
                    it.canonicalFactJson.contains(MESSAGE_CARD_BYTES_MARKER)
            }
            ?.let { stored?.envelope ?: decodeStoredFact(scope, incoming.fact.id, it.canonicalFactJson) }
            ?.fact?.actionMetadata
            ?.takeIf { it.canonicalActionMetadataKindOrNull() == MESSAGE_CARD_KIND }
        val envelope = versionPreserved
            .withStoredRetraction(storedRetraction)
            .withStoredSystemSubtype(storedSystemSubtype)
            .withStoredActionCardKeys(storedCard)
            .withStoredMessageCardRevision(storedMessageCard)
        val bytes = encodeCanonicalMessageV2(envelope, scope.serverId)
        // #raft-architecture:#56: evict cached attachment bytes whenever a stored message is
        // retracted (`deletedAt != null`) or has one or more attachments removed while staying live.
        // Fail-safe pre-filter: skip only when canonical bytes cannot contain any attachment object
        // (`"attachments":[{`). A false positive merely decodes once and can never miss an eviction.
        if (storedRow != null && storedRow.canonicalFactJson.contains(NON_EMPTY_ATTACHMENTS_BYTES_MARKER)) {
            val priorEnvelope = stored?.envelope ?: decodeStoredFact(scope, incoming.fact.id, storedRow.canonicalFactJson)
            val priorIds = priorEnvelope.fact.attachments.mapNotNull { it.id.trim().takeIf(String::isNotEmpty) }.toSet()
            if (priorIds.isNotEmpty()) {
                val nextIds =
                    if (envelope.fact.deletedAt != null) {
                        emptySet()
                    } else {
                        envelope.fact.attachments.mapNotNull { it.id.trim().takeIf(String::isNotEmpty) }.toSet()
                    }
                val removedIds = priorIds - nextIds
                if (removedIds.isNotEmpty()) {
                    evictedAttachmentIds.addAll(removedIds)
                }
            }
        }
        database.queries.insertCanonicalFactIfAbsent(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            id = envelope.fact.id,
            channelId = scope.scopeId,
            scopeKind = scope.scopeKind,
            seq = envelope.fact.seq,
            createdAt = envelope.fact.createdAt,
            canonicalFactJson = bytes,
        )
        // A snapshot replaces (its scope was cleared above), a page refreshes; an insert-only
        // frame leaves an already stored fact exactly as it is, unless it completes a partial one.
        val rewritten = (!insertOnly && !incomingBodyRejectedAsStale) || (stored != null && (stored.unknown - incomingUnknown).isNotEmpty())
        if (rewritten) database.queries.updateCanonicalFact(
            seq = envelope.fact.seq,
            createdAt = envelope.fact.createdAt,
            canonicalFactJson = bytes,
            id = envelope.fact.id,
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            channelId = scope.scopeId,
        )
        database.queries.setCanonicalFactUnknownFields(
            unknownFields = encodeUnknownFields(unknown),
            localRev = if (storedRow == null || rewritten) localRev else storedRow.localRev,
            id = envelope.fact.id,
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            channelId = scope.scopeId,
        )
        if (database.queries.countCanonicalFactInScope(
                id = envelope.fact.id,
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                channelId = scope.scopeId,
            ).executeAsOne() != 1L
        ) throw CanonicalMessageV2ScopePoisoned(scope, envelope.fact.id, poisonCause = "fact_not_in_scope")
        // Unified Message Sync Engine Phase 1a: whenever a canonical fact with same/newer version writes
        // to messageEntity, delete the matching isolated messagePreviewEntity row in the SAME transaction.
        cleanupSupersededPreviewInsideTransaction(
            scope = scope,
            writtenFact = envelope.fact,
            previousCanonicalBody = stored?.envelope?.fact?.content ?: storedRow?.let {
                runCatching { decodeStoredFact(scope, envelope.fact.id, it.canonicalFactJson).fact.content }.getOrNull()
            },
            incomingUnknown = unknown,
        )
        val completed = CANONICAL_MESSAGE_V2_ALLOWED_UNKNOWN_FRAME_AGGREGATES.filter { it in storedUnknown && it !in unknown }
        if (completed.isNotEmpty()) {
            factLogger(
                "canonical_v2_partial_completed server=${scope.serverId} scope=${scope.scopeId} " +
                    "scopeKind=${scope.scopeKind} msg=${envelope.fact.id} fields=${completed.joinToString(",")}",
            )
        }
    }

    private fun decodeAndValidateStoredRows(
        scope: SyncScopeKey,
        rows: List<MessageEntity>,
    ): Pair<List<CanonicalMessageEnvelopeV2>, Map<String, Set<MessageAggregateField>>> {
        val envelopes = rows.map { row ->
            val accepted = decodeCanonicalMessageV2(row.canonicalFactJson, scope.serverId)
                as? CanonicalMessageV2DecodeResult.Accepted
                ?: throw CanonicalMessageV2ScopePoisoned(scope, row.id, poisonCause = "stored_fact_undecodable")
            val envelope = accepted.envelope
            if (
                row.id != envelope.fact.id ||
                row.environmentId != scope.environmentId ||
                row.seq != envelope.fact.seq ||
                row.createdAt != envelope.fact.createdAt ||
                row.channelId != scope.scopeId ||
                row.scopeKind != scope.scopeKind
            ) throw CanonicalMessageV2ScopePoisoned(scope, row.id, poisonCause = "stored_row_mismatch")
            requireEnvelopeMatchesScope(scope, envelope)
            envelope
        }
        val unknownFieldsByFactId = rows.mapNotNull { row ->
            decodeUnknownFields(scope, row.id, row.unknownFields).takeIf { it.isNotEmpty() }?.let { row.id to it }
        }.toMap()
        return envelopes to unknownFieldsByFactId
    }

    override suspend fun restore(scope: SyncScopeKey): RestoredCanonicalMessageV2Scope {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher {
            val rows = database.queries.selectServerBackedMessagesForChannel(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                channelId = scope.scopeId,
            ).executeAsList()
            val (envelopes, unknownFieldsByFactId) = decodeAndValidateStoredRows(scope, rows)
            val cursor = selectCursor(scope)
            if (envelopes.isNotEmpty() && cursor == null) throw CanonicalMessageV2ScopePoisoned(scope, poisonCause = "cursor_missing")
            RestoredCanonicalMessageV2Scope(envelopes = envelopes, cursor = cursor, unknownFieldsByFactId = unknownFieldsByFactId)
        }
    }

    override suspend fun readFactsBefore(
        scope: SyncScopeKey,
        beforeSeq: Long,
        limit: Int,
    ): CanonicalMessageV2BoundedFactsPage {
        requireV2Scope(scope)
        require(limit > 0) { "limit must be positive" }
        return RaftStoreThreading.runOffStoreDispatcher {
            val rows = database.queries.selectFactsInScopeBefore(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                channelId = scope.scopeId,
                seq = beforeSeq,
                limit = limit.toLong() + 1L,
            ).executeAsList()
            val hasMoreStored = rows.size > limit
            val pageRows = rows.take(limit).asReversed()
            val (envelopes, unknownFieldsByFactId) = decodeAndValidateStoredRows(scope, pageRows)
            if (envelopes.isNotEmpty() && selectCursor(scope) == null) {
                throw CanonicalMessageV2ScopePoisoned(scope, poisonCause = "cursor_missing")
            }
            CanonicalMessageV2BoundedFactsPage(
                envelopes = envelopes,
                hasMoreStored = hasMoreStored,
                unknownFieldsByFactId = unknownFieldsByFactId,
            )
        }
    }

    override suspend fun readFactsAfter(
        scope: SyncScopeKey,
        afterSeq: Long,
        limit: Int,
    ): CanonicalMessageV2BoundedFactsPage {
        requireV2Scope(scope)
        require(limit > 0) { "limit must be positive" }
        return RaftStoreThreading.runOffStoreDispatcher {
            val rows = database.queries.selectFactsInScopeAfter(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                channelId = scope.scopeId,
                seq = afterSeq,
                limit = limit.toLong() + 1L,
            ).executeAsList()
            val hasMoreStored = rows.size > limit
            val pageRows = rows.take(limit)
            val (envelopes, unknownFieldsByFactId) = decodeAndValidateStoredRows(scope, pageRows)
            if (envelopes.isNotEmpty() && selectCursor(scope) == null) {
                throw CanonicalMessageV2ScopePoisoned(scope, poisonCause = "cursor_missing")
            }
            CanonicalMessageV2BoundedFactsPage(
                envelopes = envelopes,
                hasMoreStored = hasMoreStored,
                unknownFieldsByFactId = unknownFieldsByFactId,
            )
        }
    }

    override suspend fun hasFactBefore(
        scope: SyncScopeKey,
        beforeSeq: Long,
    ): Boolean {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.selectFactsInScopeBefore(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                channelId = scope.scopeId,
                seq = beforeSeq,
                limit = 1L,
            ).executeAsList().isNotEmpty()
        }
    }

    override suspend fun hasFactAfter(
        scope: SyncScopeKey,
        afterSeq: Long,
    ): Boolean {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.selectFactsInScopeAfter(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                channelId = scope.scopeId,
                seq = afterSeq,
                limit = 1L,
            ).executeAsList().isNotEmpty()
        }
    }

    override suspend fun highestFactSeqBefore(
        scope: SyncScopeKey,
        beforeSeq: Long,
    ): Long? {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.selectFactsInScopeBefore(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                channelId = scope.scopeId,
                seq = beforeSeq,
                limit = 1L,
            ).executeAsOneOrNull()?.seq
        }
    }

    override suspend fun lowestFactSeqAfter(
        scope: SyncScopeKey,
        afterSeq: Long,
    ): Long? {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.selectFactsInScopeAfter(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                channelId = scope.scopeId,
                seq = afterSeq,
                limit = 1L,
            ).executeAsOneOrNull()?.seq
        }
    }

    override suspend fun locateFact(
        partition: DurablePartitionKey,
        factId: String,
    ): List<CanonicalMessageV2FactLocation> {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        if (factId.isBlank() || factId != factId.trim()) return emptyList()
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.selectFactLocationById(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
                id = factId,
            ).executeAsList().map { row ->
                CanonicalMessageV2FactLocation(
                    scopeKind = row.scopeKind,
                    scopeId = row.channelId,
                    seq = row.seq,
                )
            }
        }
    }

    override suspend fun readFactById(
        scope: SyncScopeKey,
        factId: String,
    ): CanonicalMessageV2SingleFact? {
        requireV2Scope(scope)
        if (factId.isBlank() || factId != factId.trim()) return null
        return RaftStoreThreading.runOffStoreDispatcher {
            val row = selectStoredFactInsideTransaction(scope, factId) ?: return@runOffStoreDispatcher null
            runCatching {
                val envelope = decodeStoredFact(scope, factId, row.canonicalFactJson)
                val unknown = decodeUnknownFields(scope, factId, row.unknownFields)
                CanonicalMessageV2SingleFact(
                    scope = scope,
                    envelope = envelope,
                    unknownFields = unknown,
                )
            }.getOrNull()
        }
    }

    override suspend fun touchUserAccess(scope: SyncScopeKey) {
        requireV2Scope(scope)
        database.transaction {
            val header = selectCursor(scope) ?: return@transaction
            val atMs = now()
            queries.touchSyncCursorUserAccess(
                atMs = atMs,
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
            )
            touchParentScopeInsideTransaction(scope, header, atMs)
        }
    }

    private class StoredFact(val envelope: CanonicalMessageEnvelopeV2, val unknown: Set<MessageAggregateField>)

    private fun selectStoredFactInsideTransaction(scope: SyncScopeKey, id: String) =
        database.queries.selectCanonicalFactInScope(
            id = id,
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            channelId = scope.scopeId,
        ).executeAsOneOrNull()

    private fun decodeStoredFact(scope: SyncScopeKey, id: String, bytes: String): CanonicalMessageEnvelopeV2 =
        (decodeCanonicalMessageV2(bytes, scope.serverId) as? CanonicalMessageV2DecodeResult.Accepted)
            ?.envelope?.takeIf { it.fact.id == id }
            ?: throw CanonicalMessageV2ScopePoisoned(scope, id, poisonCause = "stored_fact_undecodable")

    /** The stored marker: only names of the allowed set, each once, in canonical order; else poisoned. */
    private fun decodeUnknownFields(scope: SyncScopeKey, id: String, encoded: String?): Set<MessageAggregateField> {
        if (encoded == null) return emptySet()
        val fields = encoded.split(",").map { name ->
            CANONICAL_MESSAGE_V2_ALLOWED_UNKNOWN_FRAME_AGGREGATES.firstOrNull { it.name == name }
                ?: throw CanonicalMessageV2ScopePoisoned(scope, id, poisonCause = "unknown_fields_invalid")
        }
        if (encodeUnknownFields(fields.toSet()) != encoded) {
            throw CanonicalMessageV2ScopePoisoned(scope, id, poisonCause = "unknown_fields_invalid")
        }
        return fields.toSet()
    }

    override suspend fun readCursor(scope: SyncScopeKey): PersistedCursor? {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher { selectCursor(scope) }
    }

    override suspend fun containsFact(scope: SyncScopeKey, factId: String): Boolean {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.countCanonicalFactInScope(
                id = factId,
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                channelId = scope.scopeId,
            ).executeAsOne() == 1L
        }
    }

    private fun selectHeader(scope: SyncScopeKey): SyncCursorEntity? =
        database.queries.selectSyncCursor(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            scopeId = scope.scopeId,
        ).executeAsOneOrNull()

    private fun selectCursor(scope: SyncScopeKey): PersistedCursor? = selectHeader(scope)?.toPersistedCursor()

    private fun SyncCursorEntity.toPersistedCursor(): PersistedCursor =
        PersistedCursor(
            latestSeq = latestSeq,
            oldestLoadedSeq = oldestLoadedSeq,
            newestLoadedSeq = newestLoadedSeq,
            hasLoadedOldest = hasLoadedOldest != 0L,
            hasLoadedNewest = hasLoadedNewest != 0L,
            epoch = epoch,
            parentScopeKind = parentScopeKind,
            parentScopeId = parentScopeId,
            rootMessageId = rootMessageId,
        )

    private fun selectLocalRevInsideTransaction(partition: DurablePartitionKey): Long =
        database.queries.selectLocalRev(
            environmentId = partition.environmentId,
            serverId = partition.serverId,
            principalId = partition.principalId,
            consumerId = partition.consumerId,
        ).executeAsOne()

    /** The partition's next write revision, stored at once (inside the writing transaction). */
    private fun nextLocalRevInsideTransaction(partition: DurablePartitionKey): Long {
        val next = selectLocalRevInsideTransaction(partition) + 1L
        database.queries.setLocalRev(
            environmentId = partition.environmentId,
            serverId = partition.serverId,
            principalId = partition.principalId,
            consumerId = partition.consumerId,
            localRev = next,
        )
        return next
    }

    /** The head mirror's edges: the oldest / newest stored fact seq inside [head]'s range. */
    private fun selectHeadFactBoundsInsideTransaction(scope: SyncScopeKey, head: CanonicalMessageV2Segment?): Pair<Long, Long>? {
        head ?: return null
        val bounds = database.queries.selectFactSeqBoundsInRange(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            channelId = scope.scopeId,
            seq = head.effectiveLowSeq,
            seq_ = head.highSeq,
        ).executeAsOne()
        val oldest = bounds.oldestSeq ?: return null
        val newest = bounds.newestSeq ?: return null
        return oldest to newest
    }

    override suspend fun maxLocalRev(partition: DurablePartitionKey): Long {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        return RaftStoreThreading.runOffStoreDispatcher { selectLocalRevInsideTransaction(partition) }
    }

    override suspend fun readSegments(scope: SyncScopeKey): List<CanonicalMessageV2Segment> {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher { selectSegmentsInsideTransaction(scope) }
    }

    private fun selectSegmentsInsideTransaction(scope: SyncScopeKey): List<CanonicalMessageV2Segment> =
        database.queries.selectSegmentsForScope(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            scopeId = scope.scopeId,
        ).executeAsList().map { row ->
            val source = CanonicalMessageV2SegmentSource.fromWire(row.source)
            if (source == null || row.lowSeq < 0L || row.lowSeq > row.highSeq) {
                throw CanonicalMessageV2ScopePoisoned(scope, poisonCause = "segment_invalid")
            }
            CanonicalMessageV2Segment(
                lowSeq = row.lowSeq,
                highSeq = row.highSeq,
                reachesOldest = row.reachesOldest != 0L,
                headAtVerify = row.headAtVerify != 0L,
                verifiedAtMs = row.verifiedAtMs,
                source = source,
            )
        }.also {
            if (!CanonicalMessageV2SegmentAlgebra.isNormalized(it)) {
                throw CanonicalMessageV2ScopePoisoned(scope, poisonCause = "segments_not_normalized")
            }
        }

    /** Writes [after] over [before] (both the scope's normalized segments): only the rows that differ. */
    private fun replaceSegmentsInsideTransaction(
        scope: SyncScopeKey,
        before: List<CanonicalMessageV2Segment>,
        after: List<CanonicalMessageV2Segment>,
    ) {
        require(CanonicalMessageV2SegmentAlgebra.isNormalized(after)) { "segments are not normalized" }
        val afterLows = after.map { it.lowSeq }.toSet()
        before.filter { it.lowSeq !in afterLows }.forEach { gone ->
            database.queries.deleteSegment(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
                lowSeq = gone.lowSeq,
            )
        }
        (after - before.toSet()).forEach { segment ->
            database.queries.upsertSegment(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
                lowSeq = segment.lowSeq,
                highSeq = segment.highSeq,
                reachesOldest = if (segment.reachesOldest) 1L else 0L,
                headAtVerify = if (segment.headAtVerify) 1L else 0L,
                verifiedAtMs = segment.verifiedAtMs,
                source = segment.source.wire,
            )
        }
    }

    /**
     * Phase 1: the legacy writers own one window, and it is the head segment. After a legacy write the
     * scope's segments are: those strictly below the window that do not touch it (none before Phase 2), then
     * the window itself. A snapshot cleared the scope's facts, so it drops every other segment; the legacy
     * cap's pruning trims every segment below the pruned edge. An unchanged window keeps its stored row.
     * Phase 2c: islands survive too (dropping one would make its facts loose, and the reader shows loose facts); one
     * the window reaches merges into it, and the head then stays that wide on later writes.
     */
    private fun syncLegacyWindowSegmentsInsideTransaction(
        scope: SyncScopeKey,
        written: PersistedCursor,
        rebaseline: Boolean,
        prunedThroughSeq: Long?,
    ) {
        val before = selectSegmentsInsideTransaction(scope)
        var segments = if (rebaseline) emptyList() else before
        if (prunedThroughSeq != null) segments = CanonicalMessageV2SegmentAlgebra.trimBelow(segments, prunedThroughSeq)
        val written0 = written.legacyWindowSegment(verifiedAtMs = now())
        segments = if (written0 == null) {
            segments.filterNot { it.source.rootsHead }
        } else {
            val oldHead = CanonicalMessageV2SegmentAlgebra.head(segments)
            val window = if (oldHead != null && oldHead.highSeq > written0.highSeq && CanonicalMessageV2SegmentAlgebra.joins(oldHead, written0)) {
                written0.copy(highSeq = oldHead.highSeq, headAtVerify = oldHead.headAtVerify)
            } else {
                written0
            }
            val unchanged = segments.firstOrNull { it.source.rootsHead && it.sameRangeAs(window) }
            val below = segments.filter { it.highSeq + 1L < window.effectiveLowSeq }
            val islands = segments.filterNot { it.source.rootsHead || it in below }
            val above = islands.filter { it.effectiveLowSeq > window.highSeq + 1L }
            (islands - above.toSet()).fold((below + above + (unchanged ?: window)).sortedBy { it.lowSeq }) { acc, reached ->
                if (reached.highSeq <= window.highSeq && reached.effectiveLowSeq >= window.effectiveLowSeq) {
                    acc
                } else {
                    CanonicalMessageV2SegmentAlgebra.union(acc, reached)
                }
            }
        }
        replaceSegmentsInsideTransaction(scope, before, segments)
    }

    override suspend fun clearScope(scope: SyncScopeKey): Set<SyncScopeKey> {
        requireV2Scope(scope)
        val clearedScopes = mutableSetOf<SyncScopeKey>()
        database.transaction {
            evictScopeAndDependentRepliesInsideTransaction(scope, clearedScopes)
        }
        (clearedScopes + scope).forEach { evicted ->
            scopeInvalidationBus.emit(
                partition = evicted.partition,
                scopeKind = evicted.scopeKind,
                scopeId = evicted.scopeId,
                reason = MessageSyncScopeChangeReason.ScopeEvicted,
            )
        }
        if (clearedScopes.isNotEmpty()) {
            runCatchingPreservingCancellation { RaftImageCacheHooks.clearAttachmentImageCaches() }
        }
        return clearedScopes
    }

    override suspend fun clearPartition(partition: DurablePartitionKey) {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        database.transaction {
            queries.clearCanonicalFactsForPartition(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
            )
            queries.clearSyncCursorsForPartition(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
            )
            queries.clearMessageViewerOverlaysForPartition(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
            )
            queries.clearSegmentsForPartition(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
            )
            queries.clearMessagePreviewsForPartition(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
            )
            // The partition's reply summaries (schema v13) go with its messages. The table has no
            // environment or consumer column: its rows are the V2 partition's, by server + principal.
            queries.deleteThreadReplySummariesForServerPrincipal(
                serverId = partition.serverId,
                principalId = partition.principalId,
            )
            // The write revision is kept on purpose: a request that read it before this clear must never
            // overwrite a fact written after it, so the counter never restarts.
        }
        scopeInvalidationBus.emit(
            partition = partition,
            scopeKind = null,
            scopeId = null,
            reason = MessageSyncScopeChangeReason.PartitionCleared,
        )
        runCatchingPreservingCancellation { RaftImageCacheHooks.clearAttachmentImageCaches() }
    }

    override suspend fun clearHeadVerification(partition: DurablePartitionKey) {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        database.transaction {
            queries.clearHeadAtVerifyForPartition(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
            )
            queries.clearHasLoadedNewestForPartition(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
            )
        }
    }

    override suspend fun baselinedScopeKinds(partition: DurablePartitionKey, scopeId: SyncScopeId): List<String> {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        requireOpaqueDurableIdentity("scopeId", scopeId)
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.selectSyncCursorScopeKindsForScopeId(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
                scopeId = scopeId,
            ).executeAsList()
        }
    }

    override suspend fun knownPartitions(): List<DurablePartitionKey> =
        RaftStoreThreading.runOffStoreDispatcher {
            database.queries.selectCanonicalMessageV2Partitions(
                consumerId = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
                consumerId_ = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
                consumerId__ = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
                consumerId___ = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
                consumerId____ = SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID,
            ).executeAsList().map { row ->
                DurablePartitionKey(
                    environmentId = row.environmentId,
                    serverId = row.serverId,
                    principalId = row.principalId,
                    consumerId = row.consumerId,
                )
            }
        }

    override suspend fun upsertPreviews(
        scope: SyncScopeKey,
        previews: List<MessagePreviewRecord>,
        knownReplyCount: Int?,
    ): CanonicalMessageV2PreviewWriteResult {
        requireV2Scope(scope)
        val writtenIds = mutableSetOf<String>()
        val hydrationNeededIds = mutableSetOf<String>()
        val evictedScopes = mutableSetOf<SyncScopeKey>()
        database.transaction {
            previews.forEach { rawPreview ->
                val cleanId = rawPreview.id.trim().takeIf { it.isNotEmpty() } ?: return@forEach
                val incoming = rawPreview.copy(
                    id = cleanId,
                    bodyRevision = normalizeCanonicalBodyRevision(rawPreview.bodyRevision),
                    createdAt = normalizeCanonicalTimestamp(rawPreview.createdAt) ?: rawPreview.createdAt?.trim()?.takeIf { it.isNotEmpty() },
                    updatedAt = normalizeCanonicalTimestamp(rawPreview.updatedAt),
                    attachmentCount = rawPreview.attachmentCount.coerceAtLeast(0),
                )
                val incomingSnapshot = incoming.toVersionSnapshot()
                // 1. Compare against any canonical fact in messageEntity (NEVER write to messageEntity!).
                val storedCanonicalRow = selectStoredFactInsideTransaction(scope, cleanId)
                if (storedCanonicalRow != null) {
                    val storedCanonical = decodeStoredFact(scope, cleanId, storedCanonicalRow.canonicalFactJson)
                    val storedUnknown = decodeUnknownFields(scope, cleanId, storedCanonicalRow.unknownFields)
                    val canonicalSnapshot = storedCanonical.fact.toVersionSnapshot(
                        completeness = if (storedUnknown.isEmpty()) {
                            MessageFactCompleteness.CanonicalFull
                        } else {
                            MessageFactCompleteness.PartialRealtime
                        },
                    )
                    when (evaluateVersionFirstMerge(canonicalSnapshot, incomingSnapshot)) {
                        MessageVersionMergeDecision.KeepStored,
                        is MessageVersionMergeDecision.MergeSameVersion,
                        -> return@forEach

                        MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration -> {
                            // B1 / C non-body guard: keep stored canonical body untouched while marking
                            // needsFullHydration=1 for background silent metadata refresh.
                            upsertPreviewRowInsideTransaction(
                                scope = scope,
                                preview = incoming.copy(
                                    content = storedCanonical.fact.content,
                                    truncated = false,
                                    needsFullHydration = true,
                                ),
                            )
                            writtenIds += cleanId
                            hydrationNeededIds += cleanId
                        }

                        MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate,
                        is MessageVersionMergeDecision.AcceptIncoming,
                        -> {
                            upsertPreviewRowInsideTransaction(
                                scope = scope,
                                preview = incoming.copy(needsFullHydration = true),
                            )
                            writtenIds += cleanId
                            hydrationNeededIds += cleanId
                        }
                    }
                    return@forEach
                }

                // 2. No canonical row exists: merge against any existing isolated preview row.
                val existingPreview = queries.selectMessagePreviewInScope(
                    environmentId = scope.environmentId,
                    serverId = scope.serverId,
                    principalId = scope.principalId,
                    consumerId = scope.consumerId,
                    scopeKind = scope.scopeKind,
                    scopeId = scope.scopeId,
                    id = cleanId,
                ).executeAsOneOrNull()?.toRecord()
                when (val decision = evaluateVersionFirstMerge(existingPreview?.toVersionSnapshot(), incomingSnapshot)) {
                    MessageVersionMergeDecision.KeepStored -> return@forEach
                    MessageVersionMergeDecision.KeepStoredBodyMarkNeedsFullHydration -> {
                        val kept = existingPreview ?: incoming
                        upsertPreviewRowInsideTransaction(
                            scope = scope,
                            preview = kept.copy(
                                updatedAt = incoming.updatedAt ?: kept.updatedAt,
                                needsFullHydration = true,
                                writtenAtMs = maxOf(kept.writtenAtMs, incoming.writtenAtMs),
                            ),
                        )
                        writtenIds += cleanId
                        hydrationNeededIds += cleanId
                    }
                    MessageVersionMergeDecision.ReplaceDisplayedBodyWithPreviewAndHydrate -> {
                        upsertPreviewRowInsideTransaction(
                            scope = scope,
                            preview = incoming.copy(needsFullHydration = true),
                        )
                        writtenIds += cleanId
                        hydrationNeededIds += cleanId
                    }
                    is MessageVersionMergeDecision.AcceptIncoming -> {
                        val needsHydration = incoming.needsFullHydration || decision.needsFullHydration
                        upsertPreviewRowInsideTransaction(
                            scope = scope,
                            preview = incoming.copy(needsFullHydration = needsHydration),
                        )
                        writtenIds += cleanId
                        if (needsHydration) hydrationNeededIds += cleanId
                    }
                    is MessageVersionMergeDecision.MergeSameVersion -> {
                        if (decision.incomingWinsBody) {
                            val needsHydration = incoming.needsFullHydration || (existingPreview?.needsFullHydration == true)
                            upsertPreviewRowInsideTransaction(
                                scope = scope,
                                preview = incoming.copy(needsFullHydration = needsHydration),
                            )
                            writtenIds += cleanId
                            if (needsHydration) hydrationNeededIds += cleanId
                        }
                    }
                }
            }

            // Enforce per-scope retention cap on messagePreviewEntity as well.
            pruneScopePreviewsInsideTransaction(scope)

            // Soft knownReplyCount hint on syncCursorEntity ONLY (never writes messageSegmentEntity.reachesOldest!).
            if (knownReplyCount != null && knownReplyCount >= 0) {
                queries.updateSyncCursorKnownReplyCount(
                    knownReplyCount = knownReplyCount.toLong(),
                    environmentId = scope.environmentId,
                    serverId = scope.serverId,
                    principalId = scope.principalId,
                    consumerId = scope.consumerId,
                    scopeKind = scope.scopeKind,
                    scopeId = scope.scopeId,
                )
            }

            evictedScopes += prunePartitionInsideTransaction(scope.partition)
        }
        if (writtenIds.isNotEmpty() || (knownReplyCount != null && knownReplyCount >= 0)) {
            scopeInvalidationBus.emit(
                partition = scope.partition,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
                reason = MessageSyncScopeChangeReason.PreviewWrite,
                touchedMessageIds = writtenIds.toSet(),
            )
        }
        evictedScopes.forEach { evicted ->
            scopeInvalidationBus.emit(
                partition = evicted.partition,
                scopeKind = evicted.scopeKind,
                scopeId = evicted.scopeId,
                reason = MessageSyncScopeChangeReason.RetentionPruned,
            )
        }
        return CanonicalMessageV2PreviewWriteResult(
            writtenIds = writtenIds,
            hydrationNeededIds = hydrationNeededIds,
            evictedScopes = evictedScopes,
        )
    }

    override suspend fun readPreviews(scope: SyncScopeKey): List<MessagePreviewRecord> {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.selectMessagePreviewsForScope(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
            ).executeAsList().map { it.toRecord() }
        }
    }

    override suspend fun readPreviewById(
        partition: DurablePartitionKey,
        messageId: String,
    ): List<ScopedMessagePreviewCandidate> {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        if (messageId.isBlank() || messageId != messageId.trim()) return emptyList()
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.selectMessagePreviewByIdInPartition(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
                id = messageId,
            ).executeAsList().map { row ->
                ScopedMessagePreviewCandidate(
                    scopeKind = row.scopeKind,
                    scopeId = row.scopeId,
                    preview = row.toRecord(),
                )
            }
        }
    }

    override suspend fun readKnownReplyCount(scope: SyncScopeKey): Int? {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher { selectHeader(scope)?.knownReplyCount?.toInt() }
    }

    override suspend fun reconcileServerVisibleScopes(
        partition: DurablePartitionKey,
        authoritativeVisibleScopeIds: Set<SyncScopeId>,
    ): Set<SyncScopeKey> {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        val evictedScopes = mutableSetOf<SyncScopeKey>()
        database.transaction {
            val storedTopLevelScopes = queries.selectTopLevelScopesForPartition(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
                environmentId_ = partition.environmentId,
                serverId_ = partition.serverId,
                principalId_ = partition.principalId,
                consumerId_ = partition.consumerId,
            ).executeAsList()
            storedTopLevelScopes.forEach { row ->
                if (row.scopeId !in authoritativeVisibleScopeIds) {
                    val scope = SyncScopeKey(
                        partition = partition,
                        scopeId = row.scopeId,
                        scopeKind = row.scopeKind,
                    )
                    evictScopeAndDependentRepliesInsideTransaction(scope, evictedScopes)
                }
            }
            // Also evict any cached reply-thread scope whose parent channel/DM is absent from the
            // authoritative server channel list (even if the parent channel itself was never cached).
            val storedThreadScopes = queries.selectThreadScopesWithParentForPartition(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
            ).executeAsList()
            storedThreadScopes.forEach { row ->
                val parentId = row.parentScopeId ?: return@forEach
                if (parentId !in authoritativeVisibleScopeIds) {
                    val threadScope = SyncScopeKey(
                        partition = partition,
                        scopeId = row.scopeId,
                        scopeKind = row.scopeKind,
                    )
                    evictScopeAndDependentRepliesInsideTransaction(threadScope, evictedScopes)
                }
            }
        }
        evictedScopes.forEach { evicted ->
            scopeInvalidationBus.emit(
                partition = evicted.partition,
                scopeKind = evicted.scopeKind,
                scopeId = evicted.scopeId,
                reason = MessageSyncScopeChangeReason.ScopeEvicted,
            )
        }
        if (evictedScopes.isNotEmpty()) {
            runCatchingPreservingCancellation { RaftImageCacheHooks.clearAttachmentImageCaches() }
        }
        return evictedScopes
    }

    override suspend fun clearStaleThreadPreviewsOnMaterializedId(
        partition: DurablePartitionKey,
        oldThreadScopeId: SyncScopeId,
        newThreadScopeId: SyncScopeId,
    ): Int {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        if (oldThreadScopeId.isBlank() || newThreadScopeId.isBlank() || oldThreadScopeId == newThreadScopeId) return 0
        var deletedCount = 0
        database.transaction {
            val existing = queries.selectMessagePreviewsForScope(
                environmentId = partition.environmentId,
                serverId = partition.serverId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
                scopeKind = "thread",
                scopeId = oldThreadScopeId,
            ).executeAsList()
            deletedCount = existing.size
            if (deletedCount > 0) {
                queries.clearMessagePreviewsForScope(
                    environmentId = partition.environmentId,
                    serverId = partition.serverId,
                    principalId = partition.principalId,
                    consumerId = partition.consumerId,
                    scopeKind = "thread",
                    scopeId = oldThreadScopeId,
                )
            }
        }
        if (deletedCount > 0) {
            scopeInvalidationBus.emit(
                partition = partition,
                scopeKind = "thread",
                scopeId = oldThreadScopeId,
                reason = MessageSyncScopeChangeReason.PreviewWrite,
            )
        }
        return deletedCount
    }

    override suspend fun recordHiddenForMeOverlay(
        scope: SyncScopeKey,
        messageId: String,
    ): Boolean {
        requireV2Scope(scope)
        val cleanId = messageId.trim().takeIf { it.isNotEmpty() } ?: return false
        var inserted = false
        database.transaction {
            val existing = queries.selectMessageViewerOverlay(
                serverId = scope.serverId,
                environmentId = scope.environmentId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
                subjectKind = "message",
                subjectId = cleanId,
                overlayKind = "hidden_for_me",
            ).executeAsOneOrNull()
            if (existing == null) {
                queries.insertMessageViewerOverlay(
                    environmentId = scope.environmentId,
                    serverId = scope.serverId,
                    principalId = scope.principalId,
                    consumerId = scope.consumerId,
                    scopeKind = scope.scopeKind,
                    scopeId = scope.scopeId,
                    subjectKind = "message",
                    subjectId = cleanId,
                    overlayKind = "hidden_for_me",
                    overlayVersion = 1L,
                    completeness = "complete",
                    payloadJson = """{"hiddenForMe":true}""",
                )
                inserted = true
            }
        }
        if (inserted) {
            scopeInvalidationBus.emit(
                partition = scope.partition,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
                reason = MessageSyncScopeChangeReason.ViewerOverlayWrite,
                touchedMessageIds = setOf(cleanId),
            )
        }
        return inserted
    }

    override suspend fun readHiddenForMeMessageIds(scope: SyncScopeKey): Set<String> {
        requireV2Scope(scope)
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.selectHiddenForMeMessageIdsInScope(
                serverId = scope.serverId,
                environmentId = scope.environmentId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
            ).executeAsList().toSet()
        }
    }

    override suspend fun isMessageHiddenForMeInPartition(
        partition: DurablePartitionKey,
        messageId: String,
    ): Boolean {
        require(partition.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID)
        val cleanId = messageId.trim().takeIf { it.isNotEmpty() } ?: return false
        return RaftStoreThreading.runOffStoreDispatcher {
            database.queries.countHiddenForMeOverlayInPartition(
                serverId = partition.serverId,
                environmentId = partition.environmentId,
                principalId = partition.principalId,
                consumerId = partition.consumerId,
                subjectId = cleanId,
            ).executeAsOne() > 0L
        }
    }

    private fun upsertPreviewRowInsideTransaction(scope: SyncScopeKey, preview: MessagePreviewRecord) {
        database.queries.upsertMessagePreview(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            scopeId = scope.scopeId,
            id = preview.id,
            content = preview.content,
            senderId = preview.senderId,
            senderName = preview.senderName,
            senderType = preview.senderType,
            createdAt = preview.createdAt,
            updatedAt = preview.updatedAt,
            bodyRevision = preview.bodyRevision,
            truncated = if (preview.truncated) 1L else 0L,
            attachmentCount = preview.attachmentCount.toLong(),
            needsFullHydration = if (preview.needsFullHydration) 1L else 0L,
            source = preview.source.wire,
            writtenAtMs = preview.writtenAtMs,
        )
    }

    private fun cleanupSupersededPreviewInsideTransaction(
        scope: SyncScopeKey,
        writtenFact: CanonicalMessageNodeV2,
        previousCanonicalBody: String?,
        incomingUnknown: Set<MessageAggregateField>,
    ) {
        val existingPreview = database.queries.selectMessagePreviewInScope(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            scopeId = scope.scopeId,
            id = writtenFact.id,
        ).executeAsOneOrNull() ?: return
        val previewRecord = existingPreview.toRecord()
        val canonicalSnapshot = writtenFact.toVersionSnapshot(
            completeness = if (incomingUnknown.isEmpty()) {
                MessageFactCompleteness.CanonicalFull
            } else {
                MessageFactCompleteness.PartialRealtime
            },
        )
        val decision = evaluateVersionFirstMerge(previewRecord.toVersionSnapshot(), canonicalSnapshot)
        val shouldDeletePreview = when (decision) {
            is MessageVersionMergeDecision.AcceptIncoming -> decision.deletePreview
            is MessageVersionMergeDecision.MergeSameVersion -> decision.deletePreview
            else -> false
        }
        if (shouldDeletePreview) {
            database.queries.deleteMessagePreviewInScope(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
                id = writtenFact.id,
            )
            if (previewRecord.needsFullHydration && previousCanonicalBody != null) {
                MessageSyncEngineMetrics.recordPreviewRefetchResult(
                    previousCanonicalBody = previousCanonicalBody,
                    refetchedCanonicalBody = writtenFact.content,
                    scopeKind = scope.scopeKind,
                    scopeId = scope.scopeId,
                    messageId = writtenFact.id,
                )
            }
        }
    }

    private fun pruneScopePreviewsInsideTransaction(scope: SyncScopeKey) {
        val excessIds = database.queries.selectMessagePreviewIdsBeyondLimit(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            scopeId = scope.scopeId,
            value = retention.maxFactsPerScope.toLong(),
        ).executeAsList()
        excessIds.forEach { previewId ->
            database.queries.deleteMessagePreviewInScope(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                scopeId = scope.scopeId,
                id = previewId,
            )
        }
    }

    /**
     * Per-scope cap: keeps the newest [CanonicalMessageV2RetentionPolicy.maxFactsPerScope] facts (pinned
     * thread roots excluded). When it removes facts the window no longer reaches [cursor]'s oldest edge,
     * so it returns the cursor to commit instead (task #168 — the adjacent page writer's surviving-oldest
     * rule): its oldest edge is the oldest fact newer than everything pruned, and `hasLoadedOldest` is
     * cleared. `null` = nothing was pruned; commit [cursor] as it is.
     */
    /**
     * Segment-aware per-scope retention (design §6; applyCoverage). Pinned thread roots never count and are
     * never deleted. In order:
     * 1. more than [CanonicalMessageV2RetentionPolicy.maxSegmentsPerScope] segments: the least recently
     *    verified non-head segments go, with their facts;
     * 2. over [CanonicalMessageV2RetentionPolicy.maxFactsPerScope] facts: the oldest loose facts beyond
     *    [CanonicalMessageV2RetentionPolicy.looseFactAllowancePerScope];
     * 3. then whole non-head segments, least recently verified first;
     * 4. then the head's oldest facts: the head then starts above them and no longer reaches the oldest.
     * Returns the segments to store.
     */
    private fun pruneScopeBySegmentsInsideTransaction(
        scope: SyncScopeKey,
        segments: List<CanonicalMessageV2Segment>,
    ): List<CanonicalMessageV2Segment> {
        val count = database.queries.countUnpinnedFactsInScope(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            channelId = scope.scopeId,
        ).executeAsOne()
        if (count <= retention.maxFactsPerScope && segments.size <= retention.maxSegmentsPerScope) return segments
        val facts = database.queries.selectUnpinnedFactSeqsInScope(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            channelId = scope.scopeId,
        ).executeAsList().map { it.id to it.seq }.toMutableList()
        fun delete(victims: List<Pair<String, Long>>) {
            victims.forEach { (id, _) ->
                database.queries.deleteCanonicalFactInScope(
                    id = id,
                    environmentId = scope.environmentId,
                    serverId = scope.serverId,
                    principalId = scope.principalId,
                    consumerId = scope.consumerId,
                    scopeKind = scope.scopeKind,
                    channelId = scope.scopeId,
                )
            }
            facts.removeAll(victims.toSet())
        }
        val head = CanonicalMessageV2SegmentAlgebra.head(segments)
        val live = segments.toMutableList()
        fun leastRecentlyVerified(): CanonicalMessageV2Segment? = live
            .filter { it != head }
            .minWithOrNull(compareBy<CanonicalMessageV2Segment> { it.verifiedAtMs }.thenBy { it.lowSeq })
        fun dropSegment(victim: CanonicalMessageV2Segment) {
            delete(facts.filter { (_, seq) -> seq in victim })
            live.remove(victim)
        }
        // 1. segment cap
        while (live.size > retention.maxSegmentsPerScope) dropSegment(leastRecentlyVerified() ?: break)
        // 2. loose facts beyond the allowance, oldest first
        val looseExcess = facts.filter { (_, seq) -> CanonicalMessageV2SegmentAlgebra.memberOf(live, seq) == null }
            .let { loose -> loose.take((loose.size - retention.looseFactAllowancePerScope).coerceAtLeast(0)) }
        delete(looseExcess.take((facts.size - retention.maxFactsPerScope).coerceAtLeast(0)))
        // 3. whole non-head segments
        while (facts.size > retention.maxFactsPerScope) dropSegment(leastRecentlyVerified() ?: break)
        // 4. the head's low end
        val over = facts.size - retention.maxFactsPerScope
        if (over > 0 && head != null) {
            val trimmed = facts.filter { (_, seq) -> seq in head }.take(over)
            if (trimmed.isNotEmpty()) {
                delete(trimmed)
                val cut = trimmed.maxOf { it.second }
                val trimmedHead = CanonicalMessageV2SegmentAlgebra.trimBelow(listOf(head), cut)
                live.remove(head)
                live += trimmedHead
            }
        }
        return live.sortedBy { it.lowSeq }
    }

    private class LegacyPrune(val cursor: PersistedCursor, val prunedThroughSeq: Long)

    /** Phase 2c: over the cap, a legacy write first drops islands, least recently verified first, with their facts. */
    private fun dropIslandsOverScopeCapInsideTransaction(scope: SyncScopeKey) {
        val before = selectSegmentsInsideTransaction(scope)
        if (before.all { it.source.rootsHead }) return
        val facts = database.queries.selectUnpinnedFactSeqsInScope(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            channelId = scope.scopeId,
        ).executeAsList().map { it.id to it.seq }.toMutableList()
        val live = before.toMutableList()
        while (facts.size > retention.maxFactsPerScope) {
            val victim = live.filterNot { it.source.rootsHead }
                .minWithOrNull(compareBy<CanonicalMessageV2Segment> { it.verifiedAtMs }.thenBy { it.lowSeq }) ?: break
            facts.filter { (_, seq) -> seq in victim }.forEach { fact ->
                database.queries.deleteCanonicalFactInScope(
                    id = fact.first,
                    environmentId = scope.environmentId,
                    serverId = scope.serverId,
                    principalId = scope.principalId,
                    consumerId = scope.consumerId,
                    scopeKind = scope.scopeKind,
                    channelId = scope.scopeId,
                )
                facts.remove(fact)
            }
            live.remove(victim)
        }
        if (live.size != before.size) replaceSegmentsInsideTransaction(scope, before, live)
    }

    private fun pruneScopeInsideTransaction(scope: SyncScopeKey, cursor: PersistedCursor): LegacyPrune? {
        val pruned = database.queries.selectCanonicalFactIdsBeyondLimit(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            channelId = scope.scopeId,
            value_ = retention.maxFactsPerScope.toLong(),
        ).executeAsList()
        if (pruned.isEmpty()) return null
        pruned.forEach { fact ->
            database.queries.deleteCanonicalFactInScope(
                id = fact.id,
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                scopeKind = scope.scopeKind,
                channelId = scope.scopeId,
            )
        }
        val newestPruned = pruned.maxOf { it.seq }
        val survivingOldest = database.queries.selectOldestCanonicalFactSeqAbove(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            channelId = scope.scopeId,
            seq = newestPruned,
        ).executeAsOne().oldestSeq
        val oldest = listOfNotNull(cursor.oldestLoadedSeq, survivingOldest).maxOrNull()
        return LegacyPrune(cursor.copy(oldestLoadedSeq = oldest, hasLoadedOldest = false), newestPruned)
    }

    /**
     * A reply-thread write is a use of its parent scope (task #168 step 3): the parent channel / DM
     * cursor's `updatedAtMs` moves with it, in the same transaction, so a thread write can never make
     * its own parent the least-recently-written scope and cascade-evict itself with it.
     */
    private fun touchParentScopeInsideTransaction(
        scope: SyncScopeKey,
        cursor: PersistedCursor,
        atMs: Long = now(),
    ) {
        if (scope.scopeKind != THREAD_SCOPE_KIND) return
        val parentKind = cursor.parentScopeKind ?: return
        val parentId = cursor.parentScopeId ?: return
        database.queries.touchSyncCursorUserAccess(
            atMs = atMs,
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = parentKind,
            scopeId = parentId,
        )
    }

    /**
     * Partition retention (task #168 step 3: thread scopes have their own budget). Scopes are ranked
     * most recently used first: by `lastUserAccessAtMs` (schema v10; a never-opened scope ranks last), then
     * `updatedAtMs`. Every legacy write sets both to the same value, so legacy scopes rank exactly as they
     * did by `updatedAtMs`. Evicted in this order:
     * 1. `ttl`: any scope not used (opened, or for a never-opened scope written) within
     *    [CanonicalMessageV2RetentionPolicy.scopeTtlMs];
     * 2. `thread_cap`: thread scopes beyond [CanonicalMessageV2RetentionPolicy.maxThreadScopesPerPartition],
     *    least recently written first — never a channel to make room for a thread;
     * 3. `fact_cap` / `byte_cap`: while the partition is over a cap, the least recently written
     *    THREAD scope goes first;
     * 4. channel / DM scopes, newest first, exactly as before threads existed: a scope is kept while it
     *    fits [CanonicalMessageV2RetentionPolicy.maxScopesPerPartition] (counting channel / DM scopes
     *    only) and the remaining fact / byte budget (`scope_cap` / `fact_cap` / `byte_cap`).
     * Evicting a channel / DM also evicts the reply threads that depend on it (`parent_evicted`).
     */
    private fun prunePartitionInsideTransaction(partition: DurablePartitionKey): Set<SyncScopeKey> {
        val cutoff = now() - retention.scopeTtlMs
        val evictedScopes = mutableSetOf<SyncScopeKey>()
        val previewStatsByScope = database.queries.selectPreviewRetentionStatsForPartition(
            environmentId = partition.environmentId,
            serverId = partition.serverId,
            principalId = partition.principalId,
            consumerId = partition.consumerId,
        ).executeAsList().associate { row ->
            SyncScopeKey(partition = partition, scopeId = row.scopeId, scopeKind = row.scopeKind) to
                (row.previewCount to row.byteCount.toDouble())
        }
        val stats = database.queries.selectCanonicalScopeRetentionStats(
            environmentId = partition.environmentId,
            serverId = partition.serverId,
            principalId = partition.principalId,
            consumerId = partition.consumerId,
        ).executeAsList().map { row ->
            val key = SyncScopeKey(partition = partition, scopeId = row.scopeId, scopeKind = row.scopeKind)
            val previewExtra = previewStatsByScope[key]
            ScopeRetentionStats(
                scope = key,
                updatedAtMs = row.updatedAtMs,
                lastUserAccessAtMs = row.lastUserAccessAtMs,
                factCount = row.factCount + (previewExtra?.first ?: 0L),
                byteCount = row.byteCount + (previewExtra?.second ?: 0.0),
            )
        }.withDependentAccessRank()
        val pinnedScopes = resolvePinnedScopesInsideTransaction(partition, stats)
        fun evict(stat: ScopeRetentionStats, reason: String) {
            if (stat.scope in evictedScopes || stat.scope in pinnedScopes) return
            logEviction(stat.scope, reason)
            val before = evictedScopes.toSet()
            evictScopeAndDependentRepliesInsideTransaction(stat.scope, evictedScopes)
            (evictedScopes - before - stat.scope).forEach { logEviction(it, "parent_evicted") }
        }

        // 1. ttl (never evict a conversation currently being observed on screen)
        stats
            .filter { it.scope !in pinnedScopes && (it.lastUserAccessAtMs ?: it.updatedAtMs) < cutoff }
            .forEach { evict(it, "ttl") }
        // 2. thread cap (stats are newest first; actively observed threads stay pinned and
        //    only unpinned threads are pruned to stay within budget)
        val threads = stats.filter { it.scope.scopeKind == THREAD_SCOPE_KIND && it.scope !in evictedScopes }
        val pinnedThreadCount = threads.count { it.scope in pinnedScopes }
        val unpinnedThreadBudget = (retention.maxThreadScopesPerPartition - pinnedThreadCount).coerceAtLeast(0)
        threads
            .filter { it.scope !in pinnedScopes }
            .drop(unpinnedThreadBudget)
            .forEach { evict(it, "thread_cap") }
        // 3. fact / byte pressure is relieved by unpinned threads first, least recently written first.
        fun live() = stats.filter { it.scope !in evictedScopes }
        while (true) {
            val alive = live()
            val reason = when {
                alive.sumOf { it.factCount } > retention.maxFactsPerPartition -> "fact_cap"
                alive.sumOf { it.byteCount } > retention.maxBytesPerPartition -> "byte_cap"
                else -> null
            } ?: break
            val victim = alive.lastOrNull { it.scope.scopeKind == THREAD_SCOPE_KIND && it.scope !in pinnedScopes } ?: break
            evict(victim, reason)
        }
        // 4. channel / DM scopes: reserve budget for actively observed scopes (and parents of
        //    actively observed reply threads), then apply the greedy LRU pass to unpinned scopes.
        val keptThreads = live().filter { it.scope.scopeKind == THREAD_SCOPE_KIND }
        val liveTopLevel = stats.filter { it.scope.scopeKind != THREAD_SCOPE_KIND && it.scope !in evictedScopes }
        val pinnedTopLevel = liveTopLevel.filter { it.scope in pinnedScopes }
        var retainedScopes = pinnedTopLevel.size
        var retainedFacts = keptThreads.sumOf { it.factCount } + pinnedTopLevel.sumOf { it.factCount }
        var retainedBytes = keptThreads.sumOf { it.byteCount } + pinnedTopLevel.sumOf { it.byteCount }
        liveTopLevel.filter { it.scope !in pinnedScopes }.forEach { stat ->
            if (stat.scope in evictedScopes) return@forEach
            val reason = when {
                retainedScopes >= retention.maxScopesPerPartition -> "scope_cap"
                retainedFacts + stat.factCount > retention.maxFactsPerPartition -> "fact_cap"
                retainedBytes + stat.byteCount > retention.maxBytesPerPartition -> "byte_cap"
                else -> null
            }
            if (reason == null) {
                retainedScopes += 1
                retainedFacts += stat.factCount
                retainedBytes += stat.byteCount
            } else {
                evict(stat, reason)
            }
        }
        return evictedScopes
    }

    /**
     * Resolves every scope inside [partition] that is currently actively observed on screen, plus
     * the parent channel/DM scope of any actively observed reply thread so parent eviction cannot
     * cascade-delete an open thread (`parent_evicted`).
     */
    private fun resolvePinnedScopesInsideTransaction(
        partition: DurablePartitionKey,
        stats: List<ScopeRetentionStats>,
    ): Set<SyncScopeKey> {
        val isObserved = scopeInvalidationBus.activeObservedMatcher(partition)
        val pinned = mutableSetOf<SyncScopeKey>()
        stats.forEach { stat ->
            if (isObserved(stat.scope)) {
                pinned += stat.scope
                if (stat.scope.scopeKind == THREAD_SCOPE_KIND) {
                    val header = selectHeader(stat.scope)
                    val parentKind = header?.parentScopeKind
                    val parentId = header?.parentScopeId
                    if (parentKind != null && parentId != null) {
                        pinned += SyncScopeKey(
                            partition = partition,
                            scopeId = parentId,
                            scopeKind = parentKind,
                        )
                    }
                }
            }
        }
        return pinned
    }

    private data class ScopeRetentionStats(
        val scope: SyncScopeKey,
        val updatedAtMs: Long,
        val lastUserAccessAtMs: Long?,
        val factCount: Long,
        val byteCount: Double,
    )

    /**
     * Message storage Phase 3a: a channel / DM header written only by realtime (never opened: access NULL, ranked
     * least recently used) may be the parent of a reply thread the user did open. Evicting the parent evicts its
     * replies too (`parent_evicted`), so a top-level scope ranks by the most recent access of itself OR any of its
     * reply threads. Thread scopes keep their own rank. Same order otherwise: accessed first (newest first), then
     * by last write; a legacy scope (no dependent thread) ranks exactly as before.
     */
    private fun List<ScopeRetentionStats>.withDependentAccessRank(): List<ScopeRetentionStats> {
        val threads = filter { it.scope.scopeKind == THREAD_SCOPE_KIND && it.lastUserAccessAtMs != null }
        if (threads.isEmpty()) return this
        val childAccessByParent = mutableMapOf<SyncScopeKey, Long>()
        threads.forEach { thread ->
            val header = selectHeader(thread.scope) ?: return@forEach
            val parentKind = header.parentScopeKind ?: return@forEach
            val parentId = header.parentScopeId ?: return@forEach
            val parent = SyncScopeKey(partition = thread.scope.partition, scopeId = parentId, scopeKind = parentKind)
            val access = checkNotNull(thread.lastUserAccessAtMs)
            childAccessByParent[parent] = maxOf(childAccessByParent[parent] ?: access, access)
        }
        if (childAccessByParent.isEmpty()) return this
        return map { stat ->
            val childAccess = childAccessByParent[stat.scope] ?: return@map stat
            stat.copy(lastUserAccessAtMs = maxOf(stat.lastUserAccessAtMs ?: childAccess, childAccess))
        }.sortedWith(
            compareBy<ScopeRetentionStats> { it.lastUserAccessAtMs == null }
                .thenByDescending { it.lastUserAccessAtMs ?: Long.MIN_VALUE }
                .thenByDescending { it.updatedAtMs }
                .thenBy { it.scope.scopeKind }
                .thenBy { it.scope.scopeId },
        )
    }

    private fun logEviction(scope: SyncScopeKey, reason: String) {
        logger(
            "outcome=scope_evicted server=${scope.serverId} scope=${scope.scopeId} " +
                "scopeKind=${scope.scopeKind} reason=$reason",
        )
    }

    private fun evictScopeAndDependentRepliesInsideTransaction(
        scope: SyncScopeKey,
        evictedScopes: MutableSet<SyncScopeKey>,
    ) {
        if (!evictedScopes.add(scope)) return
        if (scope.scopeKind != "thread") {
            database.queries.selectReplyScopesDependingOnParent(
                environmentId = scope.environmentId,
                serverId = scope.serverId,
                principalId = scope.principalId,
                consumerId = scope.consumerId,
                parentScopeKind = scope.scopeKind,
                parentScopeId = scope.scopeId,
            ).executeAsList().forEach { dependent ->
                val replyScope = SyncScopeKey(
                    partition = scope.partition,
                    scopeId = dependent.scopeId,
                    scopeKind = dependent.scopeKind,
                )
                if (evictedScopes.add(replyScope)) clearScopeInsideTransaction(replyScope)
            }
        }
        clearScopeInsideTransaction(scope)
    }

    private fun clearScopeInsideTransaction(scope: SyncScopeKey) {
        database.queries.clearCanonicalFactsForScope(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            channelId = scope.scopeId,
        )
        database.queries.deleteSyncCursorForScope(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            scopeId = scope.scopeId,
        )
        database.queries.deleteMessageViewerOverlaysForScope(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            scopeId = scope.scopeId,
        )
        database.queries.clearSegmentsForScope(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            scopeId = scope.scopeId,
        )
        database.queries.clearMessagePreviewsForScope(
            environmentId = scope.environmentId,
            serverId = scope.serverId,
            principalId = scope.principalId,
            consumerId = scope.consumerId,
            scopeKind = scope.scopeKind,
            scopeId = scope.scopeId,
        )
        // The reply summaries of the conversation's parents (schema v13, keyed by the replies page =
        // server + principal + parent scope) go with its messages. A thread scope is no replies page.
        if (scope.scopeKind != THREAD_SCOPE_KIND) {
            database.queries.deleteThreadReplySummariesForPage(
                serverId = scope.serverId,
                principalId = scope.principalId,
                parentScopeKind = scope.scopeKind,
                parentScopeId = scope.scopeId,
            )
        }
    }
}

@RaftCoreInternalApi data class CanonicalMessageV2RetentionPolicy(
    val maxFactsPerScope: Int = 500,
    /** Segment-aware scope retention (applyCoverage): at most this many segments per scope. */
    val maxSegmentsPerScope: Int = 32,
    /**
     * Segment-aware scope retention: loose facts (in no segment) up to this many are kept before a
     * segment is evicted; beyond it the oldest loose facts go first.
     */
    val looseFactAllowancePerScope: Int = minOf(100, maxFactsPerScope - 1),
    /** Channel / DM scopes only; thread scopes have [maxThreadScopesPerPartition]. */
    val maxScopesPerPartition: Int = 64,
    /** Reply-thread scopes (task #168 step 3); evicted before any channel / DM scope. */
    val maxThreadScopesPerPartition: Int = 24,
    val maxFactsPerPartition: Long = 20_000,
    val maxBytesPerPartition: Double = 32.0 * 1024.0 * 1024.0,
    val scopeTtlMs: Long = 30L * 24L * 60L * 60L * 1_000L,
) {
    init {
        require(maxFactsPerScope > 0)
        require(maxSegmentsPerScope > 0)
        require(looseFactAllowancePerScope in 0 until maxFactsPerScope)
        require(maxScopesPerPartition > 0)
        require(maxThreadScopesPerPartition > 0)
        require(maxFactsPerPartition >= maxFactsPerScope)
        require(maxBytesPerPartition > 0.0)
        require(scopeTtlMs > 0L)
    }
}

sealed interface AttachmentCommentsCacheLookupV2 {
    data object Unknown : AttachmentCommentsCacheLookupV2
    data class Loaded(val commentIds: List<String>) : AttachmentCommentsCacheLookupV2
}

/** Receiver-private typed read cache. A room-stripped null is represented by doing nothing. */
class AttachmentCommentsReadCacheV2 {
    private data class Entry(val parentScope: SyncScopeKey, val commentIds: List<String>)
    private val entries = mutableMapOf<AttachmentCommentsReadKeyV2, Entry>()

    fun put(key: AttachmentCommentsReadKeyV2, parentScope: SyncScopeKey, commentIds: List<String>) {
        require(key.partition == parentScope.partition)
        entries[key] = Entry(parentScope, commentIds.toList())
    }

    fun roomStrippedNull(key: AttachmentCommentsReadKeyV2) = Unit

    fun get(key: AttachmentCommentsReadKeyV2): AttachmentCommentsCacheLookupV2 =
        entries[key]?.let { AttachmentCommentsCacheLookupV2.Loaded(it.commentIds) }
            ?: AttachmentCommentsCacheLookupV2.Unknown

    fun invalidateParent(parentScope: SyncScopeKey) {
        entries.entries.removeAll { it.value.parentScope == parentScope }
    }
}

@RaftCoreInternalApi fun requireV2Scope(scope: SyncScopeKey) {
    require(scope.consumerId == SYNC_CORE_MESSAGES_V2_DURABLE_CONSUMER_ID) {
        "V2 must not read or write the V1 durable partition"
    }
}

private const val THREAD_SCOPE_KIND: String = "thread"

/**
 * The legacy window of a cursor as a segment: `[oldest, newest]`, or `[0, 0]` for an empty baseline
 * (both edges NULL, oldest reached). `null` = the cursor claims no window.
 */
@RaftCoreInternalApi fun PersistedCursor.legacyWindowSegment(
    verifiedAtMs: Long,
    source: CanonicalMessageV2SegmentSource = CanonicalMessageV2SegmentSource.Legacy,
): CanonicalMessageV2Segment? {
    val oldest = oldestLoadedSeq
    val newest = newestLoadedSeq
    return when {
        oldest != null && newest != null && oldest in 0L..newest ->
            CanonicalMessageV2Segment(oldest, newest, hasLoadedOldest, hasLoadedNewest, verifiedAtMs, source)
        oldest == null && newest == null && hasLoadedOldest ->
            CanonicalMessageV2Segment(0L, 0L, reachesOldest = true, headAtVerify = hasLoadedNewest, verifiedAtMs, source)
        else -> null
    }
}

/**
 * This cursor with its window columns mirroring [head] (the scope's head segment; `null` = no window). The
 * edges keep the legacy convention — they are seqs of stored facts ([headFactBounds]: the oldest / newest
 * stored fact inside the head's range), never a claim bound no message has; a head without a stored fact
 * (an empty baseline) has no edges. The flags are the head's.
 */
@RaftCoreInternalApi fun PersistedCursor.mirroring(head: CanonicalMessageV2Segment?, headFactBounds: Pair<Long, Long>?): PersistedCursor = when {
    head == null -> copy(oldestLoadedSeq = null, newestLoadedSeq = null, hasLoadedOldest = false, hasLoadedNewest = false)
    else -> copy(
        oldestLoadedSeq = headFactBounds?.first,
        newestLoadedSeq = headFactBounds?.second,
        hasLoadedOldest = head.reachesOldest,
        hasLoadedNewest = head.headAtVerify,
    )
}

private fun CanonicalMessageV2Segment.sameRangeAs(other: CanonicalMessageV2Segment): Boolean =
    lowSeq == other.lowSeq && highSeq == other.highSeq &&
        reachesOldest == other.reachesOldest && headAtVerify == other.headAtVerify

/** Task #14a: the `unknownFields` column value; `null` = every aggregate known. */
private fun encodeUnknownFields(fields: Set<MessageAggregateField>): String? =
    CANONICAL_MESSAGE_V2_ALLOWED_UNKNOWN_FRAME_AGGREGATES.filter { it in fields }.joinToString(",").ifEmpty { null }

/** This envelope with [fields] (allowed-unknown aggregates only) taken from [source]. */
/** The `$.fact.deletedAt` key as it appears in canonical bytes (pre-filter only; the decode decides). */
private const val RETRACTION_BYTES_MARKER = "\"deletedAt\":"

/** Non-empty attachments array prefix in compact canonical bytes (fail-safe pre-filter; decode decides). */
private const val NON_EMPTY_ATTACHMENTS_BYTES_MARKER = "\"attachments\":[{"

/** The `$.fact.systemSubtype` key as it appears in canonical bytes (pre-filter only; the decode decides). */
private const val SYSTEM_SUBTYPE_BYTES_MARKER = "\"systemSubtype\":"

/** Version-first metadata keys as they appear in canonical bytes (pre-filter only; the decode decides). */
private val VERSION_METADATA_BYTES_MARKERS = listOf(
    "\"bodyRevision\":",
    "\"editedAt\":",
    "\"updatedAt\":",
)

private fun CanonicalMessageNodeV2.toVersionSnapshot(
    completeness: MessageFactCompleteness,
): MessageVersionSnapshot = MessageVersionSnapshot(
    deletedAt = deletedAt,
    bodyRevision = bodyRevision,
    editedAt = editedAt,
    updatedAt = updatedAt,
    content = content,
    completeness = completeness,
    truncated = false,
    versionless = false,
)

private fun MessagePreviewRecord.toVersionSnapshot(): MessageVersionSnapshot = MessageVersionSnapshot(
    deletedAt = null,
    bodyRevision = bodyRevision,
    editedAt = null,
    updatedAt = updatedAt,
    content = content,
    completeness = MessageFactCompleteness.PreviewStub,
    truncated = truncated,
    versionless = bodyRevision == null && updatedAt == null,
)

private fun MessagePreviewEntity.toRecord(): MessagePreviewRecord = MessagePreviewRecord(
    id = id,
    content = content,
    senderId = senderId,
    senderName = senderName,
    senderType = senderType,
    createdAt = createdAt,
    updatedAt = updatedAt,
    bodyRevision = bodyRevision,
    truncated = truncated != 0L,
    attachmentCount = attachmentCount.toInt().coerceAtLeast(0),
    needsFullHydration = needsFullHydration != 0L,
    source = MessagePreviewSource.fromWire(source) ?: MessagePreviewSource.ActivityReply,
    writtenAtMs = writtenAtMs,
)

/**
 * Preserves monotonic version metadata (`bodyRevision`, `editedAt`, `updatedAt`) from [stored]
 * when a narrower canonical write omits them, without downgrading newer values.
 */
private fun CanonicalMessageEnvelopeV2.withMonotonicVersionMetadataFrom(
    stored: CanonicalMessageNodeV2,
): CanonicalMessageEnvelopeV2 {
    val keptRevision = when {
        fact.bodyRevision == null -> stored.bodyRevision
        stored.bodyRevision == null -> fact.bodyRevision
        compareCanonicalBodyRevision(fact.bodyRevision, stored.bodyRevision) >= 0 -> fact.bodyRevision
        else -> stored.bodyRevision
    }
    val keptEditedAt = pickLaterCanonicalTimestamp(fact.editedAt, stored.editedAt)
    val keptUpdatedAt = pickLaterCanonicalTimestamp(fact.updatedAt, stored.updatedAt)
    return if (
        keptRevision == fact.bodyRevision &&
        keptEditedAt == fact.editedAt &&
        keptUpdatedAt == fact.updatedAt
    ) {
        this
    } else {
        copy(
            fact = fact.copy(
                bodyRevision = keptRevision,
                editedAt = keptEditedAt,
                updatedAt = keptUpdatedAt,
            ),
        )
    }
}

private fun pickLaterCanonicalTimestamp(a: String?, b: String?): String? {
    if (a == null) return b
    if (b == null) return a
    val aMs = build.raft.app.model.parseRaftTimestampEpochMillisOrNull(a) ?: return b
    val bMs = build.raft.app.model.parseRaftTimestampEpochMillisOrNull(b) ?: return a
    return if (aMs >= bMs) a else b
}

/** [retracted] (the stored copy of this fact, known retracted) over a frame that does not know it. */
private fun CanonicalMessageEnvelopeV2.withStoredRetraction(retracted: CanonicalMessageNodeV2?): CanonicalMessageEnvelopeV2 =
    if (retracted == null || fact.deletedAt != null) {
        this
    } else {
        copy(
            fact = fact.copy(
                deletedAt = retracted.deletedAt,
                content = retracted.content,
                attachments = emptyList(),
                reactions = emptyList(),
            ),
        )
    }

/** Keeps the stored immutable `systemSubtype` when a narrower update frame omits it. */
private fun CanonicalMessageEnvelopeV2.withStoredSystemSubtype(systemSubtype: String?): CanonicalMessageEnvelopeV2 =
    if (systemSubtype == null || fact.systemSubtype != null) this else copy(fact = fact.copy(systemSubtype = systemSubtype))

/** The manifest-v8 optional action-card keys as they appear in canonical bytes (pre-filter only). */
private val ACTION_CARD_ONE_WAY_BYTES_MARKERS = listOf(
    "\"sourceServerId\":",
    "\"targetServerName\":",
    "\"confirmationVersion\":",
    "\"presentation\":",
    "\"expiresAt\":",
    "\"requesterUserId\":",
    "\"requesterAgentId\":",
    "\"closedAt\":",
    "\"closedBy\":",
    "\"handledBy\":",
    "\"seatOutcome\":",
    "\"state\":\"executed\"",
    "\"state\":\"closed\"",
    "\"state\":\"withdrawn\"",
    "\"state\":\"expired\"",
    "\"state\":\"declined\"",
)

private const val MESSAGE_CARD_BYTES_MARKER = "\"kind\":\"message-card\""

private val ACTION_CARD_TERMINAL_STATES = setOf("executed", "closed", "withdrawn", "expired", "declined")

private val ACTION_CARD_CLOSURE_KEYS = setOf("closedAt", "closedBy", "handledBy", "seatOutcome")

private val ACTION_CARD_ONE_WAY_KEYS = listOf(
    "sourceServerId",
    "targetServerName",
    "presentation",
    "expiresAt",
    "requesterUserId",
    "requesterAgentId",
    "closedAt",
    "closedBy",
    "handledBy",
    "seatOutcome",
)

private fun JsonObject.jsonStringOrNull(key: String): String? =
    (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

private fun JsonObject.jsonIntOrNull(key: String): Int? =
    (this[key] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

/**
 * [storedCard] (the stored copy of this card) under a frame card that may not know its optional
 * keys, or under a stale open copy (`prepared`, `frozen`, `reconfirm_required`, ...) arriving after
 * a terminal card mutation (`dm:@artin:#195`). A terminal card goes back to an open state only
 * when both copies carry `confirmationVersion` and the incoming one is strictly higher (a
 * reopened / reconfirmed card, web slock#18926): message-sync-core [isRegressingActionCardState],
 * the same rule the screen merge reads (`ThreadActionCard.isNewerThan`).
 */
private fun CanonicalMessageEnvelopeV2.withStoredActionCardKeys(
    storedCard: JsonObject?,
): CanonicalMessageEnvelopeV2 {
    val card = fact.actionMetadata?.takeIf { it.canonicalActionMetadataKindOrNull() == "action-card" } ?: return this
    if (storedCard == null || storedCard.canonicalActionMetadataKindOrNull() != "action-card") return this
    val storedVer = storedCard.jsonIntOrNull("confirmationVersion")?.takeIf { it >= 0 }
    val incomingVer = card.jsonIntOrNull("confirmationVersion")?.takeIf { it >= 0 }
    val storedState = storedCard.jsonStringOrNull("state")?.takeIf { it.isNotBlank() } ?: "prepared"
    val incomingState = card.jsonStringOrNull("state")?.takeIf { it.isNotBlank() } ?: "prepared"
    val isStaleOpenOverTerminal =
        isRegressingActionCardState(
            storedState = storedState,
            incomingState = incomingState,
            storedConfirmationVersion = storedVer,
            incomingConfirmationVersion = incomingVer,
        )
    val isLegitimateReopen =
        !isStaleOpenOverTerminal &&
            storedState.lowercase() in ACTION_CARD_TERMINAL_STATES &&
            incomingState.lowercase() !in ACTION_CARD_TERMINAL_STATES
    val primary = if (isStaleOpenOverTerminal) storedCard else card
    val fallback = if (isStaleOpenOverTerminal) card else storedCard
    val merged = LinkedHashMap<String, JsonElement>(primary.size + ACTION_CARD_ONE_WAY_KEYS.size + 1)
    primary.forEach { (k, v) -> merged[k] = v }
    for (key in ACTION_CARD_ONE_WAY_KEYS) {
        if (isLegitimateReopen && key in ACTION_CARD_CLOSURE_KEYS) continue
        val current = merged[key]
        val other = fallback[key]
        if ((current == null || current is JsonNull) && other != null && other !is JsonNull) {
            merged[key] = other
        }
    }
    val maxVer = listOfNotNull(incomingVer, storedVer).maxOrNull()
    if (maxVer != null) {
        merged["confirmationVersion"] = JsonPrimitive(maxVer)
    }
    val kept = JsonObject(merged)
    return if (kept == card) this else copy(fact = fact.copy(actionMetadata = kept))
}

/** Keeps the higher `message-card` revision when an older or unversioned card snapshot arrives out of order. */
private fun CanonicalMessageEnvelopeV2.withStoredMessageCardRevision(
    storedMessageCard: JsonObject?,
): CanonicalMessageEnvelopeV2 {
    val incomingCard = fact.actionMetadata?.takeIf { it.canonicalActionMetadataKindOrNull() == MESSAGE_CARD_KIND } ?: return this
    if (storedMessageCard == null || storedMessageCard.canonicalActionMetadataKindOrNull() != MESSAGE_CARD_KIND) return this
    val storedRev = storedMessageCard.jsonIntOrNull("revision")?.takeIf { it >= 1 } ?: return this
    val incomingRev = incomingCard.jsonIntOrNull("revision")?.takeIf { it >= 1 }
    return if (incomingRev == null || incomingRev < storedRev) {
        copy(fact = fact.copy(actionMetadata = storedMessageCard))
    } else {
        this
    }
}

private fun CanonicalMessageEnvelopeV2.withAggregatesFrom(
    source: CanonicalMessageEnvelopeV2,
    fields: Set<MessageAggregateField>,
): CanonicalMessageEnvelopeV2 =
    fields.fold(this) { merged, field ->
        when (field) {
            MessageAggregateField.SenderDescription ->
                merged.copy(fact = merged.fact.copy(senderDescription = source.fact.senderDescription))
            MessageAggregateField.Reactions -> merged.copy(fact = merged.fact.copy(reactions = source.fact.reactions))
            else -> error("$field is not an allowed unknown V2 aggregate")
        }
    }

private fun requireUnknownFieldsInFrame(
    envelopes: List<CanonicalMessageEnvelopeV2>,
    unknownFieldsByFactId: Map<String, Set<MessageAggregateField>>,
) {
    require(
        unknownFieldsByFactId.all { (id, fields) ->
            fields.isNotEmpty() && CANONICAL_MESSAGE_V2_ALLOWED_UNKNOWN_FRAME_AGGREGATES.containsAll(fields) &&
                envelopes.any { it.fact.id == id }
        },
    ) { "unknown V2 aggregates outside the allowed set or the frame" }
}

@RaftCoreInternalApi fun PersistedCursor.threadParent(): CanonicalMessageV2ThreadParent? {
    val kind = parentScopeKind ?: return null
    val id = parentScopeId ?: return null
    val root = rootMessageId ?: return null
    return CanonicalMessageV2ThreadParent(kind, id, root)
}

private fun requireEnvelopeMatchesScope(scope: SyncScopeKey, envelope: CanonicalMessageEnvelopeV2) {
    val diagnostic = validateCanonicalMessageV2(envelope, scope.serverId)
    if (diagnostic != null) throw CanonicalMessageV2ScopePoisoned(scope, envelope.fact.id, poisonCause = "invalid_fact")
    val matches = when (val context = envelope.context) {
        is CanonicalConversationContextV2.TopLevel ->
            context.scope.scopeId == scope.scopeId && context.scope.scopeKind == scope.scopeKind
        is CanonicalConversationContextV2.Thread ->
            context.replyScope.scopeId == scope.scopeId && scope.scopeKind == "thread"
    }
    if (!matches) throw CanonicalMessageV2ScopePoisoned(scope, envelope.fact.id, poisonCause = "fact_names_another_scope")
}

private fun requireCursorMatchesScope(
    scope: SyncScopeKey,
    cursor: PersistedCursor,
    envelopes: List<CanonicalMessageEnvelopeV2>,
    /** `false` for a realtime loose write: a frame may name a stale parent KIND; id and root must still match. */
    checkParentKind: Boolean = true,
) {
    if (scope.scopeKind != "thread") {
        if (cursor.parentScopeKind != null || cursor.parentScopeId != null || cursor.rootMessageId != null) {
            throw CanonicalMessageV2ScopePoisoned(scope, poisonCause = "top_level_cursor_names_parent")
        }
        return
    }
    val parentKind = cursor.parentScopeKind?.takeIf { it in setOf("channel", "private", "dm", "joint") }
        ?: throw CanonicalMessageV2ScopePoisoned(scope, poisonCause = "thread_cursor_without_parent")
    val parentScopeId = cursor.parentScopeId?.takeIf { it.isNotBlank() }
        ?: throw CanonicalMessageV2ScopePoisoned(scope, poisonCause = "thread_cursor_without_parent")
    val rootMessageId = cursor.rootMessageId?.takeIf { it.isNotBlank() }
        ?: throw CanonicalMessageV2ScopePoisoned(scope, poisonCause = "thread_cursor_without_parent")
    envelopes.forEach { envelope ->
        val context = envelope.context as? CanonicalConversationContextV2.Thread
            ?: throw CanonicalMessageV2ScopePoisoned(scope, envelope.fact.id, poisonCause = "thread_fact_not_a_reply")
        if (
            (checkParentKind && context.parentTopLevelScope.scopeKind != parentKind) ||
            context.parentTopLevelScope.scopeId != parentScopeId ||
            context.rootMessageRef.messageId != rootMessageId
        ) throw CanonicalMessageV2ScopePoisoned(scope, envelope.fact.id, poisonCause = "thread_fact_parent_mismatch")
    }
}

private val TopLevelScopeRefV2.scopeKind: String
    get() = when (this) {
        is TopLevelScopeRefV2.Channel -> "channel"
        is TopLevelScopeRefV2.Private -> "private"
        is TopLevelScopeRefV2.DirectMessage -> "dm"
        is TopLevelScopeRefV2.Joint -> "joint"
        is TopLevelScopeRefV2.Task -> CANONICAL_MESSAGE_V2_TASK_SCOPE_KIND
    }
