package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.isJointActivityRow

import build.raft.app.model.InboxItemKind
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlin.time.TimeSource

/**
 * Activity is served from a RisingWave view that lags the synchronous Postgres
 * Done/read write by seconds (and, under RW slowness, from a short-lived Redis
 * copy). A confirmed Done or read therefore stays applied locally until the
 * served row carries a NEWER activity marker, or until this per-row hold lapses.
 *
 * Mirrors botiverse/slock web `INBOX_LOCAL_MUTATION_HOLD_MS` (PR #10363, 96916b7f9).
 * 90s = the 60s stale-cache bound + RW lag + request time; after it a row the
 * server still serves is shown again, so a server that never applied the
 * mutation stays observable rather than masked. The server no longer serves a
 * cache older than the user's own write (slock #10360), so in practice the
 * overlay only covers the few-second view lag and the cap is a backstop.
 */
@RaftCoreInternalApi const val ActivityLocalMutationHoldMillis: Long = 90_000L

/** Upper bound on one mutation request (matches the 30s client request timeout). */
@RaftCoreInternalApi const val ActivityLocalMutationRequestTimeoutMillis: Long = 30_000L

/**
 * Realtime-triggered Activity refetches are throttled leading+trailing to one
 * per window, measured from the last reset load of any kind (web
 * `INBOX_BACKGROUND_REFRESH_INTERVAL_MS`). User-initiated loads are never delayed.
 */
@RaftCoreInternalApi const val ActivityRealtimeBackgroundRefreshIntervalMillis: Long = 2_500L

/**
 * The Activity list's realtime refetch window while the Activity surface is hidden (a conversation
 * pushed over it, another tab). The entry Refresh reads the list anyway; this only keeps the
 * Activity unread summary's facts from going quiet for long (feedback fb-52cc0499).
 */
@RaftCoreInternalApi const val ActivityHiddenRealtimeBackgroundRefreshIntervalMillis: Long = 30_000L

/**
 * The Activity unread summary's (badge, `channels/inbox?limit=1`) minimum gap between reads that only
 * realtime events asked for. A burst of messages costs one read per window instead of one per
 * [ActivityRealtimeBackgroundRefreshIntervalMillis]; reads the person caused (their own read, a
 * return, a server switch) keep the short window (feedback fb-52cc0499: 453 badge reads in 28 min).
 */
@RaftCoreInternalApi const val ActivityUnreadRealtimeMinIntervalMillis: Long = 10_000L

/**
 * `mobile_inbox_inplace_v0` (Inbox refresh step 4, rule 5): while the Activity list is visible and
 * live messages patched rows in place, it is re-read (`inplace_reconcile`) at most once per this
 * window, the first time this long after the patch. A read of any kind in between covers it.
 */
@RaftCoreInternalApi const val ActivityInPlaceReconcileIntervalMillis: Long = 60_000L

/**
 * #triage 84d44d75: after a realtime-triggered Activity read answers behind the newest
 * `message:new` seq (the warehouse view lags the write by ~1-2 s), re-read after these waits, at
 * most once each, then stop.
 */
@RaftCoreInternalApi val ActivityRealtimeCatchUpRetryDelaysMillis: List<Long> = listOf(1_500L, 3_000L)

/**
 * #wg-mobile-sync:#619 (slock #20039/#20046/#20058, web `INBOX_REOPEN_CATCH_UP_RETRY_DELAYS_MS`):
 * a row Done hid (or an Unread row revived on top) has no live patch showing the new message when
 * hidden, and under read-warehouse lag it can take longer than 3 s, so it gets one later 10 s read.
 */
@RaftCoreInternalApi val ActivityReopenCatchUpRetryDelaysMillis: List<Long> = listOf(1_500L, 3_000L, 10_000L)

/**
 * A visible `Refresh` (tab entry, return from a pushed page, app resume) joins a foreground reset
 * load only while that load is younger than this window; an older one is superseded. Every
 * Activity tab entry used to fire up to three Refreshes in one frame (shell SetSelectedTab, the
 * `active` edge, the pageDidAppear tick), and a load started while the tab was hidden — the
 * server-switch LoadInitial on a slow network — swallowed every later entry until the user pulled
 * (Hands 679ef9ce, 2026-10-21).
 */
@RaftCoreInternalApi const val ActivityRefreshCoalesceWindowMillis: Long = 2_000L

/**
 * Whether a visible `Refresh` joins the load already in flight instead of starting its own.
 * [inFlightAgeMillis] is null when no foreground reset load is in flight (no load, a LoadMore,
 * or a background reconcile — those never stand in for a visible refresh).
 */
@RaftCoreInternalApi fun activityRefreshJoinsInFlightLoad(inFlightAgeMillis: Long?, windowMillis: Long): Boolean =
    inFlightAgeMillis != null && inFlightAgeMillis < windowMillis

/**
 * Monotonic milliseconds since the store was created; injectable for virtual-time tests.
 *
 * Device sleep: `TimeSource.Monotonic` is `System.nanoTime()` on JVM/Android and
 * `mach_absolute_time` on iOS, neither of which advances while the device is
 * asleep, so a hold (and a throttle window) is measured in awake time and can
 * outlive its wall-clock length across a sleep. That only keeps an already-handled
 * row hidden longer; newer activity still retires the entry immediately.
 */
@RaftCoreInternalApi fun activityMonotonicClock(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}

/**
 * The activity marker captured at click time.
 *
 * [seq] is the server's authority frontier for the row's own scope
 * (`readState.latestActivity.seq`, same field web keys on via
 * `inboxItemLatestMarker`). It is deliberately NOT `firstUnreadMessageId`: a
 * Done/read write moves the read cursor, so a lagging row legitimately loses its
 * first-unread id while carrying the same activity, and keying on it made the
 * hidden row reappear. [anchor] (latest-activity message id) and [replyCount]
 * are used only when the row carried no authority frontier at click time.
 */
@RaftCoreInternalApi data class ActivityOverlayMarker(
    val seq: String?,
    val anchor: MessageId?,
    val replyCount: Int = 0,
    val isThread: Boolean = false,
    /**
     * The row carried a storage Done frontier (`doneFrontierSeq`). Realtime
     * patches never move [seq] on such rows, and a Done covers only that
     * served seq, so a strictly newer served seq alone is uncovered activity
     * (web `inboxMarkerIsNewer` is seq-only); the reply-count guard below is
     * for rows whose seq a patch may have left behind its reply count.
     */
    val storageFrontier: Boolean = false,
    /**
     * #raft-architecture:#67: a joint row. Its [seq] is the served (storage) read-state frontier sequence,
     * which a socket patch never moves, and [anchor] is the message the row showed, a live one included.
     * Across different messages, joint ordering uses [anchor] and server [at], never [seq] (see [isNewerThan]
     * and [ActivityLocalMutationOverlay.evaluateDoneHold]).
     */
    val joint: Boolean = false,
    /**
     * #raft-architecture:#67 (Tenny 9959d843), a joint row only: the server-stored createdAt (epoch ms) of [anchor],
     * the row's latest message (a channel or DM row's `lastMessageAt`, a thread row's `latestActivityAt`); null when
     * unknown. A joint read hold ends on a newer message by this time, never by seq ([jointReadHoldEnds]).
     */
    val at: Long? = null,
) {
    /** No frontier and no anchor: nothing to compare against, so no hold (web parity). */
    val hasFrontier: Boolean get() = seq != null || anchor != null
}

