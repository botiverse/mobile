package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ServerId
import build.raft.app.network.RAFT_OS_SLEEP_DETECTION_MIN_MS
import build.raft.app.network.RaftDeviceMonotonicClockSnapshot
import build.raft.app.network.RaftProcessVisibilitySnapshot
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** The most pages one pull reads before it stops (the cursor is kept; the next trigger goes on). */
@RaftCoreInternalApi const val SYNC_CHANGES_MAX_PAGES_PER_PULL: Int = 40

/**
 * The longest one `sync/changes` request may take. Past it the pull fails (`timeout`), a transient
 * failure ([isTransientSyncChangesFailure]): the first on a cursor keeps it and asks for no full
 * refetch, the second in a row drops it and a reconnect / foreground caller falls back to its
 * full-list refetch. Until #proj-mobile:#112 every failure dropped the cursor and fell back at
 * once (web client, Scout 10-27).
 */
@RaftCoreInternalApi const val SYNC_CHANGES_REQUEST_TIMEOUT_MILLIS: Long = 5_000L

/**
 * Outer safety backstop for a single [RaftSyncChangesApi.changes] call when the API transport
 * itself enforces [SYNC_CHANGES_REQUEST_TIMEOUT_MILLIS] per HTTP attempt (leaving room for a
 * proactive or 401-triggered auth refresh outside the 5 s HTTP budget, `#proj-mobile:#269`).
 */
@RaftCoreInternalApi const val SYNC_CHANGES_OUTER_SAFETY_TIMEOUT_MILLIS: Long = 25_000L

/**
 * Transient failures ([isTransientSyncChangesFailure]) in a row on the same cursor before it is
 * forgotten (CTO, #proj-mobile:#112; "Pull failures" in slock packages/shared/src/syncChanges.ts). During a server deploy every app pulling in those minutes
 * fails at once: dropping the cursor (or falling back to the full-list refetch) on the first
 * failure turned each of them into a full reload and made the load spike worse. A first failure
 * keeps the cursor; one retry 30–60 s later ([RaftSyncTransientRetry]) or the next normal trigger
 * (reconnect, foreground, server select, with its usual jitter) pulls again, whichever comes
 * first. A cursor that fails twice in a row is still not retried forever. The count is stored with
 * the cursor ([RaftSyncCursorStore.recordFailure]), so an app restart does not reset it.
 */
@RaftCoreInternalApi const val SYNC_CHANGES_CURSOR_FAILURES_BEFORE_FORGET: Int = 2

/**
 * A failure the server gets over by itself (a deploy, a brief outage), as the "Pull failures"
 * section of slock packages/shared/src/syncChanges.ts defines it for web and the app alike
 * (slock #13765, #proj-mobile:#112): no answer (`http_0`, the network client's transport error,
 * or [SYNC_CHANGES_REQUEST_TIMEOUT_MILLIS]), a 5xx (any status from 500 up, as web), 408 or 429.
 * These count against the cursor ([SYNC_CHANGES_CURSOR_FAILURES_BEFORE_FORGET]). Anything else
 * drops it at once: `invalid_cursor`, 401, 403 (of `sync/changes` itself; a snapshot list's 403 is
 * "not readable, skip", [RaftSyncSnapshotRead.NotReadable]), any other 4xx, a malformed body.
 *
 * Mobile-only exemption (#proj-mobile:#602), outside this shared rule: a request that never got the
 * server's answer ([isClientSideSyncChangesFailure]: `cancelled` on the client, `gate_blocked` by the
 * reachability gate, `auth_refresh_failed` when the token refresh ahead of it got no reply and it was
 * never sent) neither counts against nor drops the cursor. Web has no such client-side outcomes. A
 * request the server answered (a 401 whose refresh then failed included) follows the rule above.
 */
@RaftCoreInternalApi fun isTransientSyncChangesFailure(code: String): Boolean {
    if (code == "timeout") return true
    val status = code.removePrefix("http_").takeIf { it != code }?.toIntOrNull() ?: return false
    return status == 0 || status == 408 || status == 429 || status >= 500
}

/** The shortest wait a `retryAfterMs` may ask for (slock sends about 2 s). */
@RaftCoreInternalApi const val SYNC_CHANGES_RETRY_AFTER_MIN_MILLIS: Long = 1_000L

/** The longest wait a `retryAfterMs` may ask for (slock #19767/#19768: 60 s * 1.25 = 75 s). */
@RaftCoreInternalApi const val SYNC_CHANGES_RETRY_AFTER_MAX_MILLIS: Long = 75_000L

/** A server `retryAfterMs`, clamped to [SYNC_CHANGES_RETRY_AFTER_MIN_MILLIS]..[SYNC_CHANGES_RETRY_AFTER_MAX_MILLIS]. */
@RaftCoreInternalApi fun syncRetryAfterMillis(serverMillis: Long): Long =
    serverMillis.coerceIn(SYNC_CHANGES_RETRY_AFTER_MIN_MILLIS, SYNC_CHANGES_RETRY_AFTER_MAX_MILLIS)

/** The most a pull triggered by a socket RE-connect waits before its first request (Ray 10-27). */
@RaftCoreInternalApi const val SYNC_CHANGES_RECONNECT_PULL_JITTER_MAX_MILLIS: Long = 2_000L

/**
 * One page of changes, coalesced for the stores: the newest change per (entity, id) wins, so
 * duplicates (a change the snapshot already held) are harmless. Changes made before a scope was
 * removed in the same page are dropped with it.
 */
@RaftCoreInternalApi data class RaftSyncApplyPlan(
    /** Upsert rows per entity, by id (the newest row of the page). */
    val upserts: Map<RaftSyncRowEntity, Map<String, JsonObject>> = emptyMap(),
    /** Deleted ids per entity (no later upsert in the page). */
    val deletes: Map<RaftSyncRowEntity, Set<String>> = emptyMap(),
    /** Conversation id -> the largest read position the page moved it to (null: not a read move). */
    val staleConversations: Map<String, Long?> = emptyMap(),
    /**
     * Conversation id -> the state its changes carried, merged per kind (the later change's part
     * wins, web `planSyncChanges`). Null once one of its changes carried none: only the lists can
     * bring that conversation up to date. Same keys as [staleConversations].
     */
    val conversationStates: Map<String, RaftSyncConversationState?> = emptyMap(),
    /** Snapshots to retake: known entities with an unknown op, and added scopes. */
    val snapshots: Set<RaftSyncSnapshot> = emptySet(),
    /** Channels the viewer gained (their member rosters are retaken with [snapshots]). */
    val addedChannelIds: Set<String> = emptySet(),
    /** Scopes the viewer lost, in order: drop everything held under them. */
    val removedScopes: List<RaftSyncChange.ScopeRemoved> = emptyList(),
    /**
     * `inbox_row` changes (inbox_row capability), in seq order, one per row id (the later wins; the
     * server sends one per id per response anyway).
     */
    val inboxRows: List<RaftSyncInboxRowChange> = emptyList(),
    /**
     * `task` upserts and channel-scoped deletes (botiverse/slock #14975), in seq order, coalesced
     * per `(taskId, channelId)` so a task move (delete in old channel + upsert in new channel) keeps
     * both operations.
     */
    val taskChanges: List<RaftSyncTaskChange> = emptyList(),
    /** Channels whose task lists need a full re-read (`task` `op: "resnapshot"`). */
    val taskResnapshotChannelIds: Set<String> = emptySet(),
    /**
     * `saved_message` changes (`saved_message` capability), in seq order, coalesced by message
     * `id` (the later change wins).
     */
    val savedMessageChanges: List<RaftSyncSavedMessageChange> = emptyList(),
    /** Optional top-level `savedReset` carried on the same page (`access_lost`). */
    val savedReset: RaftSyncSavedReset? = null,
    /** Whether an unknown `saved_message` op requested a Saved snapshot reload. */
    val savedResnapshotRequested: Boolean = false,
    /** Optional [AgentMovingTracker.moveEventsSoFar] captured before the `/api/sync/changes` fetch. */
    val rosterMovesWatermark: Long? = null,
) {
    val isEmpty: Boolean
        get() =
            upserts.isEmpty() && deletes.isEmpty() && staleConversations.isEmpty() && snapshots.isEmpty() &&
                addedChannelIds.isEmpty() && removedScopes.isEmpty() && inboxRows.isEmpty() &&
                taskChanges.isEmpty() && taskResnapshotChannelIds.isEmpty() &&
                savedMessageChanges.isEmpty() && savedReset == null && !savedResnapshotRequested

    fun upsertsOf(entity: RaftSyncRowEntity): Map<String, JsonObject> = upserts[entity].orEmpty()

    fun deletesOf(entity: RaftSyncRowEntity): Set<String> = deletes[entity].orEmpty()
}

