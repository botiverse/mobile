package build.raft.app.data

import build.raft.app.RaftCoreInternalApi

import build.raft.app.model.ActivityChanged
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.MessageNew
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ThreadUpdated
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.withContext

/** `X-Raft-Fetch-Reason`, the header web sends on whole-list Activity reads (packages/web listFetchReason.ts). */
@RaftCoreInternalApi const val RaftFetchReasonHeader = "X-Raft-Fetch-Reason"

/** `X-Raft-Fetch-Trigger` (shared `INBOX_REFRESH_TRIGGER_HEADER`, botiverse/slock #13126). */
@RaftCoreInternalApi const val RaftFetchTriggerHeader = "X-Raft-Fetch-Trigger"

/** `X-Raft-Fetch-Coalesced` (shared `INBOX_REFRESH_COALESCED_HEADER`): the requests one read stands for. */
@RaftCoreInternalApi const val RaftFetchCoalescedHeader = "X-Raft-Fetch-Coalesced"

/** The server records any larger count as this (server `INBOX_FETCH_COALESCED_CAP`); the app sends no more. */
@RaftCoreInternalApi const val RaftFetchCoalescedCap = 1000

/**
 * Why the app read the Activity list (`GET /api/channels/inbox`). The wire values are
 * web's `ListFetchReason` (botiverse/slock packages/web/src/store/listFetchReason.ts, server
 * `ACTIVITY_LIST_FETCH_REASONS`), plus `page` for every `offset > 0` page (slock #16583 /
 * #triage:#618); the server records these and files anything else under `other`. Only the header is
 * new: which reads happen, and when, is unchanged.
 */
enum class InboxFetchReason(val wireValue: String) {
    /** First load: app start, opening Activity, switching server. */
    Initial("initial"),
    /** After the socket reconnected, without a sync cursor. */
    Reconnect("reconnect"),
    /** The app or the Activity tab became visible again. */
    Visibility("visibility"),
    /** The sync stream asked for a full snapshot (reset, new cursor). */
    SyncReset("sync_reset"),
    /** A realtime event could not be applied in place (re-read). */
    RealtimeFallback("realtime_fallback"),
    /** The person asked for it: an action, a filter, a pull. */
    Manual("manual"),
    /** A sync change without the row's state (older server). */
    LegacyNoFields("legacy_no_fields"),
    /** A sync change the app did not patch in place. */
    SyncUnpatchable("sync_unpatchable"),
    /**
     * `mobile_inbox_inplace_v0`: the at-most-once-per-minute re-read of a visible list whose rows
     * live messages patched in place ([ActivityInPlaceReconcileIntervalMillis]). Mobile-only for
     * now: a server without it in `ACTIVITY_LIST_FETCH_REASONS` files it under `other`.
     */
    InPlaceReconcile("inplace_reconcile"),
    /**
     * Continuation / pagination page (`offset > 0`, both user `LoadMore` and `loadCanonicalDepth`
     * tail pages; botiverse/slock #16583 / #triage:#618, web parity). Sent without a trigger header
     * so whole-list reloads are counted cleanly as `fetch_kind=list AND fetch_reason != 'page'`.
     */
    Page("page"),
    /**
     * `inbox_row_position_v1`: not a list read. The per-row position rule re-reads only the rows it
     * cannot judge (`GET /channels/inbox?ids=`), web `position_reread` (server
     * `ACTIVITY_ROW_FETCH_REASONS`); its trigger says why ([InboxRefreshTrigger.AmbiguousSeq]...).
     */
    PositionReread("position_reread"),
    /**
     * `inbox_row_position_v1`: not a list read. One live message in [ActivityPositionAuditEvery]
     * applied in place with no re-read has its row read once (`?ids=`), and the answer judges it
     * (web `position_audit`, slock inboxRowPosition.ts `flushRowRereads`); trigger `position_audit`.
     */
    PositionAudit("position_audit"),
}

