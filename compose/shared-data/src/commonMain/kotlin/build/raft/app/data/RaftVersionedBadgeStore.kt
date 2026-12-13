@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.data

import kotlin.concurrent.Volatile
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

const val RAFT_VERSIONED_BADGE_PREF_KEY = "raft_versioned_badge_state_v1"

/**
 * Provisional hold timeout `T = 30 s` (`#proj-notification:#9` contract §4).
 * Bounds local lowering holds when RisingWave lags or when a write carries no `readSeq`.
 */
const val RAFT_BADGE_HOLD_TIMEOUT_MILLIS = 30_000L

const val RAFT_BADGE_VERSION_GAP_MIN_MILLIS = -86_400_000L
const val RAFT_BADGE_VERSION_GAP_MAX_MILLIS = 86_400_000L

private val versionedBadgeJson =
    Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
        explicitNulls = false
    }

/** Closed source enum for versioned badge inputs (`#proj-notification:#9` §6 / §8). */
enum class RaftVersionedBadgeSource(val wire: String) {
    Alert("alert"),
    Sync("sync"),
    Retract("retract"),
    Realtime("realtime"),
    Http("http");

    fun toBadgeSource(): RaftBadgeSource =
        when (this) {
            Alert -> RaftBadgeSource.Alert
            Sync -> RaftBadgeSource.Sync
            Retract -> RaftBadgeSource.Retract
            Realtime -> RaftBadgeSource.Realtime
            Http -> RaftBadgeSource.Http
        }

    companion object {
        fun fromWire(raw: String?): RaftVersionedBadgeSource? {
            val clean = raw?.trim()?.lowercase() ?: return null
            return entries.firstOrNull { it.wire == clean }
        }
    }
}

/** One per-server term of a full versioned badge snapshot (`#proj-notification:#9` §2). */
@Serializable
data class RaftServerBadgeTerm(
    val serverId: String,
    val count: Int,
    val readSeq: Long,
) {
    init {
        require(serverId.isNotBlank()) { "serverId must not be blank" }
        require(count >= 0) { "count must be >= 0" }
        require(readSeq >= 0L) { "readSeq must be >= 0" }
    }
}

/** Full cross-server badge snapshot (`GET /api/me/badge` and realtime `notification:badge`). */
@Serializable
data class RaftVersionedBadgeSnapshot(
    val computedAt: Long,
    val total: Int,
    val byServer: List<RaftServerBadgeTerm>,
) {
    init {
        require(computedAt > 0L) { "computedAt must be > 0" }
        require(total >= 0) { "total must be >= 0" }
    }
}

/** Single-server badge term carried on APNs/FCM `alert`, `sync`, and `retract` pushes (`slock#17388`). */
data class RaftSingleServerBadgeTerm(
    val serverId: String,
    val serverBadge: Int,
    val computedAt: Long,
    val readSeq: Long,
    val legacyTotalBadge: Int? = null,
) {
    init {
        require(serverId.isNotBlank()) { "serverId must not be blank" }
        require(serverBadge >= 0) { "serverBadge must be >= 0" }
        require(computedAt > 0L) { "computedAt must be > 0" }
        require(readSeq >= 0L) { "readSeq must be >= 0" }
        if (legacyTotalBadge != null) {
            require(legacyTotalBadge >= 0) { "legacyTotalBadge must be >= 0" }
        }
    }
}

/** Active local lowering hold for one server (`#proj-notification:#9` §4). */
sealed interface ActiveBadgeHold {
    val startedAtMs: Long
    val expiresAtMs: Long

    /** Lowering read / read-all with `X-Raft-Read-Seq`: holds until `incoming.readSeq >= targetReadSeq` or expiry. */
    data class ReadSeq(
        val targetReadSeq: Long,
        override val startedAtMs: Long,
        override val expiresAtMs: Long,
    ) : ActiveBadgeHold

    /** Step 1 Done / unfollow / mute (no `readSeq`): holds until expiry, lowering monotonically if incoming count <= local. */
    data class TimeOnly(
        override val startedAtMs: Long,
        override val expiresAtMs: Long,
    ) : ActiveBadgeHold

    /** Fallback for read / read-all without `X-Raft-Read-Seq`: holds only until next newer full snapshot or expiry. */
    data class UntilNextSnapshot(
        val minSnapshotComputedAt: Long,
        override val startedAtMs: Long,
        override val expiresAtMs: Long,
    ) : ActiveBadgeHold
}

/** Persisted per-server badge state maintained by [VersionedBadgeEngine]. */
data class ServerBadgeState(
    val effectiveCount: Int,
    val serverComputedAt: Long = 0L,
    val lastSnapshotReadSeq: Long = 0L,
    val localReadSeq: Long = 0L,
    val holds: List<ActiveBadgeHold> = emptyList(),
) {
    constructor(
        effectiveCount: Int,
        serverComputedAt: Long = 0L,
        lastSnapshotReadSeq: Long = 0L,
        localReadSeq: Long = 0L,
        hold: ActiveBadgeHold?,
    ) : this(
        effectiveCount = effectiveCount,
        serverComputedAt = serverComputedAt,
        lastSnapshotReadSeq = lastSnapshotReadSeq,
        localReadSeq = localReadSeq,
        holds = listOfNotNull(hold),
    )

    /** Most recently armed active hold on this server, or `null` when [holds] is empty. */
    val hold: ActiveBadgeHold?
        get() = holds.lastOrNull()
}

/** One expired local badge hold released at [ageMs] milliseconds after start. */
data class ExpiredBadgeHold(
    val serverId: String,
    val ageMs: Long,
)

/** Result of applying a full snapshot or single-server push term. */
data class VersionedBadgeApplyResult(
    val effectiveTotal: Int,
    val effectiveServerCount: Int? = null,
    val effectiveByServer: Map<String, Int>,
    val applied: Boolean,
    val staleDropped: Boolean,
    val heldServerCount: Int,
    val readSeqRegressed: Boolean,
    val expiredHolds: List<ExpiredBadgeHold> = emptyList(),
    /** Full snapshots only: servers whose local hold this snapshot released (not counting hold expiry). */
    val holdsReleased: Int = 0,
    /** Full snapshots only: hold / read-seq state captured under the same lock just before this snapshot applied. */
    val preSnapshot: VersionedBadgePreSnapshotDiagnostics? = null,
)

/**
 * Hold and read-seq state read inside [VersionedBadgeEngine.applyFullSnapshot] after due holds expire
 * but before the snapshot's terms apply. A full snapshot releases holds and raises `lastSnapshotReadSeq`,
 * so the same values read after the apply are structurally `0` / caught up.
 */
data class VersionedBadgePreSnapshotDiagnostics(
    val heldServers: Int,
    val readSeqBehindServers: Int,
    val localReadSeqByServer: Map<String, Long>,
    val snapshotReadSeqByServer: Map<String, Long>,
)

/** Public reactive summary of the versioned badge store. */
data class VersionedBadgePublicState(
    val hasFullSnapshot: Boolean = false,
    val effectiveTotal: Int = 0,
    val effectiveByServer: Map<String, Int> = emptyMap(),
    val appliedComputedAt: Long = 0L,
    val heldServerCount: Int = 0,
    val earliestHoldExpiryMillis: Long? = null,
    val lastSource: RaftBadgeSource? = null,
)