@RaftCoreInternalApi fun List<RaftSyncChange>.toSyncApplyPlan(
    savedReset: RaftSyncSavedReset? = null,
    rosterMovesWatermark: Long? = null,
): RaftSyncApplyPlan {
    // entity -> id -> row (upsert) or null (delete), newest last.
    val rows = LinkedHashMap<RaftSyncRowEntity, LinkedHashMap<String, JsonObject?>>()
    val stale = LinkedHashMap<String, Long?>()
    val states = LinkedHashMap<String, RaftSyncConversationState?>()
    val snapshots = LinkedHashSet<RaftSyncSnapshot>()
    val addedChannels = LinkedHashSet<String>()
    val removed = ArrayList<RaftSyncChange.ScopeRemoved>()
    val inboxRows = LinkedHashMap<String, RaftSyncInboxRowChange>()
    // (taskId, channelId?) -> latest TaskUpsert or TaskDelete so moved tasks keep both old-channel
    // delete and new-channel upsert (matching slock services/syncChanges.ts `coalesce`).
    val taskRows = LinkedHashMap<Pair<String, String?>, RaftSyncTaskChange>()
    val taskResnapshotChannels = LinkedHashSet<String>()
    val savedMessageRows = LinkedHashMap<String, RaftSyncSavedMessageChange>()
    var savedResnapshotRequested = false
    var serverScopeRemoved = false
    for (change in this) {
        when (change) {
            is RaftSyncChange.Upsert -> rows.getOrPut(change.entity) { LinkedHashMap() }.apply {
                remove(change.id)
                put(change.id, change.row)
            }
            is RaftSyncChange.Delete -> rows.getOrPut(change.entity) { LinkedHashMap() }.apply {
                remove(change.id)
                put(change.id, null)
            }
            is RaftSyncChange.ConversationStale -> {
                val previous = stale[change.conversationId]
                stale[change.conversationId] =
                    when {
                        previous == null -> change.refSeq
                        change.refSeq == null -> previous
                        else -> maxOf(previous, change.refSeq)
                    }
                val previousState = states[change.conversationId]
                states[change.conversationId] =
                    when {
                        change.state == null -> null
                        change.conversationId !in states -> change.state
                        previousState == null -> null
                        else ->
                            RaftSyncConversationState(
                                read = change.state.read ?: previousState.read,
                                done = change.state.done ?: previousState.done,
                                follow = change.state.follow ?: previousState.follow,
                            )
                    }
            }
            is RaftSyncChange.ScopeAdded -> {
                snapshots += change.snapshots
                if (change.kind == RaftSyncScopeKind.Channel) addedChannels += change.id
            }
            is RaftSyncChange.ScopeRemoved -> {
                removed += change
                when (change.kind) {
                    RaftSyncScopeKind.Channel -> {
                        val channelId = change.id
                        rows[RaftSyncRowEntity.Channel]?.remove(channelId)
                        rows[RaftSyncRowEntity.ChannelMember]?.keys?.removeAll { it.substringBefore(':') == channelId }
                        stale.remove(channelId)
                        states.remove(channelId)
                        addedChannels.remove(channelId)
                        taskRows.keys.removeAll { (_, ch) -> ch == channelId }
                        taskResnapshotChannels.remove(channelId)
                    }
                    // The whole server left: nothing collected so far may be applied.
                    RaftSyncScopeKind.Server -> {
                        serverScopeRemoved = true
                        rows.clear()
                        stale.clear()
                        states.clear()
                        snapshots.clear()
                        addedChannels.clear()
                        inboxRows.clear()
                        taskRows.clear()
                        taskResnapshotChannels.clear()
                        savedMessageRows.clear()
                        savedResnapshotRequested = false
                    }
                }
            }
            is RaftSyncInboxRowChange -> inboxRows.apply {
                remove(change.id)
                put(change.id, change)
            }
            is RaftSyncChange.TaskUpsert -> {
                val channelId =
                    (change.row["channelId"] as? JsonPrimitive)
                        ?.takeIf { it.isString }
                        ?.content
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                val key = change.id to channelId
                taskRows.remove(key)
                taskRows[key] = change
            }
            is RaftSyncChange.TaskDelete -> {
                val channelId = change.channelId.trim().takeIf { it.isNotEmpty() }
                val key = change.id to channelId
                taskRows.remove(key)
                taskRows[key] = change
            }
            is RaftSyncChange.TaskResnapshot -> {
                val channelId = change.channelId.trim().takeIf { it.isNotEmpty() }
                if (channelId != null) {
                    taskRows.keys.removeAll { (_, ch) -> ch == channelId }
                    taskResnapshotChannels += channelId
                } else {
                    snapshots += RaftSyncSnapshot.Tasks
                }
            }
            is RaftSyncSavedMessageChange -> savedMessageRows.apply {
                remove(change.id)
                put(change.id, change)
            }
            is RaftSyncChange.Resnapshot -> {
                if (change.entity == "saved_message") {
                    savedResnapshotRequested = true
                } else {
                    snapshots += change.snapshots
                }
            }
        }
    }
    val upserts = LinkedHashMap<RaftSyncRowEntity, Map<String, JsonObject>>()
    val deletes = LinkedHashMap<RaftSyncRowEntity, Set<String>>()
    rows.forEach { (entity, byId) ->
        val entityUpserts = LinkedHashMap<String, JsonObject>()
        val entityDeletes = LinkedHashSet<String>()
        byId.forEach { (id, row) -> if (row == null) entityDeletes += id else entityUpserts[id] = row }
        if (entityUpserts.isNotEmpty()) upserts[entity] = entityUpserts
        if (entityDeletes.isNotEmpty()) deletes[entity] = entityDeletes
    }
    return RaftSyncApplyPlan(
        upserts = upserts,
        deletes = deletes,
        staleConversations = stale,
        conversationStates = states,
        snapshots = snapshots,
        addedChannelIds = addedChannels,
        removedScopes = removed,
        // Applied in seq order (stable: the server's order within one seq; message rows share the response's).
        inboxRows = inboxRows.values.sortedBy { it.seq },
        taskChanges = taskRows.values.sortedBy { it.seq },
        taskResnapshotChannelIds = taskResnapshotChannels,
        savedMessageChanges = savedMessageRows.values.sortedBy { it.seq },
        savedReset = if (serverScopeRemoved) null else savedReset,
        savedResnapshotRequested = savedResnapshotRequested,
        rosterMovesWatermark = rosterMovesWatermark,
    )
}

