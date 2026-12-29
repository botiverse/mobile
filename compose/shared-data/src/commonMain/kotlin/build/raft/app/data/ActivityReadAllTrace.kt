package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Mobile parity with `botiverse/slock` `#triage:#1019` (`packages/web/src/utils/activityReadAllTrace.ts`
 * and `packages/web/src/store/inboxReadAllTotals.ts`): one `slock.activity.read_all_settled` event per
 * "Mark all as read" press, 20 s after the server has applied the write (after a `202`, once frontier
 * polling completes), reporting what Activity still shows unread from before the press.
 *
 * Sends no extra network requests and carries closed-set strings, booleans, and bounded counts only
 * (capped at [ActivityReadAllLeftoverCap]; no ids, names, or seqs). Conversations only; object rows
 * are excluded.
 */
@RaftCoreInternalApi const val ActivityReadAllSettledTraceName = "slock.activity.read_all_settled"

/** Maximum reported leftover count (web `READ_ALL_LEFTOVER_CAP = 1000`). */
@RaftCoreInternalApi const val ActivityReadAllLeftoverCap = 1000

/** Delay after the write is applied before judging leftover unread (web `LEFTOVER_CHECK_MS`). */
@RaftCoreInternalApi const val ActivityReadAllLeftoverCheckMillis = 20_000L

/** Extra grace after a total hold expires before judging (web `LEFTOVER_AFTER_HOLD_MS`). */
@RaftCoreInternalApi const val ActivityReadAllLeftoverAfterHoldMillis = 5_000L

@RaftCoreInternalApi enum class ActivityReadAllOutcome(val wireValue: String) {
    Judged("judged"),
    NotJudged("not_judged"),
    WriteFailed("write_failed"),
}

/** Fixed closed-set reason emitted on `outcome = not_judged` (`#triage:#1019`, `#triage:#1055`). */
@RaftCoreInternalApi enum class ActivityReadAllNotJudgedReason(val wireValue: String) {
    FilteredView("filtered_view"),
    NoRows("no_rows"),
    PressedAgain("pressed_again"),
    ServerChanged("server_changed"),
    ScreenUnloaded("screen_unloaded"),
}

/** Both `All` and `Unread` expose the full conversation unread total (matching web). */
@RaftCoreInternalApi fun InboxFilter.isReadAllWholeListView(): Boolean =
    this == InboxFilter.All || this == InboxFilter.Unread

@RaftCoreInternalApi data class ActivityReadAllSettledEvent(
    val outcome: ActivityReadAllOutcome,
    val wasPending: Boolean,
    /** With [ActivityReadAllOutcome.Judged] only; capped at [ActivityReadAllLeftoverCap]. */
    val screenLeftover: Int? = null,
    /**
     * With [ActivityReadAllOutcome.Judged] only; omitted when no first-page `All` or `Unread`
     * answer was requested after the write was applied. Capped at [ActivityReadAllLeftoverCap].
     */
    val serverLeftover: Int? = null,
    /** With [ActivityReadAllOutcome.Judged] only: waited for the read-all total hold to expire. */
    val holdExpired: Boolean? = null,
    /** With [ActivityReadAllOutcome.NotJudged] only: fixed closed-set reason why the press was not judged. */
    val notJudgedReason: ActivityReadAllNotJudgedReason? = null,
) {
    fun toTraceAttrs(): JsonObject =
        buildJsonObject {
            put("outcome", outcome.wireValue)
            put("was_pending", wasPending)
            if (outcome == ActivityReadAllOutcome.Judged) {
                put("screen_leftover", (screenLeftover ?: 0).coerceIn(0, ActivityReadAllLeftoverCap))
                if (serverLeftover != null) {
                    put("server_leftover", serverLeftover.coerceIn(0, ActivityReadAllLeftoverCap))
                }
                put("hold_expired", holdExpired == true)
            } else if (outcome == ActivityReadAllOutcome.NotJudged && notJudgedReason != null) {
                put("not_judged_reason", notJudgedReason.wireValue)
            }
        }
}

/**
 * Highest canonical `latestActivitySeq` across listed conversation rows at the time of the press.
 * Returns `null` if no listed conversation row carries a canonical seq.
 */