/** Structured Step 1 telemetry snapshot aligned with `mobile.badge.reconciled` (`#proj-notification:#9` §8). */
data class VersionedBadgeDiagnosticsSnapshot(
    val appliedComputedAt: Long,
    val serverComputedAt: Long,
    val lastWrittenBadge: Int?,
    val msSinceLastPush: Long?,
    val staleDroppedAlert: Int,
    val staleDroppedSync: Int,
    val staleDroppedRetract: Int,
    val staleDroppedRealtime: Int,
    val staleDroppedHttp: Int,
    val snapshotReadSeq: Long,
    val localReadSeq: Long,
    val readSeqBehindServers: Int,
    val heldServers: Int,
    val holdExpired: Int,
    val holdExpiredAgeMs: Long,
    val readSeqRegressed: Int,
    /** Positive `X-Raft-Read-Seq` values reported to the store since the last `resetCounters` read. */
    val readSeqHeadersSeen: Int = 0,
    /** Holds the reconciling full snapshot released; `null` when no snapshot applied (e.g. transient failure). */
    val holdsReleasedBySnapshot: Int? = null,
    /** Highest `byServer[].readSeq` on the wire of the reconciling snapshot; `null` when no snapshot applied. */
    val snapshotReadSeqMax: Long? = null,
    /** Whether the active server appears in the reconciling snapshot's `byServer`; `null` when unknown. */
    val activeInSnapshot: Boolean? = null,
    /** Lagging badge raises (`0 < incomingReadSeq < localReadSeq`, `incomingCount > effectiveCount`) guarded per trigger (`#proj-o11y:#55`). */
    val readSeqGuardedAlert: Int = 0,
    val readSeqGuardedSync: Int = 0,
    val readSeqGuardedRetract: Int = 0,
    val readSeqGuardedRealtime: Int = 0,
    val readSeqGuardedHttp: Int = 0,
) {
    /**
     * Records what the reconciling snapshot carried on the wire, independent of how the store merged it:
     * [snapshotReadSeqMax] across its `byServer` terms and whether [activeServerId] is one of them.
     */
    fun withReconcilingSnapshot(
        snapshot: RaftVersionedBadgeSnapshot?,
        activeServerId: String?,
    ): VersionedBadgeDiagnosticsSnapshot {
        if (snapshot == null) return this
        val active = activeServerId?.trim()?.takeIf { it.isNotEmpty() }
        return copy(
            snapshotReadSeqMax = snapshot.byServer.maxOfOrNull { it.readSeq }?.coerceAtLeast(0L) ?: 0L,
            activeInSnapshot = active?.let { id -> snapshot.byServer.any { it.serverId.trim() == id } },
        )
    }

    /**
     * Replaces [heldServers], [readSeqBehindServers], [localReadSeq], and [snapshotReadSeq] with the values
     * captured before the reconciling snapshot applied ([pre]) for [activeServerId], and records
     * [holdsReleasedBySnapshot]. Returns `this` unchanged (apart from the release count) when [pre] is `null`.
     */
    fun withPreSnapshot(
        pre: VersionedBadgePreSnapshotDiagnostics?,
        activeServerId: String?,
        holdsReleasedBySnapshot: Int,
    ): VersionedBadgeDiagnosticsSnapshot {
        val released = holdsReleasedBySnapshot.coerceAtLeast(0)
        if (pre == null) return copy(holdsReleasedBySnapshot = released)
        val active = activeServerId?.trim()?.takeIf { it.isNotEmpty() }
        return copy(
            heldServers = pre.heldServers,
            readSeqBehindServers = pre.readSeqBehindServers,
            localReadSeq = active?.let { pre.localReadSeqByServer[it] } ?: 0L,
            snapshotReadSeq = active?.let { pre.snapshotReadSeqByServer[it] } ?: 0L,
            holdsReleasedBySnapshot = released,
        )
    }

    val staleDroppedBySource: Map<RaftVersionedBadgeSource, Int>
        get() =
            mapOf(
                RaftVersionedBadgeSource.Alert to staleDroppedAlert,
                RaftVersionedBadgeSource.Sync to staleDroppedSync,
                RaftVersionedBadgeSource.Retract to staleDroppedRetract,
                RaftVersionedBadgeSource.Realtime to staleDroppedRealtime,
                RaftVersionedBadgeSource.Http to staleDroppedHttp,
            )

    val readSeqGuardedBySource: Map<RaftVersionedBadgeSource, Int>
        get() =
            mapOf(
                RaftVersionedBadgeSource.Alert to readSeqGuardedAlert,
                RaftVersionedBadgeSource.Sync to readSeqGuardedSync,
                RaftVersionedBadgeSource.Retract to readSeqGuardedRetract,
                RaftVersionedBadgeSource.Realtime to readSeqGuardedRealtime,
                RaftVersionedBadgeSource.Http to readSeqGuardedHttp,
            )

    /** Signed gap (`incomingServerComputedAt - appliedComputedAt`), bounded to ±86,400,000 ms (`version_gap_ms`). */
    fun versionGapMs(incomingServerComputedAt: Long): Long? {
        if (appliedComputedAt <= 0L || incomingServerComputedAt <= 0L) return null
        return (incomingServerComputedAt - appliedComputedAt).coerceIn(
            RAFT_BADGE_VERSION_GAP_MIN_MILLIS,
            RAFT_BADGE_VERSION_GAP_MAX_MILLIS,
        )
    }
}

/**
 * Strict parser for `{ computedAt, total, byServer: [{ serverId, count, readSeq }] }`.
 * Rejects ISO strings, quoted numbers, floats, booleans, negative values, and malformed `byServer` items.
 */
fun parseRaftVersionedBadgeSnapshot(bodyText: String): RaftVersionedBadgeSnapshot? {
    val trimmed = bodyText.trim()
    if (trimmed.isEmpty()) return null
    val root =
        runCatching { versionedBadgeJson.parseToJsonElement(trimmed) }.getOrNull() as? JsonObject
            ?: return null
    return parseRaftVersionedBadgeSnapshotObject(root)
}

/** Strict parser for an already-parsed JSON object representing a full versioned badge snapshot. */
fun parseRaftVersionedBadgeSnapshotObject(root: JsonObject): RaftVersionedBadgeSnapshot? {
    val computedAt = root["computedAt"].strictJsonLongOrNull()?.takeIf { it > 0L } ?: return null
    val total = root["total"].strictJsonNonNegativeIntOrNull() ?: return null
    val byServerArray = root["byServer"] as? JsonArray ?: return null
    val terms = ArrayList<RaftServerBadgeTerm>(byServerArray.size)
    for (element in byServerArray) {
        val item = element as? JsonObject ?: return null
        val serverId = item["serverId"].strictJsonNonBlankStringOrNull() ?: return null
        val count = item["count"].strictJsonNonNegativeIntOrNull() ?: return null
        val readSeq = item["readSeq"].strictJsonLongOrNull()?.takeIf { it >= 0L } ?: return null
        terms += RaftServerBadgeTerm(serverId = serverId, count = count, readSeq = readSeq)
    }
    return RaftVersionedBadgeSnapshot(
        computedAt = computedAt,
        total = total,
        byServer = terms,
    )
}

private fun JsonElement?.strictJsonLongOrNull(): Long? {
    val primitive = this as? JsonPrimitive ?: return null
    if (primitive.isString) return null
    val raw = primitive.content
    if (raw.isEmpty()) return null
    for (index in raw.indices) {
        val ch = raw[index]
        if (index == 0 && ch == '-') continue
        if (ch !in '0'..'9') return null
    }
    return raw.toLongOrNull()
}

private fun JsonElement?.strictJsonNonNegativeIntOrNull(): Int? {
    val value = strictJsonLongOrNull() ?: return null
    if (value < 0L || value > Int.MAX_VALUE.toLong()) return null
    return value.toInt()
}

private fun JsonElement?.strictJsonNonBlankStringOrNull(): String? {
    val primitive = this as? JsonPrimitive ?: return null
    if (!primitive.isString) return null
    return primitive.content.trim().takeIf { it.isNotEmpty() }
}

private const val PERSISTED_HOLD_READ_SEQ = "read_seq"
private const val PERSISTED_HOLD_TIME_ONLY = "time_only"
private const val PERSISTED_HOLD_UNTIL_NEXT_SNAPSHOT = "until_next_snapshot"