/**
 * Which realtime event made the app re-read the Activity list with reason
 * [InboxFetchReason.RealtimeFallback], sent as `X-Raft-Fetch-Trigger`. The first eight wire values
 * are exactly shared `INBOX_REFRESH_TRIGGERS` (botiverse/slock packages/shared/src/
 * inboxRefreshTrigger.ts, #13126), in its order. [Other] names an app re-read no shared value
 * describes (an edit, a task change, a reconnect catch-up, another device's read or Done, a local
 * fact landing mid-read, a stale-answer recovery); the server files it, like any unlisted value,
 * under `other`, apart from `unknown` (no header). Observability only: which reads happen, and
 * when, is unchanged.
 */
enum class InboxRefreshTrigger(val wireValue: String) {
    /** A new live message (`message:new`) moved a channel, DM or thread row. */
    MessageNew("message_new"),
    /** `message:new` for a message the Activity list already shows (a repeat delivery, my own send). */
    MessageEcho("message_echo"),
    /** A thread reply (`thread:updated`) moved a followed-thread row. */
    ThreadReply("thread_reply"),
    /** `thread:updated` applied after a thread-replies rebaseline snapshot (web only today). */
    ThreadReplyRebaseline("thread_reply_rebaseline"),
    /** `activity:changed`: first-party objects changed for this person. */
    ActivityChanged("activity_changed"),
    /** `dm:new`: a new DM was opened with this person. */
    DmNew("dm_new"),
    /** This device's thread read-all was persisted while Activity is loaded (web only today). */
    ReadPersisted("read_persisted"),
    /** The list answered still behind the newest live message; re-read. */
    CatchUpRetry("catch_up_retry"),
    /** An app re-read none of the shared values describes. */
    Other("other"),
    // `inbox_row_position_v1`: why a row re-read ([InboxFetchReason.PositionReread]) was asked for
    // (shared `INBOX_REFRESH_TRIGGERS`, same wire values); [RowMissing] is the list read that follows
    // a row re-read whose answer left out a listed row.
    /** A live message at or below its row's delivered position that this client had not applied. */
    AmbiguousSeq("ambiguous_seq"),
    /** An answer arrived after a commit-order inversion on the row. */
    RowInversion("row_inversion"),
    /** An event for a row without a position. */
    RowNullPosition("row_null_position"),
    /** A live message the unread predicate cannot judge (a system line without its provenance, no seq). */
    RowUnjudged("row_unjudged"),
    /** A read below the row's shown position, or of a mention-only row: it cannot be split here. */
    RowPartialRead("row_partial_read"),
    /** A row re-read's answer left out a listed row: the list is re-read (`realtime_fallback`). */
    RowMissing("row_missing"),
    /** `thread:updated` whose `replyCount` is more than one past the listed thread row's (web `reply_gap`): a list read, sent by the in-place path the position rule does not take (#raft-architecture:#81). */
    ReplyGap("reply_gap"),
    /** `inbox_row_position_v1`: `thread:updated` said the listed thread row missed replies; that row only is re-read. */
    RowReplyGap("row_reply_gap"),
    /** `inbox_row_position_v1`: the sampled audit read of a row a live message was applied to ([InboxFetchReason.PositionAudit]). */
    PositionAudit("position_audit"),
    /**
     * #triage:#632 (botiverse/slock #16816): `activity_done:updated` undone for a row the list does
     * not show: that row is asked for alone (`?ids=`, `position_reread`) and inserted from the answer.
     */
    RowUndone("row_undone"),
    /**
     * `task_waiting_on_you_v0` (botiverse/slock #16759 / #17085): `task:updated` put a new waiting
     * hold on the signed-in user for a listed task row, so that row (or the list when row position
     * is off) is re-read to pick up the server's `waiting` metadata.
     */
    TaskWaiting("task_waiting"),
    // #raft-architecture:#67 stage-2 observability: split former `other` fallbacks so stage-3
    // `inboxTotals` / `not_listed` can be verified per trigger.
    /** `hasMore=true` off-page row upsert/delete/insert whose effect on `totalUnreadCount` cannot be proved locally. */
    OffpageUnreadUncertain("offpage_unread_uncertain"),
    /** Remote Done for an unlisted row when unloaded pages may still hold unread, or `ApplyRemoteDone` cannot tell. */
    RemoteDoneOffpage("remote_done_offpage"),
    /** Remote read / mark-unread affecting an unlisted or uncovered scope. */
    RemoteReadOffpage("remote_read_offpage"),
    /** `NotificationLevelChanged` or `PerReceiverNotificationPrefsChanged` for the active server. */
    NotificationLevel("notification_level"),
    /** `ThreadFollowersUpdated` for a listed task conversation row. */
    ThreadFollowers("thread_followers"),
    /** `TaskDeleted` for a listed task conversation row. */
    TaskDeleted("task_deleted"),
    /** `RealtimeRefreshRequired` for `RealtimeRefreshScope.Reminders`. */
    Reminders("reminders"),
    /**
     * `slock#19098`: a reply into a thread/task conversation not held in the unread-only
     * followed-thread list reloading the followed-thread unread list (`followed_not_listed`).
     */
    FollowedNotListed("followed_not_listed"),
    /**
     * `slock#19098` / `#19099`: targeted `GET /channels/:id/threads?parentMessageIds=` read
     * asking whether this viewer follows the unlisted thread(s) before deciding to reload the list.
     */
    FollowedNotListedAsk("followed_not_listed_ask"),
}

