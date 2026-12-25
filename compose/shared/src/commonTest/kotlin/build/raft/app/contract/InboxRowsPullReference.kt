package build.raft.app.contract

import build.raft.app.data.ActivityRowAnswer
import build.raft.app.data.ActivityRowEvent
import build.raft.app.data.ActivityRowRereadReason
import build.raft.app.data.ActivityRowState
import build.raft.app.data.ActivitySyncRowChange
import build.raft.app.data.activityRowDisplayPosition
import build.raft.app.data.activityRowFromAnswer
import build.raft.app.data.applySyncInboxRowChange
import build.raft.app.data.compareActivityRowSeq
import build.raft.app.data.reduceActivityRow
import kotlin.math.max
import kotlin.math.min
import kotlin.time.Instant

/*
 * A test-only REFERENCE port of slock's inbox_row.v2 session rule, for the `sync_inbox_pull` and
 * `sync_inbox_stream_only` contract cases (#raft-architecture:#67, #68; #proj-mobile:#724):
 *
 * - `reduceInboxRowsPull` and its helpers: slock `packages/shared/src/inboxRowsPull.ts`
 * - `checkInboxRow*`: slock `packages/shared/src/inboxRowCheck.ts`
 *
 * both at botiverse/slock f5303df74a241bc4c9ef18fdc4e2a2fcf4720848 (the activity-row SOURCE_SHA it was ported at).
 * Line for line, names kept (Kotlin case), so a slock change maps onto it. It reuses the app's own port of the per-row
 * position rule (ActivityRowPosition.kt = slock activityRowPosition.ts), whose `keep` returns the same instance as
 * slock's does, so slock's `===` identity checks are `===` here too.
 *
 * It is NOT the app's consumer: the App does not follow inbox_row.v2 or the stream-only rule yet (stage 3), so those
 * cases keep their `knownGaps: app`. It proves the loader reads the cases, and is the spec a stage-3 consumer in
 * SharedActivityStore has to match.
 *
 * Left out, because no case can reach it (a stage-3 consumer needs it, see the activity-row README, stream-only rule 2):
 * the 0-10 s spread of a reconnect's pull after a lost connection (it comes before the `trigger` step), the excluded
 * reads after Mark all read, and which held joint rows to ask for by id when the joint list leaves them out.
 *
 * Differences from the TypeScript that change nothing the cases see: `undefined` vs absent keys are nullable fields
 * (OwnActionBefore keeps "totals absent" as [InboxOwnActionBefore.hasTotals]); maps are insertion-ordered as JS
 * objects with non-numeric keys are (the case ids are letters); `Date.parse` is [inboxTimeMs] (NaN when unparsable).
 */

internal val InboxRowsBootstrapBackoffMs = listOf(0L, 5_000L, 15_000L, 60_000L)
internal const val InboxRowsDefaultRetryMs = 5_000L
internal const val InboxRowsListModeRecheckMs = 600_000L
internal const val InboxStreamOnlyFloorPullMs = 60_000L
internal const val InboxRowsHeldBoundMs = 30_000L
internal const val InboxFilteredViewRereadMs = 5_000L
internal val InboxStreamOnlyRepullMs = listOf(1_000L, 2_000L, 4_000L)
internal const val InboxTotalsAskGapMs = 5_000L
internal const val InboxTotalsAskRepeats = 6

/** slock `InboxPullRow`. [delivered]: stream-only, the row as the last answer left it while live messages sit on top. */
internal data class InboxPullRow(
    val id: String,
    val kind: ActivityRowExcludedKind? = null,
    val activityAt: String,
    val group: String? = null,
    val row: ActivityRowState,
    val delivered: InboxDelivered? = null,
)

internal data class InboxDelivered(val activityAt: String, val row: ActivityRowState)

/** slock `InboxPullServedRow`. */
internal data class InboxPullServedRow(
    val id: String,
    val kind: ActivityRowExcludedKind? = null,
    val activityAt: String,
    val group: String? = null,
    val row: ActivityRowAnswer,
)

/** slock `InboxPullChange`. */
internal sealed interface InboxPullChange {
    val id: String

    data class Upsert(val served: InboxPullServedRow) : InboxPullChange {
        override val id: String get() = served.id
    }

    data class Delete(override val id: String, val position: String?, val reason: ActivityRowDeleteReason) : InboxPullChange
}

/** slock `InboxPullAnswer` ([inboxReset]: its reason). */
internal data class InboxPullAnswer(
    val cursor: String,
    val logSeq: Long? = null,
    val inboxRows: ActivityRowInboxRowsServed? = null,
    val changes: List<InboxPullChange>,
    val inboxReset: String? = null,
    val retryAfterMs: Long? = null,
    val historyCutoff: String? = null,
    val inboxTotals: ActivityRowInboxTotals? = null,
    val totalsPending: ActivityRowTotalsPending? = null,
)

/** slock `InboxPullEvent`. */
internal sealed interface InboxPullEvent {
    data class Pull(val answer: InboxPullAnswer) : InboxPullEvent

    data class Snapshot(
        val syncCursor: String?,
        val retryAfterMs: Long? = null,
        val rows: List<InboxPullServedRow>,
        val totals: ActivityRowInboxTotals? = null,
        val hasMore: Boolean? = null,
    ) : InboxPullEvent

    data object SnapshotSent : InboxPullEvent

    data object SnapshotFailed : InboxPullEvent

    data class Page(val rows: List<InboxPullServedRow>, val hasMore: Boolean? = null) : InboxPullEvent

    data class Trigger(val trigger: ActivityRowPullTrigger) : InboxPullEvent

    data class Wait(val ms: Long) : InboxPullEvent

    data object PullSent : InboxPullEvent

    data object PullFailed : InboxPullEvent

    /** [counts]: slock's `counts === undefined ? true : counts` already applied (null: cannot be judged). */
    data class LiveUnread(
        val id: String,
        val seq: String? = null,
        val kind: ActivityRowExcludedKind? = null,
        val counts: Boolean? = true,
        val mentionsViewer: Boolean = false,
        val moves: Boolean = true,
        val at: String? = null,
    ) : InboxPullEvent

    data class KnownRead(val id: String, val seq: String) : InboxPullEvent

    data class ExcludedRow(val id: String, val row: InboxPullServedRow?) : InboxPullEvent

    data class LogPull(val cursor: String, val changes: List<ActivityRowLogChange>) : InboxPullEvent

    data class OwnAction(val action: ActivityRowOwnAction, val id: String? = null) : InboxPullEvent

    data class OwnActionAccepted(val action: ActivityRowOwnAction, val id: String? = null) : InboxPullEvent

    data class OwnActionFailed(val action: ActivityRowOwnAction, val id: String? = null) : InboxPullEvent

    data class FilteredList(val ids: List<String>) : InboxPullEvent

    data object LeaveFilteredView : InboxPullEvent
}

/** slock `InboxPullNext`: [request] `pull`, `snapshot` or `none`. */
internal data class InboxPullNext(val request: String, val afterMs: Long, val since: String? = null, val totalsFrom: String? = null)

/** slock `InboxTotalsAsk`. */
internal data class InboxTotalsAsk(
    val due: Boolean,
    val asked: String?,
    val sent: Boolean,
    val repeatAtMs: Long,
    val repeats: Int,
    val startedAtMs: Long?,
    val acting: List<String>,
)

/**
 * Stream-only (§6.2): Mark all read, until the totals counted after it are here. Meanwhile no other
 * `inboxTotals` are taken: they may be from before the write.
 */
internal data class InboxReadAllTotals(
    val writes: Int,
    val saved: Boolean,
    val asked: Boolean,
    val passed: Boolean,
)

/** slock `OwnActionBefore`; [hasTotals] false = its `totals` absent (totals that arrived since are newer). */
internal data class InboxOwnActionBefore(val rows: Map<String, InboxPullRow?>, val hasTotals: Boolean, val totals: ActivityRowInboxTotals?)

/** slock `InboxRowLocal`. */
internal enum class InboxRowLocal { Moved, Partly, Read }

internal data class InboxFilteredView(val ids: List<String>, val readAtMs: Long, val rereadAtMs: Long?)