@RaftCoreInternalApi fun InboxItem.activityOverlayMarker(): ActivityOverlayMarker =
    ActivityOverlayMarker(
        seq =
            if (kind == InboxItemKind.Object) {
                activityObject?.doneFrontierSeq?.takeIf(::isCanonicalActivitySeq)
            } else {
                readStateLatestActivitySeq?.takeIf(::isCanonicalActivitySeq)
            },
        anchor =
            if (isJointActivityRow() && kind != InboxItemKind.Thread) {
                // A live patch moves a channel row's last message, not its latest-activity id.
                lastMessageId ?: latestActivityMessageId ?: parentMessageId
            } else {
                latestActivityMessageId ?: lastMessageId ?: parentMessageId
            },
        replyCount = replyCount,
        isThread = kind == InboxItemKind.Thread,
        storageFrontier = doneFrontierSeqPresent || kind == InboxItemKind.Object,
        joint = isJointActivityRow(),
        at = if (isJointActivityRow()) parseRaftTimestampEpochMillisOrNull(jointLatestMessageAt()) else null,
    )

/** A joint row's latest message's server-stored createdAt: a thread row's `latestActivityAt`, else `lastMessageAt`. */
@RaftCoreInternalApi fun InboxItem.jointLatestMessageAt(): String? =
    if (kind == InboxItemKind.Thread) latestActivityAt else lastMessageAt

/**
 * #raft-architecture:#67 (AndyLok ac9589e7, Tenny 9959d843; web `applyJointOpenReadHolds`, shared rule 3 of
 * `joint_live`): whether an answer ([served]) ends a read made here on a joint row ([held]). It ends when the answer
 * shows the row read at the message read (by id: the server has the read), or has a newer message by the server's
 * createdAt. An answer at the message read that is still unread, or at an older message, or whose time (or the held
 * one) is unknown keeps the hold: never by seq, the live and served seqs being two sequences.
 */
@RaftCoreInternalApi fun jointReadHoldEnds(served: InboxItem, held: ActivityOverlayMarker): Boolean {
    val marker = served.activityOverlayMarker()
    val atRead = marker.anchor == held.anchor
    if (atRead) return served.unreadCount <= 0 && !served.hasMention
    return held.at != null && marker.at != null && marker.at > held.at
}

/**
 * True only for activity strictly newer than the held marker. A lagging list can
 * carry an OLDER seq than the one recorded at click; that is still the same,
 * already-handled row.
 *
 * Thread rows additionally need a higher reply count: a realtime ThreadUpdated
 * patch raises the local reply count without a frontier seq, so a click on the
 * patched row records the pre-patch seq; the served row catching up to that same
 * reply then carries a newer seq but not a newer reply.
 */
@RaftCoreInternalApi fun ActivityOverlayMarker.isNewerThan(held: ActivityOverlayMarker): Boolean {
    // #raft-architecture:#67 (Tenny 9bcb5389, slock#19240 `jointRowMoved`): order joint rows strictly
    // by message id + server createdAt, never by seq. Same non-null message id stays covered (`false`);
    // strictly older server createdAt stays covered (`false`); strictly newer or unknown order (same ms,
    // missing timestamp, or anchorless row with no id) counts as newer (`true`) so a hold never hides a
    // message it cannot place.
    if (held.joint || joint) {
        if (held.anchor != null && anchor == held.anchor) return false
        if (held.at != null && at != null && at < held.at) return false
        return true
    }
    val threadAdvanced = !held.isThread || replyCount > held.replyCount
    if (held.seq != null && seq != null) {
        return compareActivitySeq(seq, held.seq) > 0 && (threadAdvanced || held.storageFrontier)
    }
    // Without a frontier on both sides (old server, or a held seq the served row
    // no longer carries), message ids carry no order: fall back to anchor + reply
    // count. A thread row whose reply count is not ahead of the click-time count
    // (the click saw a realtime-patched row) is an older copy, not new activity.
    return held.anchor != null && anchor != held.anchor && threadAdvanced
}

/**
 * #raft-architecture:#67 (Tenny f9020bd2): whether a served row (this marker) ends a read hold of a conversation's
 * read cursor ([held], the row as read here). The read moved the cursor past every message the conversation had,
 * quiet lines too, so a served marker past the row as shown can be one the read covered (an answer computed before
 * the read landed, still counting it). Before the read's ack ([ackSeq] null) no served answer ends the hold, except
 * one that has a live counted message after the read; after it, a marker past the ack's `maxReadSeq` does too. A
 * failed write or the deadline also ends it.
 * A thread row also needs a higher reply count ([isNewerThan]).
 */
@RaftCoreInternalApi fun ActivityOverlayMarker.isPastReadAck(
    held: ActivityOverlayMarker,
    ackSeq: String?,
    /** The newest live counted message after the read ([ActivityLocalMutationOverlay.noteLiveCounted]). */
    liveCountedSeq: String? = null,
    /** This device's write answered ([ActivityLocalMutationOverlay.confirmRead]). */
    acked: Boolean = false,
    /**
     * #raft-architecture:#81: bounded target of an in-flight `ToSeq` read (null for unbounded `read-all`).
     * A `ToSeq(seq)` read can never cover activity past `seq`, so served answers past `readCapSeq` release
     * immediately instead of hiding unread messages until the ack fires `row_unjudged`.
     */
    readCapSeq: String? = null,
): Boolean {
    // A row read with no seq (an anchor-only marker, an old server): no cursor to compare, as before. Nor once the
    // write answered with no `maxReadSeq`: no cursor to hold by, so a newer marker ends it (web: no ack hold then).
    if (held.seq == null || (acked && ackSeq == null)) return isNewerThan(held)
    val served = seq ?: return false
    val threadAdvanced = !held.isThread || replyCount > held.replyCount
    if (!threadAdvanced && !held.storageFrontier) return false
    val effectiveCap = ackSeq ?: readCapSeq
    val pastAck = effectiveCap != null && compareActivitySeq(served, effectiveCap) > 0
    val hasLiveCounted = liveCountedSeq != null && compareActivitySeq(served, liveCountedSeq) >= 0
    return pastAck || hasLiveCounted
}