/** Where pulled changes go: the existing stores, through their reducers. */
@RaftCoreInternalApi interface RaftSyncChangesSink {
    /**
     * Retake [snapshots] through the existing list endpoints ([reason]: `first_sync`, `reset_<reason>`).
     * False when one could not be taken: the cursor is then not advanced, so the next pull asks again.
     * A list this viewer may not read (403) counts as taken ([RaftSyncSnapshotRead.NotReadable]).
     */
    suspend fun reloadSnapshots(scope: RaftSyncScope, snapshots: Set<RaftSyncSnapshot>, reason: String): Boolean

    /** Applies one page's changes. */
    suspend fun apply(scope: RaftSyncScope, plan: RaftSyncApplyPlan)

    /** Applies one page's changes and reports what Activity did with the page's `inbox_row` changes. */
    suspend fun applyPage(scope: RaftSyncScope, plan: RaftSyncApplyPlan): RaftSyncPageApplyResult {
        apply(scope, plan)
        return RaftSyncPageApplyResult()
    }

    /**
     * `inboxReset` (inbox_row capability): retake the inbox snapshot (the Activity list), [reason]
     * `inbox_reset_<reason>`. Not awaited, like any Activity reload; the page's changes were applied first.
     */
    suspend fun reloadInbox(scope: RaftSyncScope, reason: String) {}

    /**
     * Full stream `reset` (`too_old` / `too_many` / `forced`): mark local saved state as needing a
     * fresh snapshot and reload Saved if active for this scope.
     */
    suspend fun onSavedFullReset(scope: RaftSyncScope, reason: String) {}

    /**
     * Reads again what an earlier pull's reloads failed to read ([RaftSyncReloadLedger]), at the
     * start of a pull from a cursor: a page with no changes reloads nothing by itself.
     */
    suspend fun retakeFailedReloads(scope: RaftSyncScope) {}
}

/** What [RaftSyncChangesSink.applyPage] did with one page's `inbox_row` changes. */
@RaftCoreInternalApi data class RaftSyncPageApplyResult(
    /** `inbox_row` changes applied to Activity. */
    val inboxRowsApplied: Int = 0,
    /** The page had `inbox_row` changes and they came back [RaftSyncInboxRowsOutcome.NotApplied]. */
    val inboxRowsNotApplied: Boolean = false,
)

@RaftCoreInternalApi sealed interface RaftSyncPullResult {
    data class Synced(
        val pages: Int,
        val changes: Int,
        val firstSync: Boolean,
        val resetReason: String?,
        /** Stopped at [SYNC_CHANGES_MAX_PAGES_PER_PULL] with `hasMore` still set. */
        val truncated: Boolean,
        /** The stored cursor differs from the one the pull started from (equality only: it stays opaque). */
        val cursorAdvanced: Boolean = true,
        /**
         * The last page's `retryAfterMs` ([syncRetryAfterMillis]-clamped): the server holds a row back
         * until its read model catches up; pull again after this long (the caller schedules it).
         */
        val retryAfterMillis: Long? = null,
        /**
         * An `inboxReset` that came with `retryAfterMs`: retake the inbox snapshot after this long (the
         * snapshot is read from the same lagging read model). One without a delay was retaken at once.
         */
        val inboxReloadAfterMillis: Long? = null,
        /** The last `inboxReset` reason of the pull, for the log. */
        val inboxResetReason: String? = null,
        /** Changes of the entities this client does not read ([RaftSyncChangesPage.ignoredEntities]) over the pull's pages. */
        val ignoredEntities: Map<String, Int> = emptyMap(),
        /** Number of `inbox_row` changes applied to Activity over the pull's pages. */
        val inboxRowsApplied: Int = 0,
        /** Number of `inbox_row` changes the server sent over the pull's applied pages (before any coalescing). */
        val inboxRowsReceived: Int = 0,
        /** Pages whose `inbox_row` changes came back [RaftSyncInboxRowsOutcome.NotApplied]. */
        val inboxRowsNotAppliedPages: Int = 0,
        /** The last `savedReset` reason of the pull, for diagnostics. */
        val savedResetReason: String? = null,
    ) : RaftSyncPullResult {
        /**
         * Go on in a follow-up pull: stopped at the page cap with more waiting, and the cursor moved.
         * A server answering `hasMore` with the cursor it was given would otherwise be pulled
         * again forever, 40 requests a round (Tenny, #proj-mobile:#112 should-fix a).
         */
        val needsFollowUp: Boolean
            get() = truncated && cursorAdvanced
    }

    data class Failed(
        val code: String,
        /**
         * A first transient failure on the stored cursor: the cursor stays, and one retry 30–60 s
         * later or the next normal trigger pulls again (#proj-mobile:#112,
         * [SYNC_CHANGES_CURSOR_FAILURES_BEFORE_FORGET], [RaftSyncTransientRetry]).
         */
        val cursorKept: Boolean = false,
    ) : RaftSyncPullResult {
        /**
         * The caller's full-list refetch must stand in for this pull: the cursor was dropped (the
         * second transient failure in a row on it, `invalid_cursor`, a snapshot that failed, any
         * other failure) or there was none. Not on a first failure that kept the cursor
         * ([cursorKept]): a full reload then would put the same load on a server that is
         * deploying as dropping the cursor did (#proj-mobile:#112). Not when the scope itself is
         * gone (signed out, server switched). Not when the request never got the server's answer
         * ([isClientSideSyncChangesFailure], #proj-mobile:#602): nothing was learned about the server;
         * the one transient retry ([RaftSyncTransientRetry]) pulls again, with or without a cursor.
         */
        val needsFullRefetchFallback: Boolean
            get() = code != SCOPE_RETIRED && code != PREEMPTED && !isClientSideSyncChangesFailure(code) && !cursorKept

        companion object {
            const val SCOPE_RETIRED: String = "scope_retired"
            /** Preempted by a newly arrived foreground pull while running or queued as a stale background pull. */
            const val PREEMPTED: String = "preempted"
        }
    }
}

/**
 * Timing breakdown for one [RaftSyncChangesEngine.pullWithOutcome] call (ms), kept separate from
 * [RaftSyncPullResult] so result equality stays deterministic.
 */