internal data class InboxPullExpected(val seq: String, val tries: Int, val nudges: Int)

/** slock `InboxRowCheck`. */
internal data class InboxRowCheck(
    val id: String,
    val result: String,
    val outcome: String,
    val answerBehind: Boolean,
    val merged: ActivityRowInPlaceMerged? = null,
    val afterUpToAnswer: Boolean,
    val reported: String,
)

/** slock `InboxPullState` ([mode] `sync` or `list`). */
internal data class InboxPullState(
    val mode: String,
    val cursor: String?,
    val logCursor: String?,
    val rowLaneSeq: Long?,
    val removed: Map<String, Long>,
    val removedAtRequest: List<String>?,
    val local: Map<String, InboxRowLocal>,
    val takenBack: Map<String, List<String>>,
    val rows: Map<String, InboxPullRow>,
    val excludes: List<ActivityRowExcludedKind>,
    val backoffStep: Int?,
    val totals: ActivityRowInboxTotals?,
    val streamOnly: Boolean,
    val awaitingSyncCursor: Boolean,
    val loadedThrough: String?,
    val received: List<String>,
    val ownActions: Map<String, InboxOwnActionBefore>,
    val nowMs: Long,
    val filteredView: InboxFilteredView?,
    val expected: Map<String, InboxPullExpected>,
    val totalsAsk: InboxTotalsAsk,
    /** null: no Mark all read is waiting for its totals. */
    val readAll: InboxReadAllTotals?,
    /** Pulls have had no answer since the last one answered `ok` (slock `InboxPullBackoff`). null: none failed. */
    val pullBackoff: InboxPullBackoff?,
    /** Stream-only (§6.1), on [nowMs]: a held answer said not to pull before this. null: none since the last `ok` answer. */
    val heldUntilMs: Long?,
)

/**
 * slock `InboxPullBackoff` (§6.5 (3), (4)): pulls without an answer since an `ok` one ([failures]), when the next may go
 * out ([retryAtMs]), and the first without an answer since an `ok` or `held` one ([silentSinceMs], null: held since).
 */
internal data class InboxPullBackoff(val failures: Int, val retryAtMs: Long, val silentSinceMs: Long?)

/**
 * slock `InboxExcludedReads`: the reads of the rows a pull excludes. [joint]: the viewer's joint rows alone
 * (`?scope=joint`); [ids]: joint rows by id; [objects]: the object rows alone (`?scope=artifacts`). Never the first window.
 */
internal data class InboxExcludedReads(val joint: Boolean, val ids: List<String>, val objects: Boolean)

internal val InboxNoExcludedReads = InboxExcludedReads(joint = false, ids = emptyList(), objects = false)

/** slock `INBOX_EXCLUDED_READS_AFTER_A_GAP`: events were missed, so both kinds are read, whatever is held. */
internal val InboxExcludedReadsAfterAGap = InboxExcludedReads(joint = true, ids = emptyList(), objects = true)

/** slock `InboxPullResult`. [excludedReads] (stream-only, a reconnect): beside the pull; null: none. */
internal data class InboxPullResult(
    val state: InboxPullState,
    val next: InboxPullNext,
    val checks: List<InboxRowCheck>? = null,
    val excludedReads: InboxExcludedReads? = null,
)

/** slock `initialInboxPullState`. */
internal fun initialInboxPullState(
    cursor: String? = null,
    rows: List<InboxPullRow> = emptyList(),
    totals: ActivityRowInboxTotals? = null,
    streamOnly: Boolean? = null,
    loadedThrough: String? = null,
    received: List<String>? = null,
    logCursor: String? = null,
): InboxPullState =
    InboxPullState(
        mode = "sync", cursor = cursor, rows = rows.associateBy { it.id }, excludes = emptyList(), backoffStep = null, totals = totals,
        streamOnly = streamOnly ?: false, awaitingSyncCursor = false, loadedThrough = loadedThrough, received = received ?: emptyList(),
        ownActions = emptyMap(), nowMs = 0, filteredView = null, expected = emptyMap(),
        logCursor = logCursor, rowLaneSeq = null, removed = emptyMap(), removedAtRequest = null, local = emptyMap(), takenBack = emptyMap(),
        totalsAsk = noTotalsAsk(null), readAll = null, pullBackoff = null, heldUntilMs = null,
    )

private fun InboxTotalsAsk.notAsked() = copy(asked = null, sent = false, repeatAtMs = 0, repeats = 0)

private fun noTotalsAsk(startedAtMs: Long?) = InboxTotalsAsk(due = false, asked = null, sent = false, repeatAtMs = 0, repeats = 0, startedAtMs = startedAtMs, acting = emptyList())

private fun totalsAskDueMs(state: InboxPullState): Long {
    val ask = state.totalsAsk
    if (ask.asked != null) return max(0L, ask.repeatAtMs - state.nowMs)
    return if (ask.startedAtMs == null) 0L else max(0L, ask.startedAtMs + InboxTotalsAskGapMs - state.nowMs)
}

/** slock `inboxPullTotalsFrom`. */
internal fun inboxPullTotalsFrom(state: InboxPullState): String? {
    if (!inboxStreamOnly(state)) return null
    val ask = state.totalsAsk
    return if ((ask.asked != null || ask.due) && totalsAskDueMs(state) == 0L) ask.asked ?: "now" else null
}

/** slock `inboxStreamOnly`. */
internal fun inboxStreamOnly(state: InboxPullState): Boolean = state.mode == "sync" && state.streamOnly

/** slock `inboxPullCaughtUp`. */
internal fun inboxPullCaughtUp(state: InboxPullState): Boolean = state.cursor != null && !state.awaitingSyncCursor

/** slock `inboxPullRowShown`. */
internal fun inboxPullRowShown(state: InboxPullState, row: InboxPullRow): Boolean {
    val through = state.loadedThrough
    if (!inboxStreamOnly(state) || through == null) return true
    return !(inboxTimeMs(row.activityAt) < inboxTimeMs(through))
}

/** JavaScript `Date.parse` for the cases' ISO 8601 UTC times: epoch ms, NaN when unparsable (every comparison false). */
internal fun inboxTimeMs(time: String): Double = runCatching { Instant.parse(time).toEpochMilliseconds().toDouble() }.getOrDefault(Double.NaN)

/** slock `reduceInboxRowsPull`. */
internal fun reduceInboxRowsPullReference(state: InboxPullState, event: InboxPullEvent): InboxPullResult {
    val result = afterPullWait(event, reduceEvent(state, event))
    val next = withTotalsAsk(state, event, result)
    return if (next == result.next) result else result.copy(next = next)
}

/** How long until a pull may go out: a held answer's `retryAfterMs`, or while pulls fail their step. 0: now. */
private fun pullWaitMs(state: InboxPullState): Long =
    maxOf(0L, (state.pullBackoff?.retryAtMs ?: state.nowMs) - state.nowMs, (state.heldUntilMs ?: state.nowMs) - state.nowMs)

/** The step the next pull waits after `failures` in a row: 5 s, 15 s, 60 s, capped. */
private fun pullBackoffStepMs(failures: Int): Long = InboxRowsBootstrapBackoffMs[min(failures, InboxRowsBootstrapBackoffMs.size - 1)]

private fun InboxPullEvent.isReconnectOrForeground() = this is InboxPullEvent.Trigger && trigger != ActivityRowPullTrigger.Socket

/**
 * Stream-only, after a held answer (§6.1) or while pulls fail (§6.5 (3)): nothing here asks for a pull sooner than that
 * wait, but a reconnect or the foreground, once.
 */
private fun afterPullWait(event: InboxPullEvent, result: InboxPullResult): InboxPullResult {
    val next = result.next
    if (next.request != "pull" || event is InboxPullEvent.Pull || event.isReconnectOrForeground() || !inboxStreamOnly(result.state)) return result
    val waitMs = pullWaitMs(result.state)
    return if (next.afterMs >= waitMs) result else result.copy(next = next.copy(afterMs = waitMs))
}

