package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.isJointActivityRow
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberKind
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageSystemProvenance
import build.raft.app.model.MessageType
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/*
 * `inbox_row_position_v1` (#triage:#244, inbox redesign step 2), the app side of web
 * `packages/web/src/store/inboxRowPosition.ts`: SharedActivityStore keeps each listed Activity row by
 * the shared per-row position rule ([reduceActivityRow], [activityLiveUnread]). This file holds what
 * the store needs beyond the row it shows (the ledger) and the pure helpers that turn store rows and
 * live messages into the reducer's inputs and back. The store owns when they run.
 */

/** How long a row asked for waits before its read (web `ROW_REREAD_DELAY_MS`): the view lags the write by ~1-2 s. */
@RaftCoreInternalApi const val ActivityRowRereadDelayMillis: Long = 1_500L

/**
 * One live message in this many applied in place with no re-read is audited (web `POSITION_AUDIT_EVERY`, a counter).
 * 1 from 1.47.0 (#raft-architecture:#67, Tenny 5e7692cf / 2a490857): full position audit without lowering the
 * 765-sample weekly gate threshold.
 */
@RaftCoreInternalApi const val ActivityPositionAuditEvery: Int = 1

/**
 * #raft-architecture:#67: an audit of a message read on arrival waits for the page's read of that conversation
 * (coalesced ~2 s, then sent) to be acked before its row read; past this it reads anyway, and a drift it finds
 * is judged by the [ActivityAuditReadAckFollowupDelayMillis] re-check instead.
 */
@RaftCoreInternalApi const val ActivityAuditReadAckWaitMaxMillis: Long = 10_000L

/**
 * #raft-architecture:#67: an audit of a message read on arrival whose read was not seen acked, and whose answer
 * disagrees, is read once more this long after that answer; that re-check is the audit's verdict (only a
 * re-check that still disagrees is a conflict). The selected-read follow-up's delay (`#triage:#245`).
 */
@RaftCoreInternalApi const val ActivityAuditReadAckFollowupDelayMillis: Long = ActivitySelectedReadFollowupDelayMillis

/** An audit whose answer was behind its row is read once more this long after that answer (web `AUDIT_FOLLOWUP_DELAY_MS`). */
@RaftCoreInternalApi const val ActivityAuditFollowupDelayMillis: Long = 5_000L

/** The route's `ids` limit (server `INBOX_ROW_IDS_MAX`). */
@RaftCoreInternalApi const val ActivityRowRereadIdsMax: Int = 50

/** Answers that may leave an insert ask's row, or a live-moved row (`leftOut`), out (view lag behind write) first (web `ROW_INSERT_RETRIES`). */
@RaftCoreInternalApi const val ActivityRowInsertMaxRetries: Int = 2

/**
 * Fallback time bound on a live move (web `LIVE_MOVED_KEEP_MS`, #raft-architecture:#66):
 * the rule keeps a row by position, not time; this only stops a row whose re-read keeps failing
 * from being kept forever.
 */
@RaftCoreInternalApi const val ActivityLiveMovedKeepMillis: Long = 90_000L

/** Rows with a kept state; past this the oldest go (web `ROW_STATE_CAP`). */
@RaftCoreInternalApi const val ActivityRowPositionStateCap: Int = 500

/** What the reducer needs per row beyond the row shown. Web `RowClientState`. */
@RaftCoreInternalApi data class ActivityRowClientState(
    val position: String?,
    val applied: List<ActivityRowAppliedSeq>,
    val inversionObserved: Boolean,
    /** #raft-architecture:#66: live move outstanding until an answer delivers this position. */
    val liveMovedSeq: String? = null,
    /** Timestamp when [liveMovedSeq] was last moved (fallback bound [ActivityLiveMovedKeepMillis]). */
    val liveMovedAtMillis: Long? = null,
    /** Unread count the server's totals already had for this row before the live move. */
    val liveMovedBaseline: Int? = null,
) {
    /** The position the row shows with this state ([activityRowDisplayPosition]). */
    fun displayPosition(): String? = applied.lastOrNull { it.moves }?.seq ?: position
}

/** One event produced by folding the read-state ledger into the row's read seq (slock `takeLedgerReadEvents`). */
@RaftCoreInternalApi enum class ActivityLedgerFoldEvent { MarkUnread, Read }

/** Result of one [ActivityRowPositionLedger.foldLedgerRead] call (contract rule `read_state_fold`). */
@RaftCoreInternalApi sealed interface ActivityLedgerFoldOutcome {
    /** Accepted state gone or older version than the last folded one: drop fold, read seq and ceiling. */
    data object Forget : ActivityLedgerFoldOutcome

    /** Ordered reducer events produced by this fold (`[]` when nothing new). */
    data class Events(val events: List<ActivityLedgerFoldEvent>) : ActivityLedgerFoldOutcome
}