@RaftCoreInternalApi fun activityReadAllMaxListedSeq(items: List<InboxItem>): String? {
    var maxSeq: String? = null
    for (item in items) {
        if (item.activityRowScopeId() == null) continue
        val seq = item.latestActivitySeq?.takeIf(::isCanonicalActivitySeq) ?: continue
        if (maxSeq == null || compareActivitySeq(seq, maxSeq) > 0) {
            maxSeq = seq
        }
    }
    return maxSeq
}

/**
 * Unread count in [totalUnreadCount] not explained by listed conversation rows with activity newer
 * than [throughSeq], listed conversation rows lacking a canonical seq, or conversations marked unread
 * locally since the press (mirroring web `leftoverOf` in `inboxReadAllTotals.ts`).
 */
@RaftCoreInternalApi fun activityReadAllLeftover(
    throughSeq: String?,
    totalUnreadCount: Int,
    items: List<InboxItem>,
    markedUnreadScopeIds: Set<String>,
): Int {
    var explained = 0
    for (item in items) {
        val scopeId = item.activityRowScopeId() ?: continue
        val rowUnread = item.unreadCount
        if (rowUnread <= 0) continue
        val seq = item.latestActivitySeq?.takeIf(::isCanonicalActivitySeq)
        val marked = scopeId in markedUnreadScopeIds
        // A row without a canonical seq cannot be placed relative to the press: not counted as left over.
        if (marked || seq == null || compareActivitySeq(seq, throughSeq) > 0) {
            explained += rowUnread
        }
    }
    return (totalUnreadCount - explained).coerceAtLeast(0)
}

/**
 * Tracks the active "Mark all as read" press on a [SharedActivityStore] and emits at most one
 * `slock.activity.read_all_settled` event per press. Read-only telemetry: never mutates store state
 * and never throws.
 */