@Serializable
internal data class PersistedBadgeHold(
    val kind: String,
    val targetReadSeq: Long? = null,
    val minSnapshotComputedAt: Long? = null,
    val startedAtMs: Long,
    val expiresAtMs: Long,
) {
    fun toDomain(): ActiveBadgeHold? =
        when (kind) {
            PERSISTED_HOLD_READ_SEQ -> {
                val target = targetReadSeq?.takeIf { it > 0L } ?: return null
                ActiveBadgeHold.ReadSeq(
                    targetReadSeq = target,
                    startedAtMs = startedAtMs,
                    expiresAtMs = expiresAtMs,
                )
            }
            PERSISTED_HOLD_TIME_ONLY ->
                ActiveBadgeHold.TimeOnly(
                    startedAtMs = startedAtMs,
                    expiresAtMs = expiresAtMs,
                )
            PERSISTED_HOLD_UNTIL_NEXT_SNAPSHOT ->
                ActiveBadgeHold.UntilNextSnapshot(
                    minSnapshotComputedAt = (minSnapshotComputedAt ?: 0L).coerceAtLeast(0L),
                    startedAtMs = startedAtMs,
                    expiresAtMs = expiresAtMs,
                )
            else -> null
        }

    companion object {
        fun fromDomain(hold: ActiveBadgeHold): PersistedBadgeHold =
            when (hold) {
                is ActiveBadgeHold.ReadSeq ->
                    PersistedBadgeHold(
                        kind = PERSISTED_HOLD_READ_SEQ,
                        targetReadSeq = hold.targetReadSeq,
                        startedAtMs = hold.startedAtMs,
                        expiresAtMs = hold.expiresAtMs,
                    )
                is ActiveBadgeHold.TimeOnly ->
                    PersistedBadgeHold(
                        kind = PERSISTED_HOLD_TIME_ONLY,
                        startedAtMs = hold.startedAtMs,
                        expiresAtMs = hold.expiresAtMs,
                    )
                is ActiveBadgeHold.UntilNextSnapshot ->
                    PersistedBadgeHold(
                        kind = PERSISTED_HOLD_UNTIL_NEXT_SNAPSHOT,
                        minSnapshotComputedAt = hold.minSnapshotComputedAt,
                        startedAtMs = hold.startedAtMs,
                        expiresAtMs = hold.expiresAtMs,
                    )
            }
    }
}

@Serializable
internal data class PersistedServerBadgeState(
    val effectiveCount: Int = 0,
    val serverComputedAt: Long = 0L,
    val lastSnapshotReadSeq: Long = 0L,
    val localReadSeq: Long = 0L,
    val hold: PersistedBadgeHold? = null,
    val holds: List<PersistedBadgeHold> = emptyList(),
) {
    fun toDomain(): ServerBadgeState {
        val decodedHolds =
            if (holds.isNotEmpty()) {
                holds.mapNotNull(PersistedBadgeHold::toDomain)
            } else {
                listOfNotNull(hold?.toDomain())
            }
        return ServerBadgeState(
            effectiveCount = effectiveCount.coerceAtLeast(0),
            serverComputedAt = serverComputedAt.coerceAtLeast(0L),
            lastSnapshotReadSeq = lastSnapshotReadSeq.coerceAtLeast(0L),
            localReadSeq = localReadSeq.coerceAtLeast(0L),
            holds = normalizeActiveBadgeHolds(decodedHolds),
        )
    }

    companion object {
        fun fromDomain(state: ServerBadgeState): PersistedServerBadgeState {
            val normalized = normalizeActiveBadgeHolds(state.holds)
            return PersistedServerBadgeState(
                effectiveCount = state.effectiveCount.coerceAtLeast(0),
                serverComputedAt = state.serverComputedAt.coerceAtLeast(0L),
                lastSnapshotReadSeq = state.lastSnapshotReadSeq.coerceAtLeast(0L),
                localReadSeq = state.localReadSeq.coerceAtLeast(0L),
                hold = normalized.lastOrNull()?.let(PersistedBadgeHold::fromDomain),
                holds = normalized.map(PersistedBadgeHold::fromDomain),
            )
        }
    }
}

private fun normalizeActiveBadgeHolds(raw: List<ActiveBadgeHold>): List<ActiveBadgeHold> {
    if (raw.size <= 1) return raw
    var latestReadSeq: ActiveBadgeHold.ReadSeq? = null
    var latestTimeOnly: ActiveBadgeHold.TimeOnly? = null
    var latestUntilNext: ActiveBadgeHold.UntilNextSnapshot? = null
    val order = ArrayList<String>(3)
    for (hold in raw) {
        when (hold) {
            is ActiveBadgeHold.ReadSeq -> {
                val prev = latestReadSeq
                latestReadSeq =
                    if (prev == null) {
                        hold
                    } else {
                        ActiveBadgeHold.ReadSeq(
                            targetReadSeq = maxOf(prev.targetReadSeq, hold.targetReadSeq),
                            startedAtMs = if (hold.expiresAtMs >= prev.expiresAtMs) hold.startedAtMs else prev.startedAtMs,
                            expiresAtMs = maxOf(prev.expiresAtMs, hold.expiresAtMs),
                        )
                    }
                order.remove(PERSISTED_HOLD_READ_SEQ)
                order.add(PERSISTED_HOLD_READ_SEQ)
            }
            is ActiveBadgeHold.TimeOnly -> {
                val prev = latestTimeOnly
                latestTimeOnly =
                    if (prev == null || hold.expiresAtMs >= prev.expiresAtMs) hold else prev
                order.remove(PERSISTED_HOLD_TIME_ONLY)
                order.add(PERSISTED_HOLD_TIME_ONLY)
            }
            is ActiveBadgeHold.UntilNextSnapshot -> {
                val prev = latestUntilNext
                latestUntilNext =
                    if (prev == null) {
                        hold
                    } else {
                        ActiveBadgeHold.UntilNextSnapshot(
                            minSnapshotComputedAt = maxOf(prev.minSnapshotComputedAt, hold.minSnapshotComputedAt),
                            startedAtMs = if (hold.expiresAtMs >= prev.expiresAtMs) hold.startedAtMs else prev.startedAtMs,
                            expiresAtMs = maxOf(prev.expiresAtMs, hold.expiresAtMs),
                        )
                    }
                order.remove(PERSISTED_HOLD_UNTIL_NEXT_SNAPSHOT)
                order.add(PERSISTED_HOLD_UNTIL_NEXT_SNAPSHOT)
            }
        }
    }
    return order.mapNotNull { kind ->
        when (kind) {
            PERSISTED_HOLD_READ_SEQ -> latestReadSeq
            PERSISTED_HOLD_TIME_ONLY -> latestTimeOnly
            PERSISTED_HOLD_UNTIL_NEXT_SNAPSHOT -> latestUntilNext
            else -> null
        }
    }
}

@Serializable
internal data class PersistedVersionedBadgeState(
    val version: Int = 1,
    val accountId: String? = null,
    val hasFullSnapshot: Boolean = false,
    val lastMembershipComputedAt: Long = 0L,
    val lastAppliedComputedAt: Long = 0L,
    val lastWrittenBadge: Int? = null,
    val lastPushAppliedAtMs: Long? = null,
    val lastSource: String? = null,
    val servers: Map<String, PersistedServerBadgeState> = emptyMap(),
)

/**
 * Thread-safe, persisted per-server versioned badge state machine (`#proj-notification:#9` Step 1).
 *
 * Enforces:
 * - Per-server monotonic `computedAt` watermarks so a single-server push never drops a full snapshot for other servers.
 * - Full-snapshot-only `lastMembershipComputedAt` pruning so removed / `none`-mode servers drop cleanly while older
 *   snapshots or single-server pushes never drop newer memberships.
 * - Per-server local lowering holds (`ReadSeq`, `TimeOnly`, and `UntilNextSnapshot`) bounded by [holdTimeoutMillis].
 * - Strict account boundary wipe on sign-out or account switch.
 */