/**
 * Per row (by its conversation: the channel, DM, thread or task conversation id) the position its
 * last answer delivered, the seqs applied above it since and whether an inversion was seen. Valid
 * only while the row still shows the position it implies: another path moved the row, and the
 * state starts again from the row as shown (web `rowPositionStateOf`).
 *
 * Beside it, per row, the highest seq the viewer read ([ActivityRowState.readSeq]): a fact about the
 * conversation's reads, not about the row's position, so it is kept when the position state is not.
 */
@RaftCoreInternalApi class ActivityRowPositionLedger(
    private val cap: Int = ActivityRowPositionStateCap,
    private val nowMillis: () -> Long = { 0L },
) {
    private data class ReadSeqCeiling(val seq: String, val version: Long? = null)

    private val lock = SynchronizedObject()
    private val states = LinkedHashMap<String, ActivityRowClientState>()
    private val readSeqs = LinkedHashMap<String, String>()
    /** Per row, the read seq a Mark as Unread cleared ([ActivityRowState.readSeqCeiling]), with the fold version if known. */
    private val readSeqCeilings = LinkedHashMap<String, ReadSeqCeiling>()
    /** Per row, the accepted read state last folded into its read seq ([foldLedgerRead]). Web `folded`. */
    private val folded = LinkedHashMap<String, ActivityLedgerReadState>()
    /**
     * Per row, this device's newest read ack ([noteReadAck]) until the ledger holds a read state at or past its
     * version: an older one folded meanwhile is not a Mark as Unread (#raft-architecture:#81).
     */
    private val readAcks = LinkedHashMap<String, ActivityLedgerReadState>()
    /** Last non-empty fold outcome per scope (observed by contract tests). */
    private val lastFolds = LinkedHashMap<String, ActivityLedgerFoldOutcome>()
    /** The reducer's row: [row] as shown, with the state kept for it while it still shows its position. */
    fun stateOf(row: InboxItem): ActivityRowState {
        val scopeId = row.activityRowScopeId()
        val kept = scopeId?.let { synchronized(lock) { states[it] } }
        val (readSeq, readSeqCeiling) = scopeId?.let { synchronized(lock) { readSeqs[it] to readSeqCeilings[it]?.seq } } ?: (null to null)
        val shown = row.latestActivitySeq
        val valid = kept != null && kept.displayPosition() == shown
        val applied = if (valid) kept!!.applied else emptyList()
        return ActivityRowState(
            unreadCount = row.unreadCount,
            hasMention = row.hasMention,
            position = if (valid) kept!!.position else shown?.takeIf(::isCanonicalActivitySeq),
            // #raft-architecture:#67 (slock read_below_uncounted_mention_keeps_at): a line applied without moving the
            // row (an @ past the mute) only stays put on a row that was not mention-only, and the reducer keeps
            // `mentionOnly` false after it; so does this. A read through the position keeps that @, and one through
            // the @ clears it (also once the ledger's fold has already read the line).
            mentionOnly = row.unreadCount == 0 && row.hasMention && applied.none { !it.moves },
            applied = applied,
            inversionObserved = if (valid) kept!!.inversionObserved else false,
            readSeq = readSeq,
            readSeqCeiling = readSeqCeiling,
            liveMovedSeq = if (valid) kept!!.liveMovedSeq else null,
        )
    }

    /** The row's reducer state for an answer that leaves it out: a live move past [ActivityLiveMovedKeepMillis] no longer counts. Web `leftOutStateOf`. */
    fun leftOutStateOf(row: InboxItem): ActivityRowState {
        val state = stateOf(row)
        if (state.liveMovedSeq == null) return state
        val at = row.activityRowScopeId()?.let { synchronized(lock) { states[it]?.liveMovedAtMillis } }
        return if (at != null && nowMillis() - at <= ActivityLiveMovedKeepMillis) state else state.copy(liveMovedSeq = null)
    }

    /** Whether a first-window answer leaving out [row] would keep it (live move within fallback bound). Web `isLiveMovedRow`. */
    fun isLiveMovedRow(row: InboxItem): Boolean = leftOutStateOf(row).liveMovedSeq != null

    /** The unread count the server's totals already had for [scopeId] before its live move (0 if none). */
    fun liveMovedBaseline(scopeId: String): Int = synchronized(lock) { states[scopeId]?.liveMovedBaseline ?: 0 }

    /** The row is gone: drop its kept position / live-move state (web `forgetRowState`). */
    fun forget(scopeId: String) {
        synchronized(lock) { states.remove(scopeId) }
    }

    /** The state kept for [row] is the one [stateOf] uses (web `kept_state=1`). */
    fun keptStateValid(row: InboxItem): Boolean {
        val kept = row.activityRowScopeId()?.let { synchronized(lock) { states[it] } } ?: return false
        return kept.displayPosition() == row.latestActivitySeq
    }

    /**
     * Keep [row] as the reducer's state for [scopeId] (web `keepRowState`). A live move ([ActivityRowState.liveMovedSeq])
     * is timed from when it last moved; [baseline] starts a move (the unread the server's totals had before it),
     * else the move's prior baseline is kept.
     */
    fun keep(scopeId: String, row: ActivityRowState, baseline: Int? = null) {
        synchronized(lock) {
            val prior = states[scopeId]
            val movedSeq = row.liveMovedSeq
            val movedAt =
                if (movedSeq == null) {
                    null
                } else if (prior?.liveMovedSeq == movedSeq && prior.liveMovedAtMillis != null) {
                    prior.liveMovedAtMillis
                } else {
                    nowMillis()
                }
            val movedBaseline = if (movedSeq == null) null else (baseline ?: prior?.liveMovedBaseline ?: 0)
            states.remove(scopeId)
            states[scopeId] =
                ActivityRowClientState(
                    position = row.position,
                    applied = row.applied,
                    inversionObserved = row.inversionObserved,
                    liveMovedSeq = movedSeq,
                    liveMovedAtMillis = movedAt,
                    liveMovedBaseline = movedBaseline,
                )
            while (states.size > cap) states.remove(states.keys.first())
            row.readSeq?.let { raiseReadSeqLocked(scopeId, it) }
        }
    }

    /**
     * A read of the conversation through [seq] (a local read of the row, a read ack): raises its read seq, never
     * lowers it; at or below a Mark as Unread's ceiling it changes nothing, above it the ceiling goes. Also marks
     * kept applied live seqs at or below [seq] as read so a lagging answer below them cannot count them again
     * (#raft-architecture:#81).
     */
    fun noteRead(scopeId: String, seq: String?) {
        if (seq == null || !isCanonicalActivitySeq(seq)) return
        synchronized(lock) {
            if (raiseReadSeqLocked(scopeId, seq)) {
                readAppliedLocked(scopeId, seq)
            }
        }
    }

    /**
     * This device's read write was answered: [noteRead] through [maxReadSeq], and the ack's [readStateVersion] is kept
     * (#raft-architecture:#81). Web takes the ack into its read-state ledger with its version (`applyReadAllAck`), so
     * a read state older than the ack is never folded after it. The checkpoint folded here does not take the ack, so
     * [foldLedgerRead] compares the versions: without that, an earlier read's state (a lower cursor) arriving after
     * the ack read as a cursor moved back, and dropped the read just made.
     *
     * When the ack carries no [readStateVersion], any pre-existing older checkpoint already in the shared ledger
     * ([priorLedger]) predates this read and is marked folded so the next answer does not mistake it for a Mark as
     * Unread; any newer version arriving after the ack still folds normally.
     *
     * Returns `true` when this versioned ack was already superseded by a strictly newer folded read state whose
     * cursor rewound below [maxReadSeq] (e.g. a remote counted Mark as Unread that arrived via socket while this
     * read POST was still in flight); callers must drop any local read hold for [scopeId] in that case.
     */
    fun noteReadAck(
        scopeId: String,
        maxReadSeq: Long?,
        readStateVersion: Long?,
        priorLedger: ActivityLedgerReadState? = null,
    ): Boolean {
        val cursor = maxReadSeq?.takeIf { it >= 0L } ?: return false
        val cursorSeq = cursor.toString()
        val version = readStateVersion?.takeIf { it > 0L }
        synchronized(lock) {
            val last = folded[scopeId]
            // A versioned ack strictly older than the version already folded cannot override a newer read/mark state.
            if (version != null && last != null && version < last.readStateVersion) {
                if (last.maxReadSeq < cursor) {
                    val cleared = readSeqs.remove(scopeId)
                    val ceilingSeq =
                        listOfNotNull(readSeqCeilings[scopeId]?.seq, cleared, cursorSeq).maxWith(::compareActivityRowSeq)
                    readSeqCeilings.remove(scopeId)
                    readSeqCeilings[scopeId] = ReadSeqCeiling(seq = ceilingSeq, version = last.readStateVersion)
                    while (readSeqCeilings.size > cap) readSeqCeilings.remove(readSeqCeilings.keys.first())
                    return true
                }
                return false
            }
            if (raiseReadSeqLocked(scopeId, cursorSeq, version = version)) {
                readAppliedLocked(scopeId, cursorSeq)
            }
            if (version != null) {
                if (version <= (last?.readStateVersion ?: 0L)) return false
                if (version <= (readAcks[scopeId]?.readStateVersion ?: 0L)) return false
                readAcks.remove(scopeId)
                readAcks[scopeId] = ActivityLedgerReadState(maxReadSeq = cursor, readStateVersion = version)
                while (readAcks.size > cap) readAcks.remove(readAcks.keys.first())
            } else if (priorLedger != null && priorLedger.maxReadSeq < cursor) {
                if (last == null || priorLedger.readStateVersion > last.readStateVersion) {
                    folded.remove(scopeId)
                    folded[scopeId] = priorLedger
                    while (folded.size > cap) folded.remove(folded.keys.first())
                }
            }
            return false
        }
    }

    /** The server holds no read state for the conversation any more: its versions begin again, the kept ack's says nothing. */
    fun forgetReadAck(scopeId: String) {
        synchronized(lock) { readAcks.remove(scopeId) }
    }

    /**
     * #proj-mobile:#723: a read noted through [seq] ([noteRead], a read on arrival) never reached the server: the
     * read seq goes when nothing higher was noted since (a higher read, an ack, still holds). No ceiling is kept,
     * unlike [forgetRead]: nothing was marked unread, and a later read of the same seq must still count.
     */
    fun withdrawRead(scopeId: String, seq: String) {
        if (!isCanonicalActivitySeq(seq)) return
        synchronized(lock) {
            val kept = readSeqs[scopeId] ?: return
            if (compareActivityRowSeq(kept, seq) <= 0) readSeqs.remove(scopeId)
        }
    }

    /**
     * #raft-architecture:#67: a held read on arrival for [scopeId] was dropped before sending. Restores
     * `counts` / `mention` on any kept [ActivityRowAppliedSeq] entries in [suppressed] (seq -> counts/mention)
     * while preserving `position`, `liveMovedSeq`, and `liveMovedBaseline` so `#66` live-move retention and
     * lagging-answer merges continue to work accurately.
     */
    fun restoreSuppressedApplied(scopeId: String, suppressed: Map<String, Pair<Boolean, Boolean>>) {
        if (suppressed.isEmpty()) return
        synchronized(lock) {
            val kept = states[scopeId] ?: return
            var changed = false
            val updatedApplied =
                kept.applied.map { entry ->
                    val restored = suppressed[entry.seq]
                    if (restored != null && ((restored.first && !entry.counts) || (restored.second && !entry.mention))) {
                        changed = true
                        entry.copy(counts = entry.counts || restored.first, mention = entry.mention || restored.second)
                    } else {
                        entry
                    }
                }
            if (changed) {
                states[scopeId] = kept.copy(applied = updatedApplied)
            }
        }
    }

    /**
     * The server's read cursor for the conversation, from the durable read-state path (read state v1), which
     * keeps its own versions: its read seq becomes [seq], lower too. The last fold's cursor follows it (its
     * version stays: the checkpoint's), so a later checkpoint fold judges a rewind from the cursor applied here.
     */
    fun setReadCursor(scopeId: String, seq: String?) {
        synchronized(lock) {
            readSeqs.remove(scopeId)
            readSeqCeilings.remove(scopeId)
            if (seq != null && isCanonicalActivitySeq(seq)) {
                putReadSeqLocked(scopeId, seq)
                val cursor = seq.toLongOrNull()
                folded[scopeId]?.let { last -> if (cursor != null) folded[scopeId] = last.copy(maxReadSeq = cursor) }
            }
        }
    }

    /**
     * Web `foldLedgerReadByPosition` / `takeLedgerReadEvents` (botiverse/slock #15307): the read state the store's
     * ledger (the per-receiver read checkpoint) holds for the conversation, [accepted] (null: none), into its read
     * seq, whichever path accepted it (this store, Home, which shares the checkpoints). Once per accepted version:
     * - marked unread ([markedUnread]: nothing countable), or its cursor below the last folded one or the read seq,
     *   whichever is higher (a counted Mark as Unread elsewhere: the server moves the cursor back and sends no flag;
     *   an own send raises the read seq with no version): Mark as Unread ([forgetRead]), so an answer at or below
     *   the old read keeps its unread; then, unless marked, a read at the cursor ([noteRead]), which also reads
     *   the applied live seqs at or below it (web `withAppliedRead`: a later answer below them does not count them
     *   again). A false alarm only drops the read seq (safe); a missed mark would hide an unread;
     * - older than this device's own read ack ([noteReadAck]): nothing, the ack already has more;
     * - no accepted state any more, or an older version than the one folded (the cursor row deleted, e.g. access
     *   lost, and begun again from v1): the fold, the read seq and its ceiling go, so a new v1 is not ignored.
     */
    fun foldLedgerRead(
        scopeId: String,
        accepted: ActivityLedgerReadState?,
        markedUnread: Boolean,
        deferRewindForPendingLocalRead: Boolean = false,
    ): ActivityLedgerFoldOutcome =
        synchronized(lock) {
            val last = folded[scopeId]
            if (last != null && (accepted == null || accepted.readStateVersion < last.readStateVersion)) {
                folded.remove(scopeId)
                readSeqs.remove(scopeId)
                readSeqCeilings.remove(scopeId)
                readAcks.remove(scopeId)
                return@synchronized recordFoldLocked(scopeId, ActivityLedgerFoldOutcome.Forget)
            }
            if (accepted == null || (last != null && accepted.readStateVersion <= last.readStateVersion)) {
                return@synchronized ActivityLedgerFoldOutcome.Events(emptyList())
            }
            val ack = readAcks[scopeId]
            if (ack != null) {
                if (accepted.readStateVersion < ack.readStateVersion) {
                    folded.remove(scopeId)
                    folded[scopeId] = accepted
                    while (folded.size > cap) folded.remove(folded.keys.first())
                    return@synchronized ActivityLedgerFoldOutcome.Events(emptyList())
                }
                readAcks.remove(scopeId)
            }
            if (markedUnread) {
                folded.remove(scopeId)
                folded[scopeId] = accepted
                while (folded.size > cap) folded.remove(folded.keys.first())
                forgetReadLocked(scopeId, version = accepted.readStateVersion)
                return@synchronized recordFoldLocked(
                    scopeId,
                    ActivityLedgerFoldOutcome.Events(listOf(ActivityLedgerFoldEvent.MarkUnread)),
                )
            }
            val cursor = accepted.maxReadSeq.toString()
            val readSeq = readSeqs[scopeId]
            val rewound =
                (last != null && accepted.maxReadSeq < last.maxReadSeq) ||
                    (readSeq != null && compareActivityRowSeq(cursor, readSeq) < 0)
            // #raft-architecture:#81: while this device's own read POST is still in flight (no ack version yet),
            // an unflagged read state below the local read seq (an earlier checkpoint from Home, or an earlier
            // read's socket event) cannot be ordered against the in-flight write. Defer folding it (leaving
            // `folded` untouched) so it neither false-rewinds nor gets lost if it turns out to be newer than the
            // ack once the write settles.
            if (rewound && deferRewindForPendingLocalRead) {
                return@synchronized ActivityLedgerFoldOutcome.Events(emptyList())
            }
            folded.remove(scopeId)
            folded[scopeId] = accepted
            while (folded.size > cap) folded.remove(folded.keys.first())
            if (rewound) forgetReadLocked(scopeId, version = accepted.readStateVersion)
            val events =
                buildList {
                    if (rewound) add(ActivityLedgerFoldEvent.MarkUnread)
                    if (isCanonicalActivitySeq(cursor)) {
                        readAppliedLocked(scopeId, cursor)
                        raiseReadSeqLocked(scopeId, cursor, version = accepted.readStateVersion)
                        add(ActivityLedgerFoldEvent.Read)
                    }
                }
            val outcome = ActivityLedgerFoldOutcome.Events(events)
            if (events.isNotEmpty()) recordFoldLocked(scopeId, outcome) else outcome
        }

    private fun recordFoldLocked(scopeId: String, outcome: ActivityLedgerFoldOutcome): ActivityLedgerFoldOutcome {
        lastFolds.remove(scopeId)
        lastFolds[scopeId] = outcome
        while (lastFolds.size > cap) lastFolds.remove(lastFolds.keys.first())
        return outcome
    }

    /**
     * Mark as Unread here: the read cursor moved back, the read seq no longer holds; it is kept as the ceiling a
     * later read ack must pass ([ActivityRowEvent.MarkUnread]).
     */
    fun forgetRead(scopeId: String) {
        synchronized(lock) { forgetReadLocked(scopeId) }
    }

    /** The kept applied seqs at or below [seq] no longer count or light the @ (they stay applied). Web `withAppliedRead`. */
    private fun readAppliedLocked(scopeId: String, seq: String) {
        val kept = states[scopeId] ?: return
        val covered = { entry: ActivityRowAppliedSeq ->
            isCanonicalActivitySeq(entry.seq) && compareActivityRowSeq(entry.seq, seq) <= 0 && (entry.counts || entry.mention)
        }
        if (kept.applied.none(covered)) return
        states[scopeId] = kept.copy(applied = kept.applied.map { if (covered(it)) it.copy(counts = false, mention = false) else it })
    }

    private fun forgetReadLocked(scopeId: String, version: Long? = null) {
        val cleared = readSeqs.remove(scopeId)
        val existing = readSeqCeilings[scopeId]
        if (cleared == null) {
            if (existing != null && version != null && (existing.version == null || version > existing.version)) {
                readSeqCeilings[scopeId] = existing.copy(version = version)
            }
            return
        }
        val ceilingSeq = existing?.seq?.takeIf { compareActivityRowSeq(it, cleared) > 0 } ?: cleared
        val ceilingVersion =
            if (version == null) {
                null
            } else {
                existing?.version?.let { maxOf(it, version) } ?: version
            }
        readSeqCeilings.remove(scopeId)
        readSeqCeilings[scopeId] = ReadSeqCeiling(seq = ceilingSeq, version = ceilingVersion)
        while (readSeqCeilings.size > cap) readSeqCeilings.remove(readSeqCeilings.keys.first())
    }

    private fun raiseReadSeqLocked(scopeId: String, seq: String, version: Long? = null): Boolean {
        val ceiling = readSeqCeilings[scopeId]
        if (ceiling != null) {
            val liftedByVersion = version != null && ceiling.version != null && version > ceiling.version
            if (!liftedByVersion && compareActivityRowSeq(seq, ceiling.seq) <= 0) return false
            readSeqCeilings.remove(scopeId)
        }
        val kept = readSeqs[scopeId]
        if (kept != null && compareActivityRowSeq(seq, kept) <= 0) return true
        readSeqs.remove(scopeId)
        putReadSeqLocked(scopeId, seq)
        return true
    }

    private fun putReadSeqLocked(scopeId: String, seq: String) {
        readSeqs[scopeId] = seq
        while (readSeqs.size > cap) readSeqs.remove(readSeqs.keys.first())
    }

    /** A row first listed by an answer: its state starts at the answer's position. */
    fun start(scopeId: String, position: String?) {
        keep(
            scopeId,
            ActivityRowState(
                unreadCount = 0,
                hasMention = false,
                position = position?.takeIf(::isCanonicalActivitySeq),
                mentionOnly = false,
            ),
        )
    }

    fun clear() {
        synchronized(lock) {
            states.clear()
            readSeqs.clear()
            readSeqCeilings.clear()
            folded.clear()
            readAcks.clear()
            lastFolds.clear()
        }
    }

    @RaftCoreInternalApi fun keptForTest(scopeId: String): ActivityRowClientState? = synchronized(lock) { states[scopeId] }

    @RaftCoreInternalApi fun readSeqForTest(scopeId: String): String? = synchronized(lock) { readSeqs[scopeId] }

    @RaftCoreInternalApi fun readSeqCeilingForTest(scopeId: String): String? = synchronized(lock) { readSeqCeilings[scopeId]?.seq }

    @RaftCoreInternalApi fun resetLastFoldForTest(scopeId: String) {
        synchronized(lock) { lastFolds.remove(scopeId) }
    }

    @RaftCoreInternalApi fun lastFoldForTest(scopeId: String): ActivityLedgerFoldOutcome =
        synchronized(lock) { lastFolds[scopeId] ?: ActivityLedgerFoldOutcome.Events(emptyList()) }
}