@RaftCoreInternalApi class ActivityReadAllSettledTracker(
    private val scope: CoroutineScope,
    private val nowMillis: () -> Long,
    private val readScreen: () -> SharedActivityState,
    private val activeHoldExpiryToWaitMillis: (owner: ActivityOverlayOwner?, holdGeneration: Long) -> Long?,
    private val checkDelayMillis: Long = ActivityReadAllLeftoverCheckMillis,
    private val afterHoldDelayMillis: Long = ActivityReadAllLeftoverAfterHoldMillis,
    private val timerContext: CoroutineContext = EmptyCoroutineContext,
    private val sink: (serverId: String, event: ActivityReadAllSettledEvent) -> Unit,
) {
    @RaftCoreInternalApi class Press internal constructor(
        internal val serverId: String,
        internal val owner: ActivityOverlayOwner?,
        internal val throughSeq: String?,
        internal val startFilter: InboxFilter,
        internal val holdGeneration: Long,
    ) {
        internal var saved: Boolean = false
        internal var wasPending: Boolean = false
        internal var serverLeftover: Int? = null
        internal val markedUnreadScopeIds: MutableSet<String> = HashSet()
        internal var timerJob: Job? = null
        internal var waitingForHoldExpiry: Boolean = false
        internal var reported: Boolean = false
    }

    private val lock = SynchronizedObject()
    private var latest: Press? = null

    fun beginPress(
        serverId: String,
        owner: ActivityOverlayOwner?,
        items: List<InboxItem>,
        selectedFilter: InboxFilter,
        holdGeneration: Long,
    ): Press {
        val throughSeq = activityReadAllMaxListedSeq(items)
        val next =
            Press(
                serverId = serverId,
                owner = owner,
                throughSeq = throughSeq,
                startFilter = selectedFilter,
                holdGeneration = holdGeneration,
            )
        var supersededJob: Job? = null
        var supersededEmission: Pair<String, ActivityReadAllSettledEvent>? = null
        synchronized(lock) {
            val previous = latest
            if (previous != null && !previous.reported) {
                previous.reported = true
                supersededJob = previous.timerJob
                previous.timerJob = null
                supersededEmission =
                    previous.serverId to
                        ActivityReadAllSettledEvent(
                            outcome = ActivityReadAllOutcome.NotJudged,
                            wasPending = previous.wasPending,
                            notJudgedReason = ActivityReadAllNotJudgedReason.PressedAgain,
                        )
            }
            latest = next
        }
        supersededJob?.cancel()
        supersededEmission?.let { (sid, event) -> emitSafe(sid, event) }
        return next
    }

    fun markPending(press: Press?) {
        if (press == null) return
        synchronized(lock) {
            if (!press.reported) {
                press.wasPending = true
            }
        }
    }

    fun onWriteApplied(press: Press?, wasPending: Boolean) {
        if (press == null) return
        var supersededJob: Job? = null
        synchronized(lock) {
            if (press.reported || latest !== press) return
            press.wasPending = press.wasPending || wasPending
            press.saved = true
            supersededJob = press.timerJob
            press.timerJob = launchCheckTimer(press, checkDelayMillis, holdExpired = false)
        }
        supersededJob?.cancel()
    }

    fun onWriteFailed(press: Press?) {
        settleEarly(press, ActivityReadAllOutcome.WriteFailed, notJudgedReason = null)
    }

    fun onWriteAbandoned(press: Press?) {
        settleEarly(press, ActivityReadAllOutcome.NotJudged, notJudgedReason = ActivityReadAllNotJudgedReason.ServerChanged)
    }

    /**
     * `#triage:#1019`: when the 20 s check deferred because `serverPending` was still active (up to
     * the 10-minute token TTL) and the server subsequently confirms `included`, wake and settle
     * promptly with `holdExpired = false` instead of sleeping until token expiry.
     */
    fun onHoldSettled(owner: ActivityOverlayOwner?, holdGeneration: Long) {
        var cancelledJob: Job? = null
        var settlePress: Press? = null
        synchronized(lock) {
            val current = latest ?: return
            if (current.reported || !current.waitingForHoldExpiry) return
            if (current.holdGeneration != holdGeneration) return
            if (owner != null && current.owner != null && current.owner != owner) return
            current.waitingForHoldExpiry = false
            cancelledJob = current.timerJob
            current.timerJob = null
            settlePress = current
        }
        cancelledJob?.cancel()
        settlePress?.let { press -> onTimerFired(press, holdExpired = false, bypassHoldWait = true) }
    }

    /**
     * Captures the active applied press right before a first-page `All` inbox refresh starts so
     * only answers requested *after* the write applied populate `server_leftover`.
     */
    fun captureRequestTarget(serverId: String, userId: String?): Press? =
        synchronized(lock) {
            val current = latest ?: return@synchronized null
            if (current.reported || !current.saved) return@synchronized null
            if (current.serverId != serverId) return@synchronized null
            if (current.owner?.userId != null && userId != null && current.owner.userId != userId) {
                return@synchronized null
            }
            current
        }

    /** Records `server_leftover` from a raw first-page `All` server answer before local holds/overlays. */
    fun recordServerAnswer(target: Press?, totalUnreadCount: Int, items: List<InboxItem>) {
        if (target == null) return
        synchronized(lock) {
            if (latest !== target || target.reported || !target.saved) return
            target.serverLeftover =
                activityReadAllLeftover(
                    throughSeq = target.throughSeq,
                    totalUnreadCount = totalUnreadCount,
                    items = items,
                    markedUnreadScopeIds = target.markedUnreadScopeIds,
                )
        }
    }

    /** Conversations marked unread in this app since the press are excluded from leftover counts. */
    fun noteMarkedUnread(owner: ActivityOverlayOwner?, scopeId: String) {
        if (scopeId.isBlank()) return
        synchronized(lock) {
            val current = latest ?: return
            if (current.reported) return
            if (owner != null && current.owner != null && current.owner != owner) return
            current.markedUnreadScopeIds += scopeId
        }
    }

    fun onOwnerChangedOrReset() {
        var cancelledJob: Job? = null
        var emission: Pair<String, ActivityReadAllSettledEvent>? = null
        synchronized(lock) {
            val current = latest
            latest = null
            if (current != null && !current.reported) {
                current.reported = true
                cancelledJob = current.timerJob
                current.timerJob = null
                emission =
                    current.serverId to
                        ActivityReadAllSettledEvent(
                            outcome = ActivityReadAllOutcome.NotJudged,
                            wasPending = current.wasPending,
                            notJudgedReason = ActivityReadAllNotJudgedReason.ServerChanged,
                        )
            }
        }
        cancelledJob?.cancel()
        emission?.let { (sid, event) -> emitSafe(sid, event) }
    }

    private fun settleEarly(
        press: Press?,
        outcome: ActivityReadAllOutcome,
        notJudgedReason: ActivityReadAllNotJudgedReason?,
    ) {
        if (press == null) return
        var cancelledJob: Job? = null
        var emission: Pair<String, ActivityReadAllSettledEvent>? = null
        synchronized(lock) {
            if (press.reported) return
            press.reported = true
            cancelledJob = press.timerJob
            press.timerJob = null
            if (latest === press) latest = null
            emission =
                press.serverId to
                    ActivityReadAllSettledEvent(
                        outcome = outcome,
                        wasPending = press.wasPending,
                        notJudgedReason = notJudgedReason,
                    )
        }
        cancelledJob?.cancel()
        emission?.let { (sid, event) -> emitSafe(sid, event) }
    }

    private fun launchCheckTimer(press: Press, delayMillis: Long, holdExpired: Boolean): Job =
        scope.launch(timerContext) {
            delay(delayMillis.coerceAtLeast(0L))
            onTimerFired(press, holdExpired)
        }

    private fun onTimerFired(press: Press, holdExpired: Boolean, bypassHoldWait: Boolean = false) {
        val stillActive = synchronized(lock) { !press.reported && latest === press }
        if (!stillActive) return

        if (!holdExpired && !bypassHoldWait) {
            val holdExpiresAt = activeHoldExpiryToWaitMillis(press.owner, press.holdGeneration)
            if (holdExpiresAt != null) {
                val waitMillis = (holdExpiresAt - nowMillis()).coerceAtLeast(0L) + afterHoldDelayMillis
                synchronized(lock) {
                    if (!press.reported && latest === press) {
                        press.waitingForHoldExpiry = true
                        press.timerJob = launchCheckTimer(press, waitMillis, holdExpired = true)
                    }
                }
                return
            }
        }

        val screen = readScreen()
        val emission: Pair<String, ActivityReadAllSettledEvent>? =
            synchronized(lock) {
                if (press.reported || latest !== press) return@synchronized null
                press.reported = true
                press.timerJob = null
                latest = null
                val sameOwner =
                    screen.ownerServerId == press.serverId &&
                        (press.owner?.userId == null || screen.ownerUserId == null || screen.ownerUserId == press.owner.userId)
                val notJudgedReason =
                    when {
                        !sameOwner -> ActivityReadAllNotJudgedReason.ServerChanged
                        !press.startFilter.isReadAllWholeListView() || !screen.selectedFilter.isReadAllWholeListView() ->
                            ActivityReadAllNotJudgedReason.FilteredView
                        press.throughSeq == null -> ActivityReadAllNotJudgedReason.NoRows
                        screen.snapshot == null -> ActivityReadAllNotJudgedReason.ScreenUnloaded
                        else -> null
                    }
                val event =
                    if (notJudgedReason == null) {
                        ActivityReadAllSettledEvent(
                            outcome = ActivityReadAllOutcome.Judged,
                            wasPending = press.wasPending,
                            screenLeftover =
                                activityReadAllLeftover(
                                    throughSeq = press.throughSeq,
                                    totalUnreadCount = screen.totalUnreadCount,
                                    items = screen.items,
                                    markedUnreadScopeIds = press.markedUnreadScopeIds,
                                ),
                            serverLeftover = press.serverLeftover,
                            holdExpired = holdExpired,
                        )
                    } else {
                        ActivityReadAllSettledEvent(
                            outcome = ActivityReadAllOutcome.NotJudged,
                            wasPending = press.wasPending,
                            notJudgedReason = notJudgedReason,
                        )
                    }
                press.serverId to event
            }
        emission?.let { (sid, event) -> emitSafe(sid, event) }
    }

    private fun emitSafe(serverId: String, event: ActivityReadAllSettledEvent) {
        try {
            sink(serverId, event)
        } catch (_: Throwable) {
            // Read-only telemetry never affects Mark all as read or store state.
        }
    }
}