class VersionedBadgeEngine(
    private val preferenceStore: SharedPreferenceStore,
    private val nowEpochMillis: () -> Long,
    private val holdTimeoutMillis: Long = RAFT_BADGE_HOLD_TIMEOUT_MILLIS,
    private val prefKey: String = RAFT_VERSIONED_BADGE_PREF_KEY,
    private val onStatePublished: ((VersionedBadgePublicState) -> Unit)? = null,
) {
    init {
        require(holdTimeoutMillis > 0L) { "holdTimeoutMillis must be > 0" }
    }

    private val lock = SynchronizedObject()
    private var loaded = false
    private var accountId: String? = null
    private var hasFullSnapshot = false
    private var lastMembershipComputedAt = 0L
    private var lastAppliedComputedAt = 0L
    private var lastWrittenBadge: Int? = null
    private var lastPushAppliedAtMs: Long? = null
    private var lastSource: RaftBadgeSource? = null
    private val servers = LinkedHashMap<String, ServerBadgeState>()

    private val staleDroppedBySource = mutableMapOf<RaftVersionedBadgeSource, Int>()
    private val readSeqGuardedBySource = mutableMapOf<RaftVersionedBadgeSource, Int>()
    private var holdExpiredCount = 0
    private var holdExpiredMaxAgeMs = 0L
    private var readSeqRegressedCount = 0
    private var readSeqHeadersSeenCount = 0

    private val _state = MutableStateFlow(VersionedBadgePublicState())
    val state: StateFlow<VersionedBadgePublicState> = _state

    init {
        synchronized(lock) {
            ensureLoadedLocked()
            publishStateLocked()
        }
    }

    fun applyFullSnapshot(
        snapshot: RaftVersionedBadgeSnapshot,
        source: RaftVersionedBadgeSource,
        nowMs: Long = nowEpochMillis(),
    ): VersionedBadgeApplyResult =
        synchronized(lock) {
            ensureLoadedLocked()
            val expiredHolds = expireHoldsIfDueLocked(nowMs)
            val preSnapshot = preSnapshotDiagnosticsLocked()
            var anyUpdated = false
            var anyStaleDropped = false
            var anyRegressed = false
            var holdsReleased = 0
            val incomingIds = LinkedHashSet<String>(snapshot.byServer.size)

            for (term in snapshot.byServer) {
                val serverId = term.serverId.trim()
                if (serverId.isEmpty()) continue
                incomingIds.add(serverId)
                val existing = servers[serverId]
                if (existing != null && snapshot.computedAt < existing.serverComputedAt) {
                    incrementStaleDroppedLocked(source)
                    anyStaleDropped = true
                    continue
                }
                // The server sends readSeq = 0 when its query did not read this server's read revision:
                // "not read this time", not "read position 0". Keep the stored value and count no regression.
                val hasIncomingReadSeq = term.readSeq > 0L
                if (
                    hasIncomingReadSeq &&
                    existing != null &&
                    existing.lastSnapshotReadSeq > 0L &&
                    term.readSeq < existing.lastSnapshotReadSeq
                ) {
                    readSeqRegressedCount += 1
                    anyRegressed = true
                }
                val laggingLocalReadRaise =
                    existing != null &&
                        hasIncomingReadSeq &&
                        existing.localReadSeq > 0L &&
                        term.readSeq < existing.localReadSeq &&
                        term.count > existing.effectiveCount
                val guardedWithoutHold =
                    existing != null &&
                        existing.serverComputedAt > 0L &&
                        existing.holds.isEmpty() &&
                        source != RaftVersionedBadgeSource.Http &&
                        laggingLocalReadRaise
                val (nextCount, nextHolds) =
                    if (guardedWithoutHold && existing != null) {
                        existing.effectiveCount to emptyList()
                    } else {
                        resolveFullSnapshotCountAndHolds(
                            existing = existing,
                            incomingCount = term.count,
                            incomingReadSeq = term.readSeq,
                            snapshotComputedAt = snapshot.computedAt,
                        )
                    }
                val guardedByReadSeqHold =
                    existing?.holds?.any { it is ActiveBadgeHold.ReadSeq } == true &&
                        nextHolds.any { it is ActiveBadgeHold.ReadSeq } &&
                        laggingLocalReadRaise
                if (guardedWithoutHold || guardedByReadSeqHold) {
                    incrementReadSeqGuardedLocked(source)
                }
                if (existing?.holds?.isNotEmpty() == true && nextHolds.isEmpty()) {
                    holdsReleased += 1
                }
                val nextSnapshotReadSeq =
                    when {
                        guardedWithoutHold && existing != null -> maxOf(existing.lastSnapshotReadSeq, term.readSeq)
                        hasIncomingReadSeq -> term.readSeq
                        else -> existing?.lastSnapshotReadSeq ?: 0L
                    }
                servers[serverId] =
                    ServerBadgeState(
                        effectiveCount = nextCount,
                        serverComputedAt = snapshot.computedAt,
                        lastSnapshotReadSeq = nextSnapshotReadSeq,
                        localReadSeq = existing?.localReadSeq ?: 0L,
                        holds = nextHolds,
                    )
                anyUpdated = true
            }

            if (snapshot.computedAt >= lastMembershipComputedAt) {
                lastMembershipComputedAt = snapshot.computedAt
                val removedKeys = servers.keys.filter { it !in incomingIds }
                for (key in removedKeys) {
                    servers.remove(key)
                }
                if (!hasFullSnapshot || removedKeys.isNotEmpty() || snapshot.byServer.isEmpty()) {
                    anyUpdated = true
                }
            } else if (snapshot.byServer.isEmpty()) {
                incrementStaleDroppedLocked(source)
                anyStaleDropped = true
            }

            if (!hasFullSnapshot) {
                hasFullSnapshot = true
                anyUpdated = true
            }

            if (anyUpdated) {
                lastAppliedComputedAt = maxOf(lastAppliedComputedAt, snapshot.computedAt)
                lastSource = source.toBadgeSource()
            }

            val effectiveByServer = snapshotEffectiveByServerLocked()
            val effectiveTotal = effectiveByServer.values.sum()
            if (anyUpdated) {
                lastWrittenBadge = effectiveTotal
            }
            if (anyUpdated || expiredHolds.isNotEmpty()) {
                persistLocked()
                publishStateLocked()
            }

            VersionedBadgeApplyResult(
                effectiveTotal = effectiveTotal,
                effectiveServerCount = null,
                effectiveByServer = effectiveByServer,
                applied = anyUpdated,
                staleDropped = anyStaleDropped,
                heldServerCount = countHeldServersLocked(),
                readSeqRegressed = anyRegressed,
                expiredHolds = expiredHolds,
                holdsReleased = holdsReleased,
                preSnapshot = preSnapshot,
            )
        }

    fun applySingleServerTerm(
        term: RaftSingleServerBadgeTerm,
        source: RaftVersionedBadgeSource,
        nowMs: Long = nowEpochMillis(),
    ): VersionedBadgeApplyResult =
        synchronized(lock) {
            ensureLoadedLocked()
            val expiredHolds = expireHoldsIfDueLocked(nowMs)
            val serverId = term.serverId.trim()
            val existing = servers[serverId]

            if (existing != null && term.computedAt < existing.serverComputedAt) {
                incrementStaleDroppedLocked(source)
                if (expiredHolds.isNotEmpty()) {
                    persistLocked()
                    publishStateLocked()
                }
                val effectiveByServer = snapshotEffectiveByServerLocked()
                val effectiveTotal =
                    if (hasFullSnapshot) {
                        effectiveByServer.values.sum()
                    } else {
                        lastWrittenBadge ?: effectiveByServer.values.sum()
                    }
                return@synchronized VersionedBadgeApplyResult(
                    effectiveTotal = effectiveTotal,
                    effectiveServerCount = existing.effectiveCount,
                    effectiveByServer = effectiveByServer,
                    applied = false,
                    staleDropped = true,
                    heldServerCount = countHeldServersLocked(),
                    readSeqRegressed = false,
                    expiredHolds = expiredHolds,
                )
            }

            val hasIncomingReadSeq = term.readSeq > 0L
            val nextSnapshotReadSeq =
                if (hasIncomingReadSeq) {
                    term.readSeq
                } else {
                    existing?.lastSnapshotReadSeq ?: 0L
                }
            val regressed =
                hasIncomingReadSeq &&
                    existing != null &&
                    existing.lastSnapshotReadSeq > 0L &&
                    term.readSeq < existing.lastSnapshotReadSeq
            if (regressed) {
                readSeqRegressedCount += 1
            }

            val laggingLocalReadRaise =
                existing != null &&
                    hasIncomingReadSeq &&
                    existing.localReadSeq > 0L &&
                    term.readSeq < existing.localReadSeq &&
                    term.serverBadge > existing.effectiveCount
            val guardedWithoutHold =
                existing != null &&
                    existing.serverComputedAt > 0L &&
                    existing.holds.isEmpty() &&
                    source != RaftVersionedBadgeSource.Http &&
                    laggingLocalReadRaise
            val (nextCount, nextHolds) =
                if (guardedWithoutHold && existing != null) {
                    existing.effectiveCount to emptyList()
                } else {
                    resolveSingleServerCountAndHolds(
                        existing = existing,
                        incomingCount = term.serverBadge,
                        incomingReadSeq = term.readSeq,
                    )
                }
            val guardedByReadSeqHold =
                existing?.holds?.any { it is ActiveBadgeHold.ReadSeq } == true &&
                    nextHolds.any { it is ActiveBadgeHold.ReadSeq } &&
                    laggingLocalReadRaise
            if (guardedWithoutHold || guardedByReadSeqHold) {
                incrementReadSeqGuardedLocked(source)
            }
            val resolvedSnapshotReadSeq =
                if (guardedWithoutHold && existing != null) {
                    maxOf(existing.lastSnapshotReadSeq, term.readSeq)
                } else {
                    nextSnapshotReadSeq
                }
            servers[serverId] =
                ServerBadgeState(
                    effectiveCount = nextCount,
                    serverComputedAt = term.computedAt,
                    lastSnapshotReadSeq = resolvedSnapshotReadSeq,
                    localReadSeq = existing?.localReadSeq ?: 0L,
                    holds = nextHolds,
                )
            lastAppliedComputedAt = maxOf(lastAppliedComputedAt, term.computedAt)
            lastSource = source.toBadgeSource()
            if (
                source == RaftVersionedBadgeSource.Alert ||
                source == RaftVersionedBadgeSource.Sync ||
                source == RaftVersionedBadgeSource.Retract
            ) {
                lastPushAppliedAtMs = nowMs.coerceAtLeast(0L)
            }

            val effectiveByServer = snapshotEffectiveByServerLocked()
            val effectiveTotal =
                if (hasFullSnapshot) {
                    effectiveByServer.values.sum()
                } else {
                    val legacy = term.legacyTotalBadge
                    if (legacy != null) {
                        val heldReduction =
                            if ((nextHolds.isNotEmpty() || guardedWithoutHold) && nextCount < term.serverBadge) {
                                term.serverBadge - nextCount
                            } else {
                                0
                            }
                        (legacy - heldReduction).coerceAtLeast(0)
                    } else {
                        effectiveByServer.values.sum()
                    }
                }
            lastWrittenBadge = effectiveTotal
            persistLocked()
            publishStateLocked()

            VersionedBadgeApplyResult(
                effectiveTotal = effectiveTotal,
                effectiveServerCount = nextCount,
                effectiveByServer = effectiveByServer,
                applied = true,
                staleDropped = false,
                heldServerCount = countHeldServersLocked(),
                readSeqRegressed = regressed,
                expiredHolds = expiredHolds,
            )
        }

    fun recordLocalLoweringWrite(
        serverId: String,
        newLocalCount: Int,
        readSeq: Long? = null,
        isTimeOnlyAction: Boolean = false,
        nowMs: Long = nowEpochMillis(),
        countReadSeqHeader: Boolean = true,
    ): VersionedBadgePublicState =
        synchronized(lock) {
            ensureLoadedLocked()
            val cleanServerId = serverId.trim()
            if (cleanServerId.isEmpty()) return@synchronized _state.value
            expireHoldsIfDueLocked(nowMs)

            val clampedCount = newLocalCount.coerceAtLeast(0)
            val existing = servers[cleanServerId]
            val currentServerComputedAt = existing?.serverComputedAt ?: 0L
            val currentLastSnapshotReadSeq = existing?.lastSnapshotReadSeq ?: 0L
            val existingLocalReadSeq = existing?.localReadSeq ?: 0L
            val expiresAtMs = nowMs + holdTimeoutMillis

            val existingHolds = existing?.holds.orEmpty()
            val nextLocalReadSeq: Long
            val nextHolds: List<ActiveBadgeHold>
            when {
                readSeq != null && readSeq > 0L -> {
                    if (countReadSeqHeader) {
                        readSeqHeadersSeenCount += 1
                    }
                    nextLocalReadSeq = maxOf(existingLocalReadSeq, readSeq)
                    val preservedOtherHolds = existingHolds.filterNot { it is ActiveBadgeHold.ReadSeq }
                    nextHolds =
                        if (currentLastSnapshotReadSeq < nextLocalReadSeq) {
                            preservedOtherHolds +
                                ActiveBadgeHold.ReadSeq(
                                    targetReadSeq = nextLocalReadSeq,
                                    startedAtMs = nowMs,
                                    expiresAtMs = expiresAtMs,
                                )
                        } else {
                            preservedOtherHolds
                        }
                }
                isTimeOnlyAction -> {
                    nextLocalReadSeq = existingLocalReadSeq
                    val preservedOtherHolds = existingHolds.filterNot { it is ActiveBadgeHold.TimeOnly }
                    nextHolds =
                        preservedOtherHolds +
                            ActiveBadgeHold.TimeOnly(
                                startedAtMs = nowMs,
                                expiresAtMs = expiresAtMs,
                            )
                }
                else -> {
                    nextLocalReadSeq = existingLocalReadSeq
                    val previousMinSnapshotComputedAt =
                        existingHolds
                            .filterIsInstance<ActiveBadgeHold.UntilNextSnapshot>()
                            .maxOfOrNull { it.minSnapshotComputedAt }
                            ?: 0L
                    val preservedOtherHolds = existingHolds.filterNot { it is ActiveBadgeHold.UntilNextSnapshot }
                    nextHolds =
                        preservedOtherHolds +
                            ActiveBadgeHold.UntilNextSnapshot(
                                minSnapshotComputedAt = maxOf(currentServerComputedAt, previousMinSnapshotComputedAt),
                                startedAtMs = nowMs,
                                expiresAtMs = expiresAtMs,
                            )
                }
            }

            servers[cleanServerId] =
                ServerBadgeState(
                    effectiveCount = clampedCount,
                    serverComputedAt = currentServerComputedAt,
                    lastSnapshotReadSeq = currentLastSnapshotReadSeq,
                    localReadSeq = nextLocalReadSeq,
                    holds = nextHolds,
                )
            lastSource = RaftBadgeSource.App
            persistLocked()
            publishStateLocked()
            _state.value
        }

    /**
     * Records an observed `X-Raft-Read-Seq` from a successful read/read-all write when the caller
     * does not know the full post-write local server count. Advances `localReadSeq` and refreshes
     * an already-active `ReadSeq` hold if present, without fabricating a `0` effective count or
     * arming a fresh hold against an unknown post-write count.
     */
    fun recordObservedReadSeq(
        serverId: String,
        readSeq: Long,
        nowMs: Long = nowEpochMillis(),
    ): VersionedBadgePublicState =
        synchronized(lock) {
            ensureLoadedLocked()
            val cleanServerId = serverId.trim()
            if (cleanServerId.isEmpty() || readSeq <= 0L) return@synchronized _state.value
            expireHoldsIfDueLocked(nowMs)
            readSeqHeadersSeenCount += 1

            val existing = servers[cleanServerId]
            val currentServerComputedAt = existing?.serverComputedAt ?: 0L
            val currentLastSnapshotReadSeq = existing?.lastSnapshotReadSeq ?: 0L
            val nextLocalReadSeq = maxOf(existing?.localReadSeq ?: 0L, readSeq)
            val existingHolds = existing?.holds.orEmpty()
            val hasReadSeqHold = existingHolds.any { it is ActiveBadgeHold.ReadSeq }
            val nextHolds =
                if (hasReadSeqHold) {
                    val preservedOtherHolds = existingHolds.filterNot { it is ActiveBadgeHold.ReadSeq }
                    if (currentLastSnapshotReadSeq < nextLocalReadSeq) {
                        preservedOtherHolds +
                            ActiveBadgeHold.ReadSeq(
                                targetReadSeq = nextLocalReadSeq,
                                startedAtMs = nowMs,
                                expiresAtMs = nowMs + holdTimeoutMillis,
                            )
                    } else {
                        preservedOtherHolds
                    }
                } else {
                    existingHolds
                }
            servers[cleanServerId] =
                ServerBadgeState(
                    effectiveCount = existing?.effectiveCount ?: 0,
                    serverComputedAt = currentServerComputedAt,
                    lastSnapshotReadSeq = currentLastSnapshotReadSeq,
                    localReadSeq = nextLocalReadSeq,
                    holds = nextHolds,
                )
            persistLocked()
            publishStateLocked()
            _state.value
        }

    fun expireHoldsIfDue(nowMs: Long = nowEpochMillis()): List<ExpiredBadgeHold> =
        synchronized(lock) {
            ensureLoadedLocked()
            val expired = expireHoldsIfDueLocked(nowMs)
            if (expired.isNotEmpty()) {
                persistLocked()
                publishStateLocked()
            }
            expired
        }

    fun onSignedIn(accountId: String?) {
        val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            ensureLoadedLocked()
            val previous = this.accountId
            if (previous != null && previous != cleanAccount) {
                clearAllStateLocked(nextAccountId = cleanAccount, deletePrefWhenEmpty = false)
                persistLocked()
                publishStateLocked()
            } else if (previous == null) {
                this.accountId = cleanAccount
                persistLocked()
                publishStateLocked()
            }
        }
    }

    fun onSignedOut() {
        synchronized(lock) {
            loaded = true
            clearAllStateLocked(nextAccountId = null, deletePrefWhenEmpty = true)
            publishStateLocked()
        }
    }

    fun diagnosticsSnapshot(
        activeServerId: String? = null,
        nowMs: Long = nowEpochMillis(),
        resetCounters: Boolean = false,
    ): VersionedBadgeDiagnosticsSnapshot =
        synchronized(lock) {
            ensureLoadedLocked()
            val expired = expireHoldsIfDueLocked(nowMs)
            if (expired.isNotEmpty()) {
                persistLocked()
                publishStateLocked()
            }
            val cleanActiveServer = activeServerId?.trim()?.takeIf { it.isNotEmpty() }
            val activeState = cleanActiveServer?.let { servers[it] }
            val behindCount = countReadSeqBehindServersLocked()
            val msSinceLastPush =
                lastPushAppliedAtMs?.let { lastPush -> (nowMs - lastPush).coerceAtLeast(0L) }
            val snapshot =
                VersionedBadgeDiagnosticsSnapshot(
                    appliedComputedAt = lastAppliedComputedAt,
                    serverComputedAt = activeState?.serverComputedAt ?: 0L,
                    lastWrittenBadge = lastWrittenBadge,
                    msSinceLastPush = msSinceLastPush,
                    staleDroppedAlert = staleDroppedBySource[RaftVersionedBadgeSource.Alert] ?: 0,
                    staleDroppedSync = staleDroppedBySource[RaftVersionedBadgeSource.Sync] ?: 0,
                    staleDroppedRetract = staleDroppedBySource[RaftVersionedBadgeSource.Retract] ?: 0,
                    staleDroppedRealtime = staleDroppedBySource[RaftVersionedBadgeSource.Realtime] ?: 0,
                    staleDroppedHttp = staleDroppedBySource[RaftVersionedBadgeSource.Http] ?: 0,
                    snapshotReadSeq = activeState?.lastSnapshotReadSeq ?: 0L,
                    localReadSeq = activeState?.localReadSeq ?: 0L,
                    readSeqBehindServers = behindCount,
                    heldServers = countHeldServersLocked(),
                    holdExpired = holdExpiredCount,
                    holdExpiredAgeMs = holdExpiredMaxAgeMs,
                    readSeqRegressed = readSeqRegressedCount,
                    readSeqHeadersSeen = readSeqHeadersSeenCount,
                    readSeqGuardedAlert = readSeqGuardedBySource[RaftVersionedBadgeSource.Alert] ?: 0,
                    readSeqGuardedSync = readSeqGuardedBySource[RaftVersionedBadgeSource.Sync] ?: 0,
                    readSeqGuardedRetract = readSeqGuardedBySource[RaftVersionedBadgeSource.Retract] ?: 0,
                    readSeqGuardedRealtime = readSeqGuardedBySource[RaftVersionedBadgeSource.Realtime] ?: 0,
                    readSeqGuardedHttp = readSeqGuardedBySource[RaftVersionedBadgeSource.Http] ?: 0,
                )
            if (resetCounters) {
                staleDroppedBySource.clear()
                readSeqGuardedBySource.clear()
                holdExpiredCount = 0
                holdExpiredMaxAgeMs = 0L
                readSeqRegressedCount = 0
                readSeqHeadersSeenCount = 0
            }
            snapshot
        }

    fun serverState(serverId: String): ServerBadgeState? =
        synchronized(lock) {
            ensureLoadedLocked()
            servers[serverId.trim()]
        }

    fun lastMembershipComputedAt(): Long =
        synchronized(lock) {
            ensureLoadedLocked()
            lastMembershipComputedAt
        }

    fun earliestHoldExpiryMillis(): Long? =
        synchronized(lock) {
            ensureLoadedLocked()
            earliestHoldExpiryMillisLocked()
        }

    private fun resolveFullSnapshotCountAndHolds(
        existing: ServerBadgeState?,
        incomingCount: Int,
        incomingReadSeq: Long,
        snapshotComputedAt: Long,
    ): Pair<Int, List<ActiveBadgeHold>> {
        val activeHolds = existing?.holds.orEmpty()
        if (activeHolds.isEmpty() || existing == null) return incomingCount to emptyList()
        val remaining = ArrayList<ActiveBadgeHold>(activeHolds.size)
        for (hold in activeHolds) {
            val satisfied =
                when (hold) {
                    is ActiveBadgeHold.ReadSeq -> incomingReadSeq >= hold.targetReadSeq
                    is ActiveBadgeHold.UntilNextSnapshot ->
                        hold.minSnapshotComputedAt == 0L || snapshotComputedAt > hold.minSnapshotComputedAt
                    is ActiveBadgeHold.TimeOnly -> false
                }
            if (!satisfied) {
                remaining += hold
            }
        }
        if (remaining.isEmpty()) {
            return incomingCount to emptyList()
        }
        val requiresExactHold =
            remaining.any { it is ActiveBadgeHold.ReadSeq || it is ActiveBadgeHold.UntilNextSnapshot }
        val nextCount =
            if (requiresExactHold) {
                existing.effectiveCount
            } else {
                minOf(existing.effectiveCount, incomingCount)
            }
        return nextCount to remaining
    }

    private fun resolveSingleServerCountAndHolds(
        existing: ServerBadgeState?,
        incomingCount: Int,
        incomingReadSeq: Long,
    ): Pair<Int, List<ActiveBadgeHold>> {
        val activeHolds = existing?.holds.orEmpty()
        if (activeHolds.isEmpty() || existing == null) return incomingCount to emptyList()
        val remaining = ArrayList<ActiveBadgeHold>(activeHolds.size)
        for (hold in activeHolds) {
            val satisfied =
                when (hold) {
                    is ActiveBadgeHold.ReadSeq -> incomingReadSeq >= hold.targetReadSeq
                    // Only a full snapshot or hold expiry releases UntilNextSnapshot.
                    is ActiveBadgeHold.UntilNextSnapshot -> false
                    is ActiveBadgeHold.TimeOnly -> false
                }
            if (!satisfied) {
                remaining += hold
            }
        }
        if (remaining.isEmpty()) {
            return incomingCount to emptyList()
        }
        val requiresExactHold =
            remaining.any { it is ActiveBadgeHold.ReadSeq || it is ActiveBadgeHold.UntilNextSnapshot }
        val nextCount =
            if (requiresExactHold) {
                existing.effectiveCount
            } else {
                minOf(existing.effectiveCount, incomingCount)
            }
        return nextCount to remaining
    }

    private fun expireHoldsIfDueLocked(nowMs: Long): List<ExpiredBadgeHold> {
        if (servers.isEmpty()) return emptyList()
        var expired: MutableList<ExpiredBadgeHold>? = null
        val keys = servers.keys.toList()
        for (serverId in keys) {
            val current = servers[serverId] ?: continue
            if (current.holds.isEmpty()) continue
            val remaining = ArrayList<ActiveBadgeHold>(current.holds.size)
            var removedAny = false
            for (hold in current.holds) {
                if (nowMs >= hold.expiresAtMs) {
                    removedAny = true
                    val ageMs = (nowMs - hold.startedAtMs).coerceAtLeast(0L)
                    holdExpiredCount += 1
                    if (ageMs > holdExpiredMaxAgeMs) {
                        holdExpiredMaxAgeMs = ageMs
                    }
                    val list = expired ?: mutableListOf<ExpiredBadgeHold>().also { expired = it }
                    list += ExpiredBadgeHold(serverId = serverId, ageMs = ageMs)
                } else {
                    remaining += hold
                }
            }
            if (removedAny) {
                servers[serverId] = current.copy(holds = remaining)
            }
        }
        return expired ?: emptyList()
    }

    private fun incrementStaleDroppedLocked(source: RaftVersionedBadgeSource) {
        staleDroppedBySource[source] = (staleDroppedBySource[source] ?: 0) + 1
    }

    private fun incrementReadSeqGuardedLocked(source: RaftVersionedBadgeSource) {
        readSeqGuardedBySource[source] = (readSeqGuardedBySource[source] ?: 0) + 1
    }

    private fun countHeldServersLocked(): Int =
        servers.values.count { it.holds.isNotEmpty() }

    private fun countReadSeqBehindServersLocked(): Int =
        servers.values.count { state -> state.localReadSeq > state.lastSnapshotReadSeq }

    private fun preSnapshotDiagnosticsLocked(): VersionedBadgePreSnapshotDiagnostics =
        VersionedBadgePreSnapshotDiagnostics(
            heldServers = countHeldServersLocked(),
            readSeqBehindServers = countReadSeqBehindServersLocked(),
            localReadSeqByServer = servers.mapValues { (_, state) -> state.localReadSeq },
            snapshotReadSeqByServer = servers.mapValues { (_, state) -> state.lastSnapshotReadSeq },
        )

    private fun earliestHoldExpiryMillisLocked(): Long? =
        servers.values.asSequence().flatMap { it.holds.asSequence() }.map { it.expiresAtMs }.minOrNull()

    private fun snapshotEffectiveByServerLocked(): Map<String, Int> {
        if (servers.isEmpty()) return emptyMap()
        val result = LinkedHashMap<String, Int>(servers.size)
        for ((id, state) in servers) {
            result[id] = state.effectiveCount
        }
        return result
    }

    private fun clearAllStateLocked(nextAccountId: String?, deletePrefWhenEmpty: Boolean) {
        accountId = nextAccountId
        hasFullSnapshot = false
        lastMembershipComputedAt = 0L
        lastAppliedComputedAt = 0L
        lastWrittenBadge = null
        lastPushAppliedAtMs = null
        lastSource = null
        servers.clear()
        staleDroppedBySource.clear()
        readSeqGuardedBySource.clear()
        holdExpiredCount = 0
        holdExpiredMaxAgeMs = 0L
        readSeqRegressedCount = 0
        readSeqHeadersSeenCount = 0
        if (deletePrefWhenEmpty) {
            runCatching { preferenceStore.putString(prefKey, null) }
        }
    }

    private fun publishStateLocked() {
        val effectiveByServer = snapshotEffectiveByServerLocked()
        val next =
            VersionedBadgePublicState(
                hasFullSnapshot = hasFullSnapshot,
                effectiveTotal = effectiveByServer.values.sum(),
                effectiveByServer = effectiveByServer,
                appliedComputedAt = lastAppliedComputedAt,
                heldServerCount = countHeldServersLocked(),
                earliestHoldExpiryMillis = earliestHoldExpiryMillisLocked(),
                lastSource = lastSource,
            )
        _state.value = next
        onStatePublished?.invoke(next)
    }

    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val raw = runCatching { preferenceStore.getString(prefKey) }.getOrNull()?.trim().orEmpty()
        if (raw.isEmpty()) return
        val decoded =
            runCatching {
                versionedBadgeJson.decodeFromString(PersistedVersionedBadgeState.serializer(), raw)
            }.getOrNull() ?: return
        accountId = decoded.accountId?.trim()?.takeIf { it.isNotEmpty() }
        hasFullSnapshot = decoded.hasFullSnapshot
        lastMembershipComputedAt = decoded.lastMembershipComputedAt.coerceAtLeast(0L)
        lastAppliedComputedAt = decoded.lastAppliedComputedAt.coerceAtLeast(0L)
        lastWrittenBadge = decoded.lastWrittenBadge?.coerceAtLeast(0)
        lastPushAppliedAtMs = decoded.lastPushAppliedAtMs?.coerceAtLeast(0L)
        lastSource = RaftBadgeSource.fromWire(decoded.lastSource)
        servers.clear()
        for ((rawId, persistedServer) in decoded.servers) {
            val cleanId = rawId.trim()
            if (cleanId.isNotEmpty()) {
                servers[cleanId] = persistedServer.toDomain()
            }
        }
    }

    private fun persistLocked() {
        runCatching {
            if (
                accountId == null &&
                !hasFullSnapshot &&
                lastMembershipComputedAt == 0L &&
                lastAppliedComputedAt == 0L &&
                lastWrittenBadge == null &&
                lastPushAppliedAtMs == null &&
                lastSource == null &&
                servers.isEmpty()
            ) {
                preferenceStore.putString(prefKey, null)
                return
            }
            val payload =
                PersistedVersionedBadgeState(
                    version = 1,
                    accountId = accountId,
                    hasFullSnapshot = hasFullSnapshot,
                    lastMembershipComputedAt = lastMembershipComputedAt,
                    lastAppliedComputedAt = lastAppliedComputedAt,
                    lastWrittenBadge = lastWrittenBadge,
                    lastPushAppliedAtMs = lastPushAppliedAtMs,
                    lastSource = lastSource?.wire,
                    servers = servers.mapValues { (_, state) -> PersistedServerBadgeState.fromDomain(state) },
                )
            preferenceStore.putString(
                prefKey,
                versionedBadgeJson.encodeToString(PersistedVersionedBadgeState.serializer(), payload),
            )
        }
    }
}