/** The conversation id the row's position state and its re-read (`?ids=`) go by: the thread's own channel for a thread row. */
@RaftCoreInternalApi fun InboxItem.activityRowScopeId(): String? =
    when (kind) {
        InboxItemKind.Thread -> (threadChannelId ?: channelId).value
        InboxItemKind.Channel, InboxItemKind.DirectMessage -> channelId.value
        else -> null
    }

/**
 * A row the position rule keeps: a channel, DM, thread or task conversation row, not a joint one (its
 * frontiers are in another server's seq space; web `isJoint`).
 */
@RaftCoreInternalApi fun InboxItem.isActivityPositionRow(): Boolean = activityRowScopeId() != null && !isJointActivityRow()

/**
 * A read only this screen knows of (a local read hold on the row, [held]): the applied seqs it covers do not count
 * again (web `withReadApplied`). The hold reaches only through its seq (#raft-architecture:#67, class A): a live
 * message above it arrived after the read and still counts, as web's hold is released by such a message
 * (`releaseActivityReadHoldForMessage`). A hold with no seq ([ActivityHeldRead.All]) covers every applied seq.
 */
@RaftCoreInternalApi fun ActivityRowState.withHeldReadApplied(held: ActivityHeldRead): ActivityRowState =
    when (held) {
        ActivityHeldRead.None -> this
        ActivityHeldRead.All -> withAllAppliedRead()
        is ActivityHeldRead.Through -> {
            val covered = { entry: ActivityRowAppliedSeq ->
                isCanonicalActivitySeq(entry.seq) && compareActivityRowSeq(entry.seq, held.seq) <= 0 && (entry.counts || entry.mention)
            }
            if (applied.none(covered)) this else copy(applied = applied.map { if (covered(it)) it.copy(counts = false, mention = false) else it })
        }
    }