@RaftCoreInternalApi fun isCanonicalActivitySeq(value: String): Boolean =
    value.isNotEmpty() &&
        value.all { it in '0'..'9' } &&
        (value.length == 1 || value[0] != '0')

/** Positive canonical decimal seq (`^[1-9][0-9]*$`, web `CANONICAL_SEQ` in `inboxDoneEvent.ts`). */
@RaftCoreInternalApi fun isCanonicalPositiveActivitySeq(value: String): Boolean =
    value.isNotEmpty() &&
        value[0] in '1'..'9' &&
        value.all { it in '0'..'9' }

/**
 * Exact decimal comparison (no Long overflow / precision loss). Absent or
 * non-canonical values lose to any canonical value; two absent values are equal.
 */
@RaftCoreInternalApi fun compareActivitySeq(a: String?, b: String?): Int {
    val left = a?.takeIf(::isCanonicalActivitySeq)
    val right = b?.takeIf(::isCanonicalActivitySeq)
    if (left == null && right == null) return 0
    if (left == null) return -1
    if (right == null) return 1
    if (left.length != right.length) return left.length.compareTo(right.length)
    return left.compareTo(right).coerceIn(-1, 1)
}

/**
 * Overlay entries never cross server or account boundaries. [userId] is null only
 * when the session has no account id yet; entries are then keyed by server alone
 * (an account switch resets the store, so they cannot leak across accounts).
 */
@RaftCoreInternalApi data class ActivityOverlayOwner(
    val serverId: String,
    val userId: String?
)

/**
 * Per-owner, per-row local mutation overlay (Done or read).
 *
 * An entry is pending until the server confirms the write; the confirmation
 * starts that row's own hold. A pending entry still carries a backstop deadline
 * ([pendingBackstopMillis]) so a write that never reports back cannot hide the
 * row forever. A later mutation on another row never extends this row's timer.
 * Entries retire when the server serves newer activity for the row, when the
 * hold lapses, or when the user undoes / the write fails. Absence from a
 * refreshed list does NOT retire an entry: a later stale copy may still carry
 * the row.
 *
 * Undoing a Done elsewhere: mobile has no such path today (the
 * `markThreadUndone` repository call has no caller and the server emits no
 * undone realtime event). If one is added it must [forget] the row here.
 */
/**
 * Click-time row snapshot captured alongside a local user Done hold (#proj-o11y:#53, mirrors
 * `botiverse/slock` `packages/web/src/store/inboxDoneRows.ts` in #16943). Distinguishes a
 * read-state marker that merely caught up with an in-place realtime patch from genuinely newer
 * activity, and carries the closed-set trace fields for `slock.activity.item_reappeared` and
 * `slock.activity.done_committed`. Remote Dones (`activity_done:updated`) leave this null.
 */
@RaftCoreInternalApi data class ActivityLocalDoneMeta(
    val shownLatestActivitySeq: String?,
    val isJoint: Boolean,
    val rowKind: ActivityDoneTraceRowKind,
    val wasUnreadAtClick: Boolean,
    val clickedAtMillis: Long,
)

/** What a local read hold on a row covers ([ActivityLocalMutationOverlay.heldRead]). */
@RaftCoreInternalApi sealed interface ActivityHeldRead {
    data object None : ActivityHeldRead
    data object All : ActivityHeldRead
    data class Through(val seq: String) : ActivityHeldRead
}

/** What this device's read ack does to a read hold ([ActivityLocalMutationOverlay.confirmRead]). */
@RaftCoreInternalApi enum class ActivityReadAckOutcome { NotArmed, Held, Reread }

/** A kept answer's activity with no seq ([ActivityLocalMutationOverlay.confirmRead] cannot judge it). */
private const val ActivityKeptUnknown = "unknown"

/** Outcome of checking whether a live message reopens an armed Done overlay hold (slock #20039). */
@RaftCoreInternalApi data class ActivityDoneReopenMatch(
    val key: String,
    val isJoint: Boolean,
)

/** Outcome of evaluating a Done overlay entry against a freshly served row. */
@RaftCoreInternalApi sealed interface ActivityDoneHoldOutcome {
    data object NotHeld : ActivityDoneHoldOutcome
    data object Held : ActivityDoneHoldOutcome
    data object Expired : ActivityDoneHoldOutcome
    data class FrontierCaughtUp(val meta: ActivityLocalDoneMeta) : ActivityDoneHoldOutcome
    data class LiftedMarkerNewer(
        val meta: ActivityLocalDoneMeta?,
        val newerActivity: Boolean,
    ) : ActivityDoneHoldOutcome
}