private fun withTotalsAsk(before: InboxPullState, event: InboxPullEvent, result: InboxPullResult): InboxPullNext {
    val state = result.state
    val next = result.next
    val ask = state.totalsAsk
    if (!inboxStreamOnly(state) || next.request == "snapshot" || (ask.asked == null && !ask.due)) return next
    // While a pull has to wait, with that one; a reconnect or the foreground does not wait for it (afterPullWait).
    val dueMs = max(totalsAskDueMs(state), if (event.isReconnectOrForeground()) 0L else pullWaitMs(state))
    val totalsFrom = ask.asked ?: "now"
    // An event in between: only a change that starts an ask has a pull of its own.
    if (next.request == "none") return if (ask.asked != null || before.totalsAsk.due) next else InboxPullNext("pull", dueMs, totalsFrom = totalsFrom)
    val told = ask.sent || event is InboxPullEvent.PullFailed || (event is InboxPullEvent.Pull && event.answer.retryAfterMs != null)
    val afterMs = if (told) next.afterMs else min(next.afterMs, dueMs)
    return next.copy(afterMs = afterMs, totalsFrom = if (afterMs >= dueMs) totalsFrom else next.totalsFrom)
}

private fun answeredAsk(ask: InboxTotalsAsk, nowMs: Long, pending: ActivityRowTotalsPending?): InboxTotalsAsk {
    if (!ask.sent) return ask
    if (pending == null || ask.repeats >= InboxTotalsAskRepeats) return ask.notAsked()
    return ask.copy(asked = pending.from, sent = false, repeatAtMs = nowMs + pending.retryAfterMs)
}

/** Mark all read's wait after an answer, or a failed pull, that left the ask as [ask]: over once the ask made after it is. */
private fun readAllAfter(state: InboxPullState, ask: InboxTotalsAsk): InboxReadAllTotals? =
    if (state.readAll?.asked == true && state.totalsAsk.sent && ask.asked == null) null else state.readAll

private fun reduceEvent(state: InboxPullState, event: InboxPullEvent): InboxPullResult =
    when (event) {
        is InboxPullEvent.Pull -> applyPull(state, event.answer)
        is InboxPullEvent.Snapshot -> applySnapshot(state, event)
        InboxPullEvent.SnapshotFailed -> {
            val step = nextBackoffStep(state)
            InboxPullResult(state.copy(backoffStep = step, removedAtRequest = null), snapshotNext(state, InboxRowsBootstrapBackoffMs[step]))
        }
        InboxPullEvent.SnapshotSent -> InboxPullResult(state.copy(removedAtRequest = state.removed.keys.toList()), none())
        is InboxPullEvent.Page -> InboxPullResult(applyPage(state, event), none())
        is InboxPullEvent.Trigger -> applyTrigger(state, event.trigger)
        is InboxPullEvent.Wait -> InboxPullResult(state.copy(nowMs = state.nowMs + event.ms), none())
        InboxPullEvent.PullSent -> {
            val totalsFrom = inboxPullTotalsFrom(state)
            val ask = state.totalsAsk
            if (totalsFrom == null) {
                InboxPullResult(if (ask.sent) state.copy(totalsAsk = ask.copy(sent = false)) else state, none())
            } else {
                // `now` covers every change until it goes out, also one sent again. Only the first is a start.
                val sentAsk =
                    ask.copy(
                        due = ask.due && totalsFrom != "now", asked = totalsFrom, sent = true,
                        repeats = if (totalsFrom == "now") 0 else ask.repeats + 1,
                        startedAtMs = if (ask.asked == null) state.nowMs else ask.startedAtMs,
                    )
                val readAll =
                    if (state.readAll != null && totalsFrom == "now" && state.readAll.writes == 0) {
                        state.readAll.copy(asked = true)
                    } else {
                        state.readAll
                    }
                InboxPullResult(state.copy(totalsAsk = sentAsk, readAll = readAll), none())
            }
        }
        InboxPullEvent.PullFailed -> {
            // The ask it carried is sent again as it was; not past its last repeat.
            var failed = state
            val ask = failed.totalsAsk
            if (ask.sent) {
                val nextAsk = if (ask.repeats >= InboxTotalsAskRepeats) ask.notAsked() else ask.copy(sent = false)
                failed = failed.copy(totalsAsk = nextAsk, readAll = readAllAfter(failed, nextAsk))
            }
            // §6.0, §6.2c (d): no answer at all (a held one counts) for the held bound, from the first failed pull on, is
            // rows_unavailable: keep showing the rows and bootstrap with the §2 backoff.
            if (!inboxStreamOnly(failed)) {
                InboxPullResult(failed, InboxPullNext("pull", InboxRowsDefaultRetryMs))
            } else {
                val failures = (failed.pullBackoff?.failures ?: 0) + 1
                val stepMs = pullBackoffStepMs(failures)
                val silentSinceMs = failed.pullBackoff?.silentSinceMs ?: failed.nowMs
                val silentMs = failed.nowMs - silentSinceMs
                if (silentMs >= InboxRowsHeldBoundMs) {
                    // First windows already backing off (failing, or with a null cursor) keep their step.
                    val step = failed.backoffStep ?: 0
                    InboxPullResult(
                        failed.copy(backoffStep = step, pullBackoff = InboxPullBackoff(failures, failed.nowMs + stepMs, silentSinceMs)),
                        snapshotNext(failed, InboxRowsBootstrapBackoffMs[step]),
                    )
                } else {
                    // Inside the bound the next step (5 s, 15 s, 60 s), but never past the bound: that pull's failure bootstraps.
                    // A held answer's time still running (this pull was a reconnect's or the foreground's) holds too.
                    val afterMs = max(min(stepMs, InboxRowsHeldBoundMs - silentMs), (failed.heldUntilMs ?: failed.nowMs) - failed.nowMs)
                    InboxPullResult(failed.copy(pullBackoff = InboxPullBackoff(failures, failed.nowMs + afterMs, silentSinceMs)), InboxPullNext("pull", afterMs))
                }
            }
        }
        is InboxPullEvent.LiveUnread -> applyLiveMessage(state, event)
        is InboxPullEvent.KnownRead -> applyKnownRead(state, event.id, event.seq)
        is InboxPullEvent.ExcludedRow -> InboxPullResult(applyExcludedRow(state, event.id, event.row), none())
        is InboxPullEvent.LogPull -> applyLogPull(state, event)
        is InboxPullEvent.OwnAction -> InboxPullResult(applyOwnAction(state, event.action, event.id), none())
        is InboxPullEvent.OwnActionAccepted -> {
            if (event.action == ActivityRowOwnAction.MarkAllRead) {
                InboxPullResult(if (inboxStreamOnly(state)) readAllSettled(state, accepted = true) else state, none())
            } else {
                val ask = state.totalsAsk
                if (event.id == null || event.id !in ask.acting) {
                    InboxPullResult(state, none())
                } else {
                    InboxPullResult(state.copy(totalsAsk = ask.copy(due = true, acting = ask.acting.filter { it != event.id })), none())
                }
            }
        }
        is InboxPullEvent.OwnActionFailed -> {
            val key = ownActionKey(event.action, event.id)
            val before = state.ownActions[key]
            val current =
                if (event.action == ActivityRowOwnAction.MarkAllRead) {
                    readAllSettled(state, accepted = false)
                } else {
                    state
                }
            if (before == null) {
                InboxPullResult(current, none())
            } else {
                val ownActions = current.ownActions - key
                val rows = current.rows.toMutableMap()
                for ((id, row) in before.rows) {
                    if (row != null) rows[id] = row else rows.remove(id)
                }
                // What a rolled back row still shows of the client's own: the live messages on it.
                val local = current.local.toMutableMap()
                for (id in before.rows.keys) {
                    if (rows[id]?.delivered != null) local.getOrPut(id) { InboxRowLocal.Moved } else local.remove(id)
                }
                val totalsAsk = current.totalsAsk.copy(acting = current.totalsAsk.acting.filter { it != event.id })
                InboxPullResult(
                    current.copy(
                        rows = rows, local = local, totals = if (before.hasTotals) before.totals else current.totals,
                        ownActions = ownActions, totalsAsk = totalsAsk,
                    ),
                    none(),
                )
            }
        }
        is InboxPullEvent.FilteredList ->
            InboxPullResult(state.copy(filteredView = InboxFilteredView(event.ids.toList(), readAtMs = state.nowMs, rereadAtMs = null)), none())
        // The All list kept following the stream: returning to it reads nothing.
        InboxPullEvent.LeaveFilteredView -> InboxPullResult(state.copy(filteredView = null), none())
    }