/** Every applied seq read ([withHeldReadApplied] for a hold with no seq). Web `withReadApplied` (`all`). */
@RaftCoreInternalApi fun ActivityRowState.withAllAppliedRead(): ActivityRowState {
    if (applied.none { it.counts || it.mention }) return this
    return copy(applied = applied.map { it.copy(counts = false, mention = false) })
}

/** The rule's message as `message:new` carries it. [provenance] null: the frame did not carry the system provenance. */
@RaftCoreInternalApi fun Message.toActivityUnreadMessage(provenance: MessageSystemProvenance?): ActivityUnreadMessage =
    ActivityUnreadMessage(
        senderType = author.kind.activitySenderType(),
        senderId = author.id.value,
        messageType = if (messageType == MessageType.System) "system" else "chat",
        causalActorType = provenance?.causalActorType,
        causalActorId = provenance?.causalActorId,
        systemSubtype = provenance?.systemSubtype,
        carriesSystemProvenance = provenance != null,
        countsUnread = provenance?.countsUnread ?: if (!countsUnread) false else null,
        agentOnly = provenance?.agentOnly,
        quietForPeople = provenance?.quietForPeople ?: if (quietForPeople) true else null,
        mentions = mentions.map { ActivityUnreadTarget(it.type, it.id) },
    )