/** Process-wide versioned badge SSOT host (`#proj-notification:#9` Step 1). */
object RaftVersionedBadgeStore {
    @Volatile
    private var testEngineOverride: VersionedBadgeEngine? = null

    private val _state = MutableStateFlow(VersionedBadgePublicState())
    val state: StateFlow<VersionedBadgePublicState> = _state

    private val defaultEngine: VersionedBadgeEngine by lazy {
        VersionedBadgeEngine(
            preferenceStore = raftSharedPreferenceStore(),
            nowEpochMillis = { ProcessRaftDatetimeFoundationOwner.nowEpochMillis() },
            onStatePublished = { next -> _state.value = next },
        )
    }

    private fun engine(): VersionedBadgeEngine = testEngineOverride ?: defaultEngine

    fun installEngineForTest(engine: VersionedBadgeEngine?) {
        testEngineOverride = engine
        _state.value = engine?.state?.value ?: VersionedBadgePublicState()
    }

    fun applyFullSnapshot(
        snapshot: RaftVersionedBadgeSnapshot,
        source: RaftVersionedBadgeSource,
        nowMs: Long? = null,
    ): VersionedBadgeApplyResult =
        runCatching {
            val target = engine()
            val result =
                if (nowMs != null) {
                    target.applyFullSnapshot(snapshot = snapshot, source = source, nowMs = nowMs)
                } else {
                    target.applyFullSnapshot(snapshot = snapshot, source = source)
                }
            _state.value = target.state.value
            result
        }.getOrElse {
            val byServer = snapshot.byServer.associate { it.serverId to it.count }
            VersionedBadgeApplyResult(
                effectiveTotal = byServer.values.sum(),
                effectiveServerCount = null,
                effectiveByServer = byServer,
                applied = true,
                staleDropped = false,
                heldServerCount = 0,
                readSeqRegressed = false,
            )
        }