private fun applyPull(state: InboxPullState, answer: InboxPullAnswer): InboxPullResult {
    val served = answer.inboxRows?.state
    val wasStreamOnly = inboxStreamOnly(state)
    val streamOnly = answer.inboxRows?.streamOnly == true
    if (served == ActivityRowInboxRowsState.Off) {
        val listed =
            state.copy(
                mode = "list", cursor = answer.cursor, excludes = emptyList(), streamOnly = streamOnly, awaitingSyncCursor = false,
                filteredView = null, totalsAsk = noTotalsAsk(state.totalsAsk.startedAtMs), readAll = null,
            )
        // Stream-only and the rows turned off: back to list mode at once, with one first-window read (a bootstrap).
        if (wasStreamOnly) return InboxPullResult(listed, snapshotNext(listed, 0))
        return InboxPullResult(listed, InboxPullNext("pull", InboxRowsListModeRecheckMs))
    }
    // Held: nothing was read. Keep the cursor the client held; ask again, read no list. Stream-only turned off: list mode.
    if (served == ActivityRowInboxRowsState.Held) {
        val afterMs = answer.retryAfterMs ?: InboxRowsDefaultRetryMs
        val totalsAsk = answeredAsk(state.totalsAsk, state.nowMs, answer.totalsPending)
        val held =
            state.copy(
                streamOnly = streamOnly, totalsAsk = totalsAsk, readAll = readAllAfter(state, totalsAsk),
                // The server answers, and says when to pull; the next failure still takes the next step.
                pullBackoff = state.pullBackoff?.copy(retryAtMs = state.nowMs, silentSinceMs = null),
                heldUntilMs = state.nowMs + afterMs,
            )
        if (wasStreamOnly && !streamOnly) {
            return InboxPullResult(
                held.copy(awaitingSyncCursor = false, filteredView = null, totalsAsk = noTotalsAsk(state.totalsAsk.startedAtMs), readAll = null),
                snapshotNext(held, 0),
            )
        }
        return InboxPullResult(held, InboxPullNext("pull", afterMs))
    }

    // Stream-only: no row comes back for a conversation the log lane said is lost until the row lane has got as far as
    // that change; from there on the answer decides.
    val rowLaneSeq = highest(state.rowLaneSeq, answer.logSeq)
    fun waits(id: String): Boolean {
        val at = state.removed[id] ?: return false
        return rowLaneSeq == null || rowLaneSeq < at
    }
    val changes = answer.changes.filter { it is InboxPullChange.Delete || !waits(it.id) }
    val removed = state.removed.filterKeys { waits(it) }
    val applied = applyChanges(state, changes, removed)
    var rows = applied.rows
    val excludes = answer.inboxRows?.excludes ?: emptyList()
    if (!answer.historyCutoff.isNullOrEmpty()) rows = dropOlderThan(rows, answer.historyCutoff)
    val ids = changes.map { it.id }
    val totalsAsk = answeredAsk(state.totalsAsk, state.nowMs, answer.totalsPending)
    val readAll = readAllAfter(state, totalsAsk)
    // Totals as they came (newer than the cursor is fine); none, or while Mark all read waits for its own: keep the
    // client's. What was taken also replaces what a pending own action would roll back: the rows the stream brought,
    // and the totals.
    val totals = if (readAll == null) answer.inboxTotals else null
    val read =
        state.copy(
            cursor = answer.cursor, rows = rows, excludes = excludes, totals = totals ?: state.totals, streamOnly = streamOnly,
            received = if (wasStreamOnly) withIds(state.received, ids) else state.received,
            ownActions = supersedeOwnActions(state.ownActions, ids, totals != null),
            filteredView = if (wasStreamOnly) followFilteredView(state, changes) else state.filteredView,
            rowLaneSeq = rowLaneSeq, removed = removed, local = applied.local, takenBack = applied.takenBack,
            totalsAsk = totalsAsk, readAll = readAll,
            // Pulls are answered again: the next failure starts at the first step.
            pullBackoff = null, heldUntilMs = null,
        )

    // Back from list mode (the flag turned on): the rows came from list reads, so take a snapshot.
    if (state.mode == "list" && served == ActivityRowInboxRowsState.Ok) return InboxPullResult(read.copy(mode = "sync"), snapshotNext(read, 0))
    // Stream-only turned off: back to list mode at once with one first-window read; turned on: take a snapshot, then follow.
    if (wasStreamOnly != inboxStreamOnly(read)) {
        val switched =
            if (inboxStreamOnly(read)) {
                read
            } else {
                read.copy(
                    awaitingSyncCursor = false, filteredView = null, expected = emptyMap(), removed = emptyMap(), local = emptyMap(),
                    takenBack = emptyMap(), totalsAsk = noTotalsAsk(state.totalsAsk.startedAtMs), readAll = null,
                )
            }
        return InboxPullResult(switched, snapshotNext(switched, 0))
    }
    // §6.5 (15). A reset bootstraps, reading the rows and totals afresh: what the client expected starts over.
    val followed =
        if (answer.inboxReset != null) {
            Followed(read.copy(expected = emptyMap()), null, emptyList())
        } else {
            followExpected(read, answer, tookTotals = totals != null)
        }
    val next =
        if (totals == null && answer.inboxTotals != null) {
            passTotals(followed.state, answer.inboxTotals)
        } else {
            followed.state
        }
    val said = applied.checks + followed.takenBack
    fun withChecks(result: InboxPullResult) = if (said.isNotEmpty()) result.copy(checks = said) else result
    if (answer.inboxReset != null) {
        // Keep showing the rows held; bootstrap. rows_unavailable starts the backoff (at once, or after retryAfterMs if longer).
        if (answer.inboxReset == "rows_unavailable") {
            return withChecks(
                InboxPullResult(next.copy(backoffStep = 0), snapshotNext(next, max(InboxRowsBootstrapBackoffMs[0], answer.retryAfterMs ?: 0L)))
            )
        }
        return withChecks(InboxPullResult(next, snapshotNext(next, answer.retryAfterMs ?: 0L)))
    }
    if (answer.retryAfterMs != null) return withChecks(InboxPullResult(next, InboxPullNext("pull", answer.retryAfterMs)))
    // Stream-only: the position rule asks to re-read a row (it saw messages out of order): the stream sends it again.
    if (applied.reread && inboxStreamOnly(next)) return withChecks(InboxPullResult(next, pullNow()))
    // Stream-only (§6.5 (15)): the answer does not reflect a socket message yet: pull again on the repull steps.
    if (followed.repullMs != null) return withChecks(InboxPullResult(next, InboxPullNext("pull", followed.repullMs)))
    // Stream-only: pull again at least every INBOX_STREAM_ONLY_FLOOR_PULL_MS without a socket event.
    if (inboxStreamOnly(next)) return withChecks(InboxPullResult(next, InboxPullNext("pull", InboxStreamOnlyFloorPullMs)))
    return withChecks(InboxPullResult(next, none()))
}

private class AppliedChanges(
    val rows: Map<String, InboxPullRow>,
    val local: Map<String, InboxRowLocal>,
    val takenBack: Map<String, List<String>>,
    val checks: List<InboxRowCheck>,
    val reread: Boolean,
)