/**
 * #raft-architecture:#67 (report-android §7.3): what the shared rule took from a live message and what it decided, for
 * an in-place check's cause: `;subtype=<system subtype or ->;counts_unread=;agent_only=;quiet=` (`1`, `0`, or `-` when
 * the message does not say) and `;counts=` (the verdict: `1`, `0`, or `-` when the rule could not judge it).
 */
@RaftCoreInternalApi fun activityLiveMessageRuleDetail(message: Message, provenance: MessageSystemProvenance?, verdict: ActivityUnreadVerdict?): String {
    val unread = message.toActivityUnreadMessage(provenance)
    fun flag(value: Boolean?): String = when (value) { true -> "1"; false -> "0"; null -> "-" }
    return ";subtype=${unread.systemSubtype ?: message.systemSubtype ?: "-"};counts_unread=${flag(unread.countsUnread)}" +
        ";agent_only=${flag(unread.agentOnly)};quiet=${flag(unread.quietForPeople)};counts=${flag(verdict?.counts)}"
}

/**
 * One quiet-line rule for every person's Activity row (step 2c, raft-design #1440; every row kind
 * since #proj-raft-ui:#319 / slock #17075+#17080 `quietLineLeavesRow`; full people predicate behind
 * `people_activity_rows_v0` since slock #17123): true when [message] does not move this person's
 * row of [rowKind] (place, time, preview, reply count, read/Done state). Null/blank [viewerId] (no
 * session): never quiet.
 */