/** The trigger a realtime event gives the Activity re-read it asks for. */
@RaftCoreInternalApi fun RealtimeEvent.inboxRefreshTrigger(): InboxRefreshTrigger =
    when (this) {
        is MessageNew -> InboxRefreshTrigger.MessageNew
        is ThreadUpdated -> InboxRefreshTrigger.ThreadReply
        // The sync stream hands its Activity refetch over as an `ActivityChanged` with source
        // `sync_<why>` (RaftSharedStoreProvider.refreshActivity): not the `activity:changed` socket event.
        is ActivityChanged ->
            if (source.startsWith("sync_")) InboxRefreshTrigger.Other else InboxRefreshTrigger.ActivityChanged
        is DirectMessageCreated -> InboxRefreshTrigger.DmNew
        else -> InboxRefreshTrigger.Other
    }

/**
 * The trigger of a throttled re-read: the FIRST one folded into it and how many requests it stands
 * for (>= 1, itself included), web `InboxRefreshTriggerCount`.
 */
@RaftCoreInternalApi data class InboxRefreshTriggerCount(val trigger: InboxRefreshTrigger, val coalesced: Int = 1)

/** Folds [next] into this: the first trigger stays, the counts add up (web `foldInboxRefreshTrigger`). */
@RaftCoreInternalApi fun InboxRefreshTriggerCount?.foldWith(next: InboxRefreshTriggerCount?): InboxRefreshTriggerCount? =
    when {
        this == null -> next
        next == null -> this
        else -> copy(coalesced = (coalesced + next.coalesced).coerceAtMost(RaftFetchCoalescedCap))
    }

/** Folds one more request asked for by [trigger]. */
@RaftCoreInternalApi fun InboxRefreshTriggerCount?.foldWith(trigger: InboxRefreshTrigger): InboxRefreshTriggerCount =
    foldWith(InboxRefreshTriggerCount(trigger))!!

/**
 * Carries the reason of the read being made down to the repository, which turns it into the header.
 * A context element, so the repository interfaces and their fakes keep their signatures.
 */
@RaftCoreInternalApi class InboxFetchReasonContext(
    val reason: InboxFetchReason,
    val trigger: InboxRefreshTriggerCount? = null
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<InboxFetchReasonContext>
}

/**
 * Runs [block] so the inbox reads it makes are labelled [reason]; a null [reason] leaves them
 * unlabelled. [trigger] is sent only when [reason] is [InboxFetchReason.RealtimeFallback] (web
 * `listFetchReasonHeaders`: a read whose final reason is another carries none).
 */
@RaftCoreInternalApi suspend fun <T> withInboxFetchReason(
    reason: InboxFetchReason?,
    trigger: InboxRefreshTriggerCount? = null,
    block: suspend () -> T
): T =
    if (reason == null) block() else withContext(InboxFetchReasonContext(reason, trigger)) { block() }