    fun applySingleServerTerm(
        term: RaftSingleServerBadgeTerm,
        source: RaftVersionedBadgeSource,
        nowMs: Long? = null,
    ): VersionedBadgeApplyResult =
        runCatching {
            val target = engine()
            val result =
                if (nowMs != null) {
                    target.applySingleServerTerm(term = term, source = source, nowMs = nowMs)
                } else {
                    target.applySingleServerTerm(term = term, source = source)
                }
            _state.value = target.state.value
            result
        }.getOrElse {
            VersionedBadgeApplyResult(
                effectiveTotal = term.legacyTotalBadge ?: term.serverBadge,
                effectiveServerCount = term.serverBadge,
                effectiveByServer = mapOf(term.serverId to term.serverBadge),
                applied = true,
                staleDropped = false,
                heldServerCount = 0,
                readSeqRegressed = false,
            )
        }

    fun recordLocalLoweringWrite(
        serverId: String,
        newLocalCount: Int,
        readSeq: Long? = null,
        isTimeOnlyAction: Boolean = false,
        nowMs: Long? = null,
        countReadSeqHeader: Boolean = true,
    ): VersionedBadgePublicState =
        runCatching {
            val target = engine()
            val updated =
                if (nowMs != null) {
                    target.recordLocalLoweringWrite(
                        serverId = serverId,
                        newLocalCount = newLocalCount,
                        readSeq = readSeq,
                        isTimeOnlyAction = isTimeOnlyAction,
                        nowMs = nowMs,
                        countReadSeqHeader = countReadSeqHeader,
                    )
                } else {
                    target.recordLocalLoweringWrite(
                        serverId = serverId,
                        newLocalCount = newLocalCount,
                        readSeq = readSeq,
                        isTimeOnlyAction = isTimeOnlyAction,
                        countReadSeqHeader = countReadSeqHeader,
                    )
                }
            _state.value = updated
            updated
        }.getOrElse { _state.value }