@RaftCoreInternalApi fun quietLineLeavesRow(
    message: Message,
    provenance: MessageSystemProvenance?,
    viewerId: String?,
    rowKind: ActivityUnreadRowKind,
    fullRule: Boolean = false,
): Boolean {
    val cleanViewerId = viewerId?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return !peopleRowMessageMoves(message.toActivityUnreadMessage(provenance), cleanViewerId, rowKind, fullRule)
}

/**
 * #wg-mobile-sync:#619 (slock #20039, web `systemLineLeavesDoneThread`):
 * A system line does not bring back a thread or task conversation this person marked Done unless
 * it directly mentions them (an assignment does): the server keeps the conversation Done. Quiet
 * lines also leave a Done thread/task row alone.
 */
@RaftCoreInternalApi fun systemLineLeavesDoneThread(
    message: Message,
    provenance: MessageSystemProvenance?,
    viewerId: String?,
    rowKind: ActivityUnreadRowKind,
    fullRule: Boolean = false,
): Boolean {
    val cleanViewerId = viewerId?.trim()?.takeIf { it.isNotEmpty() }
    val mentioned =
        cleanViewerId != null &&
            message.mentions.any { it.type == "user" && it.id == cleanViewerId }
    if (message.messageType == MessageType.System && message.author.id.value == "system" && !mentioned) {
        return true
    }
    return quietLineLeavesRow(message, provenance, cleanViewerId, rowKind, fullRule)
}