/** The answer's changes on the rows, and what each says of a row the client had shown something on by itself. */
private fun applyChanges(state: InboxPullState, changes: List<InboxPullChange>, stillRemoved: Map<String, Long>): AppliedChanges {
    var rows: Map<String, InboxPullRow> = state.rows
    val local = state.local.toMutableMap()
    val takenBack = state.takenBack.toMutableMap()
    val checks = mutableListOf<InboxRowCheck>()
    var reread = false
    for (change in changes) {
        val id = change.id
        val shown = rows[id]
        val applied = applyChange(rows, change)
        rows = applied.rows
        reread = reread || applied.reread
        // Taken out here for a conversation lost, and the row lane has now got that far.
        if (state.removed[id] != null && stillRemoved[id] == null) {
            checks += checkInboxRowListed(id, if (change is InboxPullChange.Delete) "match" else "returned")
            continue
        }
        // A message taken back, and the row lane now has it (or one past it): was it taken back too early?
        val taken = takenBack[id]
        if (taken != null) {
            val late = if (change is InboxPullChange.Upsert) checkInboxRowTakenBackThenServed(id, taken, change.served.row.position) else null
            if (late != null) checks += late
            if (late != null || change is InboxPullChange.Delete) takenBack.remove(id)
        }
        val mine = local[id]
        if (mine == null || shown == null) continue
        if (change is InboxPullChange.Upsert) {
            val judged = checkInboxRowAnswer(id, mine, shown.row, change.served.row, rows.getValue(id).row)
            judged.check?.let { checks += it }
            if (judged.local != null) local[id] = judged.local else local.remove(id)
        } else if (rows[id] == null) {
            // `done` and `left` say why: a newer action. `not_listed` took out a row a live message had raised here.
            if ((change as InboxPullChange.Delete).reason == ActivityRowDeleteReason.NotListed && shown.delivered != null) {
                checks += checkInboxRowListed(id, "absent")
            }
            local.remove(id)
        }
    }
    return AppliedChanges(rows, local, takenBack, checks, reread)
}

/** The live messages shown as unread on a held row that no answer has counted yet. */
private fun liveNudges(row: InboxPullRow?): Int = row?.row?.applied?.count { it.counts } ?: 0

/** Moves the shown unread count, and what a pending own action would roll it back to, by what is not the action's. */
private fun nudgeTotals(state: InboxPullState, by: Int): InboxPullState {
    if (by == 0) return state
    fun nudge(totals: ActivityRowInboxTotals) = totals.copy(totalUnreadCount = max(0, totals.totalUnreadCount + by))
    return state.copy(
        totals = state.totals?.let(::nudge),
        ownActions = state.ownActions.mapValues { (_, before) -> if (before.totals != null) before.copy(totals = nudge(before.totals)) else before },
    )
}

private class LiveOnRow(val row: InboxPullRow, val reread: Boolean, val reason: ActivityRowRereadReason? = null)

/** The position rule's `live` on a held row; its activity time follows when the message moves it. */
private fun liveOnRow(held: InboxPullRow, event: InboxPullEvent.LiveUnread, seq: String): LiveOnRow {
    val result = reduceActivityRow(held.row, ActivityRowEvent.Live(seq, event.counts, event.mentionsViewer, event.moves))
    val row = result.row
    if (row === held.row) return LiveOnRow(held, result.reread, result.rereadReason)
    val moved = activityRowDisplayPosition(row) != activityRowDisplayPosition(held.row)
    return LiveOnRow(
        reread = result.reread,
        row =
            held.copy(
                row = row,
                activityAt = if (moved && event.at != null) later(held.activityAt, event.at) else held.activityAt,
                delivered = held.delivered ?: InboxDelivered(held.activityAt, held.row),
            ),
    )
}

/** A live message (§6.5 (5), (15)). */
private fun applyLiveMessage(state: InboxPullState, event: InboxPullEvent.LiveUnread): InboxPullResult {
    val held = state.rows[event.id]
    val covered = inboxStreamOnly(state) && event.kind == null && held?.kind == null
    // Of a conversation the viewer lost: nothing until the row lane has passed that change.
    if (covered && state.removed[event.id] != null) return InboxPullResult(state, none())
    val counts = event.counts
    val seq = event.seq
    if (!covered || seq == null || held == null) {
        val nudge = if (counts == true) 1 else 0
        val nudged = nudgeTotals(state, nudge)
        if (inboxStreamOnly(state) && nudge > 0 && (event.kind ?: held?.kind) == ActivityRowExcludedKind.Joint) {
            return InboxPullResult(askTotals(nudged), none())
        }
        val next = if (covered && seq != null && event.moves) expectLive(nudged, event.id, seq, if (state.totals != null) nudge else 0) else nudged
        return InboxPullResult(next, none())
    }
    val live = liveOnRow(held, event, seq)
    if (live.reread) {
        // Nothing shown for it. At or below what the answer counted: the row lane sends the row again if it was late.
        // A row without a position, or a message that cannot be judged: it waits as a row not held does.
        if (live.reason == ActivityRowRereadReason.AmbiguousSeq) return InboxPullResult(state, pullNow())
        val nudge = if (counts == true) 1 else 0
        return InboxPullResult(expectLive(nudgeTotals(state, nudge), event.id, seq, if (state.totals != null) nudge else 0), pullNow())
    }
    // A repeat, or a message that is not this row's activity (past a mute).
    if (live.row === held) return InboxPullResult(state, none())
    val nudged = nudgeTotals(state, liveNudges(live.row) - liveNudges(held))
    val applied =
        nudged.copy(
            rows = state.rows + (event.id to live.row),
            local = state.local + (event.id to (state.local[event.id] ?: InboxRowLocal.Moved)),
            // What a pending own action on the row goes back to has the message too.
            ownActions =
                nudged.ownActions.mapValues { (_, before) ->
                    val was = before.rows[event.id]
                    if (was != null) before.copy(rows = before.rows + (event.id to liveOnRow(was, event, seq).row)) else before
                },
        )
    return InboxPullResult(if (!event.moves) applied else expectLive(applied, event.id, seq, 0), none())
}

/** §6.5 (15): the conversation's highest socket message seq not reflected yet (a higher one starts the tries over). */
private fun expectLive(state: InboxPullState, id: String, seq: String, nudge: Int): InboxPullState {
    val held = state.expected[id]
    val highestSeq = if (held != null && reached(held.seq, seq)) held.seq else seq
    val tries = if (held != null && highestSeq == held.seq) held.tries else 0
    return state.copy(expected = state.expected + (id to InboxPullExpected(highestSeq, tries, (held?.nudges ?: 0) + nudge)))
}

private class Followed(val state: InboxPullState, val repullMs: Long?, val takenBack: List<InboxRowCheck>)

/** §6.5 (15), on a stream-only `ok` answer: which expected seqs it reflects, the repulls, the take-back. */
private fun followExpected(next: InboxPullState, answer: InboxPullAnswer, tookTotals: Boolean): Followed {
    if (!inboxStreamOnly(next)) return Followed(next, null, emptyList())
    val expected = LinkedHashMap<String, InboxPullExpected>()
    val rows = next.rows.toMutableMap()
    val local = next.local.toMutableMap()
    val takenBack = mutableListOf<InboxRowCheck>()
    val takenSeqs = next.takenBack.toMutableMap()
    val waits = next.awaitingSyncCursor || answer.retryAfterMs != null
    var repullMs: Long? = null
    var withdrawn = 0
    for ((id, held) in next.expected) {
        val row = rows[id]
        val carried =
            answer.changes.any { change ->
                change.id == id && (if (change is InboxPullChange.Upsert) reached(change.served.row.position, held.seq) else row == null)
            }
        if (carried || reached(row?.row?.position, held.seq)) continue
        val step = InboxStreamOnlyRepullMs.getOrNull(held.tries)
        if (waits) {
            expected[id] = held
        } else if (step != null) {
            expected[id] = held.copy(tries = held.tries + 1)
            repullMs = if (repullMs == null) step else min(repullMs, step)
        } else {
            withdrawn += held.nudges + liveNudges(row)
            // What was shown for it: on the row, or (a row not held) in the badge only.
            val delivered = row?.delivered
            if (row != null && delivered != null) takenSeqs[id] = row.row.applied.map { it.seq } else if (held.nudges > 0) takenSeqs[id] = listOf(held.seq)
            if (row == null || delivered == null) continue
            val left = withoutLive(row, delivered)
            rows[id] = left
            takenBack += checkInboxRowTakenBack(id, local[id] ?: InboxRowLocal.Moved, row.row, left.row)
            local.remove(id)
        }
    }
    val followed = next.copy(expected = expected, rows = rows, local = local, takenBack = takenSeqs)
    // Totals the answer brought never had the nudges: put back the ones still waiting. Kept ones lose those taken back.
    return Followed(nudgeTotals(followed, if (tookTotals) waitingNudges(followed) else -withdrawn), repullMs, takenBack)
}