@RaftCoreInternalApi class ActivityLocalMutationOverlay(
    private val nowMillis: () -> Long,
    private val holdMillis: Long = ActivityLocalMutationHoldMillis,
    /**
     * Deadline for an entry whose write never reports back (lost callback,
     * process suspended mid-request): remember time + request timeout + hold.
     */
    private val pendingBackstopMillis: Long = ActivityLocalMutationRequestTimeoutMillis + holdMillis
) {
    private data class Entry(
        val marker: ActivityOverlayMarker,
        val generation: Long,
        val expiresAtMillis: Long,
        val localDoneMeta: ActivityLocalDoneMeta? = null,
        /** A read hold: the highest seq the read covers, beyond [marker]'s seq (the row's applied live seqs when read). */
        val readThroughSeq: String? = null,
        /**
         * A read hold only: the read's own seq (another device's `maxReadSeq`). The hold never reaches past it,
         * whatever the row's marker or applied seqs: an @ applied above it is after the read (#raft-architecture:#67).
         */
        val readCapSeq: String? = null,
        /** A read hold only: the read left the row's @ lit (it does not reach the @), so a held answer keeps its @. */
        val keepsMention: Boolean = false,
        /**
         * #raft-architecture:#67 (Tenny f9020bd2): a read of a conversation (channel, DM or thread row, not joint), whose
         * hold a served answer ends only past the read's own cursor ([ackSeq]), never past the row as shown.
         */
        val readCursor: Boolean = false,
        /** A [readCursor] hold: the read ack's `maxReadSeq` (null: no ack yet, so no served answer ends the hold). */
        val ackSeq: String? = null,
        /**
         * A [readCursor] hold: the newest live message that counted after the read, past what it covered. A served
         * answer that has it (its marker at or past it) is taken: that message is after the read.
         */
        val liveCountedSeq: String? = null,
        /**
         * A [readCursor] hold: the `latestActivitySeq` the row showed when read. [marker]'s seq is the read-state
         * frontier, which also moves for a quiet line the row does not show ([servedWithinRead]).
         */
        val shownSeq: String? = null,
        /** A [readCursor] hold: this device's write answered ([confirmRead]), with or without [ackSeq]. */
        val acked: Boolean = false,
        /**
         * A [readCursor] hold: the newest marker seq of a served answer it kept read ([holds]); [ActivityKeptUnknown]
         * when one had no seq; null: none. The read's ack judges it ([confirmRead]).
         */
        val keptSeq: String? = null,
    )

    private val lock = SynchronizedObject()
    private var nextGeneration = 0L
    private val entries = mutableMapOf<ActivityOverlayOwner, MutableMap<String, Entry>>()

    /**
     * Records (or re-arms) the row; returns the generation a later confirm/forget
     * must match, or null when the row has no marker to hold against (no frontier
     * seq and no anchor; web registers no hold either).
     */
    fun remember(
        owner: ActivityOverlayOwner,
        item: InboxItem,
        localDoneMeta: ActivityLocalDoneMeta? = null,
        /** A read hold only: the highest live seq the row had applied when it was read (null: none). */
        readThroughSeq: String? = null,
        /** A read hold only: the seq the read went to; the hold covers nothing above it (null: no bound). */
        readCapSeq: String? = null,
        /** A read hold only: the read did not reach the row's @, which stays lit through a held answer. */
        keepsMention: Boolean = false,
        /**
         * A read hold of a conversation's read cursor (a channel, DM or thread row): a served answer ends it only past
         * this device's read ack's `maxReadSeq` ([confirm]); a read state from another device is not that ack, even at
         * or past the row as read here. A joint row keeps its own rule ([jointReadHoldEnds]).
         */
        readCursor: Boolean = false,
        /** A [readCursor] hold of a read already persisted (another device's): its `maxReadSeq`, the ack. */
        ackSeq: String? = null,
        /**
         * A Done whose write waits in its server's Done queue (`#triage:#823`, slock #18914): no
         * deadline until [startSendCap] runs as the write is sent, so a long queue does not show
         * the row again.
         */
        awaitingSend: Boolean = false,
    ): Long? =
        synchronized(lock) {
            val now = nowMillis()
            sweepExpiredLocked(now)
            val marker = item.activityOverlayMarker()
            if (!marker.hasFrontier) {
                // A previous entry for this row is superseded by this mutation.
                removeLocked(owner, item.key)
                return@synchronized null
            }
            val generation = ++nextGeneration
            entries.getOrPut(owner) { mutableMapOf() }[item.key] =
                Entry(
                    marker = marker,
                    generation = generation,
                    expiresAtMillis = if (awaitingSend) Long.MAX_VALUE else now + pendingBackstopMillis,
                    localDoneMeta = localDoneMeta,
                    readThroughSeq = readThroughSeq?.takeIf(::isCanonicalActivitySeq),
                    readCapSeq = readCapSeq?.takeIf(::isCanonicalActivitySeq),
                    keepsMention = keepsMention,
                    readCursor = readCursor && !marker.joint,
                    ackSeq = ackSeq?.takeIf(::isCanonicalActivitySeq),
                    shownSeq = item.latestActivitySeq?.takeIf { readCursor && !marker.joint && isCanonicalActivitySeq(it) },
                )
            generation
        }

    /**
     * The write for [key] remembered with `awaitingSend` is sent now: if still armed for
     * [generation], its in-flight backstop runs from here. Returns true iff it was.
     */
    fun startSendCap(owner: ActivityOverlayOwner, key: String, generation: Long): Boolean =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized false
            val entry = scoped[key] ?: return@synchronized false
            if (entry.generation != generation) return@synchronized false
            scoped[key] = entry.copy(expiresAtMillis = nowMillis() + pendingBackstopMillis)
            true
        }

    /**
     * Server confirmed the write: start this row's hold now. Returns true iff the hold was still armed for [generation].
     * [ackSeq]: the read ack's `maxReadSeq` (a read hold; null: the answer carried none).
     */
    fun confirm(owner: ActivityOverlayOwner, key: String, generation: Long, ackSeq: String? = null): Boolean =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized false
            val entry = scoped[key] ?: return@synchronized false
            if (entry.generation != generation) return@synchronized false
            scoped[key] = entry.copy(expiresAtMillis = nowMillis() + holdMillis, ackSeq = entry.higherAck(ackSeq))
            true
        }

    /**
     * #raft-architecture:#67 (Tenny f9020bd2): a live message on [key]'s conversation that counts as unread, at [seq].
     * Past what the read here covered (the row as read and the live seqs it had applied, or the ack's `maxReadSeq`),
     * it is activity after the read: a served answer that has it ends the hold (web `inFlightReadHoldsAnswer`: a row
     * a live counted message raised after the read takes the answer with it). An answer older than it is still held,
     * so the read messages it counts stay read. Returns true iff it was recorded. A joint row keeps its own rule.
     */
    fun noteLiveCounted(owner: ActivityOverlayOwner, key: String, seq: String): Boolean =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized false
            val entry = scoped[key] ?: return@synchronized false
            if (!entry.readCursor || !isCanonicalActivitySeq(seq)) return@synchronized false
            val reach = heldReadLocked(entry)
            val covered =
                (reach is ActivityHeldRead.Through && compareActivitySeq(seq, reach.seq) <= 0) ||
                    (entry.ackSeq != null && compareActivitySeq(seq, entry.ackSeq) <= 0)
            if (covered) return@synchronized false
            if (entry.liveCountedSeq != null && compareActivitySeq(seq, entry.liveCountedSeq) <= 0) return@synchronized false
            scoped[key] = entry.copy(liveCountedSeq = seq)
            true
        }

    private fun Entry.higherKept(item: InboxItem): String {
        // #raft-architecture:#81: a never-before-read non-joint conversation serves `readState: { kind: "absent" }`
        // (`activityOverlayMarker().seq == null`), while `latestActivitySeq` is in the same server-global seq space
        // as `maxReadSeq`; fall back to it so the first read's ack does not mistake it for unknown and fire a
        // spurious `row_unjudged` re-read. Joint rows still stay unknown because display seqs are not comparable.
        val served =
            item.activityOverlayMarker().seq
                ?: item.latestActivitySeq?.takeIf { !item.isJointActivityRow() && isCanonicalActivitySeq(it) }
                ?: return ActivityKeptUnknown
        val kept = keptSeq ?: return served
        if (kept == ActivityKeptUnknown) return kept
        return if (compareActivitySeq(served, kept) > 0) served else kept
    }

    private fun Entry.higherAck(seq: String?): String? {
        val next = seq?.takeIf(::isCanonicalActivitySeq) ?: return ackSeq
        return if (ackSeq == null || compareActivitySeq(next, ackSeq) > 0) next else ackSeq
    }

    /**
     * #raft-architecture:#67 (web `releaseInFlightRead`): this device's read write for [key] answered, with the ack's
     * `maxReadSeq` ([ackSeq], null: none). Starts the hold as [confirm] does. When the hold kept a served answer read
     * whose activity is past the ack, or unknown, or the ack has no seq, that answer had something the read may not
     * cover, which no later answer may come to show (a row not listed, the Unread filter, a missed live message):
     * [ActivityReadAckOutcome.Reread] asks the caller to read the row once. An answer the ack covers asks nothing.
     * A live counted message the ack covers no longer lets an answer through ([noteLiveCounted]).
     */
    fun confirmRead(owner: ActivityOverlayOwner, key: String, generation: Long, ackSeq: String?): ActivityReadAckOutcome =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized ActivityReadAckOutcome.NotArmed
            val entry = scoped[key] ?: return@synchronized ActivityReadAckOutcome.NotArmed
            if (entry.generation != generation) return@synchronized ActivityReadAckOutcome.NotArmed
            val ack = ackSeq?.takeIf(::isCanonicalActivitySeq)
            val nextAck = entry.higherAck(ack)
            val nextReadCapSeq =
                if (!entry.keepsMention && nextAck != null && entry.readCapSeq != null &&
                    compareActivitySeq(nextAck, entry.readCapSeq) > 0
                ) {
                    nextAck
                } else {
                    entry.readCapSeq
                }
            scoped[key] =
                entry.copy(
                    expiresAtMillis = nowMillis() + holdMillis,
                    ackSeq = nextAck,
                    readCapSeq = nextReadCapSeq,
                    acked = entry.readCursor || entry.acked,
                    keptSeq = null,
                    // Tenny (#67 480ca4ee): a live message the ack covers was read too (the read reached it on the
                    // server), so it no longer lets an answer through: only one past the ack does.
                    liveCountedSeq =
                        entry.liveCountedSeq?.takeUnless { live -> nextAck != null && compareActivitySeq(live, nextAck) <= 0 },
                )
            val kept = entry.keptSeq ?: return@synchronized ActivityReadAckOutcome.Held
            val covered = kept != ActivityKeptUnknown && ack != null && compareActivitySeq(kept, ack) <= 0
            if (covered) ActivityReadAckOutcome.Held else ActivityReadAckOutcome.Reread
        }

    /** Undo or failed write: drop the row immediately ([generation] null = any). */
    fun forget(owner: ActivityOverlayOwner, key: String, generation: Long? = null) {
        synchronized(lock) {
            val scoped = entries[owner] ?: return
            val entry = scoped[key] ?: return
            if (generation != null && entry.generation != generation) return
            removeLocked(owner, key)
        }
    }

    fun hasEntries(owner: ActivityOverlayOwner): Boolean =
        synchronized(lock) {
            sweepExpiredLocked(nowMillis())
            entries[owner]?.isNotEmpty() == true
        }

    fun contains(owner: ActivityOverlayOwner, key: String): Boolean =
        synchronized(lock) { entries[owner]?.containsKey(key) == true }

    /**
     * #raft-architecture:#81: whether [key] currently holds an unacknowledged local read on this device
     * (write still in flight, no server ack yet, and hold not expired).
     */
    fun hasPendingLocalRead(owner: ActivityOverlayOwner, key: String): Boolean =
        synchronized(lock) {
            val entry = entries[owner]?.get(key) ?: return@synchronized false
            entry.readCursor && !entry.acked && entry.ackSeq == null && nowMillis() <= entry.expiresAtMillis
        }

    /**
     * #wg-mobile-sync:#619 (slock #20039, web `isReopenedByLiveMessage`): returns the armed Done
     * hold entry reopened by a live message with [seq]/[messageId]/[messageAtMillis], or null if
     * none of [keys] holds a live Done that this message supersedes.
     */
    fun reopenedDoneHold(
        owner: ActivityOverlayOwner,
        keys: List<String>,
        seq: String?,
        messageId: MessageId?,
        messageAtMillis: Long?,
    ): ActivityDoneReopenMatch? =
        synchronized(lock) {
            val canonicalSeq = seq?.takeIf(::isCanonicalActivitySeq) ?: return@synchronized null
            val now = nowMillis()
            val scoped = entries[owner] ?: return@synchronized null
            for (key in keys) {
                val entry = scoped[key] ?: continue
                if (now > entry.expiresAtMillis) continue
                val reopened =
                    if (entry.marker.joint) {
                        when {
                            entry.marker.anchor != null && messageId == entry.marker.anchor -> false
                            messageAtMillis != null && entry.marker.at != null && messageAtMillis < entry.marker.at -> false
                            else -> true
                        }
                    } else if (entry.marker.seq != null) {
                        compareActivitySeq(canonicalSeq, entry.marker.seq) > 0
                    } else {
                        entry.marker.anchor != null && messageId != null && messageId != entry.marker.anchor
                    }
                if (reopened) {
                    return@synchronized ActivityDoneReopenMatch(key = key, isJoint = entry.marker.joint)
                }
            }
            null
        }

    /**
     * #wg-mobile-sync:#619 (slock #20069, web `inboxDoneHeldBehind` + `moveDoneHold`): advances an
     * armed non-joint Done hold whose marker is older than [position] (for example when the server
     * extended Done over unseen system lines and broadcast `activity_done:updated` at [position]).
     * Leaves joint holds, expired holds, and holds already at or past [position] untouched.
     */
    fun advanceDoneHoldIfBehind(owner: ActivityOverlayOwner, key: String, position: String): Boolean =
        synchronized(lock) {
            val canonical = position.takeIf(::isCanonicalActivitySeq) ?: return@synchronized false
            val now = nowMillis()
            val scoped = entries[owner] ?: return@synchronized false
            val entry = scoped[key] ?: return@synchronized false
            if (now > entry.expiresAtMillis) {
                removeLocked(owner, key)
                return@synchronized false
            }
            if (entry.marker.joint) return@synchronized false
            val heldSeq = entry.marker.seq?.takeIf(::isCanonicalActivitySeq)
            val shownSeq = entry.localDoneMeta?.shownLatestActivitySeq?.takeIf(::isCanonicalActivitySeq)
            val compareBase = heldSeq ?: shownSeq ?: return@synchronized false
            if (compareActivitySeq(canonical, compareBase) <= 0) return@synchronized false
            val nextMeta =
                entry.localDoneMeta?.let { meta ->
                    if (meta.shownLatestActivitySeq == null || compareActivitySeq(canonical, meta.shownLatestActivitySeq) > 0) {
                        meta.copy(shownLatestActivitySeq = canonical)
                    } else {
                        meta
                    }
                }
            scoped[key] =
                entry.copy(
                    marker = entry.marker.copy(seq = canonical, storageFrontier = true),
                    expiresAtMillis = maxOf(entry.expiresAtMillis, now + holdMillis),
                    localDoneMeta = nextMeta,
                )
            true
        }

    /**
     * #wg-mobile-sync:#619 (slock #20069 `moveDoneHold`): installs a confirmed non-joint marker
     * hold at [position] when replacing a no-marker frontier hold that was extended server-side.
     */
    fun rememberAtPosition(
        owner: ActivityOverlayOwner,
        key: String,
        position: String,
        isThread: Boolean,
    ) {
        val canonical = position.takeIf(::isCanonicalActivitySeq) ?: return
        synchronized(lock) {
            val now = nowMillis()
            sweepExpiredLocked(now)
            val generation = ++nextGeneration
            entries.getOrPut(owner) { mutableMapOf() }[key] =
                Entry(
                    marker =
                        ActivityOverlayMarker(
                            seq = canonical,
                            anchor = null,
                            isThread = isThread,
                            storageFrontier = true,
                        ),
                    generation = generation,
                    expiresAtMillis = now + holdMillis,
                )
        }
    }

    /**
     * #raft-architecture:#67 (class A), a read hold: how far the local read reaches, as web's read hold covers only
     * through its `maxReadSeq` (`activityReadHoldCovers`, `releaseActivityReadHoldForMessage`).
     * - [ActivityHeldRead.None]: no entry for the row;
     * - [ActivityHeldRead.Through]: the higher of the row's activity marker seq when read and the live seqs it had
     *   applied then. A live message above it arrived after the read and is not covered;
     * - [ActivityHeldRead.All]: an entry with no seq to bound it (an anchor-only marker): every applied seq, as before.
     * A hold remembered with a read cap (another device's read) reaches no further than that read went.
     */
    fun heldRead(owner: ActivityOverlayOwner, key: String): ActivityHeldRead =
        synchronized(lock) {
            val entry = entries[owner]?.get(key) ?: return@synchronized ActivityHeldRead.None
            heldReadLocked(entry)
        }

    private fun heldReadLocked(entry: Entry): ActivityHeldRead {
        val markerSeq = entry.marker.seq?.takeIf(::isCanonicalActivitySeq)
        val through =
            listOfNotNull(markerSeq, entry.readThroughSeq).maxWithOrNull { a, b -> compareActivitySeq(a, b) }
        val cap = entry.readCapSeq
        return when {
            cap != null && (through == null || compareActivitySeq(through, cap) > 0) -> ActivityHeldRead.Through(cap)
            through == null -> ActivityHeldRead.All
            else -> ActivityHeldRead.Through(through)
        }
    }

    /**
     * #raft-architecture:#67: whether live [reply] passes a local read hold on [key] (web
     * `releaseActivityReadHoldForMessage` / `activityReadHoldCovers`).
     * - Non-joint rows: `reply.seq > heldRead.seq`.
     * - Joint rows: never compare seqs; same non-null message id or strictly older server createdAt
     *   stays covered (`false`), while strictly newer or unknown order (same ms, missing time, or
     *   anchorless hold) passes the hold (`true`), matching `slock#19240` `jointLiveReopensDone`.
     */
    fun replyPassesReadHold(owner: ActivityOverlayOwner, key: String, reply: Message?): Boolean =
        synchronized(lock) {
            val entry = entries[owner]?.get(key) ?: return@synchronized false
            if (entry.marker.joint) {
                val replyMessage = reply ?: return@synchronized false
                if (entry.marker.anchor != null && replyMessage.id == entry.marker.anchor) return@synchronized false
                val replyAt = parseRaftTimestampEpochMillisOrNull(replyMessage.timestampLabel)
                val heldAt = entry.marker.at
                if (replyAt != null && heldAt != null && replyAt < heldAt) return@synchronized false
                return@synchronized true
            }
            val seq = reply?.seq?.takeIf { it >= 0L }?.toString() ?: return@synchronized false
            val held = heldReadLocked(entry) as? ActivityHeldRead.Through ?: return@synchronized false
            compareActivitySeq(seq, held.seq) > 0
        }

    /** Whether the read hold on [key] left the row's @ lit (the read did not reach it): a held answer keeps its @. */
    fun keepsMention(owner: ActivityOverlayOwner, key: String): Boolean =
        synchronized(lock) { entries[owner]?.get(key)?.keepsMention == true }

    /**
     * Whether [item], as served now, is still covered by a local mutation.
     * Newer activity or an expired hold retires the entry and returns false.
     */
    fun holds(owner: ActivityOverlayOwner, item: InboxItem): Boolean =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized false
            val entry = scoped[item.key] ?: return@synchronized false
            val expired = nowMillis() > entry.expiresAtMillis
            val released =
                when {
                    entry.marker.joint && entry.marker.anchor != null -> jointReadHoldEnds(item, entry.marker)
                    entry.readCursor ->
                        item.activityOverlayMarker().isPastReadAck(
                            entry.marker,
                            entry.ackSeq,
                            entry.liveCountedSeq,
                            entry.acked,
                            entry.readCapSeq,
                        ) &&
                            !servedWithinRead(entry, item)
                    else -> item.activityOverlayMarker().isNewerThan(entry.marker)
                }
            if (expired || released) {
                removeLocked(owner, item.key)
                false
            } else {
                // Before the ack: the newest activity of an answer kept read, for the ack to judge (confirmRead).
                if (entry.readCursor && !entry.acked) scoped[item.key] = entry.copy(keptSeq = entry.higherKept(item))
                true
            }
        }

    /**
     * #raft-architecture:#81: [item] is served at no newer counting message than this read covered
     * (`latestActivitySeq <= max(shownSeq, ackSeq)`, capped by `readCapSeq` for a remote read), and is
     * not marked unread. RisingWave's `unreadCount` and `latestActivitySeq` come from one materialized
     * row that lags Postgres by ~1-2s, whereas `readState.maxReadSeq` and `readState.latestActivity.seq`
     * are stitched live from Postgres: an answer can therefore carry fresh `readStateMaxReadSeq >= through`
     * (and a quiet-line `readStateLatestActivitySeq > ackSeq`) alongside stale RisingWave `unreadCount > 0`
     * at `latestActivitySeq <= through`. Everything RisingWave counted is at or below `through`, so the
     * hold keeps it read until RisingWave serves a newer `latestActivitySeq > through`, the row is marked
     * unread, or the hold expires.
     */
    private fun servedWithinRead(entry: Entry, item: InboxItem): Boolean {
        if (item.markedUnread) return false
        val shown = entry.shownSeq ?: return false
        val ack = entry.ackSeq
        val covered =
            if (ack != null && compareActivitySeq(ack, shown) > 0) ack else shown
        val through = entry.readCapSeq?.takeIf { compareActivitySeq(it, covered) < 0 } ?: covered
        val served = item.latestActivitySeq?.takeIf(::isCanonicalActivitySeq) ?: return false
        return compareActivitySeq(served, through) <= 0
    }

    /**
     * Evaluates a Done overlay hold against a freshly served row (#proj-o11y:#53, mirrors web
     * `inboxDoneMarkerOnlyCaughtUp` in `packages/web/src/store/inboxDoneRows.ts`).
     *
     * When a served row carries a newer read-state marker on a non-joint storage-frontier row
     * whose served `latestActivitySeq`, `doneFrontierSeq`, and `readStateLatestActivitySeq` are
     * all `<=` the `latestActivitySeq` the row showed at click time, the row stays hidden, the
     * held marker advances to the served marker (preventing duplicate catch-ups across
     * back-to-back refreshes), and [ActivityDoneHoldOutcome.FrontierCaughtUp] is returned so the
     * store writes one catch-up Done through the served `doneFrontierSeq`.
     */
    fun evaluateDoneHold(owner: ActivityOverlayOwner, item: InboxItem): ActivityDoneHoldOutcome =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized ActivityDoneHoldOutcome.NotHeld
            val entry = scoped[item.key] ?: return@synchronized ActivityDoneHoldOutcome.NotHeld
            if (nowMillis() > entry.expiresAtMillis) {
                removeLocked(owner, item.key)
                return@synchronized ActivityDoneHoldOutcome.Expired
            }
            val servedMarker = item.activityOverlayMarker()
            val showsOverHold =
                if ((entry.marker.joint || servedMarker.joint) &&
                    entry.marker.anchor != null &&
                    servedMarker.anchor == entry.marker.anchor
                ) {
                    // #raft-architecture:#67 (slock#19240 `jointDoneHoldShows`): same latest message on a joint
                    // row lifts the Done hold iff the read-state marker moved forward (a joint row's Done is not
                    // re-Done at the new frontier); an unchanged, older, or missing marker is a lagging answer.
                    entry.marker.seq != null &&
                        servedMarker.seq != null &&
                        compareActivitySeq(servedMarker.seq, entry.marker.seq) > 0
                } else {
                    servedMarker.isNewerThan(entry.marker)
                }
            if (!showsOverHold) {
                return@synchronized ActivityDoneHoldOutcome.Held
            }
            val meta = entry.localDoneMeta
            if (meta != null) {
                val shown = meta.shownLatestActivitySeq
                val newerActivity = compareActivitySeq(item.latestActivitySeq, shown) > 0
                val servedFrontier = item.doneFrontierSeq?.takeIf(::isCanonicalPositiveActivitySeq)
                val servedReadMarker = item.readStateLatestActivitySeq?.takeIf(::isCanonicalActivitySeq)
                val frontierCovered =
                    item.doneFrontierSeqPresent &&
                        servedFrontier != null &&
                        compareActivitySeq(servedFrontier, shown) <= 0
                val markerCovered =
                    servedReadMarker != null &&
                        compareActivitySeq(servedReadMarker, shown) <= 0
                if (!meta.isJoint && shown != null && !newerActivity && frontierCovered && markerCovered) {
                    scoped[item.key] = entry.copy(marker = servedMarker)
                    return@synchronized ActivityDoneHoldOutcome.FrontierCaughtUp(meta)
                }
                removeLocked(owner, item.key)
                return@synchronized ActivityDoneHoldOutcome.LiftedMarkerNewer(
                    meta = meta,
                    newerActivity = newerActivity,
                )
            }
            removeLocked(owner, item.key)
            ActivityDoneHoldOutcome.LiftedMarkerNewer(meta = null, newerActivity = false)
        }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    private fun removeLocked(owner: ActivityOverlayOwner, key: String) {
        val scoped = entries[owner] ?: return
        scoped.remove(key)
        if (scoped.isEmpty()) entries.remove(owner)
    }

    /** Drops lapsed entries of every owner so rows never served again do not accumulate. */
    private fun sweepExpiredLocked(now: Long) {
        val owners = entries.entries.iterator()
        while (owners.hasNext()) {
            val scoped = owners.next().value
            scoped.values.removeAll { entry -> now > entry.expiresAtMillis }
            if (scoped.isEmpty()) owners.remove()
        }
    }
}