/** Backwards-compatible alias for task rows. */
@RaftCoreInternalApi fun isQuietTaskLineForViewer(
    message: Message,
    provenance: MessageSystemProvenance?,
    viewerId: String?,
): Boolean = quietLineLeavesRow(message, provenance, viewerId, ActivityUnreadRowKind.Task)

/** The wire `senderType` a member kind stands for. */
@RaftCoreInternalApi fun MemberKind.activitySenderType(): String =
    when (this) {
        MemberKind.Human -> "user"
        MemberKind.Agent -> "agent"
        MemberKind.System -> "system"
        MemberKind.External -> "external"
    }

/** The rule's row kind for [row]. */
@RaftCoreInternalApi fun InboxItem.activityUnreadRowKind(): ActivityUnreadRowKind =
    when {
        kind == InboxItemKind.Thread && isTaskConversation -> ActivityUnreadRowKind.Task
        kind == InboxItemKind.Thread -> ActivityUnreadRowKind.Thread
        kind == InboxItemKind.DirectMessage -> ActivityUnreadRowKind.Dm
        else -> ActivityUnreadRowKind.Channel
    }

/**
 * The shared predicate's verdict for [message] on [row] (web `rowPositionVerdict`). The app's reader
 * is a person (`user`). [activityMuted]: the message is past the conversation's Activity mute (the
 * shell knows it; it counts only on channel and DM rows). [readOnArrival]: the conversation is open
 * on screen.
 */
@RaftCoreInternalApi fun activityRowLiveVerdict(
    row: InboxItem,
    message: Message,
    provenance: MessageSystemProvenance?,
    principalId: String,
    activityMuted: Boolean,
    readOnArrival: Boolean,
    peopleActivityRows: Boolean = false,
): ActivityUnreadVerdict {
    val rowKind = row.activityUnreadRowKind()
    val threadRow = rowKind == ActivityUnreadRowKind.Thread || rowKind == ActivityUnreadRowKind.Task
    return activityLiveUnread(
        message.toActivityUnreadMessage(provenance),
        ActivityUnreadViewer(type = "user", id = principalId),
        ActivityUnreadScope(
            rowKind = rowKind,
            threadFollowed = !row.isUnfollowedActivityThread,
            activityMuted = activityMuted && !threadRow,
            readOnArrival = readOnArrival,
        ),
        rules = ActivityUnreadRules(peopleActivityRows = peopleActivityRows),
    )
}