@RaftCoreInternalApi suspend fun currentInboxFetchReasonHeaders(): Map<String, String> =
    coroutineContext[InboxFetchReasonContext]?.let(::inboxFetchReasonHeaders).orEmpty()

@RaftCoreInternalApi fun inboxFetchReasonHeaders(context: InboxFetchReasonContext): Map<String, String> {
    val trigger =
        context.trigger?.takeIf {
            context.reason == InboxFetchReason.RealtimeFallback ||
                context.reason == InboxFetchReason.PositionReread ||
                context.reason == InboxFetchReason.PositionAudit
        }
        ?: return mapOf(RaftFetchReasonHeader to context.reason.wireValue)
    return mapOf(
        RaftFetchReasonHeader to context.reason.wireValue,
        RaftFetchTriggerHeader to trigger.trigger.wireValue,
        RaftFetchCoalescedHeader to trigger.coalesced.coerceIn(1, RaftFetchCoalescedCap).toString(),
    )
}

/**
 * The headers that only describe a read (the trigger and its count) and so do not make it a different
 * request: the in-flight GET single flight ([RaftInFlightGetDedupe]) leaves them out of its key, so
 * labelling a read never changes which reads are shared.
 */
@RaftCoreInternalApi val RaftFetchObservabilityHeaders: Set<String> =
    // `X-Raft-Prefetch` (#proj-mobile:#604) labels a read too: an open asking for the same page a
    // prefetch already has on the wire takes that answer instead of sending the read again.
    setOf(RaftFetchTriggerHeader, RaftFetchCoalescedHeader, RaftPrefetchHeader)

/**
 * The reason for a read the process unread summary store ([ProcessActivityUnreadStore]) makes, from
 * the `source` it logs for the request. Null for a source this map does not know (the header is then
 * left off and the server counts the read as `unknown`).
 */
@RaftCoreInternalApi fun activityUnreadSummaryFetchReason(source: String): InboxFetchReason? {
    // Strip the store's own suffixes ("<reason>:owner_ready", "<reason>:missing_epoch").
    val base = source.removeSuffix(":owner_ready").removeSuffix(":missing_epoch")
    return when {
        base == "ensure" ||
            base == "activity_route_attach" ||
            base == "thread_route_attach" ||
            base == "app_shell_server_ready" ||
            base == "server_switch" ||
            base == "server_ready" ||
            base == "invalidate:authenticated" -> InboxFetchReason.Initial
        base == "reconnect_after_socket_down" -> InboxFetchReason.Reconnect
        // onForeground("app_shell_<lifecycle event>")
        base.startsWith("app_shell_") || base == "app_foreground_return" -> InboxFetchReason.Visibility
        // The Activity list stopped owning the badge (its reset read failed or was stale).
        base == ActivityBadgeReleasedSummaryReason -> InboxFetchReason.Visibility
        base == "manual" || base == "manual_home_refresh" -> InboxFetchReason.Manual
        // "fact_reconcile": a realtime fact landed while a read was in flight, so the store reads again.
        base == "fact_reconcile" ||
            base.startsWith("invalidate:realtime:") || base.startsWith("invalidate:activity:") ->
            InboxFetchReason.RealtimeFallback
        // The person's own read / mark-unread actions (and their receipt outcome) change the count.
        base.startsWith("invalidate:read_prediction:") ||
            base.startsWith("invalidate:read_result:") ||
            base.startsWith("invalidate:read_failure:") ||
            base == "invalidate:read_ack" ||
            base.startsWith("invalidate:local_mark_unread:") ||
            base == "invalidate:conversation_read_all" -> InboxFetchReason.Manual
        // refreshActivity from the sync stream: "sync_changes" = rows changed, not patched in place;
        // "sync_<why>" / "inbox_reset_<why>" = the stream asked for a snapshot.
        base == "sync_changes" -> InboxFetchReason.SyncUnpatchable
        base.startsWith("sync_") || base.startsWith("inbox_reset_") -> InboxFetchReason.SyncReset
        else -> null
    }
}