@RaftCoreInternalApi data class RaftSyncPullTiming(
    /** Time spent waiting to acquire this scope's pull mutex (e.g. behind an in-flight pull). */
    val mutexWaitMillis: Long = 0L,
    /** Trigger of the pull that held this scope's mutex when this pull waited (`null` when [mutexWaitMillis] == 0). */
    val mutexHolderTrigger: String? = null,
    /** Whether the blocking mutex holder ran in or crossed background / OS sleep (`null` when not waited or visibility unknown). */
    val mutexHolderBackgrounded: Boolean? = null,
    /** Time spent inside `snapshotJitterDelay` (0–20 s on reset / rebootstrap / jittered first sync). */
    val snapshotJitterMillis: Long = 0L,
    /** Wall time spent inside the locked pull (includes [snapshotJitterMillis], snapshot reloads, and page fetches). */
    val pullDurationMillis: Long = 0L,
)

@RaftCoreInternalApi data class RaftSyncPullOutcome(
    val result: RaftSyncPullResult,
    val timing: RaftSyncPullTiming = RaftSyncPullTiming(),
    /** Whether the pull ran or attempted a first-sync bootstrap (`null` when unavailable). */
    val firstSync: Boolean? = (result as? RaftSyncPullResult.Synced)?.firstSync,
    /** Transport facts of the page request that failed the pull with no answer (`http_0`, `timeout`, client-side codes), else null. */
    val failureTransport: RaftSyncFetchTransport? = null,
)

/**
 * The incremental sync loop of one server (contract: [parseSyncChangesPage]; failures: the "Pull
 * failures" section of slock packages/shared/src/syncChanges.ts, slock #13765, shared with web).
 *
 * - No cursor: read the current cursor (no `since`), take every snapshot, store the cursor, then
 *   pull from it. A change the snapshots already hold may come again; applying by (entity, id) is
 *   idempotent.
 * - Cursor: first read again what an earlier pull's reloads failed to read
 *   ([RaftSyncChangesSink.retakeFailedReloads]); then pull pages and apply each one; while
 *   `hasMore`, pull again at once (at most [maxPagesPerPull] pages per pull). The last page's
 *   cursor is stored only once the whole pull is done (#proj-mobile:#112): a pull that fails part
 *   way keeps the cursor it started from, so the next one asks for the applied pages again
 *   instead of skipping them. A first sync's cursor is stored right after its snapshots (they hold
 *   everything up to it).
 * - `reset`: retake `reset.snapshots` (always after [snapshotJitterDelay], whatever the trigger: a
 *   reset reaches every client at once), then go on from the returned cursor.
 * - A snapshot this viewer may not read (403: a guest's `servers/:id/members`) is not a failure:
 *   the sink counts it as taken (Tenny, #proj-mobile:#112).
 * - A page request that fails transiently (no answer, past [requestTimeoutMillis], 5xx, 408, 429:
 *   [isTransientSyncChangesFailure]) counts against the stored cursor: the first failure keeps it
 *   and asks for no fallback ([RaftSyncPullResult.Failed.cursorKept]); one retry 30–60 s later
 *   ([RaftSyncTransientRetry]) or the next normal trigger pulls again. Only the
 *   [SYNC_CHANGES_CURSOR_FAILURES_BEFORE_FORGET]th in a row on the same cursor forgets it
 *   (#proj-mobile:#112: every client fails together during a deploy, and a full reload for each
 *   made the spike worse). Any other failure (`invalid_cursor`, 401, 403 and other 4xx of
 *   `sync/changes` itself, a malformed body, a snapshot that failed) forgets the cursor at once, as
 *   the 10-27 contract had it for every failure (Tenny):
 *   a cursor that keeps failing must not fail forever. Once forgotten, the next pull re-bootstraps
 *   as a first sync, after [snapshotJitterDelay]. A pull whose scope was retired keeps it.
 * - 400 `invalid_cursor`: forget the cursor and start over as a first sync (once per pull); its
 *   snapshots take [snapshotJitterDelay] (the server may have invalidated every cursor at once).
 *
 * Pulls of one scope run one at a time; a trigger during a pull waits and pulls again (cheap: no
 * changes). A pull stops as soon as [isCurrent] says the scope is no longer the signed-in binding
 * or its server is no longer the selected one (`scope_retired`).
 *
 * The pull itself is cheap. A pull with `jitterPull` (a socket RE-connect: every client reconnects
 * together after a deploy) first waits [pullJitterDelay] (0–2 s), so the pulls do not land on the
 * server in one burst; foreground and server-select pulls run at once. Its snapshot reloads (first
 * sync, reset) are full-list reads: a first sync waits [snapshotJitterDelay] before them when the
 * pull has `jitterSnapshots` (the same RE-connect; sign-in and server select take it at once), a
 * reset always does (web #11453, mobile #3756, Tenny 10-27).
 */