/** The re-read trigger for a reducer reason (web `REREAD_TRIGGER`). */
@RaftCoreInternalApi fun ActivityRowRereadReason?.rereadTrigger(): InboxRefreshTrigger =
    when (this) {
        ActivityRowRereadReason.AmbiguousSeq, null -> InboxRefreshTrigger.AmbiguousSeq
        ActivityRowRereadReason.Inversion -> InboxRefreshTrigger.RowInversion
        ActivityRowRereadReason.NullPosition -> InboxRefreshTrigger.RowNullPosition
        ActivityRowRereadReason.Unjudged -> InboxRefreshTrigger.RowUnjudged
        ActivityRowRereadReason.PartialRead -> InboxRefreshTrigger.RowPartialRead
        ActivityRowRereadReason.LiveMoved -> InboxRefreshTrigger.CatchUpRetry
    }

/** The row as the reducer leaves it: its unread and @, the first-unread / first-mention anchors with them. Web `unreadFields`. */
@RaftCoreInternalApi fun InboxItem.withActivityRowUnread(after: ActivityRowState, messageId: MessageId?): InboxItem =
    copy(
        unreadCount = after.unreadCount,
        hasMention = after.hasMention,
        firstUnreadMessageId =
            when {
                after.unreadCount == 0 -> null
                unreadCount == 0 -> messageId ?: firstUnreadMessageId
                else -> firstUnreadMessageId
            },
        firstMentionMessageId =
            when {
                !after.hasMention -> null
                hasMention -> firstMentionMessageId
                else -> messageId ?: firstMentionMessageId
            },
    )

/**
 * The read / Done frontiers move with the shown seq when they were at it (web `movedFrontiers` +
 * `skippedRereadFrontiers`): a Done or read of the patched row then covers the message it shows, and a
 * served row with a newer message is not mistaken for one the local read covered (#15049).
 */
@RaftCoreInternalApi fun InboxItem.withActivityFrontiersMovedTo(seq: String): InboxItem {
    val shown = latestActivitySeq
    if (readStateLatestActivitySeq != shown) return this
    if (doneFrontierSeqPresent && doneFrontierSeq != shown) return this
    return copy(
        readStateLatestActivitySeq = seq,
        doneFrontierSeq = if (doneFrontierSeqPresent) seq else doneFrontierSeq,
    )
}

/**
 * A row waiting for its re-read (web `PendingRow`): the first trigger it was asked for with and how
 * many asks it stands for; for an audit, the row as the patch left it ([audit]) and which follow-up
 * read it is, if one ([followup]). [serverId]: the server it was asked on (where a not-judged audit is reported).
 */
@RaftCoreInternalApi data class ActivityRowRereadPending(
    val trigger: InboxRefreshTriggerCount,
    val audit: InboxItem? = null,
    val followup: ActivityAuditFollowupOrigin? = null,
    val serverId: String? = null,
    /** Non-null for an insert ask (web `requestRowInsert`): answers that left the row out so far. */
    val insertRetries: Int? = null,
    /** Non-null for a live-moved row re-read (#raft-architecture:#66, web `leftOut`): row reads that left it out so far. */
    val leftOutRetries: Int? = null,
    /**
     * #raft-architecture:#81: asked because a sync `inbox_row` change named the row while the list was not fresh
     * enough to take it. Read even while the list is hidden (in the foreground).
     */
    val notFreshSync: Boolean = false,
    /**
     * #raft-architecture:#81 (case 4): asked because a read made elsewhere named this Joint row, which is never
     * cleared by seq (`joint_row_read_elsewhere_by_seq_rereads`): its answer is taken for the row, though the row is
     * not the position rule's.
     */
    val jointRemoteRead: ActivityJointRemoteReadAsk? = null,
    /**
     * #raft-architecture:#67: an audit of a message read on arrival, waiting for the page's read of the
     * conversation to be acked before its row read ([ActivityAuditReadAckWaitMaxMillis]).
     */
    val readWait: ActivityAuditReadWait? = null,
    /** #raft-architecture:#67: an audit of a message read on arrival read without seeing that read acked. */
    val readUnacked: Boolean = false,
    /** The audited live message's cause detail for the audit's checks (`;read_on_arrival=0|1;own=0|1`). */
    val cause: String = "",
    /** #raft-architecture:#67: a read-ack re-check's number (1 for the first); 0 for any other read. */
    val recheckAttempt: Int = 0,
)

/**
 * #raft-architecture:#67: the read an audit waits for: the page's read of stream [channelId] through [seq] (the
 * audited message), waited for since [sinceMillis]. [ackedAtMillis]: when it was first seen acked; the row is read
 * one row read delay later (the view lags the write).
 */
@RaftCoreInternalApi data class ActivityAuditReadWait(
    val channelId: String,
    val seq: Long,
    val sinceMillis: Long,
    val ackedAtMillis: Long? = null,
)

/** A follow-up audit waiting for its delay (web `followupTimers`). */
@RaftCoreInternalApi class ActivityAuditFollowup(
    val job: kotlinx.coroutines.Job,
    val row: InboxItem,
    val serverId: String?,
    val origin: ActivityAuditFollowupOrigin,
    var cause: String = "",
)