    fun recordObservedReadSeq(
        serverId: String,
        readSeq: Long,
        nowMs: Long? = null,
    ): VersionedBadgePublicState =
        runCatching {
            val target = engine()
            val updated =
                if (nowMs != null) {
                    target.recordObservedReadSeq(serverId = serverId, readSeq = readSeq, nowMs = nowMs)
                } else {
                    target.recordObservedReadSeq(serverId = serverId, readSeq = readSeq)
                }
            _state.value = updated
            updated
        }.getOrElse { _state.value }

    fun expireHoldsIfDue(
        nowMs: Long? = null,
    ): List<ExpiredBadgeHold> =
        runCatching {
            val target = engine()
            val expired =
                if (nowMs != null) {
                    target.expireHoldsIfDue(nowMs = nowMs)
                } else {
                    target.expireHoldsIfDue()
                }
            _state.value = target.state.value
            expired
        }.getOrDefault(emptyList())

    fun earliestHoldExpiryMillis(): Long? =
        runCatching { engine().earliestHoldExpiryMillis() }.getOrNull()

    fun onSignedIn(accountId: String?) {
        runCatching {
            val target = engine()
            target.onSignedIn(accountId = accountId)
            _state.value = target.state.value
        }
    }

    fun onSignedOut() {
        runCatching {
            val target = engine()
            target.onSignedOut()
            _state.value = target.state.value
        }
    }