@RaftCoreInternalApi class RaftSyncChangesEngine(
    private val api: RaftSyncChangesApi,
    private val cursors: RaftSyncCursorStore,
    private val sink: RaftSyncChangesSink,
    private val isCurrent: (RaftSyncScope) -> Boolean = { true },
    private val pageLimit: Int = SYNC_CHANGES_PAGE_LIMIT,
    private val maxPagesPerPull: Int = SYNC_CHANGES_MAX_PAGES_PER_PULL,
    private val snapshotJitterDelay: suspend () -> Unit = {},
    private val pullJitterDelay: suspend () -> Unit = {},
    private val requestTimeoutMillis: Long = SYNC_CHANGES_REQUEST_TIMEOUT_MILLIS,
    private val logger: (String) -> Unit = {},
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val outerTimeoutMillis: Long = requestTimeoutMillis,
    private val visibilitySnapshot: () -> RaftProcessVisibilitySnapshot? = { null },
    private val deviceClockSnapshot: () -> RaftDeviceMonotonicClockSnapshot? = { null },
    private val captureRosterMovesWatermark: () -> Long? = { null },
) {
    /** Per-pull preemption coordination, guarded by [lock]. */
    private class PullPreemptionState {
        var preempted: Boolean = false
        /** True once `synced()` has entered its final non-suspending cursor commit + return path. */
        var committing: Boolean = false
    }

    private class ActiveMutexHolder(
        val state: ScopeMutexState,
        val trigger: String,
        val pullJob: Job?,
        val preemptionState: PullPreemptionState,
        val startVisibility: RaftProcessVisibilitySnapshot?,
        val startDeviceClock: RaftDeviceMonotonicClockSnapshot?,
    ) {
        /** Finalized under [lock] before unlocking so waiters read a consistent value. */
        var backgrounded: Boolean? = null
    }

    private class MutexWaiter(
        val trigger: String,
        val pullJob: Job?,
        val preemptionState: PullPreemptionState,
        val startVisibility: RaftProcessVisibilitySnapshot?,
        val startDeviceClock: RaftDeviceMonotonicClockSnapshot?,
        var segmentStart: TimeMark,
    ) {
        var longestBlocker: ActiveMutexHolder? = null
        var longestBlockerMs: Long = -1L
    }

    private class ScopeMutexState {
        val mutex: Mutex = Mutex()
        var activeHolder: ActiveMutexHolder? = null
        var lastCompletedHolder: ActiveMutexHolder? = null
        val waiters: MutableList<MutexWaiter> = mutableListOf()
    }

    private data class PreemptTarget(
        val trigger: String,
        val role: String,
        val job: Job,
    )

    private data class MutexAcquisition(
        val holder: ActiveMutexHolder,
        val waitMillis: Long,
        val blockingTrigger: String?,
        val blockingBackgrounded: Boolean?,
    )

    private val lock = SynchronizedObject()
    private val scopeStates = mutableMapOf<RaftSyncScope, ScopeMutexState>()

    /** Scopes whose cursor a failed pull dropped: their re-bootstrap snapshots wait the jitter. */
    private val droppedAfterFailure = mutableSetOf<RaftSyncScope>()

    private fun isPreemptableBackgroundTrigger(trigger: String): Boolean =
        trigger == "reconnect" || trigger == "transient_retry"

    private fun evaluateHolderBackgrounded(
        startVisibility: RaftProcessVisibilitySnapshot?,
        endVisibility: RaftProcessVisibilitySnapshot?,
        startDeviceClock: RaftDeviceMonotonicClockSnapshot?,
        endDeviceClock: RaftDeviceMonotonicClockSnapshot?,
    ): Boolean? {
        val osSlept =
            startDeviceClock != null &&
                endDeviceClock != null &&
                (startDeviceClock.sleepDeltaMillisUntil(endDeviceClock) ?: 0L) >= RAFT_OS_SLEEP_DETECTION_MIN_MS
        if (osSlept) return true
        if (
            startVisibility?.processForeground == false ||
            endVisibility?.processForeground == false ||
            (
                startVisibility != null &&
                    endVisibility != null &&
                    endVisibility.backgroundEntryCount > startVisibility.backgroundEntryCount
            )
        ) {
            return true
        }
        if (startVisibility?.processForeground == true && endVisibility?.processForeground == true) {
            return false
        }
        return null
    }

    /**
     * When a foreground return pull arrives, cancel any in-flight or queued `reconnect` /
     * `transient_retry` pull on the same scope that started in background or crossed a background
     * transition / OS deep sleep (`#proj-mobile:#269`). Cancellation is performed outside [lock]
     * to avoid re-entrant lock inversion with cancellation handlers.
     */
    private fun preemptStaleBackgroundPulls(scope: RaftSyncScope, state: ScopeMutexState, trigger: String) {
        if (trigger != "foreground") return
        val nowVisibility = runCatching { visibilitySnapshot() }.getOrNull()
        val nowDeviceClock = runCatching { deviceClockSnapshot() }.getOrNull()
        val targets =
            synchronized(lock) {
                var list: MutableList<PreemptTarget>? = null
                val holder = state.activeHolder
                if (
                    holder != null &&
                    isPreemptableBackgroundTrigger(holder.trigger) &&
                    holder.pullJob != null &&
                    !holder.preemptionState.committing &&
                    !holder.preemptionState.preempted &&
                    evaluateHolderBackgrounded(
                        startVisibility = holder.startVisibility,
                        endVisibility = nowVisibility,
                        startDeviceClock = holder.startDeviceClock,
                        endDeviceClock = nowDeviceClock,
                    ) == true
                ) {
                    holder.preemptionState.preempted = true
                    list = mutableListOf(PreemptTarget(holder.trigger, "holder", holder.pullJob))
                }
                for (waiter in state.waiters) {
                    if (
                        isPreemptableBackgroundTrigger(waiter.trigger) &&
                        waiter.pullJob != null &&
                        !waiter.preemptionState.committing &&
                        !waiter.preemptionState.preempted &&
                        evaluateHolderBackgrounded(
                            startVisibility = waiter.startVisibility,
                            endVisibility = nowVisibility,
                            startDeviceClock = waiter.startDeviceClock,
                            endDeviceClock = nowDeviceClock,
                        ) == true
                    ) {
                        waiter.preemptionState.preempted = true
                        if (list == null) list = mutableListOf()
                        list += PreemptTarget(waiter.trigger, "waiter", waiter.pullJob)
                    }
                }
                list
            } ?: return
        for (target in targets) {
            logger(
                "sync_changes_preempt serverId=${scope.serverId} trigger=$trigger " +
                    "preemptedTrigger=${target.trigger} role=${target.role}"
            )
            target.job.cancel(CancellationException("preempted_by_foreground"))
        }
    }

    private suspend fun acquireScopeMutex(
        scope: RaftSyncScope,
        trigger: String,
        pullJob: Job?,
        preemptionState: PullPreemptionState,
    ): MutexAcquisition {
        val state = synchronized(lock) { scopeStates.getOrPut(scope) { ScopeMutexState() } }
        preemptStaleBackgroundPulls(scope, state, trigger)
        var waitStarted: TimeMark? = null
        var waiter: MutexWaiter? = null
        if (!state.mutex.tryLock()) {
            val started = timeSource.markNow()
            waitStarted = started
            val waitStartVisibility = runCatching { visibilitySnapshot() }.getOrNull()
            val waitStartDeviceClock = runCatching { deviceClockSnapshot() }.getOrNull()
            val registered =
                MutexWaiter(
                    trigger = trigger,
                    pullJob = pullJob,
                    preemptionState = preemptionState,
                    startVisibility = waitStartVisibility,
                    startDeviceClock = waitStartDeviceClock,
                    segmentStart = started,
                )
            waiter = registered
            synchronized(lock) { state.waiters += registered }
            // Re-check after registering as waiter to close the TOCTOU window if a stale background
            // pull acquired the mutex between our pre-check and `tryLock()`.
            preemptStaleBackgroundPulls(scope, state, trigger)
            try {
                state.mutex.lock()
            } catch (error: Throwable) {
                synchronized(lock) { state.waiters.remove(registered) }
                throw error
            }
        }
        try {
            currentCoroutineContext().ensureActive()
            val waitMillis = waitStarted?.elapsedNow()?.inWholeMilliseconds?.coerceAtLeast(0L) ?: 0L
            var blockingTrigger: String? = null
            var blockingBackgrounded: Boolean? = null
            val startVisibility = runCatching { visibilitySnapshot() }.getOrNull()
            val startDeviceClock = runCatching { deviceClockSnapshot() }.getOrNull()
            var yieldedToForeground = false
            val holder =
                synchronized(lock) {
                    if (waiter != null) {
                        state.waiters.remove(waiter)
                    }
                    // Close the TOCTOU gap between `mutex.lock()`/`tryLock()` and `activeHolder`
                    // installation: if already marked preempted (or outer job cancelled), yield now
                    // before entering `pullLocked`.
                    if (preemptionState.preempted || pullJob?.isActive == false) {
                        throw CancellationException("preempted_by_foreground")
                    }
                    // If a foreground pull queued while we were between `tryLock()` and installing
                    // `activeHolder`, yield immediately when we are a stale background pull.
                    if (isPreemptableBackgroundTrigger(trigger)) {
                        val fgWaiter = state.waiters.firstOrNull { it.trigger == "foreground" }
                        if (fgWaiter != null) {
                            val stale =
                                evaluateHolderBackgrounded(
                                    startVisibility = startVisibility,
                                    endVisibility = fgWaiter.startVisibility ?: startVisibility,
                                    startDeviceClock = startDeviceClock,
                                    endDeviceClock = fgWaiter.startDeviceClock ?: startDeviceClock,
                                ) == true ||
                                    (
                                        waiter != null &&
                                            evaluateHolderBackgrounded(
                                                startVisibility = waiter.startVisibility,
                                                endVisibility = fgWaiter.startVisibility ?: startVisibility,
                                                startDeviceClock = waiter.startDeviceClock,
                                                endDeviceClock = fgWaiter.startDeviceClock ?: startDeviceClock,
                                            ) == true
                                    )
                            if (stale) {
                                preemptionState.preempted = true
                                yieldedToForeground = true
                            }
                        }
                    }
                    if (yieldedToForeground) {
                        null
                    } else {
                        if (waiter != null && waitMillis > 0L) {
                            val blocker = waiter.longestBlocker ?: state.lastCompletedHolder
                            if (blocker != null) {
                                blockingTrigger = blocker.trigger
                                blockingBackgrounded = blocker.backgrounded
                            }
                        }
                        ActiveMutexHolder(
                            state = state,
                            trigger = trigger,
                            pullJob = pullJob,
                            preemptionState = preemptionState,
                            startVisibility = startVisibility,
                            startDeviceClock = startDeviceClock,
                        ).also { state.activeHolder = it }
                    }
                }
            if (holder == null) {
                logger(
                    "sync_changes_preempt serverId=${scope.serverId} trigger=foreground " +
                        "preemptedTrigger=$trigger role=holder"
                )
                throw CancellationException("preempted_by_foreground")
            }
            return MutexAcquisition(
                holder = holder,
                waitMillis = waitMillis,
                blockingTrigger = blockingTrigger,
                blockingBackgrounded = blockingBackgrounded,
            )
        } catch (error: Throwable) {
            synchronized(lock) {
                if (waiter != null) state.waiters.remove(waiter)
            }
            state.mutex.unlock()
            throw error
        }
    }

    private fun releaseScopeMutex(holder: ActiveMutexHolder) {
        val state = holder.state
        try {
            val endVisibility = runCatching { visibilitySnapshot() }.getOrNull()
            val endDeviceClock = runCatching { deviceClockSnapshot() }.getOrNull()
            val backgrounded =
                evaluateHolderBackgrounded(
                    startVisibility = holder.startVisibility,
                    endVisibility = endVisibility,
                    startDeviceClock = holder.startDeviceClock,
                    endDeviceClock = endDeviceClock,
                )
            val releasedAt = runCatching { timeSource.markNow() }.getOrNull()
            synchronized(lock) {
                if (state.activeHolder === holder) {
                    state.activeHolder = null
                }
                holder.backgrounded = backgrounded
                state.lastCompletedHolder = holder
                for (waiter in state.waiters) {
                    val blockedMs = waiter.segmentStart.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
                    if (releasedAt != null) waiter.segmentStart = releasedAt
                    if (waiter.longestBlocker == null || blockedMs > waiter.longestBlockerMs) {
                        waiter.longestBlocker = holder
                        waiter.longestBlockerMs = blockedMs
                    }
                }
            }
        } finally {
            state.mutex.unlock()
        }
    }

    suspend fun pull(
        scope: RaftSyncScope,
        trigger: String,
        jitterSnapshots: Boolean = false,
        jitterPull: Boolean = false,
    ): RaftSyncPullResult = pullWithOutcome(scope, trigger, jitterSnapshots, jitterPull).result

    suspend fun pullWithOutcome(
        scope: RaftSyncScope,
        trigger: String,
        jitterSnapshots: Boolean = false,
        jitterPull: Boolean = false,
    ): RaftSyncPullOutcome {
        // Before the scope's lock: a trigger arriving meanwhile is not held behind this wait.
        if (jitterPull) pullJitterDelay()
        val preemptionState = PullPreemptionState()
        var mutexWaitMillis = 0L
        var longestWaitMillis = 0L
        var mutexHolderTrigger: String? = null
        var mutexHolderBackgrounded: Boolean? = null
        var snapshotJitterMillis = 0L
        var startedAt: TimeMark? = null
        var trackedFirstSync: Boolean? = null
        var failureTransport: RaftSyncFetchTransport? = null
        val result: RaftSyncPullResult =
            try {
                coroutineScope {
                    val pullJob = coroutineContext[Job]
                    val initialAcquire = acquireScopeMutex(scope, trigger, pullJob, preemptionState)
                    var heldHolder: ActiveMutexHolder? = initialAcquire.holder
                    try {
                        mutexWaitMillis = initialAcquire.waitMillis
                        longestWaitMillis = initialAcquire.waitMillis
                        mutexHolderTrigger = initialAcquire.blockingTrigger
                        mutexHolderBackgrounded = initialAcquire.blockingBackgrounded
                        startedAt = timeSource.markNow()
                        // Release the scope mutex across the 0–20 s snapshot jitter sleep (#proj-mobile:#269)
                        // so a concurrent non-jittered foreground pull is never stalled behind a reconnect's
                        // jitter wait.
                        val awaitSnapshotJitterUnlocked: suspend () -> Unit = {
                            val releasing = heldHolder
                            heldHolder = null
                            if (releasing != null) releaseScopeMutex(releasing)
                            var jitterError: Throwable? = null
                            val jitterStarted = timeSource.markNow()
                            try {
                                snapshotJitterDelay()
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (error: Throwable) {
                                jitterError = error
                            } finally {
                                snapshotJitterMillis += jitterStarted.elapsedNow().inWholeMilliseconds.coerceAtLeast(0L)
                            }
                            val relock = acquireScopeMutex(scope, trigger, pullJob, preemptionState)
                            heldHolder = relock.holder
                            mutexWaitMillis += relock.waitMillis
                            if (
                                relock.blockingTrigger != null &&
                                (relock.waitMillis > longestWaitMillis || (mutexHolderTrigger == null && relock.waitMillis > 0L))
                            ) {
                                longestWaitMillis = relock.waitMillis
                                mutexHolderTrigger = relock.blockingTrigger
                                mutexHolderBackgrounded = relock.blockingBackgrounded
                            }
                            if (jitterError != null) throw jitterError
                        }
                        // Atomically gate final cursor commit against late foreground preemption so a
                        // committed Synced result (including delayed inboxReset / retryAfterMs) can
                        // never be converted into PREEMPTED after `cursors.write`.
                        val beginCommit: () -> Unit = {
                            synchronized(lock) {
                                if (preemptionState.preempted || pullJob?.isActive == false) {
                                    throw CancellationException("preempted_by_foreground")
                                }
                                preemptionState.committing = true
                            }
                        }
                        val lockedResult =
                            try {
                                pullLocked(
                                    scope = scope,
                                    jitterSnapshots = jitterSnapshots,
                                    awaitSnapshotJitter = awaitSnapshotJitterUnlocked,
                                    onFirstSyncChanged = { trackedFirstSync = it },
                                    onFetchFailed = { failureTransport = it.transport },
                                    beginCommit = beginCommit,
                                )
                            } catch (cancellation: CancellationException) {
                                throw cancellation
                            } catch (error: Throwable) {
                                RaftSyncPullResult.Failed("exception_${error::class.simpleName ?: "unknown"}")
                            }
                        // Keep cursor clear & droppedAfterFailure updates inside the scope mutex so
                        // the next waiting pull never races against stale cursor state.
                        when {
                            lockedResult is RaftSyncPullResult.Failed && lockedResult.needsFullRefetchFallback -> {
                                cursors.clear(scope)
                                synchronized(lock) { droppedAfterFailure += scope }
                            }
                            lockedResult is RaftSyncPullResult.Synced -> synchronized(lock) { droppedAfterFailure -= scope }
                        }
                        lockedResult
                    } finally {
                        val releasing = heldHolder
                        heldHolder = null
                        if (releasing != null) releaseScopeMutex(releasing)
                    }
                }
            } catch (cancellation: CancellationException) {
                // Re-throw genuine outer caller cancellation (e.g. unselected server / sign-out).
                currentCoroutineContext().ensureActive()
                val wasPreempted = synchronized(lock) { preemptionState.preempted }
                if (wasPreempted) {
                    RaftSyncPullResult.Failed(RaftSyncPullResult.Failed.PREEMPTED, cursorKept = false)
                } else {
                    throw cancellation
                }
            }
        val pullDurationMillis = startedAt?.elapsedNow()?.inWholeMilliseconds?.coerceAtLeast(0L) ?: 0L
        val effectiveFirstSync = (result as? RaftSyncPullResult.Synced)?.firstSync ?: trackedFirstSync
        val timing =
            RaftSyncPullTiming(
                mutexWaitMillis = mutexWaitMillis,
                mutexHolderTrigger = if (mutexWaitMillis > 0L) mutexHolderTrigger else null,
                mutexHolderBackgrounded = if (mutexWaitMillis > 0L) mutexHolderBackgrounded else null,
                snapshotJitterMillis = snapshotJitterMillis,
                pullDurationMillis = pullDurationMillis,
            )
        logger(
            "sync_changes_pull serverId=${scope.serverId} trigger=$trigger " + when (result) {
                is RaftSyncPullResult.Synced ->
                    "result=synced pages=${result.pages} changes=${result.changes} firstSync=${result.firstSync} " +
                        "reset=${result.resetReason ?: "none"} truncated=${result.truncated} " +
                        "cursorAdvanced=${result.cursorAdvanced}" +
                        (result.inboxResetReason?.let { " inboxReset=$it" } ?: "") +
                        (result.savedResetReason?.let { " savedReset=$it" } ?: "") +
                        (result.retryAfterMillis?.let { " retryAfterMs=$it" } ?: "") +
                        (result.inboxReloadAfterMillis?.let { " inboxReloadAfterMs=$it" } ?: "") +
                        // `ignored=task:3`: one count per pull instead of a line per row.
                        (result.ignoredEntities.entries.joinToString(",") { (entity, count) -> "$entity:$count" }
                            .takeIf { it.isNotEmpty() }?.let { " ignored=$it" } ?: "")
                is RaftSyncPullResult.Failed ->
                    "result=failed code=${result.code} cursorKept=${result.cursorKept}" +
                        (effectiveFirstSync?.let { " firstSync=$it" } ?: "")
            } +
                " mutexWaitMs=$mutexWaitMillis" +
                (timing.mutexHolderTrigger?.let { " mutexHolderTrigger=$it" } ?: "") +
                (timing.mutexHolderBackgrounded?.let { " mutexHolderBg=$it" } ?: "") +
                (if (snapshotJitterMillis > 0L) " snapshotJitterMs=$snapshotJitterMillis" else "") +
                " durationMs=$pullDurationMillis"
        )
        return RaftSyncPullOutcome(
            result = result,
            timing = timing,
            firstSync = effectiveFirstSync,
            failureTransport = if (result is RaftSyncPullResult.Failed) failureTransport else null,
        )
    }

    private suspend fun fetch(serverId: ServerId, since: String?): RaftSyncChangesFetch =
        withTimeoutOrNull(outerTimeoutMillis) { api.changes(serverId, since = since, limit = pageLimit) }
            ?: RaftSyncChangesFetch.Failed("timeout")

    /**
     * A page request failed with [code] while [stored] is the cursor on disk (the one the pull
     * started from, or a first sync's: pages are only stored once the whole pull is done). A
     * transient failure ([isTransientSyncChangesFailure]) counts against [stored] and keeps it below
     * [SYNC_CHANGES_CURSOR_FAILURES_BEFORE_FORGET] in a row (#proj-mobile:#112); [pull] drops it
     * otherwise. A pull that succeeds rewrites the cursor, which sets the count back to 0.
     */
    private fun failedOnCursor(scope: RaftSyncScope, stored: String, code: String): RaftSyncPullResult.Failed {
        // Cancelled on the client or never sent (#proj-mobile:#602): no answer from the server, so the
        // cursor stays and its failure count is not touched.
        if (isClientSideSyncChangesFailure(code)) return RaftSyncPullResult.Failed(code, cursorKept = true)
        if (!isTransientSyncChangesFailure(code)) return RaftSyncPullResult.Failed(code)
        val failures = cursors.recordFailure(scope, stored)
        val kept = failures < SYNC_CHANGES_CURSOR_FAILURES_BEFORE_FORGET
        logger("sync_changes_cursor_failure serverId=${scope.serverId} code=$code failures=$failures kept=$kept")
        return RaftSyncPullResult.Failed(code, cursorKept = kept)
    }

    private suspend fun pullLocked(
        scope: RaftSyncScope,
        jitterSnapshots: Boolean,
        awaitSnapshotJitter: suspend () -> Unit,
        onFirstSyncChanged: (Boolean) -> Unit,
        onFetchFailed: (RaftSyncChangesFetch.Failed) -> Unit = {},
        beginCommit: () -> Unit,
    ): RaftSyncPullResult {
        val serverId = ServerId(scope.serverId)
        var firstSync = false
        var restarted = false
        var resetReason: String? = null
        var pages = 0
        var changes = 0
        var inboxRowsApplied = 0
        var inboxRowsReceived = 0
        var inboxRowsNotAppliedPages = 0
        var retryAfter: Long? = null
        var inboxReloadAfter: Long? = null
        var inboxResetReason: String? = null
        var savedResetReason: String? = null
        // Changes of the entities this client does not read (`task`), per entity, over the pages.
        val ignored = LinkedHashMap<String, Int>()
        // The cursor on disk. Pages advance only [cursor] (in memory) and it is stored once the whole
        // pull is done: a pull failing at page 3 of 5 keeps the cursor from before page 1, so the
        // kept cursor (#proj-mobile:#112) asks for pages 1-2 again rather than skipping them. They
        // were applied already; applying by (entity, id) again is harmless.
        var stored = cursors.read(scope)
        var cursor = stored
        var startCursor = stored
        firstSync = stored == null
        onFirstSyncChanged(firstSync)
        val rebootstrap = synchronized(lock) { scope in droppedAfterFailure }

        fun synced(truncated: Boolean): RaftSyncPullResult {
            if (!isCurrent(scope)) return RaftSyncPullResult.Failed(RaftSyncPullResult.Failed.SCOPE_RETIRED)
            val end = cursor ?: return RaftSyncPullResult.Failed("no_cursor")
            beginCommit()
            // Also when [end] is the stored cursor: a pull that succeeded sets the failure count back to 0.
            cursors.write(scope, end)
            return RaftSyncPullResult.Synced(
                pages, changes, firstSync, resetReason, truncated = truncated, cursorAdvanced = end != startCursor,
                retryAfterMillis = retryAfter,
                inboxReloadAfterMillis = inboxReloadAfter,
                inboxResetReason = inboxResetReason,
                ignoredEntities = ignored.toMap(),
                inboxRowsApplied = inboxRowsApplied,
                inboxRowsReceived = inboxRowsReceived,
                inboxRowsNotAppliedPages = inboxRowsNotAppliedPages,
                savedResetReason = savedResetReason,
            )
        }

        // A first sync takes every snapshot: nothing to retake on top of it.
        if (cursor != null) {
            if (!isCurrent(scope)) return RaftSyncPullResult.Failed("scope_retired")
            // A retake that throws must not drop the cursor (a failed pull would): the pages go on.
            try {
                sink.retakeFailedReloads(scope)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                logger("sync_changes_retake serverId=${scope.serverId} result=exception type=${error::class.simpleName ?: "unknown"}")
            }
        }
        while (true) {
            if (!isCurrent(scope)) return RaftSyncPullResult.Failed("scope_retired")
            if (cursor == null) {
                firstSync = true
                onFirstSyncChanged(true)
                val start =
                    when (val fetch = fetch(serverId, since = null)) {
                        is RaftSyncChangesFetch.Page -> fetch.page
                        RaftSyncChangesFetch.InvalidCursor -> return RaftSyncPullResult.Failed("invalid_cursor")
                        // No cursor to keep: the caller's full refetch stands in, except for a client-side
                        // failure (no fallback, #proj-mobile:#602), which gets the one transient retry
                        // instead (RaftSyncTransientRetry).
                        is RaftSyncChangesFetch.Failed -> {
                            onFetchFailed(fetch)
                            return RaftSyncPullResult.Failed(fetch.code)
                        }
                    }
                // Snapshots after the cursor was read: whatever changes during them comes again.
                // A RE-connect, an invalid_cursor restart or a re-bootstrap after a failure: full lists
                // every client may ask at once. Sign-in / server select take them at once.
                val waitedJitter = jitterSnapshots || restarted || rebootstrap
                if (waitedJitter) awaitSnapshotJitter()
                if (!isCurrent(scope)) return RaftSyncPullResult.Failed("scope_retired")
                // Because `awaitSnapshotJitter` releases the scope mutex, a concurrent non-jittered
                // pull (e.g. foreground return) may have already bootstrapped the scope while we
                // slept. Adopt its cursor instead of running a duplicate full-snapshot reload or
                // regressing the stored cursor.
                val concurrentCursor = if (waitedJitter) cursors.read(scope) else null
                if (concurrentCursor != null) {
                    firstSync = false
                    onFirstSyncChanged(false)
                    stored = concurrentCursor
                    cursor = concurrentCursor
                    startCursor = concurrentCursor
                } else {
                    if (!sink.reloadSnapshots(scope, RaftSyncSnapshot.All, reason = "first_sync")) {
                        return RaftSyncPullResult.Failed("snapshot_failed")
                    }
                    if (!isCurrent(scope)) return RaftSyncPullResult.Failed("scope_retired")
                    // Stored at once, unlike a page's: the snapshots hold everything up to it, so a
                    // page failing next keeps it (and the snapshots just taken) instead of a full reload.
                    cursors.write(scope, start.cursor)
                    stored = start.cursor
                    cursor = start.cursor
                }
            }
            if (pages >= maxPagesPerPull) return synced(truncated = true)
            val rosterMovesWatermark = captureRosterMovesWatermark()
            val page =
                when (val fetch = fetch(serverId, since = cursor)) {
                    is RaftSyncChangesFetch.Page -> fetch.page
                    RaftSyncChangesFetch.InvalidCursor -> {
                        cursors.clear(scope)
                        if (restarted) return RaftSyncPullResult.Failed("invalid_cursor")
                        restarted = true
                        stored = null
                        cursor = null
                        continue
                    }
                    is RaftSyncChangesFetch.Failed -> {
                        onFetchFailed(fetch)
                        return stored?.let { failedOnCursor(scope, it, fetch.code) } ?: RaftSyncPullResult.Failed(fetch.code)
                    }
                }
            pages += 1
            if (!isCurrent(scope)) return RaftSyncPullResult.Failed("scope_retired")
            val reset = page.reset
            // Only the last page's wait counts: an earlier page's held row is asked for again by the pages after it.
            retryAfter = page.retryAfterMillis?.let(::syncRetryAfterMillis)
            if (reset != null) {
                resetReason = reset.reason
                awaitSnapshotJitter()
                if (!isCurrent(scope)) return RaftSyncPullResult.Failed("scope_retired")
                // If another pull already recovered and advanced the stored cursor while we slept
                // outside the scope mutex, adopt that fresher cursor instead of redundantly
                // reloading snapshots or regressing the cursor.
                val concurrentCursor = cursors.read(scope)
                if (concurrentCursor != null && concurrentCursor != stored) {
                    resetReason = null
                    stored = concurrentCursor
                    cursor = concurrentCursor
                    startCursor = concurrentCursor
                    continue
                }
                if (!sink.reloadSnapshots(scope, reset.snapshots, reason = "reset_${reset.reason}")) {
                    return RaftSyncPullResult.Failed("snapshot_failed")
                }
                if (!isCurrent(scope)) return RaftSyncPullResult.Failed("scope_retired")
                sink.onSavedFullReset(scope, reason = "reset_${reset.reason}")
            } else {
                changes += page.changes.size
                page.ignoredEntities.forEach { (entity, count) -> ignored[entity] = (ignored[entity] ?: 0) + count }
                page.savedReset?.let { savedResetReason = it.reason }
                val plan = page.changes.toSyncApplyPlan(savedReset = page.savedReset, rosterMovesWatermark = rosterMovesWatermark)
                inboxRowsReceived += page.changes.count { it is RaftSyncInboxRowChange }
                if (!plan.isEmpty) {
                    val applied = sink.applyPage(scope, plan)
                    inboxRowsApplied += applied.inboxRowsApplied
                    if (applied.inboxRowsNotApplied) inboxRowsNotAppliedPages += 1
                }
                // inboxReset: the changes above still apply (unlike `reset`); then the inbox snapshot, at
                // once or, with `retryAfterMs`, after it (the caller schedules that one).
                page.inboxReset?.let { inboxReset ->
                    inboxResetReason = inboxReset.reason
                    val wait = page.retryAfterMillis
                    if (wait == null) {
                        if (!isCurrent(scope)) return RaftSyncPullResult.Failed("scope_retired")
                        sink.reloadInbox(scope, reason = "inbox_reset_${inboxReset.reason}")
                    } else {
                        inboxReloadAfter = syncRetryAfterMillis(wait)
                    }
                }
            }
            if (!isCurrent(scope)) return RaftSyncPullResult.Failed("scope_retired")
            cursor = page.cursor
            if (!page.hasMore) return synced(truncated = false)
        }
    }
}
