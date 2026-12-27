package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.isJointActivityRow

import build.raft.app.model.InboxItemKind
import kotlin.random.Random
import kotlin.time.Instant
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * `mobile_inbox_inplace_v0` drift check, web `checkInPlaceDrift` (botiverse/slock
 * packages/web/src/store/inboxInPlaceUnread.ts, #13694): each first-window answer of the All list
 * is checked against the rows a live message patched in place, so the drift the in-place patch
 * leaves on screen is measured the same way on web and mobile.
 *
 * One check per patched row the answer can judge, sent as the web's `slock.state.transition`
 * (domain `inbox`, event `activity:inplace_check`): outcome `noop` when the answer agrees,
 * `conflict` when it does not, with flat attributes `inbox.inplace.trigger` (message_new /
 * thread_reply), `inbox.inplace.row_existed`, `inbox.inplace.result` and
 * `inbox.inplace.sample_rate` (every conflict is sent; one `noop` in [ActivityInPlaceNoopSample]).
 * An answer still behind the patched row judges nothing: the row waits for the next answer, up to
 * [ActivityInPlaceCheckTtlMillis]; past it the check is `result=expired`. Mobile has no
 * persisted-read event yet, so `read_persisted` is never a trigger here. `order` leaves out the
 * neighbour rows at a different message on the two sides: listed here ahead of the answer
 * (`;ahead=N`, web `aheadOfServed`, slock #14247) or the answer ahead of the row listed here
 * (`;behind=N`, web `behindServed`, slock #18963; never the judged row itself, whose own case is
 * `served_ahead`).
 *
 * As web (#triage:#244), whatever `inbox_row_position_v1` says: an answer only ahead of the patched
 * row that agrees is a match (`;served_ahead=1`), a note no answer judged is `expired`, a row whose
 * answer has an older read than the one accepted here is not judged on it (`;read_behind=N`, web
 * inboxServedReadBehind.ts, slock #14817), and the store judges nothing on an answer a read changed
 * under (web inboxStore `requestReadStateRevision`). Mobile also says why the list was read
 * (`inbox.inplace.fetch_reason`) and whether it was the first read after a return to the foreground
 * (`inbox.inplace.resumed`).
 */
@RaftCoreInternalApi const val ActivityInPlaceCheckTtlMillis = 90_000L
@RaftCoreInternalApi const val ActivityInPlaceExpectationsCap = 200
@RaftCoreInternalApi const val ActivityInPlaceNoopSample = 20

/**
 * `#raft-architecture:#67` (Stage 2 Rule 2): wait up to 5 minutes for the next covering pull after
 * a `served_ahead` check; past it (or when Activity hides / backgrounds), emit `served_ahead_expired`
 * with `not_judged_cause=followup_missing`.
 */
@RaftCoreInternalApi const val ActivityServedAheadFollowupTtlMillis = 300_000L

/**
 * `#raft-architecture:#81` (Tenny option A): the result suffix of a check that judged the merged row
 * because the answer was behind the row (verified only up to the answer).
 */
@RaftCoreInternalApi const val ActivityInPlaceUpToAnswerSuffix = "_up_to_answer"

/**
 * Results that judge nothing of the row's values (an expiry, a not-judged audit, a `served_ahead` and
 * its follow-up or expiry, `absent`, `appeared`): they neither carry nor clear a row's
 * `_up_to_answer` mark (Tenny 56812907; web inboxUpToAnswer.ts).
 */
private val ActivityInPlaceUnjudgedResults =
    setOf("expired", "not_judged", "served_ahead", "served_ahead_followup", "served_ahead_expired", "absent", "appeared")

/** Cap on concurrent pending `served_ahead` convergence follow-ups per store. */
@RaftCoreInternalApi const val ActivityServedAheadFollowupsCap = 200

/**
 * `#triage:#245`: delay before re-checking a `selected=1` `unread=0/N` conflict so observability
 * can confirm whether the server's unread count converges to `0` once the in-flight read lands.
 */
@RaftCoreInternalApi const val ActivitySelectedReadFollowupDelayMillis = 30_000L

/** Cap on concurrent pending selected-read convergence follow-ups per store. */
@RaftCoreInternalApi const val ActivitySelectedReadFollowupsCap = 50

/** Deterministic `followup_reason` marker in `outcomeDetail` for selected-read convergence follow-ups. */
@RaftCoreInternalApi const val ActivitySelectedReadFollowupReason = "selected_read_in_flight"

/**
 * `followup_reason` of a conflict re-check whose initial check was not `selected=1` (#raft-architecture:#67,
 * Tenny ba1ec0e9: every unread/@ conflict is re-checked).
 */
@RaftCoreInternalApi const val ActivityConflictRecheckReason = "conflict"

/**
 * #raft-architecture:#67 (Tenny c8f9177b, web `MAX_BEHIND`): a re-check answered by a read model behind this device's
 * sent read is read again [ActivitySelectedReadFollowupDelayMillis] later, at most this many re-checks in all; the
 * last one still behind is `not_judged` / `behind_exhausted`.
 */
@RaftCoreInternalApi const val ActivityRecheckBehindMax = 4

/**
 * #raft-architecture:#67 (Tenny 8797581b): `;sent_read_seq=` (the highest read this device has sent for the row's
 * scope), `;served_read_seq=` (the read seq in the server's answer for the row), and `;pending_replay=1` when the
 * highest sent read sits in the persisted outbox awaiting backoff replay (5s / 15s / 45s after a retryable failure),
 * each only when applicable.
 */
@RaftCoreInternalApi fun activityReadSeqDetail(
    sentReadSeq: Long?,
    servedReadSeq: String?,
    pendingReplay: Boolean = false,
): String =
    (sentReadSeq?.let { ";sent_read_seq=$it" } ?: "") +
        (servedReadSeq?.let { ";served_read_seq=$it" } ?: "") +
        if (pendingReplay) ";pending_replay=1" else ""

/**
 * #raft-architecture:#67 (Tenny condition 3): `arrival_read_dropped` values when a held read on arrival is
 * voluntarily dropped before sending (`missed_messages` for an unfilled gap timeout/leave, or `marked_unread`
 * when Mark as Unread arrived during the coalesce window).
 */
@RaftCoreInternalApi const val ActivityArrivalReadDroppedMissedMessages = "missed_messages"
@RaftCoreInternalApi const val ActivityArrivalReadDroppedMarkedUnread = "marked_unread"

/**
 * #raft-architecture:#67 (Tenny 79eef789 / 033d9f4b): hard cap on deferring a `checkSyncRow` verdict while an
 * arrival read covering the patched row is pending, in flight, or in outbox replay. Never extended for 5s /
 * 15s / 45s retry backoff: past 10s without ack + convergence, emit `conflict` (with `;pending_replay=1` when
 * replaying).
 */
@RaftCoreInternalApi const val ActivitySyncRowArrivalReadMaxWaitMillis = 10_000L

@RaftCoreInternalApi const val ActivityArrivalReadDeferMatched = "matched"
@RaftCoreInternalApi const val ActivityArrivalReadDeferTimeout = "timeout"
@RaftCoreInternalApi const val ActivityArrivalReadDeferConflict = "conflict"
@RaftCoreInternalApi const val ActivityArrivalReadDeferDropped = "dropped"

/**
 * #raft-architecture:#67 (Tenny 033d9f4b / AndyLok 979bf981): `result` when a row carrying an active partial read
 * (`local > served` while waiting for the server to compute the remaining unread count) adopts the server's
 * count and converges. Always emitted at `sampleRate = 1` with `;partial_read_pending=1;partial_read_age_ms=<ms>`
 * and `;partial_read_converged=1`. If the adopted row still disagrees with the server, or if `local < served`,
 * the check remains `outcome = conflict`.
 */
@RaftCoreInternalApi const val ActivityPartialReadSettledResult = "partial_read_settled"

/**
 * Bounded lifetime for a pending partial-read tag: well above observed ~52s partial-read lag, while
 * guaranteeing a stale entry can never survive indefinitely and turn a later unrelated conflict into
 * a false `partial_read_settled` noop.
 */
@RaftCoreInternalApi const val ActivityPartialReadMaxAgeMillis = 5 * 60 * 1_000L

/**
 * Outcome of [ActivityInPlaceDriftCheck.checkSyncRowWithDeferral]: either nothing to emit, an immediate check,
 * or a bounded deferral (<= [ActivitySyncRowArrivalReadMaxWaitMillis] from the patch) waiting for the covering
 * arrival read to ack and be re-compared.
 */
@RaftCoreInternalApi sealed interface ActivitySyncRowCheckOutcome {
    data object None : ActivitySyncRowCheckOutcome
    data class Emit(val check: ActivityInPlaceCheck) : ActivitySyncRowCheckOutcome
    data class Deferred(
        val scopeId: String,
        val targetSeq: Long,
        val heldReadSeq: Long,
        val deadlineMillis: Long,
        val deferredCount: Int,
    ) : ActivitySyncRowCheckOutcome
}

/**
 * #raft-architecture:#67 (Tenny 8797581b, Scout's edge case as web): a re-check's answer is from a read model behind
 * this device's own read: a read it sent covers the row's [targetSeq] ([sentReadSeq] at or past it) and the answer's
 * read seq ([servedReadSeq]) is below that read. Such a re-check judges nothing (`not_judged`, `read_model_behind`).
 * No read sent, or one below the target: not behind, a difference is a conflict. An answer with no read seq is not
 * taken as behind (nothing to compare).
 */
@RaftCoreInternalApi fun activityReadModelBehind(sentReadSeq: Long?, servedReadSeq: String?, targetSeq: String?): Boolean {
    val sent = sentReadSeq ?: return false
    val target = targetSeq?.toLongOrNull() ?: return false
    if (sent < target) return false
    val served = servedReadSeq?.toLongOrNull() ?: return false
    return served < sent
}

@RaftCoreInternalApi const val ActivityInPlaceCheckTraceDomain = "inbox"
@RaftCoreInternalApi const val ActivityInPlaceCheckTraceEvent = "activity:inplace_check"

enum class ActivityInPlaceCheckOutcome(val wireValue: String) {
    Noop("noop"),
    Conflict("conflict"),
}

/**
 * `#raft-architecture:#67` (Stage 2 Rules 2 & 3): which axis drifted on a conflict or `served_ahead`
 * check (`inbox.inplace.field`).
 */
enum class ActivityInPlaceDriftField(val wireValue: String) {
    Position("position"),
    Unread("unread"),
    Both("both"),
}

@RaftCoreInternalApi fun classifyInPlaceDriftField(drifts: Collection<String>): ActivityInPlaceDriftField? {
    val hasUnread = drifts.any { it == "unread" || it == "mention" }
    val hasPosition = drifts.any { it == "order" || it == "position" || it == "absent" || it == "appeared" }
    return when {
        hasUnread && hasPosition -> ActivityInPlaceDriftField.Both
        hasUnread -> ActivityInPlaceDriftField.Unread
        hasPosition -> ActivityInPlaceDriftField.Position
        else -> null
    }
}

private fun defaultServedAheadCheckId(): String {
    val bytes = Random.Default.nextBytes(8)
    val hex = "0123456789abcdef"
    val chars = CharArray(bytes.size * 2)
    for (i in bytes.indices) {
        val v = bytes[i].toInt() and 0xFF
        chars[i * 2] = hex[v ushr 4]
        chars[i * 2 + 1] = hex[v and 0x0F]
    }
    return chars.concatToString()
}

/** One `activity:inplace_check`, as web emits it. */
data class ActivityInPlaceCheck(
    /** Web `getInboxItemKey` of the row (`channel:<id>`, `dm:<id>`, `thread:<id>`). */
    val entityId: String,
    /** The live event that patched the row (or found it absent). */
    val trigger: InboxRefreshTrigger,
    val rowExisted: Boolean,
    /**
     * `match`, `appeared`, `absent`, or the drifts joined by `+` (`served_ahead`, `unread`, `mention`, `order`);
     * a row re-read's answer behind the row adds `_up_to_answer` (#raft-architecture:#81).
     */
    val result: String,
    val outcome: ActivityInPlaceCheckOutcome,
    /** 1 for a conflict, [ActivityInPlaceNoopSample] for a sampled noop. */
    val sampleRate: Int,
    val outcomeDetail: String,
    val timestampMillis: Long,
    /**
     * Web `inbox.inplace.scope`: `list` (judged by a list answer, order included) or `row` (by an
     * `inbox_row_position_v1` row re-read's answer). Null: not sent.
     */
    val scope: String? = null,
    /** Web `inbox.inplace.reread`: `position` for a row the per-row rule patched or judged; null: not sent. */
    val reread: String? = null,
    /** Web `inbox.inplace.backend`: the judging answer's `X-Raft-Inbox-Backend`, unchanged; null: not sent. */
    val backend: String? = null,
    /** Web `inbox.inplace.not_judged_cause`, with `result=not_judged`. */
    val notJudgedCause: ActivityAuditNotJudgedCause? = null,
    /**
     * `inbox.inplace.fetch_reason` (mobile, list checks): the judging read's `X-Raft-Fetch-Reason`
     * ([InboxFetchReason.wireValue], `none` when it had none); null: not sent (row checks).
     */
    val fetchReason: String? = null,
    /** `inbox.inplace.resumed` (mobile, list checks): the judging read was the first after a return to the foreground. */
    val resumed: Boolean? = null,
    /**
     * `inbox.inplace.selected` (mobile): at check time the checked conversation is open on screen
     * (a page reads it on sight: [ConversationReadOnSight]), so its live messages are read on
     * arrival. Null: not known (no read-on-sight registry), not sent.
     */
    val selected: Boolean? = null,
    /**
     * `inbox.inplace.field` (`#raft-architecture:#67` Stage 2 Rules 2 & 3): `position`, `unread`,
     * or `both` on ordinary conflicts, `served_ahead`, `served_ahead_followup`, and `served_ahead_expired`.
     */
    val field: ActivityInPlaceDriftField? = null,
    /**
     * `inbox.inplace.check_id` (`#raft-architecture:#67` Rule 2): correlates a `served_ahead`
     * event with its `served_ahead_followup` or `served_ahead_expired`.
     */
    val checkId: String? = null,
    /**
     * `inbox.inplace.converged` (`#raft-architecture:#67` Rule 2): `"true"` / `"false"` on
     * `served_ahead_followup`.
     */
    val converged: Boolean? = null,
    /**
     * `inbox.inplace.read_anchor` (`#triage:#880`, `slock#19257`): `"joint_no_anchor"` on checks
     * of a joint row whose answer is behind the accepted read with no local message anchor to
     * place it; null on all other rows (not sent).
     */
    val readAnchor: String? = null,
    /**
     * `inbox.inplace.arrival_read_pending` (`#raft-architecture:#67`, Tenny 2a490857 / 033d9f4b):
     * `"true"` when this check was deferred (or timed out past 10s) waiting on an arrival read.
     * Null on all other checks (not sent).
     */
    val arrivalReadPending: Boolean? = null,
)

/** Mobile: why the judging list read ran, and whether it was the first one after a return to the foreground. */
@RaftCoreInternalApi data class ActivityInPlaceRead(val fetchReason: String? = null, val resumed: Boolean = false) {
    val detail: String
        get() = ";fetch_reason=${fetchReason ?: "none"};resumed=${if (resumed) 1 else 0}"
}

/**
 * Why a scheduled audit (`position_audit`) was not judged (web `AuditNotJudgedCause`,
 * inboxInPlaceUnread.ts). Each is the one check its audit ends in, so audits scheduled = checks with
 * trigger `position_audit`.
 */
enum class ActivityAuditNotJudgedCause(val wireValue: String) {
    /**
     * The row moved again before the answer (a newer live message, an answer), on the audit's read
     * and again on its follow-up (`;followup=moved`); or on the audit's read while a follow-up of the
     * row already waited (`;followup_dropped=1`).
     */
    Moved("moved"),
    /** A re-read of the row was asked for while the audit waited; it takes the audit's place. */
    SupersededByReread("superseded_by_reread"),
    /** Nobody could see the list when the audit's read was due (web: the page was hidden). */
    PageHidden("page_hidden"),
    /** A read changed while the audit's read was in flight (the answer may predate it). */
    ReadChanged("read_changed"),
    /** The audit's read failed. */
    RequestFailed("request_failed"),
    /**
     * #raft-architecture:#67: the audited message was read on arrival, its read was not seen acked, the answer
     * disagreed, and the re-check could not be asked for (one already waited for the row; `;followup_dropped=1`).
     */
    ReadPending("read_pending"),
    /** The answer left the row out (no longer the viewer's Activity row). */
    RowMissing("row_missing"),
    /** The answer had the row, but it is no longer listed here. */
    RowUnlisted("row_unlisted"),
    /** The server changed before the audit's read or its answer. */
    ServerSwitched("server_switched"),
    /** A follow-up read (after an audit's answer was behind the row) whose answer is still behind it. */
    AnswerBehind("answer_behind"),
    /**
     * #raft-architecture:#67 (Tenny 8797581b): a re-check (the read-ack audit re-check, a conflict re-check) whose answer
     * differs but comes from a read model behind a read this device sent that covers the row ([activityReadModelBehind]).
     */
    ReadModelBehind("read_model_behind"),
    /**
     * #raft-architecture:#67 (Tenny c8f9177b): the last of [ActivityRecheckBehindMax] re-checks still behind the read
     * this device sent (`;behind_exhausted=1`): a read the server has not reflected after ~2 min.
     */
    BehindExhausted("behind_exhausted"),
    /** `#raft-architecture:#67` Rule 2: a `served_ahead` check waited 5 min or hid without a covering pull. */
    FollowupMissing("followup_missing"),
    /**
     * `#raft-architecture:#67`: as [FollowupMissing], but an answer did cover the check's target while the
     * row here was at a newer message than it (a live message that answer did not have), so it was not
     * judged on it ([ActivityServedAheadFollowupRule]); no newer answer came in time.
     */
    LocalAhead("local_ahead"),
}

/**
 * `;followup_rule=` on `served_ahead_followup` / `served_ahead_expired` (#raft-architecture:#67): `2` is the
 * rule (web slock #18965 `SERVED_AHEAD_FOLLOWUP_RULE`) where a covering answer the row here has moved past
 * (local seq > served seq) is not judged, the
 * follow-up waits for a newer one and, if none comes, expires `cause=local_ahead`. Events without the
 * field are the earlier rule, which judged such an answer (a `position` conflict).
 */
@RaftCoreInternalApi const val ActivityServedAheadFollowupRule = 2

/** Web `inbox.inplace.reread` for rows the per-row position rule took (`RereadOutcome` `position`). */
@RaftCoreInternalApi const val ActivityInPlaceRereadPosition = "position"

/** Web `inbox.inplace.reread` for an unlisted followed thread inserted live from `thread:updated`. */
@RaftCoreInternalApi const val ActivityInPlaceRereadInserted = "inserted"

/** Web `inbox.inplace.reread` for an unlisted unfollowed thread whose re-read was skipped. */
@RaftCoreInternalApi const val ActivityInPlaceRereadUnfollowed = "unfollowed"

@RaftCoreInternalApi const val ActivityInPlaceScopeList = "list"
@RaftCoreInternalApi const val ActivityInPlaceScopeRow = "row"
@RaftCoreInternalApi const val ActivityInPlaceScopeSyncRow = "sync_row"

/** `#triage:#880` (`slock#19257`): `inbox.inplace.read_anchor` for a joint row no read here places. */
@RaftCoreInternalApi const val ActivityInPlaceReadAnchorJointNoAnchor = "joint_no_anchor"

@RaftCoreInternalApi const val ActivityForegroundSyncUpdatedTraceEvent = "activity:foreground_sync_updated"

/**
 * Tenny item 3 (#proj-mobile:#163): foreground return -> sync pull + Activity updated latency,
 * sent as `slock.state.transition` (`domain = "inbox"`, `event = "activity:foreground_sync_updated"`).
 */
@RaftCoreInternalApi data class ActivityForegroundSyncUpdated(
    val serverId: String,
    val durationMillis: Long,
    val inboxRowsApplied: Int,
    val syncedOk: Boolean,
    val timestampMillis: Long,
    /**
     * Failure code from [RaftSyncPullResult.Failed.code] (e.g. `timeout`, `http_0`, `snapshot_failed`), null on success.
     * `cancelled` / `gate_blocked` / `auth_refresh_failed` (#proj-mobile:#602): the request never got the
     * server's answer (it was cancelled on the client, the reachability gate answered for it, or the token
     * refresh ahead of it got no reply); these were `http_0` before.
     */
    val failureCode: String? = null,
    /** Whether a failed pull kept the stored cursor for a transient retry, null on success. */
    val cursorKept: Boolean? = null,
    /** Time waiting on the scope's sync pull mutex before starting (ms), null when unavailable. */
    val mutexWaitMillis: Long? = null,
    /** Trigger of the pull holding the scope's sync pull mutex when this pull waited, null when uncontended. */
    val mutexHolderTrigger: String? = null,
    /** Whether the blocking mutex holder ran in or crossed background / OS sleep, null when uncontended or unknown. */
    val mutexHolderBackgrounded: Boolean? = null,
    /** Time spent sleeping in `snapshotJitterDelay` (0–20 s on reset / rebootstrap), null when unavailable. */
    val snapshotJitterMillis: Long? = null,
    /** Wall time spent inside the locked sync pull (ms), null when unavailable. */
    val pullDurationMillis: Long? = null,
    /** Pages read on a synced pull, null when failed or unavailable. */
    val pages: Int? = null,
    /** Whether the pull ran or attempted a first-sync bootstrap, null when unavailable. */
    val firstSync: Boolean? = null,
    /** Server reset reason on a synced pull, null when none. */
    val resetReason: String? = null,
    /** Server `inboxReset` reason on a synced pull, null when none. */
    val inboxResetReason: String? = null,
    /** Whether a synced pull stopped at the page cap, null when failed or unavailable. */
    val truncated: Boolean? = null,
    /** `mobile.http.client` `error_code` of a failed page request with no answer (`reset`, `offline`, `timeout`, ...), else null. */
    val transportKind: String? = null,
    /** Whether that failed request went out on a pooled connection, null when unknown or not applicable. */
    val reusedConnection: Boolean? = null,
    /** Whether the app left the foreground between the return and this outcome, null when unknown. */
    val backgroundedDuring: Boolean? = null,
    /** Why the failed page request never left the device (`gate_blocked`, `auth_refresh_failed`), else null. */
    val notSentReason: String? = null,
    /** `inbox_row` changes a synced pull received, 0 when failed ([RaftSyncPullResult.Synced.inboxRowsReceived]). */
    val inboxRowsReceived: Int = 0,
    /** Synced pages whose `inbox_row` changes were not applied in place, 0 when failed. */
    val inboxRowsNotAppliedPages: Int = 0,
)

private const val MAX_FOREGROUND_SYNC_TOKEN_LENGTH = 64

private fun sanitizeForegroundSyncToken(raw: String?): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val normalized =
        buildString(trimmed.length.coerceAtMost(MAX_FOREGROUND_SYNC_TOKEN_LENGTH)) {
            for (ch in trimmed) {
                if (length >= MAX_FOREGROUND_SYNC_TOKEN_LENGTH) break
                val safe =
                    ch in 'a'..'z' ||
                        ch in 'A'..'Z' ||
                        ch in '0'..'9' ||
                        ch == '_' ||
                        ch == '-' ||
                        ch == '.' ||
                        ch == ':'
                append(if (safe) ch else '_')
            }
        }
    return normalized.takeIf { it.isNotEmpty() }
}

@RaftCoreInternalApi fun activityForegroundSyncUpdatedOf(
    serverId: String,
    durationMillis: Long,
    outcome: RaftSyncPullOutcome,
    timestampMillis: Long,
    backgroundedDuring: Boolean? = null,
): ActivityForegroundSyncUpdated {
    val synced = outcome.result as? RaftSyncPullResult.Synced
    val failed = outcome.result as? RaftSyncPullResult.Failed
    val normalizedMutexWaitMillis = outcome.timing.mutexWaitMillis.coerceAtLeast(0L)
    return ActivityForegroundSyncUpdated(
        serverId = serverId,
        durationMillis = durationMillis.coerceAtLeast(0L),
        inboxRowsApplied = synced?.inboxRowsApplied ?: 0,
        syncedOk = synced != null,
        inboxRowsReceived = synced?.inboxRowsReceived ?: 0,
        inboxRowsNotAppliedPages = synced?.inboxRowsNotAppliedPages ?: 0,
        timestampMillis = timestampMillis,
        failureCode = failed?.code,
        cursorKept = failed?.cursorKept,
        mutexWaitMillis = normalizedMutexWaitMillis,
        mutexHolderTrigger = if (normalizedMutexWaitMillis > 0L) outcome.timing.mutexHolderTrigger else null,
        mutexHolderBackgrounded = if (normalizedMutexWaitMillis > 0L) outcome.timing.mutexHolderBackgrounded else null,
        snapshotJitterMillis = outcome.timing.snapshotJitterMillis.coerceAtLeast(0L),
        pullDurationMillis = outcome.timing.pullDurationMillis.coerceAtLeast(0L),
        pages = synced?.pages,
        firstSync = synced?.firstSync ?: outcome.firstSync,
        resetReason = synced?.resetReason,
        inboxResetReason = synced?.inboxResetReason,
        truncated = synced?.truncated,
        transportKind = if (failed != null) outcome.failureTransport?.kind else null,
        reusedConnection = if (failed != null) outcome.failureTransport?.reusedConnection else null,
        notSentReason = if (failed != null) outcome.failureTransport?.notSentReason else null,
        backgroundedDuring = backgroundedDuring,
    )
}

@RaftCoreInternalApi fun ActivityForegroundSyncUpdated.stateTransitionTraceAttrs(): JsonObject {
    val cleanFailureCode = sanitizeForegroundSyncToken(failureCode)
    val waitedOnMutex = (mutexWaitMillis ?: 0L) > 0L
    val cleanMutexHolderTrigger = if (waitedOnMutex) sanitizeForegroundSyncToken(mutexHolderTrigger) else null
    val effectiveMutexHolderBg = if (waitedOnMutex) mutexHolderBackgrounded else null
    val cleanResetReason = sanitizeForegroundSyncToken(resetReason)
    val cleanInboxResetReason = sanitizeForegroundSyncToken(inboxResetReason)
    val cleanTransportKind = sanitizeForegroundSyncToken(transportKind)
    val cleanNotSentReason = sanitizeForegroundSyncToken(notSentReason)
    val detail =
        buildString {
            append("duration_ms=")
            append(durationMillis)
            append(";inbox_rows_applied=")
            append(inboxRowsApplied)
            append(";inbox_rows_received=")
            append(inboxRowsReceived)
            append(";inbox_rows_not_applied_pages=")
            append(inboxRowsNotAppliedPages)
            append(";synced_ok=")
            append(if (syncedOk) 1 else 0)
            cleanFailureCode?.let { append(";failure_code=").append(it) }
            cursorKept?.let { append(";cursor_kept=").append(if (it) 1 else 0) }
            mutexWaitMillis?.let { append(";mutex_wait_ms=").append(it) }
            cleanMutexHolderTrigger?.let { append(";mutex_holder_trigger=").append(it) }
            effectiveMutexHolderBg?.let { append(";mutex_holder_bg=").append(if (it) 1 else 0) }
            snapshotJitterMillis?.let { append(";snapshot_jitter_ms=").append(it) }
            pullDurationMillis?.let { append(";pull_duration_ms=").append(it) }
            pages?.let { append(";pages=").append(it) }
            firstSync?.let { append(";first_sync=").append(if (it) 1 else 0) }
            cleanResetReason?.let { append(";reset_reason=").append(it) }
            cleanInboxResetReason?.let { append(";inbox_reset_reason=").append(it) }
            truncated?.let { append(";truncated=").append(if (it) 1 else 0) }
            cleanTransportKind?.let { append(";transport_kind=").append(it) }
            reusedConnection?.let { append(";reused_connection=").append(if (it) 1 else 0) }
            backgroundedDuring?.let { append(";backgrounded_during=").append(if (it) 1 else 0) }
            cleanNotSentReason?.let { append(";not_sent_reason=").append(it) }
        }
    return buildJsonObject {
        putJsonObject("key") {
            put("domain", ActivityInPlaceCheckTraceDomain)
            put("event", ActivityForegroundSyncUpdatedTraceEvent)
            put("outcome", if (syncedOk) "applied" else "failed")
            put("entityId", "server:$serverId")
        }
        putJsonObject("meta") {
            put("outcomeDetail", detail)
            put("touched", inboxRowsApplied)
            put("timestamp", timestampMillis)
        }
        put("duration_ms", durationMillis.toString())
        put("inbox_rows_applied", inboxRowsApplied.toString())
        put("inbox_rows_received", inboxRowsReceived.toString())
        put("inbox_rows_not_applied_pages", inboxRowsNotAppliedPages.toString())
        put("synced_ok", if (syncedOk) "true" else "false")
        cleanFailureCode?.let { put("failure_code", it) }
        cursorKept?.let { put("cursor_kept", if (it) "true" else "false") }
        mutexWaitMillis?.let { put("mutex_wait_ms", it.toString()) }
        cleanMutexHolderTrigger?.let { put("mutex_holder_trigger", it) }
        effectiveMutexHolderBg?.let { put("mutex_holder_bg", if (it) "true" else "false") }
        snapshotJitterMillis?.let { put("snapshot_jitter_ms", it.toString()) }
        pullDurationMillis?.let { put("pull_duration_ms", it.toString()) }
        pages?.let { put("pages", it.toString()) }
        firstSync?.let { put("first_sync", if (it) "true" else "false") }
        cleanResetReason?.let { put("reset_reason", it) }
        cleanInboxResetReason?.let { put("inbox_reset_reason", it) }
        truncated?.let { put("truncated", if (it) "true" else "false") }
        cleanTransportKind?.let { put("transport_kind", it) }
        reusedConnection?.let { put("reused_connection", if (it) "true" else "false") }
        backgroundedDuring?.let { put("backgrounded_during", if (it) "true" else "false") }
        cleanNotSentReason?.let { put("not_sent_reason", it) }
    }
}

/**
 * Why an audit's row is read once more (web `AuditFollowupOrigin`, inboxAuditFollowup.ts): its answer
 * was behind the row (`behind`, #triage:#244), or the row moved before its answer (`moved`,
 * #raft-architecture:#67). A follow-up's checks carry `;followup=<origin>`.
 */
enum class ActivityAuditFollowupOrigin(val wireValue: String) {
    Behind("behind"),
    Moved("moved"),
    /**
     * #raft-architecture:#67: an audit of a message read on arrival whose read was not seen acked found a drift;
     * the re-check [ActivityAuditReadAckFollowupDelayMillis] later is its verdict.
     */
    ReadAck("read_ack"),
}

/** A follow-up an audit's answer asks for (web `AuditFollowup`): its origin and the answer's detail. */
@RaftCoreInternalApi data class ActivityAuditFollowupAsk(val origin: ActivityAuditFollowupOrigin, val detail: String)

/** Web `followupDetail`: a follow-up's checks say `;followup=behind` / `;followup=moved`. */
@RaftCoreInternalApi fun activityAuditFollowupDetail(origin: ActivityAuditFollowupOrigin?): String =
    origin?.let { ";followup=${it.wireValue}" } ?: ""

/** An audited row as the patch left it, and which follow-up read the audit is, if one (web `audit` / `audit.followup`). */
@RaftCoreInternalApi data class ActivityRowAudit(
    val moved: Boolean,
    val followup: ActivityAuditFollowupOrigin?,
    /** #raft-architecture:#67: the audited message was read on arrival and that read was not seen acked before the read. */
    val readUnacked: Boolean = false,
    /** The audited live message's cause detail (`;read_on_arrival=0|1;own=0|1`), on every check of the audit. */
    val cause: String = "",
    /** #raft-architecture:#67: which read-ack re-check this is (1 for the first), [ActivityRecheckBehindMax] at most. */
    val recheckAttempt: Int = 0,
)

/**
 * The attributes web `emitStateTransitionTrace` sends (shared `buildStateTransitionTraceAttrs`
 * key/meta plus the flat `inbox.inplace.*` attributes).
 */
@RaftCoreInternalApi fun ActivityInPlaceCheck.stateTransitionTraceAttrs(): JsonObject =
    buildJsonObject {
        putJsonObject("key") {
            put("domain", ActivityInPlaceCheckTraceDomain)
            put("event", ActivityInPlaceCheckTraceEvent)
            put("outcome", outcome.wireValue)
            put("entityId", entityId)
        }
        putJsonObject("meta") {
            put("outcomeDetail", outcomeDetail)
            put("touched", 1)
            put("timestamp", timestampMillis)
        }
        put("inbox.inplace.trigger", trigger.wireValue)
        put("inbox.inplace.row_existed", if (rowExisted) "true" else "false")
        put("inbox.inplace.result", result)
        put("inbox.inplace.sample_rate", sampleRate.toString())
        scope?.let { put("inbox.inplace.scope", it) }
        reread?.let { put("inbox.inplace.reread", it) }
        backend?.let { put("inbox.inplace.backend", it) }
        notJudgedCause?.let { put("inbox.inplace.not_judged_cause", it.wireValue) }
        fetchReason?.let { put("inbox.inplace.fetch_reason", it) }
        resumed?.let { put("inbox.inplace.resumed", if (it) "true" else "false") }
        selected?.let { put("inbox.inplace.selected", if (it) "1" else "0") }
        field?.let { put("inbox.inplace.field", it.wireValue) }
        checkId?.let { put("inbox.inplace.check_id", it) }
        converged?.let { put("inbox.inplace.converged", if (it) "true" else "false") }
        readAnchor?.let { put("inbox.inplace.read_anchor", it) }
        arrivalReadPending?.let { put("inbox.inplace.arrival_read_pending", if (it) "true" else "false") }
    }

/**
 * Web `servedReadBehindScopes` (inboxServedReadBehind.ts, slock #14817): the scopes of [served] rows
 * whose read cursor is older and lower than the read accepted here ([ledgerOf]), with activity past
 * it. Such an answer counts the replies read since as unread again; its row is not judged on it.
 * Web also skips a ledger that is a mark (Mark as Unread); the mobile checkpoint does not keep the
 * mark, and a mark is saved only when nothing countable is unread (slock #11795).
 *
 * #raft-architecture:#67 (Tenny 78c9b8a8): joint rows are skipped here because
 * [ActivityLedgerReadState] carries only `maxReadSeq` + `readStateVersion` (no message id/time
 * anchor), so a seq comparison cannot judge read-behind without falling back to seq.
 */
@RaftCoreInternalApi fun servedReadBehindScopes(
    served: List<InboxItem>,
    ledgerOf: (scopeId: String) -> ActivityLedgerReadState?
): Set<String> {
    val behind = HashSet<String>()
    served.forEach { item ->
        if (!item.isConversationRow() || item.isJointActivityRow()) return@forEach
        val scopeId = item.inPlaceScopeId() ?: return@forEach
        val servedVersion = item.readStateVersion ?: return@forEach
        val servedReadSeq = item.readStateMaxReadSeq ?: return@forEach
        val latestSeq = item.readStateLatestActivitySeq ?: return@forEach
        val ledger = ledgerOf(scopeId) ?: return@forEach
        if (ledger.readStateVersion <= servedVersion) return@forEach
        val ledgerSeq = ledger.maxReadSeq.toString()
        if (compareActivitySeq(ledgerSeq, servedReadSeq) > 0 && compareActivitySeq(ledgerSeq, latestSeq) < 0) behind += scopeId
    }
    return behind
}

/**
 * `#triage:#880` (web `inboxServedReadBehind.ts` `jointNoAnchor`, `slock#19257`): scopes of joint
 * conversation rows in [served] whose read cursor is older than the accepted read ([ledgerOf])
 * with a real read (`maxReadSeq > 0`). Because mobile's [ActivityLedgerReadState] carries only
 * `maxReadSeq` + `readStateVersion` (no per-device message id/time anchor), no local read places
 * these rows: they are not held back as read-behind ([servedReadBehindScopes] skips them), and
 * their `activity:inplace_check` verdicts carry `inbox.inplace.read_anchor=joint_no_anchor`
 * (and `;read_anchor=joint_no_anchor` in `outcomeDetail`). Changes nothing shown.
 */
@RaftCoreInternalApi fun servedJointNoAnchorScopes(
    served: List<InboxItem>,
    ledgerOf: (scopeId: String) -> ActivityLedgerReadState?
): Set<String> {
    val noAnchor = HashSet<String>()
    served.forEach { item ->
        if (!item.isConversationRow() || !item.isJointActivityRow()) return@forEach
        val scopeId = item.inPlaceScopeId() ?: return@forEach
        val servedVersion = item.readStateVersion ?: return@forEach
        if (item.readStateLatestActivitySeq == null) return@forEach
        val ledger = ledgerOf(scopeId) ?: return@forEach
        if (ledger.readStateVersion <= servedVersion || ledger.maxReadSeq <= 0L) return@forEach
        noAnchor += scopeId
    }
    return noAnchor
}

private fun readAnchorOrNull(jointNoAnchor: Boolean): String? =
    if (jointNoAnchor) ActivityInPlaceReadAnchorJointNoAnchor else null

private fun readAnchorDetail(readAnchor: String?): String =
    readAnchor?.let { ";read_anchor=$it" } ?: ""

/** Web `inboxItemChannelId`: the conversation a row is (a thread's own channel); none for other rows. */
@RaftCoreInternalApi fun InboxItem.inPlaceScopeId(): String? =
    when (kind) {
        InboxItemKind.Thread -> (threadChannelId ?: channelId).value
        InboxItemKind.Channel, InboxItemKind.DirectMessage -> channelId.value
        else -> null
    }

/** Web `isConversationRow`: a channel, DM or thread row (not a mention action or object row). */
private fun InboxItem.isConversationRow(): Boolean =
    kind == InboxItemKind.Thread || kind == InboxItemKind.Channel || kind == InboxItemKind.DirectMessage

/** Not thread-safe: the store calls it under its realtime owner lock. */
@RaftCoreInternalApi class ActivityInPlaceDriftCheck(
    private val nowMillis: () -> Long,
    private val nextCheckId: () -> String,
) {
    constructor(nowMillis: () -> Long) : this(nowMillis, ::defaultServedAheadCheckId)
    private class Expectation(
        val trigger: InboxRefreshTrigger,
        val existed: Boolean,
        /** The row's seq once patched; the answer is judged only at this seq. */
        val seq: String?,
        val until: Long,
        /** Web `reread` (`position`: the per-row rule patched it); null otherwise. */
        val reread: String? = null,
        /** When the event came (`;age_ms=` at the check). */
        val at: Long = 0L,
        /** Web `causeDetail` (`;own=…;sender_type=…;message_type=…[;following=…]`); empty when not known. */
        val cause: String = "",
        /**
         * A read state for the scope arrived after the event (web `read_state=1`). Carried over by a newer patch of the
         * same scope (#raft-architecture:#67, report-android §7.3), with [readStateSeq].
         */
        var readState: Boolean = false,
        /** The `maxReadSeq` of the last read state counted in [readState] (`;read_state_seq=`). */
        var readStateSeq: Long? = null,
        /** The last read prediction for the scope since the patch, `<ToSeq or all>/<row position>` (`;pred_read=`). */
        var predRead: String? = null,
        /** The `maxReadSeq` of the last read ack for the scope since the patch (`;ack=`). */
        var ack: Long? = null,
        /** Answers not judged as their read was behind the accepted one (web `readBehind`, `;read_behind=N`). */
        var readBehind: Int = 0,
        /**
         * Web `live.readBefore` (#raft-architecture:#67): at the patch the message's seq was at or below the
         * scope's accepted read (the read landed before the message), `;read_before=1`; absent otherwise.
         */
        val readBefore: Boolean = false,
        /**
         * #raft-architecture:#67 (Tenny condition 3): a held read on arrival for this scope was voluntarily dropped
         * before sending (`missed_messages` or `marked_unread`), `;arrival_read_dropped=<reason>`.
         */
        var arrivalReadDropped: String? = null,
        /**
         * #raft-architecture:#67 (Tenny 2a490857 / 033d9f4b): true when the patched live message was read on
         * arrival, enabling bounded 10s `checkSyncRow` deferral while its arrival read is pending/in-flight/replaying.
         */
        val readOnArrival: Boolean = false,
        /** Number of times `checkSyncRow` deferred judging this expectation while an arrival read was pending. */
        var arrivalReadDeferredCount: Int = 0,
        /** Timestamp of the first `checkSyncRow` deferral for `;arrival_read_defer_ms=`. */
        var arrivalReadFirstDeferredAt: Long? = null,
        /** Highest pending/held arrival read seq observed when deferring (`;held_read_seq=`). */
        var arrivalReadHeldSeq: Long? = null,
        /**
         * Hard cap deadline (`at + ActivitySyncRowArrivalReadMaxWaitMillis`) carried across live updates so
         * continuous chatter on an open conversation can never keep deferring past 10 seconds.
         */
        var arrivalReadDeferDeadline: Long? = null,
    )

    /**
     * #raft-architecture:#67 (Tenny 033d9f4b / AndyLok 979bf981): active partial read (`readSeq < latestActivitySeq`)
     * for which mobile intentionally kept the older higher unread count until the server computes the exact remaining
     * count. [startedAtMillis] is preserved across repeated partial reads so `;partial_read_age_ms=` measures the
     * full dwell time on the stale count.
     */
    private data class PartialReadPending(
        val readSeq: Long,
        val startedAtMillis: Long,
    )

    private data class PartialReadEvaluation(
        val ageMillis: Long,
        val adoptedMatches: Boolean,
        val settledAsNoop: Boolean,
        val detail: String,
        val clearAfterCheck: Boolean,
    )

    private class PendingServedAheadFollowup(
        val checkId: String,
        val entityId: String,
        val trigger: InboxRefreshTrigger,
        val rowExisted: Boolean,
        val field: ActivityInPlaceDriftField,
        val targetSeq: String?,
        val sampleRate: Int,
        val scope: String?,
        val reread: String?,
        val readAnchor: String?,
        val recordedAt: Long,
        val until: Long,
    ) {
        /** A covering answer came while the row here was past it, so it was not judged ([ActivityAuditNotJudgedCause.LocalAhead]). */
        var waitedLocalAhead: Boolean = false
    }

    private val expectations = LinkedHashMap<String, Expectation>()
    private val partialReads = LinkedHashMap<String, PartialReadPending>()
    private val servedAheadFollowups = LinkedHashMap<String, PendingServedAheadFollowup>()

    /**
     * `#raft-architecture:#81` (Tenny 8e6dea96): rows (by entity key) whose last check was an
     * `_up_to_answer` one and that no full judgment has followed yet. In memory only, never persisted
     * (lost with the process); capped at [ActivityInPlaceExpectationsCap], oldest first.
     */
    private val upToAnswerRows = LinkedHashSet<String>()
    private var noopChecks = 0L
    private var expiredAbsentChecks = 0L

    val isEmpty: Boolean
        get() = expectations.isEmpty()

    val hasServedAheadFollowups: Boolean
        get() = servedAheadFollowups.isNotEmpty()

    val hasPendingWork: Boolean
        get() = expectations.isNotEmpty() || servedAheadFollowups.isNotEmpty()

    fun nextServedAheadExpiryAtMillis(): Long? =
        servedAheadFollowups.values.minOfOrNull { it.until }

    fun hasPendingExpectation(scopeId: String): Boolean = scopeId in expectations

    fun isDeferredExpectation(scopeId: String): Boolean = (expectations[scopeId]?.arrivalReadDeferredCount ?: 0) > 0

    fun clear() {
        expectations.clear()
        partialReads.clear()
        servedAheadFollowups.clear()
        upToAnswerRows.clear()
    }

    /** The row waits for its full judgment after an `_up_to_answer` check: that check is never sampled out. */
    private fun awaitsFullJudgment(entityId: String): Boolean = entityId in upToAnswerRows

    /**
     * `#raft-architecture:#81`: an `_up_to_answer` check marks its row (a repeat keeps the one mark and
     * does not carry it). The row's next full judgment (a result in neither
     * [ActivityInPlaceUnjudgedResults] nor ending in [ActivityInPlaceUpToAnswerSuffix]) is sent with
     * sample rate 1 and `;after_up_to_answer=1`, and clears the mark.
     */
    private fun withUpToAnswerMark(check: ActivityInPlaceCheck): ActivityInPlaceCheck {
        if (check.result.endsWith(ActivityInPlaceUpToAnswerSuffix)) {
            upToAnswerRows.remove(check.entityId)
            upToAnswerRows.add(check.entityId)
            while (upToAnswerRows.size > ActivityInPlaceExpectationsCap) upToAnswerRows.remove(upToAnswerRows.first())
            return check
        }
        if (check.result in ActivityInPlaceUnjudgedResults || !upToAnswerRows.remove(check.entityId)) return check
        return check.copy(sampleRate = 1, outcomeDetail = check.outcomeDetail + ";after_up_to_answer=1")
    }

    /** A row patched in place by a live message. */
    fun notePatched(
        row: InboxItem,
        trigger: InboxRefreshTrigger,
        reread: String? = null,
        cause: String = "",
        readBefore: Boolean = false,
        readOnArrival: Boolean = false,
    ) {
        val scopeId = row.inPlaceScopeId() ?: return
        remember(
            scopeId,
            Expectation(
                trigger = trigger,
                existed = true,
                seq = row.latestActivitySeq,
                until = 0L,
                reread = reread,
                cause = cause,
                readBefore = readBefore,
                readOnArrival = readOnArrival,
            ),
        )
    }

    /** An unlisted followed thread inserted live in place from `thread:updated` (web `noteInsertedRow` + `noteInPlaceRow`). */
    fun noteInserted(
        row: InboxItem,
        trigger: InboxRefreshTrigger = InboxRefreshTrigger.ThreadReply,
        cause: String = "",
        readOnArrival: Boolean = false,
    ) {
        val scopeId = row.inPlaceScopeId() ?: return
        remember(
            scopeId,
            Expectation(
                trigger = trigger,
                existed = false,
                seq = row.latestActivitySeq,
                until = 0L,
                reread = ActivityInPlaceRereadInserted,
                cause = cause,
                readOnArrival = readOnArrival,
            )
        )
    }

    /** Web `noteInPlaceReadState`: a read state for [scopeId] arrived (read through [maxReadSeq]); the next check says so. */
    fun noteReadState(scopeId: String, maxReadSeq: Long? = null) {
        val expected = expectations[scopeId] ?: return
        expected.readState = true
        if (maxReadSeq != null) expected.readStateSeq = maxReadSeq
    }

    /**
     * #raft-architecture:#67 (report-android §7.2): this device predicted a read of [scopeId] to [target] (a seq, or
     * `all`) while its row was at [rowPosition]; the next check says so (`;pred_read=`).
     */
    fun notePredictedRead(scopeId: String, target: String, rowPosition: String?) {
        expectations[scopeId]?.predRead = "$target/${rowPosition ?: "-"}"
    }

    /** #raft-architecture:#67 (report-android §7.2): this device's read of [scopeId] was acked at [maxReadSeq] (`;ack=`). */
    fun noteReadAck(scopeId: String, maxReadSeq: Long, rowLatestSeq: Long? = null) {
        val expected = expectations[scopeId]
        val expectationSeq = expected?.seq?.toLongOrNull()
        if (expected != null) {
            expected.ack = maxReadSeq
            if (expectationSeq != null && maxReadSeq >= expectationSeq) {
                expected.arrivalReadDropped = null
                partialReads.remove(scopeId)
            }
        }
        // Clear pending partial read even when no live expectation exists, if the ack covers the row's latest seq.
        if (rowLatestSeq != null && maxReadSeq >= rowLatestSeq) {
            partialReads.remove(scopeId)
        }
    }

    /**
     * Prunes a pending partial-read entry when a non-stale served row arrives — including when
     * [hasPendingWork] is false — so settled partial reads cannot linger and misclassify later conflicts.
     */
    fun reconcilePartialReadSettled(
        scopeId: String,
        servedUnreadCount: Int,
        servedHasMention: Boolean,
        servedReadSeq: String?,
    ) {
        val pending = partialReads[scopeId] ?: return
        val now = nowMillis()
        val expired = now - pending.startedAtMillis > ActivityPartialReadMaxAgeMillis
        val servedCoversPartial = servedReadSeq?.toLongOrNull()?.let { it >= pending.readSeq } == true
        if (expired || servedCoversPartial || (servedUnreadCount == 0 && !servedHasMention)) {
            partialReads.remove(scopeId)
        }
    }

    /**
     * #raft-architecture:#67 (Tenny 033d9f4b / AndyLok 979bf981): records that a partial read (`readSeq < rowSeq`)
     * left [scopeId] holding its prior unread count until the server computes the remaining count. Keeps the first
     * [startedAtMillis] so `;partial_read_age_ms=` reports the full time spent on the old number.
     */
    fun notePartialReadPending(scopeId: String, readSeq: Long) {
        val now = nowMillis()
        val existing = partialReads.remove(scopeId)
        partialReads[scopeId] =
            if (existing != null) {
                existing.copy(readSeq = maxOf(existing.readSeq, readSeq))
            } else {
                PartialReadPending(readSeq = readSeq, startedAtMillis = now)
            }
        while (partialReads.size > ActivityInPlaceExpectationsCap) {
            partialReads.remove(partialReads.keys.first())
        }
    }

    /** Clears any pending partial-read tag for [scopeId] (e.g. once a full read, Done, or Mark Unread replaces it). */
    fun clearPartialReadPending(scopeId: String) {
        partialReads.remove(scopeId)
    }

    /** Clears all pending partial-read tags (e.g. Mark All Read). */
    fun clearAllPartialReads() {
        partialReads.clear()
    }

    /**
     * #raft-architecture:#67 (Tenny condition 3): a held read on arrival for [scopeId] was voluntarily dropped
     * before sending (`missed_messages` or `marked_unread`). Marks the pending expectation so its next check
     * carries `;arrival_read_dropped=<reason>` and is always emitted (sample rate 1).
     */
    fun noteArrivalReadDropped(scopeId: String, reason: String) {
        expectations[scopeId]?.arrivalReadDropped = reason
    }

    /** A live message for a row the list does not show: the re-read brings it; note whether it came. */
    fun noteAbsent(scopeId: String, trigger: InboxRefreshTrigger, seq: String?) {
        if (expectations[scopeId]?.hasLocalRow == true) return
        remember(scopeId, Expectation(trigger, existed = false, seq = seq, until = 0L))
    }

    /** Web `noteAbsentRereadSkipped`: an unlisted unfollowed thread whose re-read was skipped (conflict if a later answer shows it). */
    fun noteAbsentRereadSkipped(scopeId: String, trigger: InboxRefreshTrigger = InboxRefreshTrigger.ThreadReply, seq: String? = null) {
        if (expectations[scopeId]?.hasLocalRow == true) return
        remember(scopeId, Expectation(trigger, existed = false, seq = seq, until = 0L, reread = ActivityInPlaceRereadUnfollowed))
    }

    /** A `sync_inbox_rows` delete removed the row: clear any pending expectation and partial-read mark so it does not expire later. */
    fun noteSyncRowDeleted(scopeId: String) {
        expectations.remove(scopeId)
        partialReads.remove(scopeId)
    }

    private val Expectation.hasLocalRow: Boolean
        get() = existed || reread == ActivityInPlaceRereadInserted

    private fun remember(scopeId: String, expected: Expectation) {
        val now = nowMillis()
        // #raft-architecture:#67 (report-android §7.3): a read state that came before this patch is not forgotten.
        val earlier = expectations.remove(scopeId)
        val carryDeferral = earlier != null && earlier.arrivalReadDeferredCount > 0
        expectations[scopeId] =
            Expectation(
                trigger = expected.trigger,
                existed = expected.existed,
                seq = expected.seq,
                until = now + ActivityInPlaceCheckTtlMillis,
                reread = expected.reread,
                at = now,
                cause = expected.cause,
                readState = earlier?.readState == true,
                readStateSeq = earlier?.readStateSeq,
                readBefore = expected.readBefore,
                arrivalReadDropped = earlier?.arrivalReadDropped,
                readOnArrival = expected.readOnArrival,
                arrivalReadDeferredCount = if (carryDeferral) earlier!!.arrivalReadDeferredCount else 0,
                arrivalReadFirstDeferredAt = if (carryDeferral) earlier!!.arrivalReadFirstDeferredAt else null,
                arrivalReadHeldSeq = if (carryDeferral) earlier!!.arrivalReadHeldSeq else null,
                arrivalReadDeferDeadline = if (carryDeferral) earlier!!.arrivalReadDeferDeadline else null,
            )
        if (expectations.size <= ActivityInPlaceExpectationsCap) return
        expectations.entries.removeAll { (_, known) -> now > known.until }
        while (expectations.size > ActivityInPlaceExpectationsCap) {
            expectations.remove(expectations.keys.first())
        }
    }

    private fun evaluatePartialRead(
        scopeId: String,
        localRow: InboxItem,
        servedRow: InboxItem,
        adoptedRow: InboxItem?,
        servedReadSeq: String?,
        drift: List<String>,
        now: Long,
    ): PartialReadEvaluation? {
        val pending = partialReads[scopeId] ?: return null
        val ageMs = (now - pending.startedAtMillis).coerceAtLeast(0L)
        if (ageMs > ActivityPartialReadMaxAgeMillis) {
            partialReads.remove(scopeId)
            return null
        }
        // Fail closed: if the caller did not supply the post-merge adopted row, treat the row as unadopted (localRow).
        val adopted = adoptedRow ?: localRow
        val adoptedMatches = adopted.unreadCount == servedRow.unreadCount && adopted.hasMention == servedRow.hasMention
        // Partial-read lag can ONLY explain mobile staying at an older higher unread/mention count;
        // mobile having fewer unreads or missing a mention than the server stays a real conflict.
        val strictlyHigherOrEqualLocal =
            localRow.unreadCount >= servedRow.unreadCount && (localRow.hasMention || !servedRow.hasMention)
        val onlyUnreadMentionDrift = drift.isNotEmpty() && drift.all { it == "unread" || it == "mention" }
        val settledAsNoop = onlyUnreadMentionDrift && strictlyHigherOrEqualLocal && adoptedMatches
        val servedCoversPartial = servedReadSeq?.toLongOrNull()?.let { it >= pending.readSeq } == true
        val clearAfterCheck =
            adoptedMatches &&
                (servedCoversPartial ||
                    adopted.unreadCount < localRow.unreadCount ||
                    (!adopted.hasMention && localRow.hasMention) ||
                    (adopted.unreadCount == 0 && !adopted.hasMention))
        val detail =
            ";partial_read_pending=1;partial_read_age_ms=$ageMs;partial_read_converged=${if (adoptedMatches) 1 else 0}" +
                if (!adoptedMatches) {
                    ";adopted_unread=${adopted.unreadCount}" +
                        if (adopted.hasMention != servedRow.hasMention) ";adopted_mention=${if (adopted.hasMention) 1 else 0}" else ""
                } else {
                    ""
                }
        return PartialReadEvaluation(
            ageMillis = ageMs,
            adoptedMatches = adoptedMatches,
            settledAsNoop = settledAsNoop,
            detail = detail,
            clearAfterCheck = clearAfterCheck,
        )
    }

    private fun arrivalReadDeferralDetail(
        expected: Expectation,
        deferOutcome: String,
        now: Long,
    ): String {
        val deferMs = expected.arrivalReadFirstDeferredAt?.let { (now - it).coerceAtLeast(0L) } ?: 0L
        return ";arrival_read_pending=1" +
            ";arrival_read_deferred=${expected.arrivalReadDeferredCount}" +
            ";arrival_read_defer_ms=$deferMs" +
            ";arrival_read_defer_outcome=$deferOutcome" +
            (expected.arrivalReadHeldSeq?.let { ";held_read_seq=$it" } ?: "")
    }

    /**
     * Web `checkInPlaceDrift` (slock inboxInPlaceUnread.ts): a first-window answer of the All list,
     * newest first. Judges each noted row against what the answer puts on screen ([served], after the
     * local read/Done holds) and the list shown now ([local]); a row of a [readBehind] scope
     * ([servedReadBehindScopes]) waits for another answer. A note past the stale-list bound is sent as
     * `result=expired` (emitExpired). Every check carries `inbox.inplace.scope=list`, its `reread`,
     * the answer's [backend], `;age_ms=` and the [read]'s fetch reason and resume flag. A row the
     * answer leaves out that the per-row rule keeps ([liveMoved]: a live message moved it forward,
     * #raft-architecture:#66) is `result=absent` with `;keep=live_moved`: the view's lag, kept and
     * re-read, not drift. Returns the checks to send (all conflicts, sampled noops, every patched
     * row's expiry).
     */
    private fun rememberServedAheadFollowup(
        scopeId: String,
        checkId: String,
        entityId: String,
        trigger: InboxRefreshTrigger,
        rowExisted: Boolean,
        field: ActivityInPlaceDriftField,
        targetSeq: String?,
        sampleRate: Int,
        scope: String?,
        reread: String?,
        readAnchor: String? = null,
        now: Long,
    ) {
        servedAheadFollowups.remove(scopeId)
        servedAheadFollowups[scopeId] =
            PendingServedAheadFollowup(
                checkId = checkId,
                entityId = entityId,
                trigger = trigger,
                rowExisted = rowExisted,
                field = field,
                targetSeq = targetSeq,
                sampleRate = sampleRate,
                scope = scope,
                reread = reread,
                readAnchor = readAnchor,
                recordedAt = now,
                until = now + ActivityServedAheadFollowupTtlMillis,
            )
        if (servedAheadFollowups.size <= ActivityServedAheadFollowupsCap) return
        servedAheadFollowups.entries.removeAll { (_, pending) -> now > pending.until }
        while (servedAheadFollowups.size > ActivityServedAheadFollowupsCap) {
            servedAheadFollowups.remove(servedAheadFollowups.keys.first())
        }
    }

    /**
     * `#raft-architecture:#67` Rule 2: expires pending `served_ahead` follow-ups that exceeded the
     * 5-minute TTL (or all pending follow-ups when [forceAll] is true because Activity hid or went
     * to the background).
     */
    fun expireServedAheadFollowups(forceAll: Boolean = false): List<ActivityInPlaceCheck> {
        if (servedAheadFollowups.isEmpty()) return emptyList()
        val now = nowMillis()
        val expired = mutableListOf<ActivityInPlaceCheck>()
        val iterator = servedAheadFollowups.entries.iterator()
        while (iterator.hasNext()) {
            val (_, pending) = iterator.next()
            if (!forceAll && now <= pending.until) continue
            iterator.remove()
            expired += expiredServedAheadCheck(pending, now, backend = null, read = null, scope = pending.scope)
        }
        return expired
    }

    /**
     * `#raft-architecture:#67` Rule 2: settles a pending `served_ahead` follow-up for [scopeId]
     * when a subsequent row or `sync_inbox_rows` upsert covers that row. Call BEFORE [checkSyncRow]
     * / [checkRow] so a newly recorded `served_ahead` waits for the next pull.
     */
    fun settleServedAheadFollowupForRow(
        scopeId: String,
        localRow: InboxItem?,
        servedRow: InboxItem,
        readBehind: Boolean = false,
        scope: String = ActivityInPlaceScopeSyncRow,
        backend: String? = null,
        read: ActivityInPlaceRead? = null,
        jointNoAnchor: Boolean = false,
    ): ActivityInPlaceCheck? {
        val pending = servedAheadFollowups[scopeId] ?: return null
        val now = nowMillis()
        if (now > pending.until) {
            servedAheadFollowups.remove(scopeId)
            return expiredServedAheadCheck(pending, now, backend, read, scope)
        }
        if (pending.targetSeq != null && compareActivitySeq(servedRow.latestActivitySeq, pending.targetSeq) < 0) {
            return null
        }
        if (readBehind) return null
        // The row moved past this answer here (a live message it does not have): it cannot tell
        // whether the row converged, so the follow-up waits for a newer answer (or expires local_ahead).
        if (localRow.isAheadOf(servedRow)) {
            pending.waitedLocalAhead = true
            return null
        }
        val drift =
            if (localRow == null) {
                listOf("absent")
            } else {
                buildList {
                    if (servedRow.unreadCount != localRow.unreadCount) add("unread")
                    if (servedRow.hasMention != localRow.hasMention) add("mention")
                    if (localRow.latestActivitySeq != servedRow.latestActivitySeq) add("position")
                }
            }
        servedAheadFollowups.remove(scopeId)
        val converged = drift.isEmpty()
        val followupField = if (converged) pending.field else (classifyInPlaceDriftField(drift) ?: pending.field)
        val detail =
            if (localRow == null) {
                ";absent=1"
            } else {
                ";unread=${localRow.unreadCount}/${servedRow.unreadCount}" +
                    ";mention=${if (localRow.hasMention) 1 else 0}/${if (servedRow.hasMention) 1 else 0}" +
                    ";position=${localRow.latestActivitySeq ?: "-"}/${servedRow.latestActivitySeq ?: "-"}"
            }
        return servedAheadFollowupCheck(
            pending = pending,
            entityId = localRow?.key ?: servedRow.key,
            converged = converged,
            field = followupField,
            detail = detail,
            now = now,
            scope = scope,
            backend = backend,
            read = read,
            readAnchor = readAnchorOrNull(jointNoAnchor),
        )
    }

    /**
     * `#raft-architecture:#67` Rule 2: settles a pending `served_ahead` follow-up when
     * `sync_inbox_rows` deletes the row (both server and client now remove it, so it converged).
     */
    fun settleServedAheadFollowupDeleted(scopeId: String): ActivityInPlaceCheck? {
        val pending = servedAheadFollowups.remove(scopeId) ?: return null
        val now = nowMillis()
        val read = ActivityInPlaceRead(fetchReason = "sync_inbox_rows", resumed = false)
        if (now > pending.until) {
            return expiredServedAheadCheck(pending, now, backend = null, read = read, scope = ActivityInPlaceScopeSyncRow)
        }
        return servedAheadFollowupCheck(
            pending = pending,
            entityId = pending.entityId,
            converged = true,
            field = pending.field,
            detail = ";deleted=1",
            now = now,
            scope = ActivityInPlaceScopeSyncRow,
            backend = null,
            read = read,
        )
    }

    private fun settleServedAheadFollowupsForList(
        local: List<InboxItem>,
        served: List<InboxItem>,
        ahead: Set<String>,
        orderOf: (key: String) -> SharedOrder,
        readBehind: Set<String>,
        jointNoAnchor: Set<String>,
        backend: String?,
        read: ActivityInPlaceRead,
        liveMoved: (InboxItem) -> Boolean,
        now: Long,
    ): List<ActivityInPlaceCheck> {
        if (servedAheadFollowups.isEmpty()) return emptyList()
        val settled = mutableListOf<ActivityInPlaceCheck>()
        val iterator = servedAheadFollowups.entries.iterator()
        while (iterator.hasNext()) {
            val (scopeId, pending) = iterator.next()
            if (now > pending.until) {
                iterator.remove()
                settled += expiredServedAheadCheck(pending, now, backend, read, ActivityInPlaceScopeList)
                continue
            }
            val servedRow = served.firstOrNull { it.inPlaceScopeId() == scopeId }
            val localRow = local.firstOrNull { it.inPlaceScopeId() == scopeId }
            when {
                servedRow == null && localRow == null -> {
                    iterator.remove()
                    settled +=
                        servedAheadFollowupCheck(
                            pending = pending,
                            entityId = pending.entityId,
                            converged = true,
                            field = pending.field,
                            detail = ";both_absent=1",
                            now = now,
                            scope = ActivityInPlaceScopeList,
                            backend = backend,
                            read = read,
                            readAnchor = readAnchorOrNull(scopeId in jointNoAnchor),
                        )
                }
                servedRow == null && localRow != null -> {
                    if (liveMoved(localRow)) continue
                    iterator.remove()
                    settled +=
                        servedAheadFollowupCheck(
                            pending = pending,
                            entityId = localRow.key,
                            converged = false,
                            field = ActivityInPlaceDriftField.Position,
                            detail = ";absent=1",
                            now = now,
                            scope = ActivityInPlaceScopeList,
                            backend = backend,
                            read = read,
                            readAnchor = readAnchorOrNull(scopeId in jointNoAnchor),
                        )
                }
                servedRow != null -> {
                    if (pending.targetSeq != null && compareActivitySeq(servedRow.latestActivitySeq, pending.targetSeq) < 0) {
                        continue
                    }
                    if (scopeId in readBehind) continue
                    // The row moved past this answer here: wait for one that has its message (or expire local_ahead).
                    if (localRow.isAheadOf(servedRow)) {
                        pending.waitedLocalAhead = true
                        continue
                    }
                    val drift: List<String>
                    val detail: String
                    if (localRow == null) {
                        drift = listOf("absent")
                        detail = ";absent=1"
                    } else {
                        val (localIndex, servedIndex, behindCount) = orderOf(localRow.key)
                        drift =
                            buildList {
                                if (servedRow.unreadCount != localRow.unreadCount) add("unread")
                                if (servedRow.hasMention != localRow.hasMention) add("mention")
                                if (localIndex != servedIndex) add("order")
                                if (localRow.latestActivitySeq != servedRow.latestActivitySeq) add("position")
                            }
                        detail =
                            ";unread=${localRow.unreadCount}/${servedRow.unreadCount}" +
                                ";mention=${if (localRow.hasMention) 1 else 0}/${if (servedRow.hasMention) 1 else 0}" +
                                ";order=$localIndex/$servedIndex" +
                                ";position=${localRow.latestActivitySeq ?: "-"}/${servedRow.latestActivitySeq ?: "-"}" +
                                ";ahead=${ahead.size};behind=$behindCount"
                    }
                    iterator.remove()
                    val converged = drift.isEmpty()
                    val followupField = if (converged) pending.field else (classifyInPlaceDriftField(drift) ?: pending.field)
                    settled +=
                        servedAheadFollowupCheck(
                            pending = pending,
                            entityId = localRow?.key ?: servedRow.key,
                            converged = converged,
                            field = followupField,
                            detail = detail,
                            now = now,
                            scope = ActivityInPlaceScopeList,
                            backend = backend,
                            read = read,
                            readAnchor = readAnchorOrNull(scopeId in jointNoAnchor),
                        )
                }
            }
        }
        return settled
    }

    private fun servedAheadFollowupCheck(
        pending: PendingServedAheadFollowup,
        entityId: String,
        converged: Boolean,
        field: ActivityInPlaceDriftField,
        detail: String,
        now: Long,
        scope: String?,
        backend: String?,
        read: ActivityInPlaceRead?,
        readAnchor: String? = null,
    ): ActivityInPlaceCheck =
        ActivityInPlaceCheck(
            entityId = entityId,
            trigger = pending.trigger,
            rowExisted = pending.rowExisted,
            result = "served_ahead_followup",
            outcome = if (converged) ActivityInPlaceCheckOutcome.Noop else ActivityInPlaceCheckOutcome.Conflict,
            sampleRate = pending.sampleRate,
            outcomeDetail =
                "trigger=${pending.trigger.wireValue};existed=${if (pending.rowExisted) 1 else 0}" +
                    ";result=served_ahead_followup;converged=${if (converged) "true" else "false"}" +
                    ";field=${field.wireValue};check_id=${pending.checkId}${readAnchorDetail(readAnchor)}$detail" +
                    ";followup_rule=$ActivityServedAheadFollowupRule" +
                    (pending.reread?.let { ";reread=$it" } ?: "") +
                    ";age_ms=${now - pending.recordedAt}" +
                    (read?.detail ?: ""),
            timestampMillis = now,
            scope = scope,
            reread = pending.reread,
            backend = backend,
            fetchReason = read?.let { it.fetchReason ?: "none" },
            resumed = read?.resumed,
            field = field,
            checkId = pending.checkId,
            converged = converged,
            readAnchor = readAnchor,
        )

    private fun expiredServedAheadCheck(
        pending: PendingServedAheadFollowup,
        now: Long,
        backend: String?,
        read: ActivityInPlaceRead?,
        scope: String?,
    ): ActivityInPlaceCheck {
        val cause = if (pending.waitedLocalAhead) ActivityAuditNotJudgedCause.LocalAhead else ActivityAuditNotJudgedCause.FollowupMissing
        return ActivityInPlaceCheck(
            entityId = pending.entityId,
            trigger = pending.trigger,
            rowExisted = pending.rowExisted,
            result = "served_ahead_expired",
            outcome = ActivityInPlaceCheckOutcome.Noop,
            sampleRate = pending.sampleRate,
            outcomeDetail =
                "trigger=${pending.trigger.wireValue};existed=${if (pending.rowExisted) 1 else 0}" +
                    ";result=served_ahead_expired;cause=${cause.wireValue}" +
                    ";field=${pending.field.wireValue};check_id=${pending.checkId}${readAnchorDetail(pending.readAnchor)}" +
                    ";followup_rule=$ActivityServedAheadFollowupRule" +
                    (pending.reread?.let { ";reread=$it" } ?: "") +
                    ";age_ms=${now - pending.recordedAt}" +
                    (read?.detail ?: ""),
            timestampMillis = now,
            scope = scope,
            reread = pending.reread,
            backend = backend,
            notJudgedCause = cause,
            fetchReason = read?.let { it.fetchReason ?: "none" },
            resumed = read?.resumed,
            field = pending.field,
            checkId = pending.checkId,
            readAnchor = pending.readAnchor,
        )
    }

    fun check(
        local: List<InboxItem>,
        served: List<InboxItem>,
        readBehind: Set<String> = emptySet(),
        backend: String? = null,
        read: ActivityInPlaceRead = ActivityInPlaceRead(),
        liveMoved: (InboxItem) -> Boolean = { false },
        jointNoAnchor: Set<String> = emptySet(),
        readSeqsFor: (scopeId: String, servedReadSeq: String?) -> String = { _, _ -> "" },
        adopted: List<InboxItem>? = null,
        deferredPendingArrival: (scopeId: String, targetSeq: Long, servedReadSeq: String?) -> Long? = { _, _, _ -> null },
    ): List<ActivityInPlaceCheck> {
        if (!hasPendingWork) return emptyList()
        val now = nowMillis()
        val ahead = aheadOfServed(local, served)
        val behind = behindOfServed(local, served)
        val orderOf = { key: String -> sharedOrder(local, served, ahead, behind, key) }
        val checks =
            settleServedAheadFollowupsForList(
                local = local,
                served = served,
                ahead = ahead,
                orderOf = orderOf,
                readBehind = readBehind,
                jointNoAnchor = jointNoAnchor,
                backend = backend,
                read = read,
                liveMoved = liveMoved,
                now = now,
            ).toMutableList()
        val iterator = expectations.entries.iterator()
        while (iterator.hasNext()) {
            val (scopeId, expected) = iterator.next()
            val servedRow = served.firstOrNull { it.inPlaceScopeId() == scopeId }
            val localRow = local.firstOrNull { it.inPlaceScopeId() == scopeId }
            if (now > expected.until) {
                iterator.remove()
                // Done, read away or moved on since: nothing patched in place was left to judge.
                if (expected.hasLocalRow && (localRow == null || localRow.latestActivitySeq != expected.seq)) continue
                expiredCheck(localRow?.key ?: scopeId, expected, now, backend, read)?.let(checks::add)
                continue
            }
            var result: String
            var detail = ""
            var servedAheadDrift = false
            var driftList: List<String> = emptyList()
            var timedOutArrivalRead = false
            var partialRead: PartialReadEvaluation? = null
            if (!expected.hasLocalRow) {
                // Still absent: maybe the lag; wait. Arrived: the re-read was what showed it.
                if (servedRow == null) continue
                result = "appeared"
                driftList = listOf("appeared")
                detail = ";served_unread=${servedRow.unreadCount}"
            } else if (localRow == null || localRow.latestActivitySeq != expected.seq) {
                // Done, read away, or moved on since: nothing patched in place to judge.
                iterator.remove()
                continue
            } else if (servedRow == null) {
                result = "absent"
                driftList = listOf("absent")
                if (liveMoved(localRow)) detail = ";keep=live_moved"
            } else {
                val seqOrder = compareActivitySeq(servedRow.latestActivitySeq, expected.seq)
                if (seqOrder < 0) continue
                // Its read is behind the one accepted here: its count is from the older cursor.
                if (scopeId in readBehind) {
                    expected.readBehind += 1
                    continue
                }
                val (localIndex, servedIndex, behindCount) = orderOf(localRow.key)
                val drift =
                    buildList {
                        if (servedRow.unreadCount != localRow.unreadCount) add("unread")
                        if (servedRow.hasMention != localRow.hasMention) add("mention")
                        if (localIndex != servedIndex) add("order")
                    }
                driftList = drift
                // Web: an answer at a newer message than the patched row, that agrees on the unread,
                // the @ and the order (no row ahead of it here), is a match (`;served_ahead=1`).
                // Neighbours the answer has newer (`behind`) do not stand in the way: they are the
                // same lag of this list, not a row here past the answer.
                val servedAheadOnly = seqOrder > 0 && drift.isEmpty() && ahead.isEmpty()
                servedAheadDrift = seqOrder > 0 && !servedAheadOnly
                // If an active `checkSyncRow` arrival-read deferral is still within its 10s cap and the
                // arrival read is still pending, keep waiting rather than emitting a premature conflict.
                // Past the 10s cap, record `timedOutArrivalRead` so list check reports `timeout` consistently.
                val targetSeq = expected.seq?.toLongOrNull()
                if (!servedAheadDrift && drift.isNotEmpty() && expected.arrivalReadDeferredCount > 0 &&
                    expected.arrivalReadDropped == null && targetSeq != null
                ) {
                    val deadline = expected.arrivalReadDeferDeadline ?: (expected.at + ActivitySyncRowArrivalReadMaxWaitMillis)
                    val pendingSeq = deferredPendingArrival(scopeId, targetSeq, servedRow.readStateMaxReadSeq)
                    if (now < deadline) {
                        if (pendingSeq != null && pendingSeq >= targetSeq) {
                            continue
                        }
                    } else if (pendingSeq != null && pendingSeq >= targetSeq) {
                        timedOutArrivalRead = true
                    }
                }
                if (!servedAheadDrift) {
                    val adoptedRow = adopted?.firstOrNull { it.inPlaceScopeId() == scopeId }
                    partialRead =
                        evaluatePartialRead(
                            scopeId = scopeId,
                            localRow = localRow,
                            servedRow = servedRow,
                            adoptedRow = adoptedRow,
                            servedReadSeq = servedRow.readStateMaxReadSeq,
                            drift = drift,
                            now = now,
                        )
                }
                result =
                    when {
                        servedAheadDrift -> "served_ahead"
                        partialRead?.settledAsNoop == true -> ActivityPartialReadSettledResult
                        drift.isEmpty() -> "match"
                        else -> drift.joinToString("+")
                    }
                detail =
                    ";unread=${localRow.unreadCount}/${servedRow.unreadCount}" +
                        ";mention=${if (localRow.hasMention) 1 else 0}/${if (servedRow.hasMention) 1 else 0}" +
                        ";order=$localIndex/$servedIndex" +
                        ";ahead=${ahead.size}" +
                        ";behind=$behindCount" +
                        (if (servedAheadOnly) ";served_ahead=1" else "") +
                        readSeqsFor(scopeId, servedRow.readStateMaxReadSeq) +
                        (partialRead?.detail ?: "")
            }
            iterator.remove()
            if (partialRead?.clearAfterCheck == true) partialReads.remove(scopeId)
            val wasDeferred = expected.arrivalReadDeferredCount > 0
            if (servedAheadDrift) {
                val checkId = nextCheckId()
                val field = classifyInPlaceDriftField(driftList) ?: ActivityInPlaceDriftField.Position
                val entityId = localRow?.key ?: servedRow?.key ?: scopeId
                val rawDrift = if (driftList.isEmpty()) "ahead" else driftList.joinToString("+")
                val readAnchor = readAnchorOrNull(scopeId in jointNoAnchor)
                val deferSuffix =
                    if (wasDeferred) {
                        arrivalReadDeferralDetail(
                            expected,
                            deferOutcome = if (expected.arrivalReadDropped != null) ActivityArrivalReadDeferDropped else ActivityArrivalReadDeferConflict,
                            now = now,
                        )
                    } else {
                        ""
                    }
                rememberServedAheadFollowup(
                    scopeId = scopeId,
                    checkId = checkId,
                    entityId = entityId,
                    trigger = expected.trigger,
                    rowExisted = expected.existed,
                    field = field,
                    targetSeq = servedRow?.latestActivitySeq,
                    sampleRate = 1,
                    scope = ActivityInPlaceScopeList,
                    reread = expected.reread,
                    readAnchor = readAnchor,
                    now = now,
                )
                checks +=
                    ActivityInPlaceCheck(
                        entityId = entityId,
                        trigger = expected.trigger,
                        rowExisted = expected.existed,
                        result = "served_ahead",
                        outcome = ActivityInPlaceCheckOutcome.Noop,
                        sampleRate = 1,
                        outcomeDetail =
                            "trigger=${expected.trigger.wireValue};existed=${if (expected.existed) 1 else 0};result=served_ahead" +
                                "$detail;served_ahead_drift=$rawDrift;field=${field.wireValue};check_id=$checkId" +
                                readAnchorDetail(readAnchor) + deferSuffix +
                                webListSuffix(expected, now, readBehindAlways = false) + read.detail,
                        timestampMillis = now,
                        scope = ActivityInPlaceScopeList,
                        reread = expected.reread,
                        backend = backend,
                        fetchReason = read.fetchReason ?: "none",
                        resumed = read.resumed,
                        field = field,
                        checkId = checkId,
                        readAnchor = readAnchor,
                        arrivalReadPending = if (wasDeferred) true else null,
                    )
                continue
            }
            val agrees =
                result == "match" ||
                    result == ActivityPartialReadSettledResult ||
                    (result == "appeared" && expected.reread != ActivityInPlaceRereadUnfollowed)
            val entityId = localRow?.key ?: servedRow?.key ?: scopeId
            // Every conflict; one agreement in ActivityInPlaceNoopSample (counted, so exact over a session),
            // unless the row waits for its full judgment after `_up_to_answer`, had an arrival read dropped/deferred,
            // or carried an active partial read (all reported at sample rate 1).
            val sampled =
                agrees && !wasDeferred && expected.arrivalReadDropped == null && partialRead == null && !awaitsFullJudgment(entityId)
            if (sampled && noopChecks++ % ActivityInPlaceNoopSample != 0L) continue
            val conflictField = if (agrees) null else classifyInPlaceDriftField(driftList)
            val readAnchor = readAnchorOrNull(scopeId in jointNoAnchor)
            val deferSuffix =
                if (wasDeferred) {
                    val deferOutcome =
                        when {
                            expected.arrivalReadDropped != null -> ActivityArrivalReadDeferDropped
                            timedOutArrivalRead -> ActivityArrivalReadDeferTimeout
                            agrees -> ActivityArrivalReadDeferMatched
                            else -> ActivityArrivalReadDeferConflict
                        }
                    arrivalReadDeferralDetail(expected, deferOutcome = deferOutcome, now = now)
                } else {
                    ""
                }
            checks += withUpToAnswerMark(
                ActivityInPlaceCheck(
                    entityId = entityId,
                    trigger = expected.trigger,
                    rowExisted = expected.existed,
                    result = result,
                    outcome = if (agrees) ActivityInPlaceCheckOutcome.Noop else ActivityInPlaceCheckOutcome.Conflict,
                    sampleRate = if (sampled) ActivityInPlaceNoopSample else 1,
                    outcomeDetail =
                        "trigger=${expected.trigger.wireValue};existed=${if (expected.existed) 1 else 0};result=$result$detail" +
                            (conflictField?.let { ";field=${it.wireValue}" } ?: "") +
                            readAnchorDetail(readAnchor) + deferSuffix +
                            webListSuffix(expected, now, readBehindAlways = false) + read.detail,
                    timestampMillis = now,
                    scope = ActivityInPlaceScopeList,
                    reread = expected.reread,
                    backend = backend,
                    fetchReason = read.fetchReason ?: "none",
                    resumed = read.resumed,
                    field = conflictField,
                    converged = partialRead?.adoptedMatches,
                    readAnchor = readAnchor,
                    arrivalReadPending = if (wasDeferred) true else null,
                )
            )
        }
        return checks
    }

    /**
     * Tenny requirement (#proj-mobile:#163 818f094b): judge a pending in-place expectation for
     * [scopeId] against an incoming `sync_inbox_rows` upsert ([servedRow], after local read/Done
     * holds) before [localRow] is replaced. Without full `/api/channels/inbox` reloads, expectations
     * would otherwise sit unjudged for 90 s and expire. Emits with `scope = "sync_row"` (no list
     * order comparison because incremental sync carries only changed rows).
     */
    fun checkSyncRow(
        scopeId: String,
        localRow: InboxItem?,
        servedRow: InboxItem,
        readBehind: Boolean = false,
        jointNoAnchor: Boolean = false,
        /** #raft-architecture:#67 (Tenny 8797581b): [activityReadSeqDetail], appended where the row's values are. */
        readSeqs: String = "",
        adoptedRow: InboxItem? = null,
        servedReadSeq: String? = servedRow.readStateMaxReadSeq,
    ): ActivityInPlaceCheck? =
        when (
            val outcome =
                checkSyncRowWithDeferral(
                    scopeId = scopeId,
                    localRow = localRow,
                    servedRow = servedRow,
                    adoptedRow = adoptedRow,
                    servedReadSeq = servedReadSeq,
                    readBehind = readBehind,
                    jointNoAnchor = jointNoAnchor,
                    readSeqs = readSeqs,
                )
        ) {
            is ActivitySyncRowCheckOutcome.Emit -> outcome.check
            ActivitySyncRowCheckOutcome.None,
            is ActivitySyncRowCheckOutcome.Deferred -> null
        }

    /**
     * #raft-architecture:#67 (Tenny 2a490857 / 033d9f4b & AndyLok 979bf981): `checkSyncRow` with bounded 10s
     * arrival-read deferral (`[ActivitySyncRowArrivalReadMaxWaitMillis]`, never extended for 5s/15s/45s backoff
     * replay) and non-exempt partial-read tagging (`;partial_read_pending=1;partial_read_age_ms=<ms>`).
     *
     * Every deferred settlement (`matched` / `timeout` / `conflict` / `dropped`), every `arrival_read_dropped`,
     * and every `partial_read_pending` check is emitted at `sampleRate = 1`.
     */
    fun checkSyncRowWithDeferral(
        scopeId: String,
        localRow: InboxItem?,
        servedRow: InboxItem,
        adoptedRow: InboxItem? = null,
        servedReadSeq: String? = servedRow.readStateMaxReadSeq,
        readBehind: Boolean = false,
        jointNoAnchor: Boolean = false,
        /** #raft-architecture:#67 (Tenny 8797581b): [activityReadSeqDetail], appended where the row's values are. */
        readSeqs: String = "",
        /**
         * Highest seq of a pending/in-flight/replaying (or newly acked but read-model-behind) arrival read for
         * [scopeId]; null when none covers the row. Only considered when `expected.readOnArrival == true`.
         */
        pendingArrivalReadSeq: Long? = null,
        /** False when settling at the 10s hard cap, on arrival-read drop, or on post-ack re-check. */
        allowDeferral: Boolean = true,
        /** Explicit `arrival_read_defer_outcome` override (`timeout` or `dropped`) when settled externally. */
        deferOutcomeOverride: String? = null,
    ): ActivitySyncRowCheckOutcome {
        val expected = expectations[scopeId] ?: return ActivitySyncRowCheckOutcome.None
        val now = nowMillis()
        val read = ActivityInPlaceRead(fetchReason = "sync_inbox_rows", resumed = false)
        val forcedSettle = deferOutcomeOverride != null
        if (!forcedSettle && now > expected.until) {
            expectations.remove(scopeId)
            if (expected.hasLocalRow && (localRow == null || localRow.latestActivitySeq != expected.seq)) {
                return ActivitySyncRowCheckOutcome.None
            }
            return expiredCheck(
                localRow?.key ?: servedRow.key,
                expected,
                now,
                backend = null,
                read = read,
                scope = ActivityInPlaceScopeSyncRow,
            )?.let(ActivitySyncRowCheckOutcome::Emit) ?: ActivitySyncRowCheckOutcome.None
        }
        val result: String
        val detail: String
        var servedAheadDrift = false
        var driftList: List<String> = emptyList()
        var timedOutArrivalRead = false
        var partialRead: PartialReadEvaluation? = null
        if (!expected.hasLocalRow) {
            result = "appeared"
            driftList = listOf("appeared")
            detail = ";served_unread=${servedRow.unreadCount}"
        } else if (localRow == null || (!forcedSettle && localRow.latestActivitySeq != expected.seq)) {
            expectations.remove(scopeId)
            return ActivitySyncRowCheckOutcome.None
        } else {
            val seqOrder =
                if (forcedSettle) {
                    0
                } else {
                    compareActivitySeq(servedRow.latestActivitySeq, expected.seq)
                }
            if (seqOrder < 0) return ActivitySyncRowCheckOutcome.None
            if (!forcedSettle && readBehind) {
                expected.readBehind += 1
                return ActivitySyncRowCheckOutcome.None
            }
            val drift =
                buildList {
                    if (servedRow.unreadCount != localRow.unreadCount) add("unread")
                    if (servedRow.hasMention != localRow.hasMention) add("mention")
                }
            driftList = drift
            val servedAheadOnly = seqOrder > 0 && drift.isEmpty()
            servedAheadDrift = seqOrder > 0 && !servedAheadOnly
            val targetSeq = expected.seq?.toLongOrNull()
            if (!servedAheadDrift && drift.isNotEmpty() && expected.readOnArrival &&
                expected.arrivalReadDropped == null && targetSeq != null &&
                pendingArrivalReadSeq != null && pendingArrivalReadSeq >= targetSeq
            ) {
                val deadline = expected.arrivalReadDeferDeadline ?: (expected.at + ActivitySyncRowArrivalReadMaxWaitMillis)
                if (allowDeferral && now < deadline) {
                    expected.arrivalReadDeferredCount += 1
                    if (expected.arrivalReadFirstDeferredAt == null) expected.arrivalReadFirstDeferredAt = now
                    expected.arrivalReadHeldSeq = maxOf(expected.arrivalReadHeldSeq ?: pendingArrivalReadSeq, pendingArrivalReadSeq)
                    expected.arrivalReadDeferDeadline = deadline
                    return ActivitySyncRowCheckOutcome.Deferred(
                        scopeId = scopeId,
                        targetSeq = targetSeq,
                        heldReadSeq = expected.arrivalReadHeldSeq!!,
                        deadlineMillis = deadline,
                        deferredCount = expected.arrivalReadDeferredCount,
                    )
                }
                if (expected.arrivalReadHeldSeq == null) expected.arrivalReadHeldSeq = pendingArrivalReadSeq
                if (now >= deadline) timedOutArrivalRead = true
            }
            if (!servedAheadDrift && !forcedSettle) {
                partialRead =
                    evaluatePartialRead(
                        scopeId = scopeId,
                        localRow = localRow,
                        servedRow = servedRow,
                        adoptedRow = adoptedRow,
                        servedReadSeq = servedReadSeq,
                        drift = drift,
                        now = now,
                    )
            }
            result =
                when {
                    servedAheadDrift -> "served_ahead"
                    partialRead?.settledAsNoop == true -> ActivityPartialReadSettledResult
                    drift.isEmpty() -> "match"
                    else -> drift.joinToString("+")
                }
            detail =
                ";unread=${localRow.unreadCount}/${servedRow.unreadCount}" +
                    ";mention=${if (localRow.hasMention) 1 else 0}/${if (servedRow.hasMention) 1 else 0}" +
                    (if (servedAheadOnly) ";served_ahead=1" else "") + readSeqs +
                    (partialRead?.detail ?: "")
        }
        expectations.remove(scopeId)
        if (partialRead?.clearAfterCheck == true) partialReads.remove(scopeId)
        val wasDeferred = expected.arrivalReadDeferredCount > 0 || timedOutArrivalRead || deferOutcomeOverride != null
        if (servedAheadDrift) {
            val checkId = nextCheckId()
            val field = classifyInPlaceDriftField(driftList) ?: ActivityInPlaceDriftField.Unread
            val entityId = localRow?.key ?: servedRow.key
            val readAnchor = readAnchorOrNull(jointNoAnchor)
            val deferSuffix =
                if (wasDeferred) {
                    arrivalReadDeferralDetail(
                        expected,
                        deferOutcome =
                            deferOutcomeOverride
                                ?: if (expected.arrivalReadDropped != null) ActivityArrivalReadDeferDropped else ActivityArrivalReadDeferConflict,
                        now = now,
                    )
                } else {
                    ""
                }
            rememberServedAheadFollowup(
                scopeId = scopeId,
                checkId = checkId,
                entityId = entityId,
                trigger = expected.trigger,
                rowExisted = expected.existed,
                field = field,
                targetSeq = servedRow.latestActivitySeq,
                sampleRate = 1,
                scope = ActivityInPlaceScopeSyncRow,
                reread = expected.reread,
                readAnchor = readAnchor,
                now = now,
            )
            return ActivitySyncRowCheckOutcome.Emit(
                ActivityInPlaceCheck(
                    entityId = entityId,
                    trigger = expected.trigger,
                    rowExisted = expected.existed,
                    result = "served_ahead",
                    outcome = ActivityInPlaceCheckOutcome.Noop,
                    sampleRate = 1,
                    outcomeDetail =
                        "trigger=${expected.trigger.wireValue};existed=${if (expected.existed) 1 else 0};result=served_ahead" +
                            "$detail;served_ahead_drift=${driftList.joinToString("+")};field=${field.wireValue};check_id=$checkId" +
                            readAnchorDetail(readAnchor) + deferSuffix +
                            webListSuffix(expected, now, readBehindAlways = false) + read.detail,
                    timestampMillis = now,
                    scope = ActivityInPlaceScopeSyncRow,
                    reread = expected.reread,
                    backend = null,
                    fetchReason = read.fetchReason ?: "none",
                    resumed = read.resumed,
                    field = field,
                    checkId = checkId,
                    readAnchor = readAnchor,
                    arrivalReadPending = if (wasDeferred) true else null,
                )
            )
        }
        val agrees =
            result == "match" ||
                result == ActivityPartialReadSettledResult ||
                (result == "appeared" && expected.reread != ActivityInPlaceRereadUnfollowed)
        val entityId = localRow?.key ?: servedRow.key
        val sampled =
            agrees && !wasDeferred && expected.arrivalReadDropped == null && partialRead == null && !awaitsFullJudgment(entityId)
        if (sampled && noopChecks++ % ActivityInPlaceNoopSample != 0L) return ActivitySyncRowCheckOutcome.None
        val conflictField = if (agrees) null else classifyInPlaceDriftField(driftList)
        val readAnchor = readAnchorOrNull(jointNoAnchor)
        val deferSuffix =
            if (wasDeferred) {
                val deferOutcome =
                    deferOutcomeOverride
                        ?: when {
                            expected.arrivalReadDropped != null -> ActivityArrivalReadDeferDropped
                            timedOutArrivalRead -> ActivityArrivalReadDeferTimeout
                            agrees -> ActivityArrivalReadDeferMatched
                            else -> ActivityArrivalReadDeferConflict
                        }
                arrivalReadDeferralDetail(expected, deferOutcome = deferOutcome, now = now)
            } else {
                ""
            }
        return ActivitySyncRowCheckOutcome.Emit(
            withUpToAnswerMark(
                ActivityInPlaceCheck(
                    entityId = entityId,
                    trigger = expected.trigger,
                    rowExisted = expected.existed,
                    result = result,
                    outcome = if (agrees) ActivityInPlaceCheckOutcome.Noop else ActivityInPlaceCheckOutcome.Conflict,
                    sampleRate = if (sampled) ActivityInPlaceNoopSample else 1,
                    outcomeDetail =
                        "trigger=${expected.trigger.wireValue};existed=${if (expected.existed) 1 else 0};result=$result$detail" +
                            (conflictField?.let { ";field=${it.wireValue}" } ?: "") +
                            readAnchorDetail(readAnchor) + deferSuffix +
                            webListSuffix(expected, now, readBehindAlways = false) + read.detail,
                    timestampMillis = now,
                    scope = ActivityInPlaceScopeSyncRow,
                    reread = expected.reread,
                    backend = null,
                    fetchReason = read.fetchReason ?: "none",
                    resumed = read.resumed,
                    field = conflictField,
                    converged = partialRead?.adoptedMatches,
                    readAnchor = readAnchor,
                    arrivalReadPending = if (wasDeferred) true else null,
                )
            )
        )
    }

    /**
     * Web `outcomeDetail` past the result: `;reread=`, the event's cause, `;age_ms=` (since the row
     * was patched), `;read_state=` and `;read_behind=N` (when an answer was behind the read, and
     * always for an expired check), then `;read_before=1` when the live message was already read at the patch.
     */
    private fun webListSuffix(expected: Expectation, now: Long, readBehindAlways: Boolean): String =
        (expected.reread?.let { ";reread=$it" } ?: "") + expected.cause +
            (expected.arrivalReadDropped?.let { ";arrival_read_dropped=$it" } ?: "") +
            ";age_ms=${now - expected.at};read_state=${if (expected.readState) 1 else 0}" +
            (if (readBehindAlways || expected.readBehind > 0) ";read_behind=${expected.readBehind}" else "") +
            (if (expected.readBefore) ";read_before=1" else "") +
            // #raft-architecture:#67 (report-android §7.2): the reads around the patch, each only when known.
            (expected.predRead?.let { ";pred_read=$it" } ?: "") +
            (expected.ack?.let { ";ack=$it" } ?: "") +
            (expected.readStateSeq?.let { ";read_state_seq=$it" } ?: "")

    /**
     * Web `emitExpired`: a note no answer judged within the stale-list bound, `result=expired`,
     * outcome noop. Every patched row's (sample rate 1); one unlisted row's in [ActivityInPlaceNoopSample].
     */
    private fun expiredCheck(
        entityId: String,
        expected: Expectation,
        now: Long,
        backend: String?,
        read: ActivityInPlaceRead,
        scope: String = ActivityInPlaceScopeList,
    ): ActivityInPlaceCheck? {
        if (!expected.hasLocalRow && expiredAbsentChecks++ % ActivityInPlaceNoopSample != 0L) return null
        return ActivityInPlaceCheck(
            entityId = entityId,
            trigger = expected.trigger,
            rowExisted = expected.existed,
            result = "expired",
            outcome = ActivityInPlaceCheckOutcome.Noop,
            sampleRate = if (expected.hasLocalRow) 1 else ActivityInPlaceNoopSample,
            outcomeDetail =
                "trigger=${expected.trigger.wireValue};existed=${if (expected.existed) 1 else 0};result=expired" +
                    webListSuffix(expected, now, readBehindAlways = true) + read.detail,
            timestampMillis = now,
            scope = scope,
            reread = expected.reread,
            backend = backend,
            fetchReason = read.fetchReason ?: "none",
            resumed = read.resumed,
        )
    }

    /**
     * Web `checkRowAnswerDrift` (`inbox_row_position_v1`): a row re-read's answer judges its own row.
     * [served] (after the store's holds) against [local], the row shown when it came: unread, @ and
     * position (no order). Every conflict, one agreement in [ActivityInPlaceNoopSample] (the counter
     * the list check uses), trigger = why the row was read, scope `row`.
     *
     * An audit ([audit] set, trigger `position_audit`) always ends in one check. One whose row moved
     * before its answer (a newer live message, an answer) sends nothing yet and asks for a `moved`
     * follow-up (#raft-architecture:#67): the caller reads the row once more,
     * [ActivityAuditFollowupDelayMillis] later, and that answer judges it; a follow-up whose row moved
     * again too is `not_judged` / `moved` with `;followup=moved`. The caller that cannot schedule the
     * follow-up records the audit `not_judged` / `moved` itself, with the returned detail.
     *
     * An answer behind the row, whatever [trigger] (#raft-architecture:#81, Tenny option A; it was
     * audits only), judges [merged] (the row once the answer is taken: the answer plus the live
     * messages applied above it) instead: `match_up_to_answer` or the drift with `_up_to_answer`,
     * `;answer_behind=1;merged=U/P`, always sent, outcome noop even for a drift. Only an audit then asks for a `behind` follow-up,
     * judged in full; an audit follow-up whose answer is still behind is `not_judged` /
     * `answer_behind`. The row's next full judgment (here, by a list answer or by a sync row) is
     * always sent with `;after_up_to_answer=1` ([withUpToAnswerMark]). Returns the check to send
     * (null: none, or a sampled-out agreement) and the follow-up asked for, if any.
     */
    fun checkRow(
        local: InboxItem,
        served: InboxItem,
        trigger: InboxRefreshTrigger,
        backend: String?,
        audit: ActivityRowAudit?,
        merged: InboxItem?,
        mergeNote: String,
        jointNoAnchor: Boolean = false,
        /** #raft-architecture:#67 (Tenny 8797581b): the highest read this device has sent for the row's scope. */
        sentReadSeq: Long? = null,
        /** The read seq of the server's answer as it came (before the store's holds and the ledger). */
        servedReadSeq: String? = null,
        /** #raft-architecture:#67: true when [sentReadSeq] sits in the persisted outbox awaiting backoff replay. */
        pendingReplay: Boolean = false,
    ): Pair<ActivityInPlaceCheck?, ActivityAuditFollowupAsk?> {
        val localSeq = local.latestActivitySeq
        val servedSeq = served.latestActivitySeq
        val followup =
            activityAuditFollowupDetail(audit?.followup) +
                if (audit?.followup == ActivityAuditFollowupOrigin.ReadAck) ";recheck_attempt=${audit?.recheckAttempt}" else ""
        val detail =
            ";unread=${local.unreadCount}/${served.unreadCount}" +
                ";mention=${if (local.hasMention) 1 else 0}/${if (served.hasMention) 1 else 0}" +
                ";position=${localSeq ?: "-"}/${servedSeq ?: "-"}$followup${audit?.cause.orEmpty()}" +
                activityReadSeqDetail(sentReadSeq, servedReadSeq, pendingReplay = pendingReplay)
        if (audit?.moved == true) {
            if (audit.followup == null) return null to ActivityAuditFollowupAsk(ActivityAuditFollowupOrigin.Moved, detail)
            return notJudged(local, ActivityAuditNotJudgedCause.Moved, backend, detail) to null
        }
        val behind = localSeq != null && servedSeq != null && compareActivitySeq(servedSeq, localSeq) < 0
        if (behind && audit?.followup != null) return notJudged(local, ActivityAuditNotJudgedCause.AnswerBehind, backend, detail) to null
        val upToAnswer = behind && merged != null
        val judged = if (upToAnswer) merged!! else served
        val judgedSeq = judged.latestActivitySeq
        val now = nowMillis()
        val drift =
            buildList {
                if (judged.unreadCount != local.unreadCount) add("unread")
                if (judged.hasMention != local.hasMention) add("mention")
                if (localSeq != judgedSeq) add("position")
            }
        val servedAhead = localSeq != null && servedSeq != null && compareActivitySeq(servedSeq, localSeq) > 0
        val readAnchor = readAnchorOrNull(jointNoAnchor)
        if (servedAhead && drift.isNotEmpty()) {
            val checkId = nextCheckId()
            val field = classifyInPlaceDriftField(drift) ?: ActivityInPlaceDriftField.Position
            local.inPlaceScopeId()?.let { scopeId ->
                rememberServedAheadFollowup(
                    scopeId = scopeId,
                    checkId = checkId,
                    entityId = local.key,
                    trigger = trigger,
                    rowExisted = true,
                    field = field,
                    targetSeq = servedSeq,
                    sampleRate = 1,
                    scope = ActivityInPlaceScopeRow,
                    reread = ActivityInPlaceRereadPosition,
                    readAnchor = readAnchor,
                    now = now,
                )
            }
            return rowCheck(
                entityId = local.key,
                trigger = trigger,
                outcome = ActivityInPlaceCheckOutcome.Noop,
                result = "served_ahead",
                detail = "$detail;served_ahead_drift=${drift.joinToString("+")};field=${field.wireValue};check_id=$checkId",
                sampleRate = 1,
                backend = backend,
                notJudgedCause = null,
                now = now,
                field = field,
                checkId = checkId,
                readAnchor = readAnchor,
            ) to null
        }
        val agrees = drift.isEmpty()
        // #raft-architecture:#67 (Tenny 590bd425): the page's read of a message read on arrival may not have landed
        // when this answer was computed; the re-check is the verdict, so only a re-check that still disagrees is a
        // conflict. Nothing is sent now: the audit stays one check.
        if (!agrees && !upToAnswer && audit != null && audit.readUnacked && audit.followup == null) {
            return null to ActivityAuditFollowupAsk(ActivityAuditFollowupOrigin.ReadAck, detail)
        }
        // #raft-architecture:#67 (Tenny 8797581b, c8f9177b): the re-check's answer is behind this device's own read:
        // read once more, up to ActivityRecheckBehindMax re-checks; the last still behind is `behind_exhausted`. The
        // audit stays one check: nothing is sent for the re-checks before.
        if (!agrees && !upToAnswer && audit != null && audit.followup == ActivityAuditFollowupOrigin.ReadAck &&
            activityReadModelBehind(sentReadSeq, servedReadSeq, localSeq)
        ) {
            if (audit.recheckAttempt < ActivityRecheckBehindMax) {
                return null to ActivityAuditFollowupAsk(ActivityAuditFollowupOrigin.ReadAck, detail)
            }
            return notJudged(
                local,
                ActivityAuditNotJudgedCause.BehindExhausted,
                backend,
                "$detail;behind_exhausted=1",
            ) to null
        }
        val partialRead =
            if (!upToAnswer) {
                local.inPlaceScopeId()?.let { scopeId ->
                    evaluatePartialRead(
                        scopeId = scopeId,
                        localRow = local,
                        servedRow = judged,
                        adoptedRow = merged ?: served,
                        servedReadSeq = servedReadSeq,
                        drift = drift,
                        now = now,
                    )
                }
            } else {
                null
            }
        if (partialRead?.clearAfterCheck == true) {
            local.inPlaceScopeId()?.let(partialReads::remove)
        }
        val settledAgrees = agrees || partialRead?.settledAsNoop == true
        val sampled = settledAgrees && audit == null && !upToAnswer && partialRead == null && !awaitsFullJudgment(local.key)
        if (sampled && noopChecks++ % ActivityInPlaceNoopSample != 0L) return null to null
        val result =
            when {
                partialRead?.settledAsNoop == true -> ActivityPartialReadSettledResult
                drift.isEmpty() -> "match"
                else -> drift.joinToString("+")
            } + if (upToAnswer) "_up_to_answer" else ""
        val conflictField = if (settledAgrees) null else classifyInPlaceDriftField(drift)
        val fullDetail =
            detail +
                (partialRead?.detail ?: "") +
                (conflictField?.let { ";field=${it.wireValue}" } ?: "") +
                if (upToAnswer) ";answer_behind=1;merged=${judged.unreadCount}/${judgedSeq ?: "-"}$mergeNote" else ""
        val check =
            rowCheck(
                entityId = local.key,
                trigger = trigger,
                // A check up to an older answer is never a conflict, its drift included: read by its result (Tenny 56812907).
                outcome = if (settledAgrees || upToAnswer) ActivityInPlaceCheckOutcome.Noop else ActivityInPlaceCheckOutcome.Conflict,
                result = result,
                detail = fullDetail,
                sampleRate = if (sampled) ActivityInPlaceNoopSample else 1,
                backend = backend,
                notJudgedCause = null,
                now = now,
                field = conflictField,
                converged = partialRead?.adoptedMatches,
                readAnchor = readAnchor,
            )
        return withUpToAnswerMark(check) to if (upToAnswer && audit != null) ActivityAuditFollowupAsk(ActivityAuditFollowupOrigin.Behind, detail) else null
    }

    /**
     * Web `recordAuditNotJudged`: an audit that ends without a judgment. `activity:inplace_check`,
     * outcome noop, `result=not_judged`, `inbox.inplace.not_judged_cause`, trigger `position_audit`,
     * scope `row`, always sent. [row]: the row as the patch left it (or as shown).
     */
    fun notJudged(row: InboxItem, cause: ActivityAuditNotJudgedCause, backend: String? = null, detail: String = ""): ActivityInPlaceCheck =
        rowCheck(
            entityId = row.key,
            trigger = InboxRefreshTrigger.PositionAudit,
            outcome = ActivityInPlaceCheckOutcome.Noop,
            result = "not_judged",
            detail = ";cause=${cause.wireValue}$detail",
            sampleRate = 1,
            backend = backend,
            notJudgedCause = cause,
            now = nowMillis()
        )

    /** Web `emitCheck(rowCheckExpectation(...))`: existed, reread `position`, age 0, no read state. */
    private fun rowCheck(
        entityId: String,
        trigger: InboxRefreshTrigger,
        outcome: ActivityInPlaceCheckOutcome,
        result: String,
        detail: String,
        sampleRate: Int,
        backend: String?,
        notJudgedCause: ActivityAuditNotJudgedCause?,
        now: Long,
        field: ActivityInPlaceDriftField? = null,
        checkId: String? = null,
        converged: Boolean? = null,
        readAnchor: String? = null,
    ): ActivityInPlaceCheck =
        ActivityInPlaceCheck(
            entityId = entityId,
            trigger = trigger,
            rowExisted = true,
            result = result,
            outcome = outcome,
            sampleRate = sampleRate,
            outcomeDetail =
                "trigger=${trigger.wireValue};existed=1;result=$result$detail${readAnchorDetail(readAnchor)};reread=$ActivityInPlaceRereadPosition;age_ms=0;read_state=0",
            timestampMillis = now,
            scope = "row",
            reread = ActivityInPlaceRereadPosition,
            backend = backend,
            notJudgedCause = notJudgedCause,
            field = field,
            checkId = checkId,
            converged = converged,
            readAnchor = readAnchor,
        )

    /**
     * Web `aheadOfServed` (slock #14247): keys of the rows listed here at a newer message than the
     * answer has (a live message the view has not caught up with). The answer still sorts them at
     * their old place, so they are left out of the order comparison: a lagging neighbour does not
     * move the judged row.
     */
    private fun aheadOfServed(local: List<InboxItem>, served: List<InboxItem>): Set<String> = newerThan(local, served)

    /**
     * Web `behindServed` (slock #18963), the mirror of [aheadOfServed]: keys of the rows the answer
     * has at a newer message than the one listed here (a message this list has not received or
     * applied). The answer sorts them at their new place, the list here at their old one, so as
     * neighbours they too are left out of the order comparison ([sharedOrder]).
     */
    private fun behindOfServed(local: List<InboxItem>, served: List<InboxItem>): Set<String> = newerThan(served, local)

    /**
     * Web `newerThan`: keys of [rows] at a newer activity than [others] has them. A conversation row by
     * its message seq; an object row (an Artifact) has none, so by its activity time (slock#19542,
     * #raft-architecture:#94): a comment on an Artifact re-reads the list and the answer has its row
     * above the rows here, which moves no conversation row.
     */
    private fun newerThan(rows: List<InboxItem>, others: List<InboxItem>): Set<String> {
        val byKey = others.associateBy { it.key }
        return rows
            .asSequence()
            .filter { row ->
                val other = byKey[row.key] ?: return@filter false
                if (row.kind == InboxItemKind.Object) {
                    val at = row.latestActivityAt.epochMillisOrNull() ?: return@filter false
                    val otherAt = other.latestActivityAt.epochMillisOrNull() ?: return@filter false
                    other.kind == InboxItemKind.Object && at > otherAt
                } else {
                    row.isConversationRow() && other.isConversationRow() && compareActivitySeq(row.latestActivitySeq, other.latestActivitySeq) > 0
                }
            }
            .mapTo(HashSet()) { it.key }
    }

    /**
     * Web `orderOf` (slock #18963): [key]'s place among the rows both lists have, leaving out the
     * neighbours [ahead] here and those [behind] here (never [key] itself), and how many of the
     * latter were left out for it (`;behind=N`).
     */
    private fun sharedOrder(
        local: List<InboxItem>,
        served: List<InboxItem>,
        ahead: Set<String>,
        behind: Set<String>,
        key: String,
    ): SharedOrder {
        val compared = { other: String -> other !in ahead && (other == key || other !in behind) }
        val localKeys = local.asSequence().map { it.key }.filterTo(HashSet(), compared)
        val servedKeys = served.asSequence().map { it.key }.filterTo(HashSet(), compared)
        return SharedOrder(
            localIndex = sharedIndex(local, servedKeys, key),
            servedIndex = sharedIndex(served, localKeys, key),
            behindCount = behind.size - if (key in behind) 1 else 0,
        )
    }

    /** Index of [key] among the rows both lists have, so a row only one side lists does not shift it. */
    private fun sharedIndex(rows: List<InboxItem>, others: Set<String>, key: String): Int =
        rows.asSequence().map { it.key }.filter { it in others }.indexOf(key)

    /** The judged row's place in each list and the neighbours newer in the answer left out for it. */
    private data class SharedOrder(val localIndex: Int, val servedIndex: Int, val behindCount: Int)
}

/** An ISO-8601 time (an object row's `lastActivityAt`) as epoch millis; null when absent or unreadable. */
private fun String?.epochMillisOrNull(): Long? = this?.let { runCatching { Instant.parse(it).toEpochMilliseconds() }.getOrNull() }

/**
 * Web `takeServedAheadFollowup` `localAhead` (slock #18965): this row is at a newer message than [served]
 * has (a live message the answer does not have yet). An answer without a seq for the row judges as before.
 */
private fun InboxItem?.isAheadOf(served: InboxItem): Boolean {
    val localSeq = this?.latestActivitySeq ?: return false
    val servedSeq = served.latestActivitySeq ?: return false
    return compareActivitySeq(localSeq, servedSeq) > 0
}

/** Reads `k=v` from a semicolon-delimited `outcomeDetail` string, or null when absent. */
private fun String.outcomeDetailField(key: String): String? {
    var start = 0
    val prefix = "$key="
    while (start <= length) {
        val end = indexOf(';', start).let { if (it < 0) length else it }
        if (regionMatches(start, prefix, 0, prefix.length)) {
            return substring(start + prefix.length, end)
        }
        if (end == length) break
        start = end + 1
    }
    return null
}

/**
 * True when this check is already an audit follow-up (`;followup=behind` / `;followup=moved`, or the
 * older `;followup=1`) or a selected-read follow-up (`;selected_followup=1`).
 */
@RaftCoreInternalApi fun ActivityInPlaceCheck.isFollowupCheck(): Boolean =
    outcomeDetail.outcomeDetailField("followup") != null ||
        outcomeDetail.outcomeDetailField("selected_followup") == "1"

/**
 * `#triage:#245`, widened by #raft-architecture:#67 (Tenny ba1ec0e9: every conflict is re-checked): the served unread
 * count when this check is an initial (non-follow-up) unread or @ conflict, selected or not, whatever the local
 * count; null otherwise.
 */
@RaftCoreInternalApi fun ActivityInPlaceCheck.conflictRecheckServedUnreadOrNull(): Int? {
    if (outcome != ActivityInPlaceCheckOutcome.Conflict) return null
    if (isFollowupCheck()) return null
    val resultParts = result.removeSuffix("_up_to_answer").split('+')
    if ("unread" !in resultParts && "mention" !in resultParts) return null
    val unreadField = outcomeDetail.outcomeDetailField("unread") ?: return null
    val slash = unreadField.indexOf('/')
    if (slash <= 0 || slash >= unreadField.lastIndex) return null
    return unreadField.substring(slash + 1).toIntOrNull()
}

/**
 * `#triage:#245`: builds the ~30s follow-up `activity:inplace_check` after an unread/@ conflict. Always sent with
 * `sampleRate = 1` (never sampled out) and never emits trigger `position_audit`, preserving
 * `audits scheduled = checks with trigger position_audit`. Carries no conversation ID in `outcomeDetail` or flat
 * attributes.
 *
 * #raft-architecture:#67 (Tenny ba1ec0e9, 8797581b): the local side is the row shown at re-check time
 * ([localUnreadNow], [localMentionNow]; 0 when it is no longer listed), compared with the fresh answer: equal is a
 * `match`; different is a conflict, unless the answer is from a read model behind this device's own read
 * ([activityReadModelBehind] with [sentReadSeq], the answer's `readStateMaxReadSeq` and the row's position), which
 * is `not_judged` / `read_model_behind`.
 */
@RaftCoreInternalApi fun buildSelectedReadFollowupCheck(
    entityId: String,
    trigger: InboxRefreshTrigger,
    reread: String?,
    initialScope: String?,
    initialPosition: String?,
    initialServedUnread: Int,
    served: InboxItem,
    localUnreadNow: Int?,
    backend: String?,
    readStateArrived: Boolean,
    ageMillis: Long,
    nowMillis: Long,
    jointNoAnchor: Boolean = false,
    localMentionNow: Boolean? = null,
    localPositionNow: String? = null,
    sentReadSeq: Long? = null,
    pendingReplay: Boolean = false,
    followupReason: String = ActivitySelectedReadFollowupReason,
    /** #raft-architecture:#67 (Tenny c8f9177b): which re-check of the conflict this is (1 for the first). */
    recheckAttempt: Int = 1,
): ActivityInPlaceCheck {
    val followupTrigger = if (trigger == InboxRefreshTrigger.PositionAudit) InboxRefreshTrigger.Other else trigger
    val servedSeq = served.latestActivitySeq
    val servedUnread = served.unreadCount
    val servedMention = served.hasMention
    val servedAhead =
        initialPosition != null &&
            servedSeq != null &&
            compareActivitySeq(servedSeq, initialPosition) > 0
    val localUnread = localUnreadNow ?: 0
    val localMention = localMentionNow ?: false
    val drift =
        buildList {
            if (servedUnread != localUnread) add("unread")
            if (servedMention != localMention) add("mention")
        }
    val readModelBehind =
        drift.isNotEmpty() && activityReadModelBehind(sentReadSeq, served.readStateMaxReadSeq, localPositionNow ?: initialPosition)
    val behindCause =
        if (recheckAttempt >= ActivityRecheckBehindMax) ActivityAuditNotJudgedCause.BehindExhausted else ActivityAuditNotJudgedCause.ReadModelBehind

    val outcome: ActivityInPlaceCheckOutcome
    val result: String
    val extraDetail: String
    when {
        drift.isEmpty() -> {
            outcome = ActivityInPlaceCheckOutcome.Noop
            result = "match"
            extraDetail = if (servedAhead) ";served_ahead=1" else ""
        }
        readModelBehind -> {
            outcome = ActivityInPlaceCheckOutcome.Noop
            result = "not_judged"
            extraDetail =
                ";cause=${behindCause.wireValue}" + (if (servedAhead) ";served_ahead=1" else "") +
                    if (behindCause == ActivityAuditNotJudgedCause.BehindExhausted) ";behind_exhausted=1" else ""
        }
        else -> {
            outcome = ActivityInPlaceCheckOutcome.Conflict
            result = ((if (servedAhead) listOf("served_ahead") else emptyList()) + drift).joinToString("+")
            extraDetail = ""
        }
    }

    val readAnchor = readAnchorOrNull(jointNoAnchor)
    val rereadPart = reread?.let { ";reread=$it" } ?: ""
    val initialScopePart = initialScope?.let { ";initial_scope=$it" } ?: ""
    val outcomeDetail =
        "trigger=${followupTrigger.wireValue};existed=1;result=$result" +
            ";unread=$localUnread/$servedUnread" +
            ";mention=${if (localMention) 1 else 0}/${if (servedMention) 1 else 0}" +
            ";position=${initialPosition ?: "-"}/${servedSeq ?: "-"}" +
            "$extraDetail${activityReadSeqDetail(sentReadSeq, served.readStateMaxReadSeq, pendingReplay = pendingReplay)}" +
            "${readAnchorDetail(readAnchor)}$rereadPart$initialScopePart" +
            ";initial_served_unread=$initialServedUnread" +
            ";selected_followup=1;followup_reason=$followupReason;recheck_attempt=$recheckAttempt" +
            ";age_ms=${ageMillis.coerceAtLeast(0L)}" +
            ";read_state=${if (readStateArrived) 1 else 0}"

    return ActivityInPlaceCheck(
        entityId = entityId,
        trigger = followupTrigger,
        rowExisted = true,
        result = result,
        outcome = outcome,
        sampleRate = 1,
        outcomeDetail = outcomeDetail,
        timestampMillis = nowMillis,
        scope = ActivityInPlaceScopeRow,
        reread = reread,
        backend = backend,
        notJudgedCause = if (readModelBehind) behindCause else null,
        fetchReason = null,
        resumed = null,
        field = if (outcome == ActivityInPlaceCheckOutcome.Conflict) classifyInPlaceDriftField(drift) else null,
        readAnchor = readAnchor,
    )
}