/** Outcome of evaluating a local thread follow/unfollow hold against a served row. */
@RaftCoreInternalApi enum class ActivityThreadFollowHoldOutcome {
    NoOverride,
    AlreadyMatches,
    OverrideToUnfollowed,
    OverrideToFollowed,
}

/**
 * Per-owner, generation-fenced local mutation overlay for thread Follow / Unfollow writes.
 *
 * Bridges both the in-flight mutation window and the post-ack RisingWave view lag so a refresh,
 * paged load, row reread, sync row upsert, or unlisted `thread:updated` event never resurrects an
 * unfollowed thread as followed+unread (or flips a newly followed thread back to unfollowed).
 *
 * Release conditions (no wall-clock guesswork):
 * - A fresh (`staleReason == null`) server row already reflects the target `isFollowing` state.
 * - For an unfollow hold, a fresh server row carries a direct `@mention` on strictly newer activity
 *   than the held snapshot (server-side auto-refollow on mention).
 * - The mutation request fails / is rejected / is cancelled ([forget]), or a newer follow/unfollow
 *   on the same thread supersedes the generation ([remember], [noteExternalFollowWrite]).
 * - Backstop [holdMillis] / [pendingBackstopMillis] if no fresh row ever reports back.
 */
@RaftCoreInternalApi class ActivityThreadFollowOverlay(
    private val nowMillis: () -> Long,
    private val holdMillis: Long = ActivityLocalMutationHoldMillis,
    private val pendingBackstopMillis: Long = ActivityLocalMutationRequestTimeoutMillis + holdMillis,
    private val maxEntriesPerOwner: Int = 256,
) {
    private data class Entry(
        val key: String,
        val threadChannelId: String?,
        val parentMessageId: String?,
        val following: Boolean,
        val marker: ActivityOverlayMarker,
        val generation: Long,
        val inFlight: Boolean,
        val expiresAtMillis: Long,
    )

    private val lock = SynchronizedObject()
    private var nextGeneration = 0L
    private val entries = mutableMapOf<ActivityOverlayOwner, LinkedHashMap<String, Entry>>()

    fun hasEntries(owner: ActivityOverlayOwner): Boolean =
        synchronized(lock) {
            sweepExpiredLocked(nowMillis())
            entries[owner]?.isNotEmpty() == true
        }

    fun remember(
        owner: ActivityOverlayOwner,
        item: InboxItem,
        following: Boolean,
    ): Long =
        synchronized(lock) {
            val now = nowMillis()
            sweepExpiredLocked(now)
            val threadId = item.threadChannelId?.value?.trim()?.takeIf { it.isNotEmpty() }
            val parentMsgId = item.parentMessageId?.value?.trim()?.takeIf { it.isNotEmpty() }
            val scoped = entries.getOrPut(owner) { LinkedHashMap() }
            scoped.remove(item.key)
            if (threadId != null || parentMsgId != null) {
                val iter = scoped.entries.iterator()
                while (iter.hasNext()) {
                    val existing = iter.next().value
                    if (matchesSameThread(existing, threadId, parentMsgId)) iter.remove()
                }
            }
            val generation = ++nextGeneration
            scoped[item.key] =
                Entry(
                    key = item.key,
                    threadChannelId = threadId,
                    parentMessageId = parentMsgId,
                    following = following,
                    marker = item.activityOverlayMarker(),
                    generation = generation,
                    inFlight = true,
                    expiresAtMillis = now + pendingBackstopMillis,
                )
            trimCapLocked(scoped)
            generation
        }

    fun confirm(owner: ActivityOverlayOwner, key: String, generation: Long): Boolean =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized false
            val entry = scoped[key] ?: return@synchronized false
            if (entry.generation != generation) return@synchronized false
            scoped[key] =
                entry.copy(
                    inFlight = false,
                    expiresAtMillis = nowMillis() + holdMillis,
                )
            true
        }

    fun forget(owner: ActivityOverlayOwner, key: String, generation: Long? = null): Boolean =
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized false
            val current = scoped[key] ?: return@synchronized false
            if (generation != null && current.generation != generation) return@synchronized false
            scoped.remove(key)
            if (scoped.isEmpty()) entries.remove(owner)
            true
        }

    /**
     * Releases any hold (settled or in-flight) on [threadChannelId] whose target follow state
     * disagrees with an external local follow write (e.g. following/unfollowing from the Thread
     * screen itself). Removing an in-flight entry also prevents its later [confirm] from arming a
     * 90s hold after a newer opposing write has superseded it.
     */
    fun noteExternalFollowWrite(owner: ActivityOverlayOwner, threadChannelId: String, following: Boolean) {
        val cleanThreadId = threadChannelId.trim().takeIf { it.isNotEmpty() } ?: return
        synchronized(lock) {
            val scoped = entries[owner] ?: return@synchronized
            val iter = scoped.entries.iterator()
            while (iter.hasNext()) {
                val entry = iter.next().value
                val matches = entry.threadChannelId == cleanThreadId || entry.key == "thread:$cleanThreadId"
                if (matches && entry.following != following) {
                    iter.remove()
                }
            }
            if (scoped.isEmpty()) entries.remove(owner)
        }
    }

    /** Active local follow override for an unlisted realtime `thread:updated` check, or null. */
    fun overrideForThread(
        owner: ActivityOverlayOwner?,
        threadChannelId: String?,
        parentMessageId: String?,
    ): Boolean? {
        if (owner == null) return null
        val cleanThreadId = threadChannelId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanParentMsgId = parentMessageId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanThreadId == null && cleanParentMsgId == null) return null
        return synchronized(lock) {
            val now = nowMillis()
            sweepExpiredLocked(now)
            val scoped = entries[owner] ?: return@synchronized null
            if (cleanThreadId != null) {
                scoped["thread:$cleanThreadId"]?.let { return@synchronized it.following }
            }
            scoped.values.lastOrNull { entry ->
                matchesSameThread(entry, cleanThreadId, cleanParentMsgId)
            }?.following
        }
    }

    fun evaluate(
        owner: ActivityOverlayOwner,
        item: InboxItem,
        fresh: Boolean,
    ): ActivityThreadFollowHoldOutcome {
        if (item.kind != InboxItemKind.Thread) return ActivityThreadFollowHoldOutcome.NoOverride
        return synchronized(lock) {
            val now = nowMillis()
            sweepExpiredLocked(now)
            val scoped = entries[owner] ?: return@synchronized ActivityThreadFollowHoldOutcome.NoOverride
            val entry = findMatchingEntryLocked(scoped, item) ?: return@synchronized ActivityThreadFollowHoldOutcome.NoOverride
            if (entry.following) {
                if (item.isFollowedActivityThread) {
                    if (!entry.inFlight && fresh) {
                        removeEntryLocked(owner, scoped, entry.key)
                        return@synchronized ActivityThreadFollowHoldOutcome.NoOverride
                    }
                    return@synchronized ActivityThreadFollowHoldOutcome.AlreadyMatches
                }
                return@synchronized ActivityThreadFollowHoldOutcome.OverrideToFollowed
            } else {
                if (item.isUnfollowedActivityThread) {
                    if (!entry.inFlight && fresh) {
                        removeEntryLocked(owner, scoped, entry.key)
                        return@synchronized ActivityThreadFollowHoldOutcome.NoOverride
                    }
                    return@synchronized ActivityThreadFollowHoldOutcome.AlreadyMatches
                }
                val refollowedByNewerMention =
                    !entry.inFlight &&
                        fresh &&
                        item.hasMention &&
                        entry.marker.hasFrontier &&
                        item.activityOverlayMarker().isNewerThan(entry.marker)
                if (refollowedByNewerMention) {
                    removeEntryLocked(owner, scoped, entry.key)
                    return@synchronized ActivityThreadFollowHoldOutcome.NoOverride
                }
                return@synchronized ActivityThreadFollowHoldOutcome.OverrideToUnfollowed
            }
        }
    }

    fun clear() {
        synchronized(lock) { entries.clear() }
    }

    private fun matchesSameThread(entry: Entry, threadId: String?, parentMsgId: String?): Boolean {
        if (threadId != null && entry.threadChannelId != null) {
            return threadId == entry.threadChannelId
        }
        if (threadId != null && entry.key == "thread:$threadId") {
            return true
        }
        return parentMsgId != null && entry.parentMessageId == parentMsgId
    }

    private fun findMatchingEntryLocked(scoped: LinkedHashMap<String, Entry>, item: InboxItem): Entry? {
        scoped[item.key]?.let { return it }
        val threadId = item.threadChannelId?.value?.trim()?.takeIf { it.isNotEmpty() }
        val parentMsgId = item.parentMessageId?.value?.trim()?.takeIf { it.isNotEmpty() }
        if (threadId == null && parentMsgId == null) return null
        return scoped.values.lastOrNull { entry ->
            matchesSameThread(entry, threadId, parentMsgId)
        }
    }

    private fun removeEntryLocked(owner: ActivityOverlayOwner, scoped: LinkedHashMap<String, Entry>, key: String) {
        scoped.remove(key)
        if (scoped.isEmpty()) entries.remove(owner)
    }

    private fun trimCapLocked(scoped: LinkedHashMap<String, Entry>) {
        if (scoped.size <= maxEntriesPerOwner) return
        val iter = scoped.entries.iterator()
        while (scoped.size > maxEntriesPerOwner && iter.hasNext()) {
            val candidate = iter.next().value
            if (!candidate.inFlight) iter.remove()
        }
        val forceIter = scoped.entries.iterator()
        while (scoped.size > maxEntriesPerOwner && forceIter.hasNext()) {
            forceIter.next()
            forceIter.remove()
        }
    }

    private fun sweepExpiredLocked(now: Long) {
        val owners = entries.entries.iterator()
        while (owners.hasNext()) {
            val scoped = owners.next().value
            scoped.values.removeAll { entry -> now > entry.expiresAtMillis }
            if (scoped.isEmpty()) owners.remove()
        }
    }
}