/** The live messages in the badge that no answer has yet. */
private fun waitingNudges(state: InboxPullState): Int =
    state.expected.values.sumOf { it.nudges } + state.rows.values.sumOf { liveNudges(it) }

/**
 * Totals that came while Mark all read waits for its own (`readAll`): not shown. Until one is accepted they are what a
 * failure goes back to, with the live messages they do not have.
 */
private fun passTotals(state: InboxPullState, totals: ActivityRowInboxTotals): InboxPullState {
    val readAll = state.readAll ?: return state
    val key = ownActionKey(ActivityRowOwnAction.MarkAllRead, null)
    val before = state.ownActions[key]
    val nextOwnActions =
        if (before != null && !readAll.saved) {
            state.ownActions +
                (
                    key to
                        before.copy(
                            hasTotals = true,
                            totals = totals.copy(totalUnreadCount = totals.totalUnreadCount + waitingNudges(state)),
                        )
                    )
        } else {
            state.ownActions
        }
    return state.copy(readAll = readAll.copy(passed = true), ownActions = nextOwnActions)
}

/**
 * One Mark all read was accepted, or failed. Once none is out and one was accepted, its totals are asked for; if all
 * failed, `inboxTotals` are taken again, and asked for if any were not taken meanwhile. A bootstrap in between ended
 * the wait: an accepted one still asks.
 */
private fun readAllSettled(state: InboxPullState, accepted: Boolean): InboxPullState {
    val readAll = state.readAll ?: return if (accepted) askTotals(state) else state
    val left = readAll.copy(writes = max(0, readAll.writes - 1), saved = readAll.saved || accepted)
    if (left.writes > 0) return state.copy(readAll = left)
    if (left.saved) return askTotals(state.copy(readAll = left))
    return if (readAll.passed) askTotals(state.copy(readAll = null)) else state.copy(readAll = null)
}

/** The row as its last answer left it, with the reads known since. */
private fun withoutLive(held: InboxPullRow, delivered: InboxDelivered): InboxPullRow {
    val readSeq = held.row.readSeq
    return held.copy(
        delivered = null,
        activityAt = delivered.activityAt,
        row = if (readSeq == null) delivered.row else reduceActivityRow(delivered.row, ActivityRowEvent.Read(readSeq)).row,
    )
}

/** Stream-only: a read the client knows applies at once by the position rule. */
private fun applyKnownRead(state: InboxPullState, id: String, seq: String): InboxPullResult {
    val held = state.rows[id]
    if (!inboxStreamOnly(state) || held?.kind != null) return InboxPullResult(state, none())
    if (held == null) {
        val waiting = state.expected[id]
        if (waiting == null || !reached(seq, waiting.seq)) return InboxPullResult(state, none())
        return InboxPullResult(
            nudgeTotals(state, -waiting.nudges).copy(expected = state.expected + (id to waiting.copy(nudges = 0))),
            none(),
        )
    }
    val result = reduceActivityRow(held.row, ActivityRowEvent.Read(seq))
    val row = result.row
    val rows = state.rows + (id to held.copy(row = row))
    if (result.reread) return InboxPullResult(state.copy(rows = rows, local = state.local + (id to InboxRowLocal.Read)), pullNow())
    val changed = row.unreadCount != held.row.unreadCount || row.hasMention != held.row.hasMention
    return InboxPullResult(
        nudgeTotals(state, liveNudges(rows[id]) - liveNudges(held)).copy(
            rows = rows,
            local = if (changed) state.local + (id to (state.local[id] ?: InboxRowLocal.Moved)) else state.local,
        ),
        none(),
    )
}

/** Stream-only (§6.2, Tenny 541e4e04): a row the pull excludes changed by the client's own rule or its own list read. */
private fun applyExcludedRow(state: InboxPullState, id: String, served: InboxPullServedRow?): InboxPullState {
    val held = state.rows[id]
    if (!inboxStreamOnly(state) || (held != null && held.kind == null) || (served != null && served.kind == null)) return state
    val others = state.rows - id
    val row = served?.let { InboxPullRow(id = it.id, kind = it.kind, activityAt = it.activityAt, group = it.group, row = activityRowFromAnswer(it.row)) }
    if (held == null) return if (row != null) state.copy(rows = others + (id to row)) else state
    // What an own action showed already: it stays what a failure rolls back.
    if (row != null && row.row.unreadCount == held.row.unreadCount && row.row.hasMention == held.row.hasMention &&
        activityRowDisplayPosition(row.row) == activityRowDisplayPosition(held.row) && row.activityAt == held.activityAt
    ) {
        return state
    }
    val by = if (held.kind == ActivityRowExcludedKind.Joint) (row?.row?.unreadCount ?: 0) - held.row.unreadCount else 0
    val moved = if (by == 0) state else askTotals(nudgeTotals(state, by))
    // The badge has followed the row from what a pending action of its own left: nothing of that action is left to roll back.
    val ownActions = supersedeOwnActions(moved.ownActions, listOf(id), false) - id
    return moved.copy(rows = if (row != null) others + (id to row) else others, ownActions = ownActions)
}

private fun askTotals(state: InboxPullState): InboxPullState = state.copy(totalsAsk = state.totalsAsk.copy(due = true))

/** A log-lane answer: its own cursor; stream-only, a conversation lost takes its row out at once (§6.0b). */
private fun applyLogPull(state: InboxPullState, event: InboxPullEvent.LogPull): InboxPullResult {
    val pulled = state.copy(logCursor = event.cursor)
    if (!inboxStreamOnly(state)) return InboxPullResult(pulled, none())
    var next = pulled
    for (change in event.changes) {
        val held = next.rows[change.id]
        if (change is ActivityRowLogChange.Conversation || held?.kind != null) continue
        val laneSeq = next.rowLaneSeq
        if (laneSeq != null && laneSeq >= change.seq) continue
        val waiting = next.expected[change.id]
        next =
            nudgeTotals(next, -(liveNudges(held) + (waiting?.nudges ?: 0))).copy(
                rows = next.rows - change.id,
                expected = next.expected - change.id,
                local = next.local - change.id,
                takenBack = next.takenBack - change.id,
                removed = next.removed + (change.id to max(change.seq, next.removed[change.id] ?: 0L)),
                received = withIds(next.received, listOf(change.id)),
            )
        next = next.copy(ownActions = supersedeOwnActions(next.ownActions, listOf(change.id), false))
    }
    return InboxPullResult(next, if (event.changes.isNotEmpty()) pullNow() else none())
}

/** A position (a decimal seq, or null: none) at or past `seq`, compared exactly. */
private fun reached(position: String?, seq: String): Boolean = position != null && compareActivityRowSeq(position, seq) >= 0

/** §6.2c (e): the filtered view follows the stream for the rows it shows; a row it does not show re-reads its list. */
private fun followFilteredView(state: InboxPullState, changes: List<InboxPullChange>): InboxFilteredView? {
    val view = state.filteredView ?: return null
    val shown = view.ids.toMutableSet()
    for (change in changes) if (change is InboxPullChange.Delete) shown.remove(change.id)
    val unseen = changes.any { it is InboxPullChange.Upsert && it.id !in view.ids }
    val rereadAtMs = if (unseen && view.rereadAtMs == null) max(state.nowMs, view.readAtMs + InboxFilteredViewRereadMs) else view.rereadAtMs
    return view.copy(ids = view.ids.filter { it in shown }, rereadAtMs = rereadAtMs)
}