    fun diagnosticsSnapshot(
        activeServerId: String? = null,
        nowMs: Long? = null,
        resetCounters: Boolean = false,
    ): VersionedBadgeDiagnosticsSnapshot =
        runCatching {
            val target = engine()
            val snapshot =
                if (nowMs != null) {
                    target.diagnosticsSnapshot(
                        activeServerId = activeServerId,
                        nowMs = nowMs,
                        resetCounters = resetCounters,
                    )
                } else {
                    target.diagnosticsSnapshot(
                        activeServerId = activeServerId,
                        resetCounters = resetCounters,
                    )
                }
            _state.value = target.state.value
            snapshot
        }.getOrElse {
            VersionedBadgeDiagnosticsSnapshot(
                appliedComputedAt = 0L,
                serverComputedAt = 0L,
                lastWrittenBadge = null,
                msSinceLastPush = null,
                staleDroppedAlert = 0,
                staleDroppedSync = 0,
                staleDroppedRetract = 0,
                staleDroppedRealtime = 0,
                staleDroppedHttp = 0,
                snapshotReadSeq = 0L,
                localReadSeq = 0L,
                readSeqBehindServers = 0,
                heldServers = 0,
                holdExpired = 0,
                holdExpiredAgeMs = 0L,
                readSeqRegressed = 0,
            )
        }
}

/**
 * Swift-friendly entry point exported in the shared iOS framework (primitive parameters only so
 * Swift call sites avoid boxed `KotlinInt?` / `KotlinLong?` bridging).
 */
object RaftIosVersionedBadgeBridge {
    /**
     * Applies a single-server APNs push badge term (`slock#17388`).
     * Pass `legacyBadge = -1` when the payload carries no legacy `badge`.
     * Returns `-1` when stale-dropped or invalid (caller must NOT write the OS icon badge),
     * or the non-negative `effectiveTotal` to write.
     */
    fun applySingleServerPushTerm(
        serverId: String,
        serverBadge: Int,
        computedAt: Long,
        readSeq: Long,
        legacyBadge: Int,
        sourceWire: String,
    ): Int {
        val cleanServerId = serverId.trim().takeIf { it.isNotEmpty() } ?: return -1
        if (serverBadge < 0 || computedAt <= 0L || readSeq < 0L) return -1
        val source = RaftVersionedBadgeSource.fromWire(sourceWire) ?: return -1
        val term =
            RaftSingleServerBadgeTerm(
                serverId = cleanServerId,
                serverBadge = serverBadge,
                computedAt = computedAt,
                readSeq = readSeq,
                legacyTotalBadge = legacyBadge.takeIf { it >= 0 },
            )
        val result = RaftVersionedBadgeStore.applySingleServerTerm(term = term, source = source)
        return if (result.applied) result.effectiveTotal else -1
    }

    fun onSignedOut() {
        RaftVersionedBadgeStore.onSignedOut()
    }
}
