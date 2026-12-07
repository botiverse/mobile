package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.MemberKind
import build.raft.app.model.ServerId
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

/**
 * Screen-level snapshot of one server's resolved joint-channel actors and settlement tick
 * (#proj-mobile:#553). Collected once at the screen owner so per-row reads use Compose
 * `derivedStateOf` with zero per-row coroutines.
 */
@RaftCoreInternalApi data class JointActorServerSnapshot(
    val scopeKey: Any?,
    val rows: Map<String, ResolvedActor>,
    val settledTick: Long,
)

/**
 * Display identities of senders no roster of this server carries: a joint channel's people and
 * agents whose home is the other server. Filled on demand from `POST /api/actors/resolve`
 * ([ActorResolveApi]); mirrors web `store/localTables/actorResolve.ts` (slock 808bfe1c4, #11197).
 *
 * Rules:
 * - Scoped per signed-in owner (environment + account) and server; a row of one scope is never read
 *   for another.
 * - Callers ask only for joint-channel senders; a ref this server's members / agents know (deleted
 *   agents too) is never asked, checked again when the batch is sent.
 * - Asked once per scope: refs are batched (one short debounce, chunks of
 *   [ACTOR_RESOLVE_MAX_ACTORS]), deduped, and one batch per scope is in flight at a time. An id the
 *   server leaves out is not asked again; any failure marks the refs asked and is not retried.
 * - 403 (guest) or 404/405/501 (a server without the route) turns the scope off for the session:
 *   current behaviour stays, no error is surfaced.
 * - An answer is applied only while its scope is still the server's current owner and no clear ran
 *   since the request; otherwise it is dropped. An answer equal to the stored rows does not re-emit.
 * - [clear] (sign-out / account retirement) and [clearServer] (lost access) forget rows, asked
 *   refs and disabled scopes.
 */