private fun applySnapshot(state: InboxPullState, snapshot: InboxPullEvent.Snapshot): InboxPullResult {
    val streamOnly = inboxStreamOnly(state)
    // Stream-only (§6.2c (b)): a bootstrap keeps only the first window. Otherwise nothing is removed here.
    var rows: Map<String, InboxPullRow> = if (streamOnly) emptyMap() else state.rows
    // A window requested before the log lane said a conversation is lost cannot bring its row back; one after decides.
    val decided = state.removedAtRequest ?: state.removed.keys.toList()
    val removed = state.removed.filterKeys { it !in decided }
    for (served in snapshot.rows) {
        if (removed[served.id] != null) continue
        rows = applyChange(rows, InboxPullChange.Upsert(served)).rows
    }
    var read = state.copy(rows = rows, backoffStep = null, totals = snapshot.totals ?: state.totals, removed = removed, removedAtRequest = null)
    if (streamOnly) {
        read =
            read.copy(
                received = snapshot.rows.map { it.id }, loadedThrough = pagesEnd(null, snapshot.rows, snapshot.hasMore),
                ownActions = emptyMap(), readAll = null, expected = emptyMap(), local = emptyMap(), takenBack = emptyMap(),
                // An ask still waiting goes on: the window may have been read before the change. The answer to a pull sent before it is dropped.
                totalsAsk = state.totalsAsk.copy(sent = false),
            )
    }
    // A bootstrap in list mode asks the capability again (the flag may have turned on).
    if (state.mode == "list") return InboxPullResult(read, InboxPullNext("pull", 0))
    // The cursor came with the content: take it as is, pull at once. While pulls fail, after their step instead: this
    // window says nothing of the pull.
    if (snapshot.syncCursor != null) {
        val backoff = state.pullBackoff
        return InboxPullResult(
            read.copy(
                cursor = snapshot.syncCursor, awaitingSyncCursor = false,
                pullBackoff = backoff?.copy(retryAtMs = state.nowMs + pullBackoffStepMs(backoff.failures)),
            ),
            InboxPullNext("pull", 0),
        )
    }
    // No cursor for this content: read the first window again later (stream-only: on the backoff; pulls go on).
    if (streamOnly) {
        val step = nextBackoffStep(state)
        return InboxPullResult(
            read.copy(backoffStep = step, awaitingSyncCursor = true),
            snapshotNext(read, max(snapshot.retryAfterMs ?: 0L, InboxRowsBootstrapBackoffMs[step])),
        )
    }
    return InboxPullResult(read, snapshotNext(read, snapshot.retryAfterMs ?: InboxRowsDefaultRetryMs))
}

/** Stream-only (§6.2b): the stream wins over a page. */
private fun applyPage(state: InboxPullState, page: InboxPullEvent.Page): InboxPullState {
    val streamOnly = inboxStreamOnly(state)
    val received = state.received.toSet()
    var rows = state.rows
    for (served in page.rows) {
        if (streamOnly && served.id in received) continue
        rows = applyChange(rows, InboxPullChange.Upsert(served)).rows
    }
    return if (streamOnly) state.copy(rows = rows, loadedThrough = pagesEnd(state.loadedThrough, page.rows, page.hasMore)) else state.copy(rows = rows)
}

/** Where the loaded pages end after an answer: at its last (oldest) row while the list goes on; null at the list's end. */
private fun pagesEnd(before: String?, rows: List<InboxPullServedRow>, hasMore: Boolean?): String? {
    if (hasMore != true) return null
    var end = before
    for (row in rows) if (end == null || inboxTimeMs(row.activityAt) < inboxTimeMs(end)) end = row.activityAt
    return end
}

private fun applyTrigger(state: InboxPullState, trigger: ActivityRowPullTrigger): InboxPullResult {
    // Stream-only (§6.1): a socket event, a reconnect or the foreground only triggers a pull, never a list read.
    if (inboxStreamOnly(state) || trigger == ActivityRowPullTrigger.Socket) {
        // Events were missed: the pull brings what they changed, but for the rows it excludes, which are read alone.
        val afterAGap = trigger == ActivityRowPullTrigger.Reconnect && inboxStreamOnly(state)
        return InboxPullResult(state, InboxPullNext("pull", 0), excludedReads = if (afterAGap) InboxExcludedReadsAfterAGap else null)
    }
    // Otherwise a reconnect or the foreground is a bootstrap.
    return InboxPullResult(state, snapshotNext(state, 0))
}

private fun ownActionKey(action: ActivityRowOwnAction, id: String?): String = if (action == ActivityRowOwnAction.MarkAllRead) "*" else id ?: ""

/** §6.2 (2), §6.2c (a): the viewer's own action, applied at once; what it changed is kept until it settles. */
private fun applyOwnAction(state: InboxPullState, action: ActivityRowOwnAction, id: String?): InboxPullState {
    val key = ownActionKey(action, id)
    if (action == ActivityRowOwnAction.MarkAllRead) {
        val rows = state.rows.toMutableMap()
        val before = LinkedHashMap<String, InboxPullRow?>()
        val local = state.local.toMutableMap()
        for (held in state.rows.values) {
            if (held.kind != null) continue
            before[held.id] = held
            rows[held.id] = held.copy(row = readRow(held.row))
            if (held.row.unreadCount > 0 || held.row.hasMention) local.getOrPut(held.id) { InboxRowLocal.Moved }
        }
        val expected = state.expected.mapValues { (_, waiting) -> waiting.copy(nudges = 0) }
        val totals =
            state.totals?.let { shown -> shown.copy(totalUnreadCount = 0, activeUnreadCount = 0, groups = shown.groups.map { it.copy(unreadCount = 0) }) }
        // Totals from before the write would bring the old unread back: none are taken until it is accepted and its own came.
        val readAll =
            if (inboxStreamOnly(state)) {
                InboxReadAllTotals(
                    writes = (state.readAll?.writes ?: 0) + 1,
                    saved = state.readAll?.saved ?: false,
                    asked = false,
                    passed = state.readAll != null,
                )
            } else {
                null
            }
        return state.copy(
            rows = rows, totals = totals, expected = expected, local = local, readAll = readAll,
            ownActions = state.ownActions + (key to InboxOwnActionBefore(before, hasTotals = true, totals = state.totals)),
        )
    }
    val held = (if (id == null) null else state.rows[id]) ?: return state
    val ownActions = state.ownActions + (key to InboxOwnActionBefore(mapOf(held.id to held), hasTotals = true, totals = state.totals))
    val unread = held.row.unreadCount
    // Its live messages are in the badge only (the nudge), not in the active or group counts.
    val byUnread = -unread
    val byCounted = -(unread - liveNudges(held))
    val waiting = state.expected[held.id]
    val expected = state.expected - held.id
    val nudged = nudgeTotals(state, -(waiting?.nudges ?: 0))
    // A joint row's unread changed here: its totals can be asked for once the server has the action.
    val acting = state.totalsAsk.acting
    val totalsAsk = if (held.kind == ActivityRowExcludedKind.Joint && unread > 0) state.totalsAsk.copy(acting = withIds(acting, listOf(held.id))) else state.totalsAsk
    if (action == ActivityRowOwnAction.MarkRead) {
        return state.copy(
            rows = state.rows + (held.id to held.copy(row = readRow(held.row))),
            totals = adjustTotals(nudged.totals, held, count = 0, unread = byUnread, counted = byCounted),
            ownActions = ownActions, totalsAsk = totalsAsk,
            expected = if (waiting != null) expected + (held.id to waiting.copy(nudges = 0)) else state.expected,
            local = state.local + (held.id to (state.local[held.id] ?: InboxRowLocal.Moved)),
        )
    }
    return state.copy(
        rows = state.rows - held.id,
        totals = adjustTotals(nudged.totals, held, count = -1, unread = byUnread, counted = byCounted),
        received = withIds(state.received, listOf(held.id)),
        ownActions = ownActions, expected = expected, local = state.local - held.id, totalsAsk = totalsAsk,
    )
}

/** The row read up to what it shows: no unread, no @. */
private fun readRow(row: ActivityRowState): ActivityRowState {
    val position = activityRowDisplayPosition(row) ?: return row.copy(unreadCount = 0, hasMention = false, mentionOnly = false)
    return reduceActivityRow(row, ActivityRowEvent.Read(position)).row
}