class SharedJointActorDirectory @RaftCoreInternalApi constructor(
    private val coroutineScope: CoroutineScope,
    /** The current owner of [ServerId]'s data, or null while signed out. Synchronous. */
    private val owner: (ServerId) -> ProcessServerMembersOwner?,
    /**
     * The same owner as an observable flow: a row mounted before the auth context is ready (cold
     * start, account switch) asks once the owner appears.
     */
    private val ownerFlow: (ServerId) -> Flow<ProcessServerMembersOwner?> = { serverId -> flowOf(owner(serverId)) },
    /** True when this server's members / agents (deleted agents too) already know [ActorResolveRef]. */
    private val knownLocally: (ServerId, ActorResolveRef) -> Boolean,
    private val resolve: suspend (ServerId, List<ActorResolveRef>) -> ActorResolveOutcome,
    private val debounceMillis: Long = ACTOR_RESOLVE_DEBOUNCE_MILLIS,
    private val refStore: RaftJointActorRefStore? = null,
    private val logger: (String) -> Unit = {},
) {
    private data class Scope(
        val environmentId: String,
        val accountId: String,
        val serverId: String,
    ) {
        val ownerKey: String get() = "$environmentId|$accountId"
    }

    private class ScopeRequests {
        val asked = mutableSetOf<String>()
        val completed = mutableSetOf<String>()
        val pending = LinkedHashMap<String, ActorResolveRef>()
        var flight: Job? = null
        var disabled = false
        var lastConnectedEpoch: Long? = null
    }

    private val lock = SynchronizedObject()
    private val requests = mutableMapOf<Scope, ScopeRequests>()
    private val hydratedScopes = mutableSetOf<Scope>()
    /** Actor ids hydrated from disk in each scope: painted on frame 1, still revalidated once in the background. */
    private val seededFromDurableByScope = mutableMapOf<Scope, MutableSet<String>>()
    private val _rows = MutableStateFlow<Map<Scope, Map<String, ResolvedActor>>>(emptyMap())
    private val _settledTick = MutableStateFlow(0L)

    /** Rows per scope, keyed by actor id. Exposed for tests and diagnostics. */
    @RaftCoreInternalApi val rows: StateFlow<Map<*, Map<String, ResolvedActor>>> get() = _rows.asStateFlow()

    private fun scopeOf(serverId: ServerId): Scope? {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return null
        return owner(ServerId(cleanServerId)).toScope(cleanServerId)
    }

    private fun ProcessServerMembersOwner?.toScope(cleanServerId: String): Scope? {
        val current = this ?: return null
        if (current.serverId.trim() != cleanServerId) return null
        return Scope(current.environmentId.trim(), current.accountId.trim(), cleanServerId)
    }

    private fun ensureHydrated(scope: Scope?) {
        val store = refStore ?: return
        if (scope == null) return
        synchronized(lock) {
            if (!hydratedScopes.add(scope)) return
            val persisted = store.readServer(scope.serverId, scope.ownerKey)
            if (persisted.isEmpty()) return
            val current = _rows.value
            val existing = current[scope].orEmpty()
            // Live memory entries always outrank persisted rows; persisted-only ids stay eligible
            // for one background revalidation so avatars/names updated while offline refresh cleanly.
            val seededIds = persisted.keys - existing.keys
            if (seededIds.isNotEmpty()) {
                seededFromDurableByScope.getOrPut(scope) { mutableSetOf() }.addAll(seededIds)
            }
            val merged = persisted + existing
            if (merged != existing) {
                _rows.value = current + (scope to merged)
            }
        }
    }

    private fun Map<Scope, Map<String, ResolvedActor>>.rowFor(scope: Scope?, id: String, kind: MemberKind?): ResolvedActor? {
        val row = scope?.let { this[it] }?.get(id) ?: return null
        return row.takeIf { kind == null || it.kind == kind }
    }

    /** The resolved row for [id] on [serverId] for the current owner, if any. */
    fun current(serverId: ServerId, id: String, kind: MemberKind? = null): ResolvedActor? {
        val scope = scopeOf(serverId)
        ensureHydrated(scope)
        return _rows.value.rowFor(scope, id.trim(), kind)
    }

    /** All resolved actors currently cached for [serverId] in the current owner's scope (read-only). */
    @RaftCoreInternalApi fun currentActors(serverId: ServerId): List<ResolvedActor> {
        val scope = scopeOf(serverId) ?: return emptyList()
        ensureHydrated(scope)
        return _rows.value[scope]?.values?.toList().orEmpty()
    }

    /** Current server-scoped snapshot for Compose screen-level hoisting (#proj-mobile:#553). */
    @RaftCoreInternalApi fun currentServerSnapshot(serverId: ServerId): JointActorServerSnapshot {
        val scope = scopeOf(serverId) ?: return JointActorServerSnapshot(null, emptyMap(), _settledTick.value)
        ensureHydrated(scope)
        return JointActorServerSnapshot(
            scopeKey = scope,
            rows = _rows.value[scope].orEmpty(),
            settledTick = _settledTick.value,
        )
    }

    /** Reactive server-scoped snapshot collected once per screen instead of per row (#proj-mobile:#553). */
    @OptIn(ExperimentalCoroutinesApi::class)
    @RaftCoreInternalApi fun serverSnapshotFlow(serverId: ServerId): Flow<JointActorServerSnapshot> {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() }
            ?: return flowOf(JointActorServerSnapshot(null, emptyMap(), 0L))
        return ownerFlow(ServerId(cleanServerId))
            .map { it.toScope(cleanServerId) }
            .distinctUntilChanged()
            .flatMapLatest { scope ->
                if (scope == null) {
                    flowOf(JointActorServerSnapshot(null, emptyMap(), 0L))
                } else {
                    ensureHydrated(scope)
                    combine(_rows, _settledTick) { rows, tick ->
                        JointActorServerSnapshot(
                            scopeKey = scope,
                            rows = rows[scope].orEmpty(),
                            settledTick = tick,
                        )
                    }
                }
            }
            .distinctUntilChanged()
    }

    /** Observes the cached resolved row for [id] without issuing a resolve request. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @RaftCoreInternalApi fun cachedActorFlow(serverId: ServerId, id: String, kind: MemberKind? = null): Flow<ResolvedActor?> {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return flowOf(null)
        val cleanId = id.trim()
        if (cleanId.isEmpty()) return flowOf(null)
        return ownerFlow(ServerId(cleanServerId))
            .map { it.toScope(cleanServerId) }
            .distinctUntilChanged()
            .flatMapLatest { scope ->
                if (scope == null) {
                    flowOf(null)
                } else {
                    ensureHydrated(scope)
                    _rows.map { rows -> rows.rowFor(scope, cleanId, kind) }
                }
            }
            .distinctUntilChanged()
    }

    /**
     * The resolved row for [id] in the owner's current scope, asking the server for it whenever a
     * scope becomes current (first collection, or the owner appearing / changing) and the row is
     * still missing. Emits again only when that row changes.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun actorFlow(serverId: ServerId, ref: ActorResolveRef): Flow<ResolvedActor?> {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return flowOf(null)
        val id = ref.id.trim()
        return ownerFlow(ServerId(cleanServerId))
            .map { it.toScope(cleanServerId) }
            .distinctUntilChanged()
            .flatMapLatest { scope ->
                if (scope == null) {
                    flowOf(null)
                } else {
                    ensureHydrated(scope)
                    _rows
                        .map { rows -> rows.rowFor(scope, id, ref.kind) }
                        .onStart { requestIn(scope, listOf(ref)) }
                }
            }
            .distinctUntilChanged()
    }

    /** Asks for the refs this scope has no row for and has not asked yet. Cheap to call repeatedly. */
    fun request(serverId: ServerId, refs: List<ActorResolveRef>) {
        val scope = scopeOf(serverId) ?: return
        ensureHydrated(scope)
        requestIn(scope, refs)
    }

    private fun requestIn(scope: Scope, refs: List<ActorResolveRef>) {
        synchronized(lock) {
            val state = requests.getOrPut(scope) { ScopeRequests() }
            if (state.disabled) return
            val stored = _rows.value[scope].orEmpty()
            val seeded = seededFromDurableByScope[scope].orEmpty()
            refs.forEach { raw ->
                if (raw.kind != MemberKind.Human && raw.kind != MemberKind.Agent) return@forEach
                val ref = raw.copy(id = raw.id.trim())
                if (!isActorResolveId(ref.id)) return@forEach
                val key = ref.key
                val hasFreshRow = stored[ref.id]?.kind == ref.kind && ref.id !in seeded
                if (key in state.asked || key in state.pending || hasFreshRow) return@forEach
                if (knownLocally(ServerId(scope.serverId), ref)) return@forEach
                state.pending[key] = ref
            }
            if (state.pending.isEmpty() || state.flight != null) return
            val flight = coroutineScope.launch(start = CoroutineStart.LAZY) { runFlight(scope, state) }
            state.flight = flight
            flight.start()
        }
    }

    /** The single in-flight batch loop of one scope: debounce, send, repeat while refs queued up. */
    private suspend fun runFlight(scope: Scope, state: ScopeRequests) {
        val serverId = ServerId(scope.serverId)
        val self = currentCoroutineContext()[Job]
        try {
            while (true) {
                delay(debounceMillis)
                val batch =
                    synchronized(lock) {
                        if (!isLive(scope, state)) return finishLocked(state, self)
                        val stored = _rows.value[scope].orEmpty()
                        val seeded = seededFromDurableByScope[scope].orEmpty()
                        val refs =
                            state.pending.values.filter { ref ->
                                // A roster may have learned it while the batch waited: not asked, so
                                // it stays askable if that roster later drops it.
                                val hasFreshRow = stored[ref.id]?.kind == ref.kind && ref.id !in seeded
                                !hasFreshRow && !knownLocally(serverId, ref)
                            }
                        state.pending.clear()
                        refs.forEach { state.asked += it.key }
                        // Nothing to send: the loop ends here, under the same lock a request()
                        // checks `flight` under, so a ref queued right after starts a new flight.
                        if (refs.isEmpty()) return finishLocked(state, self)
                        refs
                    }
                for (chunk in batch.chunked(ACTOR_RESOLVE_MAX_ACTORS)) {
                    val outcome =
                        try {
                            resolve(serverId, chunk)
                        } catch (cancellation: CancellationException) {
                            throw cancellation
                        } catch (error: Throwable) {
                            ActorResolveOutcome.Failed(code = -1)
                        }
                    synchronized(lock) {
                        // A sign-out, account switch or clear since the request: the answer is for
                        // a scope nobody reads now.
                        if (!isLive(scope, state)) return finishLocked(state, self)
                        chunk.forEach { state.completed += it.key }
                        when (outcome) {
                            is ActorResolveOutcome.Resolved -> upsert(scope, outcome.actors)
                            ActorResolveOutcome.Unavailable -> {
                                state.disabled = true
                                state.pending.clear()
                                finishLocked(state, self)
                            }
                            is ActorResolveOutcome.Failed -> Unit
                        }
                        bumpSettledLocked()
                    }
                    when (outcome) {
                        ActorResolveOutcome.Unavailable -> {
                            logger("actor_resolve_unavailable refs=${chunk.size}")
                            return
                        }
                        is ActorResolveOutcome.Failed ->
                            logger("actor_resolve_failed code=${outcome.code} refs=${chunk.size} retried=false")
                        is ActorResolveOutcome.Resolved -> Unit
                    }
                }
                synchronized(lock) {
                    // Same rule: decide "nothing queued" and release the flight in one locked step.
                    if (!isLive(scope, state) || state.pending.isEmpty()) return finishLocked(state, self)
                }
            }
        } finally {
            synchronized(lock) {
                if (state.flight === self) {
                    state.flight = null
                    bumpSettledLocked()
                }
            }
        }
    }

    /** Under [lock]: this flight is over; the next request() starts a new one. */
    private fun finishLocked(state: ScopeRequests, self: Job?) {
        if (state.flight === self) {
            state.flight = null
            bumpSettledLocked()
        }
    }

    private fun isLive(scope: Scope, state: ScopeRequests): Boolean =
        requests[scope] === state && scopeOf(ServerId(scope.serverId)) == scope

    /** True once [ref] in [serverId]'s current scope has a stored row, is known locally, finished its resolve attempt, or no resolve can run. */
    @RaftCoreInternalApi fun isSettled(serverId: ServerId, kind: MemberKind, id: String): Boolean {
        val scope = scopeOf(serverId) ?: return true
        val cleanId = id.trim().takeIf { it.isNotEmpty() } ?: return true
        if (!isActorResolveId(cleanId)) return true
        ensureHydrated(scope)
        return isSettledLockedCheck(scope, ActorResolveRef(kind, cleanId))
    }

    /** Reactive counterpart to [isSettled]: flips to true once a row arrives, a resolve chunk finishes, or the scope disables. */
    @OptIn(ExperimentalCoroutinesApi::class)
    @RaftCoreInternalApi fun settledFlow(serverId: ServerId, kind: MemberKind, id: String): Flow<Boolean> {
        val cleanServerId = serverId.value.trim().takeIf { it.isNotEmpty() } ?: return flowOf(true)
        val cleanId = id.trim().takeIf { it.isNotEmpty() } ?: return flowOf(true)
        if (!isActorResolveId(cleanId)) return flowOf(true)
        val ref = ActorResolveRef(kind, cleanId)
        return ownerFlow(ServerId(cleanServerId))
            .map { it.toScope(cleanServerId) }
            .distinctUntilChanged()
            .flatMapLatest { scope ->
                if (scope == null) {
                    flowOf(true)
                } else {
                    ensureHydrated(scope)
                    _settledTick.map { isSettledLockedCheck(scope, ref) }
                }
            }
            .distinctUntilChanged()
    }

    private fun isSettledLockedCheck(scope: Scope, ref: ActorResolveRef): Boolean =
        synchronized(lock) {
            if (_rows.value.rowFor(scope, ref.id, ref.kind) != null) return@synchronized true
            if (knownLocally(ServerId(scope.serverId), ref)) return@synchronized true
            val state = requests[scope] ?: return@synchronized false
            state.disabled || ref.key in state.completed
        }

    private fun bumpSettledLocked() {
        _settledTick.value += 1L
    }

    /** Under [lock]. No row changed: no emission. */
    private fun upsert(scope: Scope, actors: List<ResolvedActor>) {
        if (actors.isEmpty()) return
        seededFromDurableByScope[scope]?.let { seeded ->
            actors.forEach { seeded.remove(it.id) }
            if (seeded.isEmpty()) seededFromDurableByScope.remove(scope)
        }
        val current = _rows.value
        val existing = current[scope].orEmpty()
        val next = existing.toMutableMap()
        actors.forEach { actor -> next[actor.id] = actor }
        if (next == existing) return
        _rows.value = current + (scope to next)
        refStore?.record(scope.serverId, scope.ownerKey, actors)
        bumpSettledLocked()
    }

    /**
     * Realtime `actor:updated` on [serverId]'s socket: an other-server agent of a joint channel changed
     * its name or avatar. Its row in the current owner's scope is replaced, so faces and names follow
     * without a re-resolve (web `applyActorUpdatedEvent` → `upsertActorsIfCurrent`).
     */
    fun applyActorUpdated(serverId: ServerId, actor: ResolvedActor) {
        val scope = scopeOf(serverId) ?: return
        synchronized(lock) {
            if (scopeOf(ServerId(scope.serverId)) != scope) return
            upsert(scope, listOf(actor))
        }
        logger("actor_updated server=${scope.serverId} kind=${actor.kind.name.lowercase()}")
    }

    /**
     * Realtime `actor:invalidated` on [serverId]'s socket (`slock#18482`): a joint-channel peer
     * agent was deleted. Drop matching cached rows (memory + durable ref store), forget them as
     * asked, and immediately re-resolve any ref this scope had already shown or asked for so
     * mounted screens learn `deletedAt` live.
     */
    fun applyActorInvalidated(serverId: ServerId, refs: List<ActorResolveRef>) {
        val scope = scopeOf(serverId) ?: return
        ensureHydrated(scope)
        val validRefs =
            refs.mapNotNull { raw ->
                if (raw.kind != MemberKind.Human && raw.kind != MemberKind.Agent) return@mapNotNull null
                val cleanId = raw.id.trim()
                if (!isActorResolveId(cleanId)) return@mapNotNull null
                ActorResolveRef(raw.kind, cleanId)
            }.distinctBy { it.key }
        if (validRefs.isEmpty()) return
        val reaskRefs = mutableListOf<ActorResolveRef>()
        synchronized(lock) {
            if (scopeOf(ServerId(scope.serverId)) != scope) return
            val state = requests[scope]
            val current = _rows.value
            val existing = current[scope].orEmpty()
            val seeded = seededFromDurableByScope[scope]
            val next = existing.toMutableMap()
            val removedIds = mutableListOf<String>()
            var changed = false
            validRefs.forEach { ref ->
                val stored = next[ref.id]
                val matchesStored = stored != null && stored.kind == ref.kind
                val wasTracked =
                    matchesStored ||
                        (state != null && (ref.key in state.asked || ref.key in state.completed || ref.key in state.pending)) ||
                        (seeded != null && ref.id in seeded)
                if (matchesStored) {
                    next.remove(ref.id)
                    removedIds += ref.id
                    changed = true
                }
                if (seeded != null && seeded.remove(ref.id)) {
                    changed = true
                }
                if (state != null) {
                    if (state.asked.remove(ref.key)) changed = true
                    if (state.completed.remove(ref.key)) changed = true
                    if (state.pending.remove(ref.key) != null) changed = true
                }
                if (wasTracked) {
                    reaskRefs += ref
                }
            }
            if (seeded != null && seeded.isEmpty()) {
                seededFromDurableByScope.remove(scope)
            }
            if (removedIds.isNotEmpty()) {
                _rows.value = if (next.isEmpty()) current - scope else current + (scope to next)
            }
            // Always evict invalidated ids from durable storage too, even if this scope hadn't hydrated them.
            refStore?.remove(scope.serverId, scope.ownerKey, validRefs.map { it.id })
            if (changed) {
                bumpSettledLocked()
            }
        }
        if (reaskRefs.isNotEmpty()) {
            requestIn(scope, reaskRefs)
        }
        logger("actor_invalidated server=${scope.serverId} refs=${validRefs.size} reask=${reaskRefs.size}")
    }

    /**
     * Reconnect safety net (`slock#18482`): a socket reconnection after being offline forgets prior
     * `asked` marks and marks kept external rows for one background revalidation when next shown
     * (without flashing away their cached avatars). The first `rooms_joined` in a scope only records
     * the epoch so cold-start resolves are not duplicated.
     */
    fun onRoomsJoined(serverId: ServerId, transportEpoch: Long) {
        val scope = scopeOf(serverId) ?: return
        var forgot = false
        synchronized(lock) {
            if (scopeOf(ServerId(scope.serverId)) != scope) return
            val state = requests.getOrPut(scope) { ScopeRequests() }
            val previousEpoch = state.lastConnectedEpoch
            state.lastConnectedEpoch = transportEpoch
            if (previousEpoch == null || previousEpoch == transportEpoch) return
            state.asked.clear()
            state.completed.clear()
            val externalIds =
                _rows.value[scope]
                    .orEmpty()
                    .values
                    .filter { it.homeServerId != scope.serverId }
                    .map { it.id }
            if (externalIds.isNotEmpty()) {
                seededFromDurableByScope.getOrPut(scope) { mutableSetOf() }.addAll(externalIds)
            }
            forgot = true
        }
        if (forgot) {
            logger("actor_resolve_reconnect_reset server=${scope.serverId} epoch=$transportEpoch")
        }
    }

    /** Forgets every row, asked ref, pending batch and disabled scope (sign-out, account retirement). */
    fun clear() {
        synchronized(lock) {
            requests.values.forEach { it.flight?.cancel() }
            requests.clear()
            hydratedScopes.clear()
            seededFromDurableByScope.clear()
            _rows.value = emptyMap()
            bumpSettledLocked()
        }
    }

    /** Forgets [serverId] for every owner (the person lost access to it, or it was removed). */
    fun clearServer(serverId: ServerId) {
        val key = serverId.value.trim()
        synchronized(lock) {
            val scopes = requests.keys.filter { it.serverId == key }
            scopes.forEach { requests.remove(it)?.flight?.cancel() }
            hydratedScopes.removeAll { it.serverId == key }
            seededFromDurableByScope.keys.filter { it.serverId == key }.forEach(seededFromDurableByScope::remove)
            _rows.value = _rows.value.filterKeys { it.serverId != key }
            refStore?.forgetServer(key)
            bumpSettledLocked()
        }
    }

    @RaftCoreInternalApi companion object {
        const val ACTOR_RESOLVE_DEBOUNCE_MILLIS = 50L
    }
}