/** An object row is counted apart, as one row, read or not: none of the conversations' counts has it, nor its unread. */
private fun adjustTotals(totals: ActivityRowInboxTotals?, row: InboxPullRow, count: Int, unread: Int, counted: Int): ActivityRowInboxTotals? {
    if (totals == null) return null
    if (row.kind == ActivityRowExcludedKind.Object) {
        return totals.copy(
            objectCount = max(0, totals.objectCount + count),
            objectUnreadCount = max(0, totals.objectUnreadCount - (if (row.row.unreadCount > 0) 1 else 0)),
        )
    }
    return totals.copy(
        totalCount = totals.totalCount + count,
        totalUnreadCount = totals.totalUnreadCount + unread,
        activeUnreadCount = totals.activeUnreadCount + counted,
        groups = totals.groups.map { if (it.key == row.group) it.copy(count = it.count + count, unreadCount = it.unreadCount + counted) else it },
    )
}

private fun supersedeOwnActions(actions: Map<String, InboxOwnActionBefore>, ids: List<String>, totals: Boolean): Map<String, InboxOwnActionBefore> {
    if (ids.isEmpty() && !totals) return actions
    return actions.mapValues { (_, before) ->
        val rows = before.rows.filterKeys { it !in ids }
        if (totals) InboxOwnActionBefore(rows, hasTotals = false, totals = null) else before.copy(rows = rows)
    }
}

private fun withIds(ids: List<String>, more: List<String>): List<String> = (LinkedHashSet(ids) + more).toList()

private fun nextBackoffStep(state: InboxPullState): Int = min((state.backoffStep ?: 0) + 1, InboxRowsBootstrapBackoffMs.size - 1)

/** A bootstrap read sends the cursor the client holds as `since` (none on a cold start). */
private fun snapshotNext(state: InboxPullState, afterMs: Long) = InboxPullNext("snapshot", afterMs, since = state.cursor)

private class AppliedChange(val rows: Map<String, InboxPullRow>, val reread: Boolean)

private fun applyChange(rows: Map<String, InboxPullRow>, change: InboxPullChange): AppliedChange {
    val held = rows[change.id]
    return when (change) {
        is InboxPullChange.Delete -> {
            val result = applySyncInboxRowChange(held?.row, ActivitySyncRowChange.Delete(change.position))
            if (result.row != null) AppliedChange(rows, false) else AppliedChange(rows - change.id, false)
        }
        is InboxPullChange.Upsert -> {
            val served = change.served
            val answer = served.row
            if (held == null) {
                return AppliedChange(
                    rows + (change.id to InboxPullRow(served.id, served.kind, served.activityAt, served.group, activityRowFromAnswer(answer))),
                    false,
                )
            }
            // The row's activity time only moves forward (an older upsert is ignored by the answer merge too).
            val result = applySyncInboxRowChange(held.row, ActivitySyncRowChange.Upsert(answer))
            val row = result.row!!
            val delivered = held.delivered
            var next = held.copy(delivered = null, group = served.group ?: held.group, activityAt = later(held.activityAt, served.activityAt), row = row)
            // Live messages still on top: what is under them is this answer, unless it was older and ignored.
            if (delivered != null && row.applied.isNotEmpty()) {
                next =
                    next.copy(
                        delivered =
                            if (row === held.row) {
                                delivered
                            } else {
                                InboxDelivered(
                                    later(delivered.activityAt, served.activityAt),
                                    applySyncInboxRowChange(delivered.row, ActivitySyncRowChange.Upsert(answer)).row!!,
                                )
                            },
                    )
            }
            AppliedChange(rows + (change.id to next), result.reread)
        }
    }
}

/** The window applies to the rows the answer speaks for, not to `kind` rows (kept from list reads). */
private fun dropOlderThan(rows: Map<String, InboxPullRow>, cutoff: String): Map<String, InboxPullRow> {
    val cutoffMs = inboxTimeMs(cutoff)
    if (cutoffMs.isNaN()) return rows
    return rows.filterValues { it.kind != null || !(inboxTimeMs(it.activityAt) < cutoffMs) }
}

private fun later(a: String, b: String): String = if (inboxTimeMs(b) > inboxTimeMs(a)) b else a

private fun highest(a: Long?, b: Long?): Long? = if (b == null) a else if (a == null) b else max(a, b)

private fun pullNow() = InboxPullNext("pull", 0)

private fun none() = InboxPullNext("none", 0)

// ---- slock packages/shared/src/inboxRowCheck.ts ---------------------------------------------------------

private fun driftOf(shown: ActivityRowState, judged: ActivityRowState): List<String> =
    buildList {
        if (judged.unreadCount != shown.unreadCount) add("unread")
        if (judged.hasMention != shown.hasMention) add("mention")
        if (activityRowDisplayPosition(judged) != activityRowDisplayPosition(shown)) add("position")
    }

private fun fullCheck(id: String, drift: List<String>, local: InboxRowLocal): InboxRowCheck {
    val after = local == InboxRowLocal.Partly
    return InboxRowCheck(
        id = id, result = if (drift.isEmpty()) "match" else drift.joinToString("+"), outcome = if (drift.isEmpty()) "noop" else "conflict",
        answerBehind = false, afterUpToAnswer = after, reported = if (after || drift.isNotEmpty()) "always" else "sampled",
    )
}

internal class InboxRowAnswerCheck(val check: InboxRowCheck? = null, val local: InboxRowLocal? = null)

/** slock `checkInboxRowAnswer`: an upsert for a row with something shown on its own. */
internal fun checkInboxRowAnswer(
    id: String,
    local: InboxRowLocal,
    shown: ActivityRowState,
    served: ActivityRowAnswer,
    merged: ActivityRowState,
): InboxRowAnswerCheck {
    val position = activityRowDisplayPosition(shown)
    val servedPosition = served.position
    // No position on a side: which is newer cannot be told.
    if (servedPosition == null || position == null) return InboxRowAnswerCheck()
    // Older than the last answer: ignored by the merge, so it settles nothing.
    if (shown.position != null && compareActivityRowSeq(servedPosition, shown.position!!) < 0) return InboxRowAnswerCheck(local = local)
    if (local == InboxRowLocal.Read) return InboxRowAnswerCheck()
    val order = compareActivityRowSeq(servedPosition, position)
    // It has messages this client has not seen: what differs is news.
    if (order > 0) return InboxRowAnswerCheck()
    // Behind a live message applied here, or computed before a read made here (the merge dropped its unread).
    val behind = order < 0 || served.unreadCount != merged.unreadCount || served.hasMention != merged.hasMention
    val drift = driftOf(shown, merged)
    if (!behind) return InboxRowAnswerCheck(check = fullCheck(id, drift, local))
    return InboxRowAnswerCheck(
        local = InboxRowLocal.Partly,
        check =
            InboxRowCheck(
                id = id, result = "${if (drift.isEmpty()) "match" else drift.joinToString("+")}_up_to_answer", outcome = "noop", answerBehind = true,
                merged = ActivityRowInPlaceMerged(merged.unreadCount, activityRowDisplayPosition(merged)), afterUpToAnswer = false, reported = "always",
            ),
    )
}

/** slock `checkInboxRowTakenBack`. */
internal fun checkInboxRowTakenBack(id: String, local: InboxRowLocal, shown: ActivityRowState, left: ActivityRowState): InboxRowCheck =
    fullCheck(id, driftOf(shown, left), local)

/** slock `checkInboxRowListed`. */
internal fun checkInboxRowListed(id: String, result: String): InboxRowCheck =
    InboxRowCheck(id = id, result = result, outcome = "noop", answerBehind = false, afterUpToAnswer = false, reported = if (result == "match") "sampled" else "always")

/** slock `checkInboxRowTakenBackThenServed`. */
internal fun checkInboxRowTakenBackThenServed(id: String, taken: List<String>, position: String?): InboxRowCheck? {
    if (position == null || taken.none { compareActivityRowSeq(position, it) >= 0 }) return null
    val result = if (position in taken) "taken_back_then_brought" else "taken_back_then_passed"
    return InboxRowCheck(id = id, result = result, outcome = "noop", answerBehind = false, afterUpToAnswer = false, reported = "always")
}
