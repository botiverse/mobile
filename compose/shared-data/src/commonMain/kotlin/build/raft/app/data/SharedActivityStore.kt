package build.raft.app.data

import build.raft.app.RaftCoreInternalApi
import build.raft.app.data.realtime.ProcessRaftSocketDowntime
import build.raft.app.data.realtime.shouldRereadWithSocketDown

import build.raft.app.RaftScrollFrameSignal
import build.raft.app.activityRowTimeValue
import build.raft.app.isJointActivityRow
import build.raft.app.reportProjectionRowDropped
import build.raft.app.shownAuthorName
import build.raft.app.withKnownLatestDelegatedLabelsFrom
import build.raft.app.SharedThreadContentGeneration
import build.raft.app.SharedThreadFreshnessLedger
import build.raft.app.SharedThreadSummaryFact
import build.raft.app.model.ActivityChanged
import build.raft.app.model.ActivityDoneRowKind
import build.raft.app.model.ActivityDoneUpdated
import build.raft.app.model.ChannelId
import build.raft.app.model.parseRaftTimestampEpochMillisOrNull
import build.raft.app.model.ConversationKind
import build.raft.app.model.DirectMessageCreated
import build.raft.app.model.InboxItemKind
import build.raft.app.model.MemberId
import build.raft.app.model.MemberKind
import build.raft.app.model.MemberProfile
import build.raft.app.model.Message
import build.raft.app.model.MessageId
import build.raft.app.model.MessageNew
import build.raft.app.model.MessageSystemProvenance
import build.raft.app.model.MessageType
import build.raft.app.model.MessageUpdated
import build.raft.app.model.NotificationRetracted
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.model.PerReceiverReadStateScope
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.RealtimeRefreshRequired
import build.raft.app.model.RealtimeRefreshScope
import build.raft.app.data.realtime.RealtimeSocketEvents
import build.raft.app.model.ServerDeleted
import build.raft.app.model.ServerId
import build.raft.app.model.ServerMembershipRemoved
import build.raft.app.model.ServerSummary
import build.raft.app.model.SyncResumeResponse
import build.raft.app.model.TaskSummary
import build.raft.app.model.mentionsUser
import build.raft.app.model.ThreadFollowersUpdated
import build.raft.app.model.ThreadId
import build.raft.app.model.ThreadUpdated
import build.raft.app.model.threadIdentity
import build.raft.app.data.realtime.PerReceiverReadStateFactResult
import build.raft.app.data.realtime.PerReceiverStateVersionStore
import build.raft.app.network.sync.ReadStateV1Fact
import build.raft.app.network.sync.ReadStateV1ProductionCanary
import build.raft.app.network.sync.ReadStateV1ProductionDisposition
import build.raft.app.network.sync.ReadStateV1ProductionOwner
import build.raft.app.network.sync.SyncCoreLocalMessageWrite
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import build.raft.app.network.sync.SyncCoreViewerStateWrite
import build.raft.app.network.sync.SyncCoreViewerStateWriteCoordinator
import build.raft.app.network.sync.SyncCoreViewerWriteSource
import build.raft.app.network.sync.ReplyPreview
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Clock
import kotlin.time.TimeSource

private const val SharedActivityPageSize = 30
private val ArrivalReadDroppedSuffixRegex = Regex(";arrival_read_dropped=[^;]+")
private const val SharedActivityRefreshPageLimit = 100
private const val SharedActivityReplyPrewarmConcurrency = 2
private const val SharedActivityTailPrewarmDepthCap = 20
/**
 * artin #111, #proj-mobile:#743: a visible row's prewarm waits this long after it enters the viewport
 * before it may queue, so a fling through the list cancels it (the row scrolled away) before any
 * request goes out. A pressed row does not wait.
 */
private const val SharedActivityPrewarmSettleMillis = 250L

/**
 * #proj-mobile:#743: pressed rows loading at once, beside the visible ones. Two, so a press right after
 * another still loads ahead; a further one then waits for its open to ask.
 */
private const val SharedActivityPressedPrewarmConcurrency = 2

private data class ActivityRealtimeHighWater(
    val marker: MessageId?,
    val replyCount: Int,
    /**
     * The `message:new` seq the row was patched to. A thread row patched only by `thread:updated`
     * has none.
     */
    val seq: String? = null,
    /**
     * The patch stops holding over older served rows after this time (the stale-list bound,
     * [ActivityLocalMutationHoldMillis]): channel/DM rows (web `preserveNewerChannelActivity`) and
     * thread rows (web `ThreadActivityHighWater.until`, slock #14247).
     */
    val holdUntilMillis: Long? = null,
    /**
     * `mobile_inbox_inplace_v0`: the patch also moved the row's unread and mention, so a served row
     * still behind it keeps them (with the message fields) instead of dropping back.
     */
    val inPlaceUnread: Boolean = false,
    /**
     * Non-null while an optimistic local send (`SyncCoreLocalMessageWrite.OptimisticSendStaged`,
     * `dm:@artin:#188`) is in flight before HTTP 200 supplies the canonical `id` + `seq`.
     */
    val optimisticLocalMessageId: String? = null,
    /** Row `latestActivitySeq` before the optimistic send was staged; lets a newer canonical seq win. */
    val baselineSeq: String? = null,
)

/** What a live message did to the Activity row it names (`mobile_inbox_inplace_v0`). */
private enum class RealtimeRowPatch {
    /** The list has no row for it: only a re-read can add one. */
    Absent,
    /** The row took it in place (preview, unread, mention): no re-read. */
    Patched,
    /** The row already shows it or something newer: nothing to do. */
    Unchanged,
    /** The row exists but this frame cannot be applied in place (no seq to order it): re-read. */
    NeedsRead,
    /** `inbox_row_position_v1`: the row cannot be judged here; that one row is re-read (`?ids=`), not the list. */
    RowReread,
    /** #raft-architecture:#81: the row took the frame, but its reply count says replies were missed: the list is re-read (`reply_gap`). */
    ReplyGapRead,
}

/**
 * Who reads (`principalId`) and the conversation open on screen, which a live message there does
 * not make unread (web `liveActivityUnread`). [activeConversationId] is set only while a page reads
 * it on sight (shown, at its live tail, following the latest message, its read saved).
 * [readThrough]: the scope's accepted read seq (the per-receiver read checkpoint's `maxReadSeq`), null
 * where none is known (web `getAcceptedReadState`). [queuedReadSeqs]: the highest seq a read has queued
 * or in flight, by stream channel (web `getPendingReadSeq`).
 */
private class InPlaceUnreadContext(
    val principalId: String,
    val activeConversationId: String?,
    val readThrough: (String) -> Long? = { null },
    val queuedReadSeqs: Map<String, Long> = emptyMap(),
) {
    /**
     * #raft-architecture:#67 (web `liveActivityUnread`): a live message is read on arrival only when
     * its conversation is read on sight, or a read already queued passes its seq. Otherwise it counts
     * and lights its @ as the server does, until a read that passes it clears them.
     */
    fun readsOnArrival(streamChannelId: String, seq: Long?, snapshot: InboxSnapshot): Boolean {
        if (isActiveActivityConversation(streamChannelId, activeConversationId, snapshot)) return true
        val queued = queuedReadSeqs[streamChannelId] ?: return false
        return seq != null && seq >= 0L && queued >= seq
    }
}

/**
 * Web `liveMessageReadBefore` (#raft-architecture:#67, slock contract cases `live_at_or_below_read_seq_*`):
 * the row's accepted read (a read from another device can land before the message's `message:new`)
 * already covers [message], so it neither counts nor lights the @. The checkpoint keeps no Mark as Unread
 * flag; a counted mark rewinds its cursor, so a late message above it still counts. After a flag-only mark
 * (cursor kept) a late message at or below it stays uncounted here, as the server counts it; web and the
 * position path count it (the shared ceiling). Rare (Tenny ac2d6317).
 */
private fun InPlaceUnreadContext.readBefore(row: InboxItem, message: Message): Boolean {
    val seq = message.seq?.takeIf { it >= 0L } ?: return false
    val scopeId = row.activityRowScopeId() ?: return false
    val read = readThrough(scopeId) ?: return false
    return seq <= read
}

/**
 * Web `InboxLiveUnread` + `liveUnreadFields`: [counts] one more unread, [mention] the message
 * @-mentions the reader (a thread system line the server does not count still lights the @).
 */
private data class InPlaceLiveUnread(val counts: Boolean, val mention: Boolean, val judged: Boolean = true)

/**
 * The followed-thread unread rule (slock infra/risingwave/sql/070-followed-thread-stats-v3.sql,
 * web `UNCOUNTED_THREAD_SYSTEM_SUBTYPES`): these system lines never count on a thread row.
 */
/**
 * Web `threadSystemMessageCounts` (slock #14247 / #16667): a system message counts on a thread row
 * as the server counts it: not when the reader caused it, nor when [messageCountsAsUnreadActivity]
 * is false (history-only `countsUnread == false` or [ActivityUncountedSystemSubtypes]), and
 * never on a task conversation's row (its count is chat replies only). Without its provenance
 * ([provenance] null: the frame carried no `systemSubtype`, e.g. a `thread:updated` reply) it
 * cannot be judged and does not count; the re-read brings the server's count.
 */
private fun threadSystemMessageCounts(row: InboxItem, provenance: MessageSystemProvenance?, principalId: String): Boolean {
    if (row.isTaskConversation) return false
    if (provenance == null) return false
    if (
        !messageCountsAsUnreadActivity(
            provenance.countsUnread,
            provenance.systemSubtype,
            readerType = "user",
            agentOnly = provenance.agentOnly,
            quietForPeople = provenance.quietForPeople,
        )
    ) {
        return false
    }
    return !(provenance.causalActorType == "user" && provenance.causalActorId == principalId)
}

/**
 * Web `liveActivityUnread` + `liveUnreadFields`: a live message counts unless it is the reader's
 * own, it lands in the conversation open on screen, it is marked history-only (`countsUnread ==
 * false`, slock #16667), or the row is an unfollowed thread (the server counts none for it); a
 * system line on a thread row counts only as [threadSystemMessageCounts] says. A mention of the
 * reader still lights `@` even when `countsUnread == false`. Null: cannot tell here (a thread row
 * or reply without a seq), the row is re-read.
 */
private fun InPlaceUnreadContext.unreadFor(
    row: InboxItem,
    message: Message,
    snapshot: InboxSnapshot,
    provenance: MessageSystemProvenance?
): InPlaceLiveUnread? {
    val thread = row.kind == InboxItemKind.Thread
    if (thread && (row.latestActivitySeq == null || message.seq == null)) return null
    val streamChannelId = (message.channelId ?: message.threadChannelId)?.value ?: return null
    val live =
        message.author.id.value != principalId &&
            !readsOnArrival(streamChannelId, message.seq, snapshot) &&
            !row.isUnfollowedActivityThread
    val countsUnread =
        message.countsUnread &&
            provenance?.countsUnread != false &&
            provenance?.agentOnly != true &&
            !message.quietForPeople &&
            provenance?.quietForPeople != true
    val counts =
        live &&
            countsUnread &&
            !(thread && message.messageType == MessageType.System && !threadSystemMessageCounts(row, provenance, principalId))
    // Already read here (the shared rule's live message at or below the row's read seq).
    if (readBefore(row, message)) return InPlaceLiveUnread(counts = false, mention = false)
    return InPlaceLiveUnread(counts = counts, mention = live && message.mentions.mentionsUser(principalId))
}

private fun InboxItem.withLiveUnread(live: InPlaceLiveUnread?, messageId: MessageId): InboxItem {
    if (live == null || (!live.counts && !live.mention)) return this
    return copy(
        unreadCount = if (live.counts) unreadCount + 1 else unreadCount,
        firstUnreadMessageId = if (live.counts && unreadCount == 0) messageId else firstUnreadMessageId,
        hasMention = hasMention || live.mention,
        firstMentionMessageId = if (live.mention && !hasMention) messageId else firstMentionMessageId
    )
}

private fun InboxSnapshot.threadRowIndex(streamChannelId: ChannelId): Int =
    items.indexOfFirst { item ->
        item.kind == InboxItemKind.Thread &&
            (item.threadChannelId == streamChannelId || item.channelId == streamChannelId)
    }

/** The `thread:updated` frame's latest reply as the `message:new` it stands for. */
private fun ReplyPreview.toActivityLiveMessage(event: ThreadUpdated): Message {
    val kind =
        when (senderType.trim().lowercase()) {
            "agent" -> MemberKind.Agent
            "system" -> MemberKind.System
            "external", "external_projection" -> MemberKind.External
            else -> MemberKind.Human
        }
    return Message(
        id = MessageId(messageId),
        threadId = ThreadId(event.threadChannelId.value),
        channelId = event.threadChannelId,
        seq = seq,
        author =
            MemberProfile(
                id = MemberId(senderId),
                displayName = senderDisplayName?.takeIf { it.isNotBlank() } ?: senderName,
                handle = senderName,
                kind = kind
            ),
        timestampLabel = createdAt,
        body = content,
        messageType =
            if (kind == MemberKind.System || event.latestReplyMessageType == MessageType.System) {
                MessageType.System
            } else {
                MessageType.Chat
            },
        mentions = event.latestReplyMentions,
        delegatedBy = event.latestReplyDelegatedBy,
        deletedAt = if (event.latestReplyRetracted) event.lastReplyAt ?: createdAt else null,
        countsUnread = event.latestReplyCountsUnread,
        quietForPeople = event.latestReplyQuietForPeople,
    )
}

/**
 * [served] (the server's order, newest first) with each [held] row (in the order shown now) put above
 * the first served row older than it: a held row is the newest only until newer activity reaches
 * other rows, so it never goes back above a newer one (web sorts every row by the time it shows,
 * `sortInboxRowsByTime`). A served row with no readable time counts as older, like the web lists it
 * last; a held row with no readable time stays on top, as it was held before. Held rows going to the
 * same place keep their shown order unless their times disagree.
 */
@RaftCoreInternalApi fun activityRowsWithHeldRowsAtTheirTime(served: List<InboxItem>, held: List<InboxItem>): List<InboxItem> {
    if (held.isEmpty()) return served
    val servedTimes = served.map { item -> parseRaftTimestampEpochMillisOrNull(item.activityRowTimeValue()) }
    val heldBySlot =
        held
            .map { item -> item to parseRaftTimestampEpochMillisOrNull(item.activityRowTimeValue()) }
            .groupBy { (_, time) ->
                if (time == null) {
                    0
                } else {
                    servedTimes.indexOfFirst { servedTime -> servedTime == null || servedTime < time }
                        .takeIf { it >= 0 } ?: served.size
                }
            }
            .mapValues { (_, rows) -> rows.sortedByDescending { (_, time) -> time ?: Long.MAX_VALUE }.map { it.first } }
    return buildList(served.size + held.size) {
        served.forEachIndexed { index, item ->
            heldBySlot[index]?.let(::addAll)
            add(item)
        }
        heldBySlot[served.size]?.let(::addAll)
    }
}

/**
 * [revivedKey] (#triage:#244, web activityUnreadRevive.ts): the row Unread kept read this visit and
 * a live message brought back unread ([SharedActivityStore.reviveRetainedReadRowLocked]). An answer
 * that does not list that row is behind (the server does not have the message yet), not a filter
 * leaving it out; [channelId] is then the row's stream (a thread row's thread channel).
 */
private data class ActivityRealtimeCatchUpTarget(
    val channelId: ChannelId,
    val seq: String,
    val reopen: Boolean = false,
    val thread: Boolean = false,
    val revivedKey: String? = null,
    val messageId: MessageId? = null,
    val messageAtMillis: Long? = null,
    val isJoint: Boolean = false,
)

/**
 * #wg-mobile-sync:#619 (slock #20071, web `inboxPressedDone.ts`): a Done sent `asPressed` (a
 * system line arrived during the 8 s Undo wait) may cover less than the row showed, so unread is
 * cleared only once `activity_done:updated` names a canonical stored `position` that reaches every
 * seq this store knows for the conversation.
 */
private data class ActivityPressedDoneAwaiting(
    val generation: Long,
    val owner: ActivityOverlayOwner,
    val channelId: ChannelId,
    val shownLatestActivitySeq: String?,
    val taskId: build.raft.app.model.TaskId?,
    val unreadCount: Int,
    val followedRow: InboxItem?,
)

private data class ActivityDoneUpdatedOutcome(
    val reconcileJob: Job?,
    val settledPressedDone: ActivityPressedDoneAwaiting?,
)

/**
 * How long a pull joins a foreground refresh already in flight instead of restarting it. Older
 * loads may have hung across a background (see [ActivityRefreshCoalesceWindowMillis]); the pull
 * then supersedes them.
 */
@RaftCoreInternalApi const val ActivityPullJoinsInFlightRefreshWindowMillis: Long = 10_000L

/**
 * Ticket 67609860 (artin): a visible-route Refresh shows the Activity header indicator only when
 * the rows shown were last read at least this long ago (wall clock), like the app shell's
 * [build.raft.app.settings.AppShellResumeStaleRefreshMillis] resume backstop.
 */
@RaftCoreInternalApi const val ActivityHeaderRefreshStaleAfterMillis: Long = 60_000L

private data class ActivityRealtimeReconcileResult(
    val items: List<InboxItem>,
    val preserveTotalUnreadFloor: Boolean = false
)

data class ActivityReplyThreadPrewarmKey(
    val serverId: String,
    val parentChannelId: String,
    val parentMessageId: String,
    val threadChannelId: String,
    /**
     * artin #111: set for a channel / DM row ([build.raft.app.RaftThreadSurfaceKind.Channel] or
     * [build.raft.app.RaftThreadSurfaceKind.DirectMessage]) and a task conversation row
     * ([RaftTaskConversationChannelKind]); then [threadChannelId] is the conversation's own channel id,
     * the parent pair is blank, and [anchorMessageId] is the message the row opens at.
     * Null for a reply thread (the original marker).
     */
    val conversationSurfaceKind: String? = null,
    val anchorMessageId: String? = null,
) {
    val isConversation: Boolean
        get() = conversationSurfaceKind != null
}

data class ActivityReplyThreadPrewarmMarker(
    val key: ActivityReplyThreadPrewarmKey,
    // Owner-less content token: "did canonical content change since this marker was stamped".
    // The marker never selects a cached payload, so it carries no payload-cache owner.
    val contentGeneration: SharedThreadContentGeneration? = null,
    /** #proj-mobile:#743: the person's finger is on the row: loaded ahead of every visible-row prewarm. */
    val pressed: Boolean = false,
)

private const val MAX_WARM_ACTIVITY_SERVERS: Int = 8

class SharedActivityStore @RaftCoreInternalApi constructor(
    private var authStore: RaftAuthSessionStore,
    private var inboxRepository: InboxRepository,
    private var readReceiptRepository: ReadReceiptRepository,
    private var conversationRepository: ConversationRepository,
    private var memberRepository: MemberRepository? = null,
    private var serverMembersStore: SharedServerMembersStore? = null,
    private var tasksDataStore: SharedTasksDataStore? = null,
    // task #399: optional; resolves DM-parent thread rows' peer name from the
    // Home DM list (channels.name is not a reliable peer projection for DMs).
    private var channelRepository: ChannelRepository? = null,
    private val perReceiverStateVersionStore: PerReceiverStateVersionStore,
    private var readReceiptCoordinator: ReadReceiptCoordinator? = null,
    private var readReceiptOwnerFactory: ((String, String) -> ReadReceiptOwner)? = null,
    private var readStateV1Canary: ReadStateV1ProductionCanary? = null,
    private var prewarmReplyThread: suspend (ActivityReplyThreadPrewarmMarker) -> DataResult<Unit> = {
        DataResult.Empty(EmptyReason.NoMessages)
    },
    /**
     * True when the shared thread cache already holds this reply thread's content at its current
     * freshness generation. Only then may a queued prewarm be dropped because the user opened it.
     */
    private var replyThreadContentCached: suspend (ActivityReplyThreadPrewarmMarker) -> Boolean = { false },
    private var replyThreadFreshnessLedger: SharedThreadFreshnessLedger = SharedThreadFreshnessLedger(),
    // Shared with every visible thread page (owned by SharedThreadPayloadStore): while one is loading
    // its first content, reply prewarm does not START new loads.
    private var foregroundLoadGate: SharedForegroundLoadGate = SharedForegroundLoadGate(),
    // #proj-mobile:#743: the wait after a 429 of any prewarm. The loads write it; shared like the gate above.
    private var prewarmRateLimitPause: PrewarmRateLimitPause = PrewarmRateLimitPause(),
    /** The API base the account is signed in to: [prewarmRateLimitPause] is kept per account and environment. */
    private val apiEnvironmentId: () -> String = { "" },
    private val tailPrewarmDepthCap: Int = SharedActivityTailPrewarmDepthCap,
    private var persistSlices: List<MviPersistSlice<SharedActivityState, SharedActivityIntent>> = emptyList(),
    /**
     * The Filter menu's last choice per server (slock #11383): a server the store binds to
     * or switches to starts on it, and every pick is written back. Null keeps no choice
     * (every server starts on All, as before).
     */
    private val filterPreferences: ActivityFilterPreferenceRepository? = null,
    /** Workspace Artifacts: Done / Undo / Read / Unfollow on object rows. Null: those writes refresh instead. */
    private val activityObjectsRepository: ActivityObjectsRepository? = null,
    /** Activity Pins (`#proj-chat:#78`): synced on local Done/Unfollow/Read/Unread/MarkAllRead and overlaid with live rows. */
    private val activityPinsStore: SharedActivityPinsStore? = null,
    /** Whether `activity_pins_v0` is enabled for `serverId` (used for persisted `Pinned` filter fallback). */
    private val isActivityPinsEnabled: (serverId: String) -> Boolean = { false },
    onUnreadCountsChanged: () -> Unit = {},
    /**
     * Web #11687: how a thread's Unfollow from Activity ends, for Home's followed-thread unread
     * (the panel clears it when the person unfollows; this confirms or restores it).
     */
    onThreadUnfollowProjection: (SharedHomeIntent.ProjectThreadUnfollow) -> Unit = {},
    /**
     * `slock #16474`: following a thread or task conversation from Activity tells Home so a Lounge
     * is listed immediately or refreshed via `GET /channels/dm?include=lounges`.
     */
    onThreadFollowProjection: (SharedHomeIntent.NoteLoungeThreadFollowed) -> Unit = {},
    private var viewerStateWriteCoordinator: SyncCoreViewerStateWriteCoordinator? = null,
    onSummaryFact: (ActivityUnreadSummaryFact) -> Unit = {},
    onSummaryInvalidated: (ActivityUnreadSummaryInvalidation) -> Unit = {},
    /**
     * `inbox_row_position_v1`: the list stopped owning the badge (a reset read of it failed or
     * answered a remembered page): the summary reads it again ([ProcessActivityUnreadStore.refresh]).
     */
    private val onBadgeReleased: (serverId: String) -> Unit = {},
    private val scope: CoroutineScope,
    private var diagnosticsLogger: (String) -> Unit = {},
    /** Realtime-triggered refetch throttle window (leading + trailing); user loads are never throttled. */
    private val realtimeBackgroundRefreshIntervalMillis: Long = ActivityRealtimeBackgroundRefreshIntervalMillis,
    /**
     * The same window while the Activity surface is hidden ([SharedActivityIntent.SurfaceHidden]: another
     * tab, a pushed conversation). Null keeps [realtimeBackgroundRefreshIntervalMillis]. The process host
     * passes [ActivityHiddenRealtimeBackgroundRefreshIntervalMillis]: nobody sees the list then, and the
     * entry Refresh reads it anyway (feedback fb-52cc0499: 183 of 201 background re-reads of the 141 KB
     * first page ran while a conversation covered Activity).
     */
    private val hiddenRealtimeBackgroundRefreshIntervalMillis: Long? = null,
    /**
     * Incremental sync's reload ledger: the inbox read settles an Activity reload a sync change
     * asked for, so a failed one is read again by the next pull (#proj-mobile:#112). Null: no sync.
     */
    private val syncReloads: RaftSyncReloadLedger? = null,
    /** Monotonic clock for the throttle window and the local Done/read hold; injectable for virtual time. */
    private val nowMillis: () -> Long = activityMonotonicClock(),
    /**
     * Wall clock for [ActivityHeaderRefreshStaleAfterMillis]: the monotonic clock does not advance
     * while an iOS device sleeps, and the resume after a suspension is the refresh that must show.
     */
    private val nowEpochMillis: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /** See [ActivityRefreshCoalesceWindowMillis]. */
    private val refreshCoalesceWindowMillis: Long = ActivityRefreshCoalesceWindowMillis,
    /** Task #164: the backoff of the stale-Activity recovery read; injectable for virtual time. */
    staleRecoveryDelayMillis: (attempt: Int, retryAfterMillis: Long?) -> Long =
        { attempt, retryAfter -> raftStaleRecoveryDelayMillis(attempt, retryAfter) },
    private val localMutationHoldMillis: Long = ActivityLocalMutationHoldMillis,
    /**
     * The process is in the foreground ([RaftStaleReadRecoverySignals.foreground]). The realtime
     * background reconcile never reads while it is false; it owes one read for the return.
     */
    private val appForeground: StateFlow<Boolean> = RaftStaleReadRecoverySignals.foreground,
    private val beforeRealtimeHighWaterFold: () -> Unit = {},
    private val onRealtimePatchOwnerEntered: () -> Unit = {},
    private val onReadReceiptPredictionOwnerEntered: () -> Unit = {},
    /**
     * `mobile_inbox_inplace_v0` for the server the store is bound to (Inbox refresh step 4,
     * #triage 6db2bd32). Off (the default): every read is today's.
     */
    private val inboxInPlaceEnabled: (serverId: String) -> Boolean = { false },
    /**
     * The stream channels a page reads on sight now ([ConversationReadOnSight]; the app passes the
     * process registry). The shell's selected conversation is read on arrival only while one of
     * them is it. Null (the default): the selection alone decides, as before.
     */
    private val conversationsReadOnSight: () -> Set<String>? = { null },
    /**
     * #proj-mobile:#723: subscribes to each stream channel leaving [conversationsReadOnSight] (the app passes
     * [ConversationReadOnSight.addLeftListener]); returns the unsubscribe. A read held for that stream's
     * arrivals is sent at once.
     */
    private val subscribeReadOnSightLeft: ((String) -> Unit) -> (() -> Unit) = { {} },
    /**
     * #wg-mobile-sync:#582: the seq a read of a stream channel may not pass, while its page misses messages above it
     * ([ConversationReadOnSight.readThrough] in the app). Null: no limit.
     */
    private val readOnSightThrough: (streamChannelId: String) -> Long? = { null },
    /** See [ActivityInPlaceReconcileIntervalMillis]; injectable for virtual time. */
    private val inPlaceReconcileIntervalMillis: Long = ActivityInPlaceReconcileIntervalMillis,
    /**
     * `mobile_inbox_inplace_v0`: where each `activity:inplace_check` goes (web
     * `emitStateTransitionTrace`; [RaftClientTraceEvents.emitInPlaceCheck] in the app). Called under
     * the realtime owner lock: it must only queue.
     */
    private val inPlaceCheckSink: (serverId: String, check: ActivityInPlaceCheck) -> Unit = { _, _ -> },
    /**
     * `inbox_row_position_v1`: where each `activity:list_row_lowered` / `list_row_corrected` goes (web
     * `reportListRowsLowered`; [RaftClientTraceEvents.emitListRowLowered] in the app). Called under the
     * realtime owner lock: it must only queue.
     */
    private val listRowLoweredSink: (serverId: String, lowered: ActivityListRowLowered) -> Unit = { _, _ -> },
    /**
     * `#proj-o11y:#53` (web `slock #16943`): where `slock.activity.item_reappeared` and
     * `slock.activity.done_committed` go ([RaftClientTraceEvents.emitActivityDoneTrace] in the app).
     * Called under the realtime owner lock: it must only queue.
     */
    private val activityDoneTraceSink: (serverId: String, event: ActivityDoneTraceEvent) -> Unit = { _, _ -> },
    /**
     * #raft-architecture:#81: where each `activity:joint_remote_read` goes ([RaftClientTraceEvents.emitJointRemoteRead]
     * in the app). Called under the realtime owner lock: it must only queue.
     */
    private val jointRemoteReadSink: (serverId: String, event: ActivityJointRemoteRead) -> Unit = { _, _ -> },
    /**
     * #raft-architecture:#81: where each `activity:list_recovery` goes ([RaftClientTraceEvents.emitListRecovery] in
     * the app), one `armed` and one `result` per sampled round. Called under the realtime owner lock: it must only queue.
     */
    private val listRecoverySink: (serverId: String, event: ActivityListRecovery) -> Unit = { _, _ -> },
    /**
     * #raft-architecture:#81: the rate a list-recovery round is sampled at, read once when the round starts (the app
     * passes `trace_sample.`[ActivityListRecoveryTraceName], falling back to every round).
     */
    private val listRecoverySampleRate: (serverId: String) -> Double = { 1.0 },
    /** The draw [traceSampled] compares with [listRecoverySampleRate]; injectable for tests. */
    private val listRecoverySampleDraw: () -> Double = { kotlin.random.Random.nextDouble() },
    /** Mints a list-recovery round's id; injectable for tests. */
    private val listRecoveryRoundId: () -> String = ::randomActivityClientRequestId,
    /**
     * Where the 5 s `local_read` ack window's timer runs ([ActivityLocalReadAckHold]), added to
     * [scope]; injectable for tests. The window is measured with `delay` and `ack_delay_ms` with
     * [nowMillis].
     */
    localReadAckHoldContext: CoroutineContext = EmptyCoroutineContext,
    /**
     * `inbox_row_position_v1` for the server the store is bound to (#triage:#244, inbox redesign step
     * 2, web `rowPositionOn`). Read only where `mobile_inbox_inplace_v0` is on too: each listed row is
     * then kept by the shared per-row position rule ([reduceActivityRow]) instead of the timed
     * realtime hold, and a row it cannot judge is re-read alone (`?ids=`). Off (the default): every
     * path is today's.
     */
    private val inboxRowPositionEnabled: (serverId: String) -> Boolean = { false },
    /**
     * `people_activity_rows_v0` (`botiverse/slock` #17123): per server, default OFF. Passed as
     * `fullRule` to [quietLineLeavesRow] and `peopleActivityRows` to [activityRowLiveVerdict] /
     * [buildInsertedThreadRow] / [hiddenListMessageCounts].
     */
    private val peopleActivityRowsEnabled: (serverId: String) -> Boolean = { false },
    /**
     * Effective `activity_reply_line_v0` (`#wg-mobile-sync:#556`, botiverse/slock `#19378`/`#19397`)
     * for a server (combining the server flag with any entitled Diagnostics override via
     * [resolveEffectiveActivityReplyLineFlag]): default OFF. When OFF, live `thread:updated`,
     * retraction, hidden-for-me, and read updates perform zero extra reply-line state work.
     */
    private val activityReplyLineEnabled: (serverId: String) -> Boolean = { false },
    /** See [ActivityRowRereadDelayMillis]; injectable for virtual time. */
    private val rowRereadDelayMillis: Long = ActivityRowRereadDelayMillis,
    /** See [ActivitySelectedReadFollowupDelayMillis]; injectable for virtual time. */
    private val selectedReadFollowupDelayMillis: Long = ActivitySelectedReadFollowupDelayMillis,
    /**
     * A realtime event this list cannot settle from its own read, for the server it is bound to: a
     * live message or reply for a row it lacks (`activity_inplace result=absent`: the inbox read model
     * may not have the row yet) or a `notification:retract` (a row done or read in another session).
     * The app asks for one debounced incremental sync pull ([RaftSyncRealtimePull]). Called under the
     * realtime owner lock: it must only queue.
     */
    private val onSyncPullHint: (serverId: String, reason: String) -> Unit = { _, _ -> },
    /**
     * Activity rows in sync (#proj-mobile:#163; `sync_inbox_rows_v0`, retired fully on): when sync
     * pull is allowed for the server, `RealtimeRowPatch.Absent` and `DirectMessageCreated` rely on the coalesced
     * [RaftSyncRealtimePull] (`inbox_row` capability) instead of firing full `GET /api/channels/inbox`
     * reloads, and foreground returns rely on the foreground sync pull.
     */
    private val syncInboxRowsEnabled: (serverId: String) -> Boolean = { false },
    /**
     * Local metadata lookup for unlisted `thread:updated` frames (#proj-mobile:#163, web
     * `inboxThreadInsert.ts` / `inboxUnfollowedThreadReply.ts`): parent channel, parent message
     * author, and known follow / followed-thread metadata.
     */
    private val knownThreadContext: (
        serverId: String,
        threadChannelId: String,
        parentMessageId: String,
        parentChannelId: String?,
    ) -> ActivityUnlistedThreadContext = { _, _, _, _ -> ActivityUnlistedThreadContext() },
    /**
     * Defers hidden background-tab Activity projections while Home is actively scrolling
     * (#wg-mobile-feedback:#271). Injectable for tests.
     */
    private val isBackgroundProjectionDeferred: () -> Boolean = { RaftScrollFrameSignal.isHomeScrolling },
    private val awaitBackgroundProjectionWindow: suspend (wakeWhen: StateFlow<Boolean>) -> Unit = { wake ->
        RaftScrollFrameSignal.awaitHomeScrollSettled(cancelWhen = wake)
    },
    /**
     * #proj-o11y:#53 (slock #16951): where each `slock.activity.unread_state_flipped` event goes
     * ([RaftClientTraceEvents.emitActivityUnreadStateFlipped] in the app). Must only queue and never throw.
     */
    private val unreadFlipSink: (serverId: String, event: ActivityUnreadStateFlipped) -> Unit = { _, _ -> },
    /**
     * `task_waiting_on_you_v0` (botiverse/slock #16759 / #17085): per-server gate for re-reading
     * a listed task row when `task:updated` puts a new waiting hold on the signed-in user.
     */
    private val taskWaitingOnYouEnabled: (serverId: String) -> Boolean = { false },
    /** Mints `X-Raft-Client-Request-Id` for own Activity writes (slock `#17040`/`#17064`); injectable for tests. */
    private val activityClientRequestIdGenerator: () -> String = ::randomActivityClientRequestId,
    /**
     * Unified Message Sync Engine Phase 1b (RFC v7 §5/§7): receives fresh server-served [InboxItem]s
     * so isolated preview ingestion (`messagePreviewEntity` + `syncCursorEntity.knownReplyCount`)
     * runs strictly when `mobile_unified_message_store_v0` is enabled. Never invoked on offline
     * persisted snapshots.
     */
    private val onIngestActivityPreviews: ((serverId: String, accountId: String, items: List<InboxItem>) -> Unit)? = null,
    private val socketDownForMillis: (serverId: String) -> Long? = ProcessRaftSocketDowntime::downForMillis,
    /** Poll interval for `GET /api/read-mutations/frontier` after a `202` from `inbox/read-all` (`#triage:#988`). */
    private val pendingReadAllPollDelayMillis: Long = 1_000L,
    /** Max frontier poll attempts after a `202` from `inbox/read-all` before falling back to a refresh (`#triage:#988`). */
    private val pendingReadAllMaxPolls: Int = 45,
    /** Post-write catch-up window (same 90 s cap as single-row read hold) to suppress pre-read-all totals while RisingWave catches up (`#triage:#988`). */
    private val readAllPostWriteCatchUpMillis: Long = localMutationHoldMillis,
    /**
     * `#triage:#1019` (web `slock #20075`): where `slock.activity.read_all_settled` events go
     * ([RaftClientTraceEvents.emitActivityReadAllSettled] in the app). Must only queue and never throw.
     */
    private val activityReadAllTraceSink: (serverId: String, event: ActivityReadAllSettledEvent) -> Unit = { _, _ -> },
    /** Delay after a Mark all as read write is applied before judging leftover unread (`#triage:#1019`); injectable for virtual time. */
    private val readAllLeftoverCheckMillis: Long = ActivityReadAllLeftoverCheckMillis,
    /** Extra grace after the read-all total hold expires before judging (`#triage:#1019`); injectable for virtual time. */
    private val readAllLeftoverAfterHoldMillis: Long = ActivityReadAllLeftoverAfterHoldMillis,
    /** Optional process-wide canonical channel entity store (`#proj-mobile:#778`). */
    private val channelEntityStore: SharedChannelEntityStore? = null,
    /** `#triage:#1019`: shared process-scoped `X-Raft-Read-All-Position` token registry. */
    private val readAllPositionRegistry: ActivityReadAllPositionRegistry = ProcessActivityReadAllPositionRegistry,
) {
    private val _state = raftStoreState(SharedActivityState(), "SharedActivityStore")
    val state: StateFlow<SharedActivityState> = _state.asStateFlow()
    private val _readToggleNotices = MutableSharedFlow<RaftReadToggleNotice>(extraBufferCapacity = 4)

    /** One-shot notices of the row read toggles (the page shows them as a toast). */
    val readToggleNotices: SharedFlow<RaftReadToggleNotice> = _readToggleNotices.asSharedFlow()
    @RaftCoreInternalApi val presentationStore = SharedActivityPresentationStore()

    private var loadJob: Job? = null
    private var loadOutcome: CompletableDeferred<Boolean>? = null
    private var channelEntityObserveJob: Job? = null
    private var loadGeneration: Long = 0L
    /** [PerReceiverStateVersionStore.readStateAcceptMark] when the current list load started (only its answer is applied). */
    private var listReadMark: Long = 0L
    /** Task #164: the one pending recovery read while the shown Activity is stale. */
    private val staleRecovery =
        RaftStaleReadRecovery(
            scope = scope,
            label = "activity",
            diagnosticsLogger = { diagnosticsLogger(it) },
            delayMillis = staleRecoveryDelayMillis
        )
    /**
     * #raft-architecture:#81: [staleRecovery] is armed by a transient failure of the shown list's
     * reset read, not by a stale answer (the list is not marked stale).
     */
    @Volatile
    private var transientFailureRecovery = false
    /** #raft-architecture:#81 `;not_fresh=failed` facts: see [recordListReadFailure]. */
    @Volatile
    private var listReadFailedAtMillis: Long? = null
    @Volatile
    private var listReadFailureClass: String = "other"
    /** A recovery read [staleRecovery] started; its answer is the next one settled. */
    @Volatile
    private var recoveryReadPending = false
    /** [staleRecovery] is armed for a failed reset read (stale or transient). */
    @Volatile
    private var failureRetryArmed = false
    @Volatile
    private var failureRetryResult: String = "none"
    @Volatile
    private var failureRetryAttempts = 0
    /** #raft-architecture:#81: the list-recovery round in progress ([ActivityListRecovery]); null when none. */
    @Volatile
    private var listRecoveryRound: ActivityListRecoveryRound? = null
    /** Between [SharedActivityIntent.SurfaceHidden] and the next load the surface asks for. */
    // Written from the UI thread (dispatch), read by the reconcile loop under realtimeOwnerLock.
    @Volatile
    private var activitySurfaceHidden = false
    private var onUnreadCountsChanged: () -> Unit = onUnreadCountsChanged
    private var onThreadUnfollowProjection: (SharedHomeIntent.ProjectThreadUnfollow) -> Unit = onThreadUnfollowProjection
    private var onThreadFollowProjection: (SharedHomeIntent.NoteLoungeThreadFollowed) -> Unit = onThreadFollowProjection
    private var onSummaryFact: (ActivityUnreadSummaryFact) -> Unit = onSummaryFact
    private var onSummaryInvalidated: (ActivityUnreadSummaryInvalidation) -> Unit = onSummaryInvalidated
    // Local read / Done overlays: keep a confirmed mutation applied while the
    // lagging Activity view still serves the click-time activity marker.
    private val readOverlay = ActivityLocalMutationOverlay(nowMillis, localMutationHoldMillis)
    private data class ReadAllTotalHold(
        val generation: Long,
        val pending: Boolean,
        val expiresAtMillis: Long,
        val keptServerAnswer: Boolean = false,
        /** `#triage:#1019`: server-issued `X-Raft-Read-All-Position` token once write applied. */
        val position: String? = null,
        val positionExpiresAtMillis: Long = 0L,
        /** True while the server's latest first-page verdict for [position] is `pending`. */
        val serverPending: Boolean = false,
        val immediateRereads: Int = 0,
        val pendingBackoffAttempt: Int = 0,
        /** True when resumed from [readAllPositionRegistry] after a server switch. */
        val resumed: Boolean = false,
    ) {
        fun effectiveHoldExpiryMillis(): Long =
            if (serverPending && positionExpiresAtMillis > 0L) positionExpiresAtMillis else expiresAtMillis
    }
    private val readAllTotalHoldLock = SynchronizedObject()
    private val readAllTotalHolds = HashMap<ActivityOverlayOwner, ReadAllTotalHold>()
    private val lastMarkAllReadAtMillis = HashMap<ActivityOverlayOwner, Long>()
    private var nextReadAllHoldGeneration = 0L
    private var readAllPendingRetryJob: Job? = null

    private fun cancelReadAllPendingRetry() {
        val job =
            synchronized(readAllTotalHoldLock) {
                val existing = readAllPendingRetryJob
                readAllPendingRetryJob = null
                existing
            }
        job?.cancel()
    }

    private fun armReadAllTotalHold(
        owner: ActivityOverlayOwner?,
        pending: Boolean,
        ttlMillis: Long,
    ): Long {
        if (owner == null) return 0L
        cancelReadAllPendingRetry()
        return synchronized(readAllTotalHoldLock) {
            val generation = ++nextReadAllHoldGeneration
            val now = nowMillis()
            lastMarkAllReadAtMillis[owner] = now
            readAllTotalHolds[owner] =
                ReadAllTotalHold(
                    generation = generation,
                    pending = pending,
                    expiresAtMillis = now + ttlMillis.coerceAtLeast(1L),
                    keptServerAnswer = false,
                )
            generation
        }
    }

    private fun transitionReadAllTotalHoldToCatchUp(
        owner: ActivityOverlayOwner?,
        generation: Long,
        position: String? = null,
        positionExpiresAtMillis: Long = 0L,
    ) {
        if (owner == null || generation == 0L) return
        synchronized(readAllTotalHoldLock) {
            val existing = readAllTotalHolds[owner] ?: return
            if (existing.generation != generation) return
            val fallbackExpiry = if (readAllPostWriteCatchUpMillis <= 0L) 0L else nowMillis() + readAllPostWriteCatchUpMillis
            if (fallbackExpiry <= 0L && (position == null || positionExpiresAtMillis <= nowMillis())) {
                readAllTotalHolds.remove(owner)
            } else {
                readAllTotalHolds[owner] =
                    existing.copy(
                        pending = false,
                        expiresAtMillis = fallbackExpiry,
                        keptServerAnswer = false,
                        position = position,
                        positionExpiresAtMillis = positionExpiresAtMillis,
                        serverPending = false,
                        immediateRereads = 0,
                        pendingBackoffAttempt = 0,
                        resumed = false,
                    )
            }
        }
    }

    private fun markReadAllTotalHoldKeptServerAnswer(
        owner: ActivityOverlayOwner?,
        generation: Long,
    ) {
        if (owner == null || generation == 0L) return
        synchronized(readAllTotalHoldLock) {
            val existing = readAllTotalHolds[owner] ?: return
            if (existing.generation != generation || existing.keptServerAnswer) return
            readAllTotalHolds[owner] = existing.copy(keptServerAnswer = true)
        }
    }

    private fun markReadAllTotalHoldServerPending(
        owner: ActivityOverlayOwner?,
        generation: Long,
        positionExpiresAtMillis: Long,
    ) {
        if (owner == null || generation == 0L) return
        synchronized(readAllTotalHoldLock) {
            val existing = readAllTotalHolds[owner] ?: return
            if (existing.generation != generation) return
            readAllTotalHolds[owner] =
                existing.copy(
                    serverPending = true,
                    positionExpiresAtMillis = maxOf(existing.positionExpiresAtMillis, positionExpiresAtMillis),
                    keptServerAnswer = true,
                    resumed = false,
                )
        }
    }

    private fun clearReadAllTotalHoldServerPending(
        owner: ActivityOverlayOwner?,
        generation: Long,
    ) {
        if (owner == null || generation == 0L) return
        synchronized(readAllTotalHoldLock) {
            val existing = readAllTotalHolds[owner] ?: return
            if (existing.generation != generation || !existing.serverPending) return
            readAllTotalHolds[owner] = existing.copy(serverPending = false)
        }
    }

    private fun markReadAllTotalHoldIncluded(
        owner: ActivityOverlayOwner?,
        generation: Long,
    ) {
        if (owner == null || generation == 0L) return
        val updated =
            synchronized(readAllTotalHoldLock) {
                val existing = readAllTotalHolds[owner] ?: return@synchronized false
                if (existing.generation != generation) return@synchronized false
                // Keep `position` until its 10-minute expiry so a later lagging read still echoes
                // it and holds properly if needed, while ending the current hold/retry loop now.
                readAllTotalHolds[owner] =
                    existing.copy(
                        pending = false,
                        expiresAtMillis = 0L,
                        keptServerAnswer = false,
                        serverPending = false,
                        immediateRereads = 0,
                        pendingBackoffAttempt = 0,
                        resumed = false,
                    )
                true
            }
        if (updated) cancelReadAllPendingRetry()
    }

    private fun currentAppliedReadAllHoldGeneration(owner: ActivityOverlayOwner?): Long? {
        val hold = activeReadAllTotalHold(owner) ?: return null
        return if (hold.pending) null else hold.generation
    }

    private fun clearReadAllTotalHold(
        owner: ActivityOverlayOwner?,
        generation: Long? = null,
    ) {
        if (owner == null) return
        val removed =
            synchronized(readAllTotalHoldLock) {
                val existing = readAllTotalHolds[owner] ?: return@synchronized false
                if (generation == null || existing.generation == generation) {
                    readAllTotalHolds.remove(owner)
                    true
                } else {
                    false
                }
            }
        if (removed) cancelReadAllPendingRetry()
    }

    private fun activeReadAllTotalHold(owner: ActivityOverlayOwner?): ReadAllTotalHold? {
        if (owner == null) return null
        val now = nowMillis()
        return synchronized(readAllTotalHoldLock) {
            val existing = readAllTotalHolds[owner]
            if (existing != null) {
                val maxExpiry = maxOf(existing.expiresAtMillis, existing.positionExpiresAtMillis)
                if (now >= maxExpiry) {
                    readAllTotalHolds.remove(owner)
                } else {
                    return@synchronized existing
                }
            }
            val named = readAllPositionRegistry.current(owner.userId, owner.serverId) ?: return@synchronized null
            val resumed =
                ReadAllTotalHold(
                    generation = ++nextReadAllHoldGeneration,
                    pending = false,
                    expiresAtMillis = 0L,
                    position = named.position,
                    positionExpiresAtMillis = named.expiresAtMillis,
                    resumed = true,
                )
            readAllTotalHolds[owner] = resumed
            resumed
        }
    }

    /** `#triage:#1019` (web `slock #20075`): one `slock.activity.read_all_settled` event per Mark all as read press. */
    private val readAllSettledTrace =
        ActivityReadAllSettledTracker(
            scope = scope,
            nowMillis = nowMillis,
            readScreen = { _state.value },
            activeHoldExpiryToWaitMillis = { owner, holdGeneration ->
                val hold = activeReadAllTotalHold(owner)
                if (hold != null && hold.generation == holdGeneration && (hold.pending || hold.serverPending || hold.keptServerAnswer)) {
                    hold.effectiveHoldExpiryMillis()
                } else {
                    null
                }
            },
            checkDelayMillis = readAllLeftoverCheckMillis,
            afterHoldDelayMillis = readAllLeftoverAfterHoldMillis,
            timerContext = localReadAckHoldContext,
            sink = activityReadAllTraceSink,
        )
    /** `inbox_row_position_v1`: `local_read` lowerings waiting for this client's read ack (slock #15197). */
    private val localReadAckHold =
        ActivityLocalReadAckHold(
            scope = scope,
            nowMillis = nowMillis,
            timerContext = localReadAckHoldContext,
            log = { diagnosticsLogger(it) },
            sink = { serverId, lowered -> listRowLoweredSink(serverId, lowered) }
        )
    /** `inbox_row_position_v1`: one report per lowering per 90 s (web #15560); under the realtime lock. */
    private val listRowLoweredDedupe = ActivityListRowLoweredDedupe()
    private val unreadFlipTrace = ActivityUnreadFlipTrace(nowMillis)

    /**
     * slock #19019: while a server answer (a list load, a row re-read) is applied, its rows as served
     * (before holds and keeps), by inbox key, for the clears it makes ([withAnsweredRowsForFlips]).
     */
    private var unreadFlipAnswered: Map<String, ActivityUnreadFlipAnsweredRow>? = null

    /** Web `withInboxAnsweredRows`: the flips [block] commits carry [served]'s rows as the answer served them. */
    private inline fun <T> withAnsweredRowsForFlips(served: List<InboxItem>, backend: String?, block: () -> T): T {
        val previous = unreadFlipAnswered
        unreadFlipAnswered = ActivityUnreadFlipAnsweredRow.byKey(served, backend)
        try {
            return block()
        } finally {
            unreadFlipAnswered = previous
        }
    }
    private val doneReappearTrace = ActivityDoneReappearTrace(nowMillis)
    private val ownActivityRequests = OwnActivityRequestTracker(nowMillis, mintId = activityClientRequestIdGenerator)
    private var scopedMarkReadPredictionSource: Pair<ChannelId, ActivityUnreadFlipSource>? = null
    private val doneOverlay = ActivityLocalMutationOverlay(nowMillis, localMutationHoldMillis)
    private val threadFollowOverlay = ActivityThreadFollowOverlay(nowMillis, localMutationHoldMillis)
    private val doneFrontierHold = ActivityDoneFrontierHold(nowMillis)
    /** `#triage:#823`: every Done write goes through its server's queue, at most 3 in flight. */
    private val doneWriteQueue = ActivityDoneWriteQueue()
    private var lastResetLoadStartedAtMillis: Long? = null
    /** Wall time the shown rows were last read from the server (any refresh, background too). */
    private var lastRowsReadAtEpochMillis: Long? = null
    /** Start time of [loadJob] when it is a foreground reset load (not LoadMore / background). */
    private var foregroundResetLoadStartedAtMillis: Long? = null
    /** Start time of [loadJob] when it is any reset load (foreground or background; null for LoadMore). */
    private var inFlightResetLoadStartedAtMillis: Long? = null
    /** The generation of a non-pull refresh a pull joined: it shows the pull spinner until it lands. */
    private var pullJoinedGeneration: Long? = null
    /**
     * Local duplicate-request fence for Activity Follow/Unfollow actions.
     * The server remains the authority for the eventual boolean; this set only
     * prevents two taps from dispatching the same mutation concurrently.
     */
    private var pendingThreadFollowMutations: Set<String> = emptySet()
    /**
     * A Follow asked for while that row's Unfollow is still in flight (a swipe's Undo tapped right
     * away): run once the Unfollow settles, instead of being dropped by the fence.
     */
    private var deferredThreadFollows: Map<String, InboxItem> = emptyMap()
    private var readPredictionRevisions: Map<ChannelId, Long> = emptyMap()
    private var readPredictionItemKeys: Map<ChannelId, Set<String>> = emptyMap()
    /** Channel -> (registering prediction revision, pending read-overlay generations). */
    private var readPredictionHolds: Map<ChannelId, Pair<Long, Map<String, Long>>> = emptyMap()
    /** Channel -> (registering prediction revision, unread count cleared locally for versioned badge lowering on ack). */
    private var readPredictionRemovedUnread: Map<ChannelId, Pair<Long, Int>> = emptyMap()
    /** Unlisted / off-page channels with an in-flight local read prediction waiting on server ack. */
    private var offPageReadPredictionRevisions: Map<ChannelId, Long> = emptyMap()
    /**
     * Locally resolved mention-action rows. Never expire (pre-overlay mobile
     * behaviour): the resolution has no server write and no newer marker that
     * could retire it, so a timed hold would let the row come back.
     */
    private var resolvedMentionActionKeys: Map<ActivityOverlayOwner, Set<String>> = emptyMap()
    private val replyPrewarmSemaphore = Semaphore(SharedActivityReplyPrewarmConcurrency)
    // Activity intents can be dispatched from the Kuikly frame thread while app-scope prewarm
    // jobs complete on a coroutine worker. Keep every reply-prewarm collection behind one owner
    // lock so reset cannot iterate a HashMap while a job's finally block mutates it.
    private val replyPrewarmOwnerLock = SynchronizedObject()
    private var visibleReplyPrewarmMarkers: Map<ActivityReplyThreadPrewarmKey, ActivityReplyThreadPrewarmMarker> = emptyMap()
    private var tailReplyPrewarmMarkers: Map<ActivityReplyThreadPrewarmKey, ActivityReplyThreadPrewarmMarker> = emptyMap()
    private val completedReplyPrewarmGenerations =
        mutableMapOf<ActivityReplyThreadPrewarmKey, SharedThreadContentGeneration>()
    private val failedReplyPrewarmGenerations =
        mutableMapOf<ActivityReplyThreadPrewarmKey, SharedThreadContentGeneration>()
    private val replyPrewarmJobs = mutableMapOf<ActivityReplyThreadPrewarmKey, Job>()
    /** Prewarms past the semaphore and the foreground gate, i.e. actually loading. */
    private val replyPrewarmFetchingKeys = mutableListOf<ActivityReplyThreadPrewarmKey>()
    /** Loads of pressed rows still running (guarded by [replyPrewarmOwnerLock]). */
    private val pressedPrewarmJobs = mutableListOf<Job>()
    private var tailPrewarmLoopJob: Job? = null
    private var tailInFlightJob: Job? = null
    private var tailDrainBarrier: Job? = null
    private var realtimeBackgroundReconcileJob: Job? = null
    /** Per channel: the in-flight readability check (single-flight) and the latest event generation. */
    private val channelAccessChecks = mutableMapOf<String, Job>()
    private val channelAccessGenerations = mutableMapOf<String, Long>()
    private var realtimeBackgroundReconcileDirty = false
    /**
     * #13126 (observability only): the asks folded into the pending background reconcile, first
     * trigger and count, sent with its realtime-fallback read. Set and cleared with
     * [realtimeBackgroundReconcileDirty] (guarded by realtimeOwnerLock).
     */
    private var realtimeBackgroundReconcileTrigger: InboxRefreshTriggerCount? = null
    /**
     * #triage 84d44d75: the newest patchable `message:new` (channel + seq) seen since the inbox last
     * answered at or past it (guarded by realtimeOwnerLock). One target for the whole inbox; many
     * events raise it, they never add reads (web inboxStore `inboxCatchUpTarget`, slock #11208).
     */
    private var realtimeCatchUpTarget: ActivityRealtimeCatchUpTarget? = null
    /** Re-reads already spent on [realtimeCatchUpTarget]; bounded by [ActivityRealtimeCatchUpRetryDelaysMillis] / [ActivityReopenCatchUpRetryDelaysMillis]. */
    private var realtimeCatchUpRetries = 0
    /** The one pending catch-up re-read. */
    private var realtimeCatchUpRetryJob: Job? = null
    /** #wg-mobile-sync:#619 (slock #20071): as-pressed Done writes waiting on `activity_done:updated` position before clearing unread (guarded by realtimeOwnerLock). */
    private val pressedDoneAwaitingPosition = mutableMapOf<String, ActivityPressedDoneAwaiting>()
    private var nextPressedDoneGeneration = 0L
    /** #wg-mobile-sync:#619 (slock #20071): highest live `message:new` / `thread:updated` seq seen per scope on the current server (guarded by realtimeOwnerLock). */
    private val latestLiveActivitySeqByScope = LinkedHashMap<String, String>()
    // task #399: DM-parent thread rows whose peer could not be resolved from the
    // last DM list fetch; retried only when a NEW unresolved id appears.
    private var unresolvedDmPeerChannelIds: Set<ChannelId> = emptySet()
    private var dmPeerNamesFetchInFlight = false
    private val realtimeHighWater = mutableMapOf<String, ActivityRealtimeHighWater>()
    /** Pre-optimistic row snapshots for rollback on cancelled/dismissed local sends (`dm:@artin:#188`). */
    private val optimisticSendBaselines = mutableMapOf<String, InboxItem>()
    /** Pending optimistic local message IDs per row key, avoiding double `replyCount` on confirmation. */
    private val pendingOptimisticLocalIds = mutableMapOf<String, MutableList<String>>()
    /**
     * Sync Core Cut 3 / Step 0 (`dm:@artin:#190`): bounded LRU of per-server warm Activity state
     * (`snapshot`, `items`, `senderProfiles`, `realtimeHighWater`, pending optimistic send
     * baselines) retained across server switches for the same `ownerUserId` so switching back
     * renders warm rows at 0ms while background revalidation runs. Cleared on [reset].
     */
    private val warmServerStates = LinkedHashMap<String, WarmActivityServerState>()

    private class WarmActivityServerState(
        val ownerUserId: String?,
        val state: SharedActivityState,
        val realtimeHighWater: Map<String, ActivityRealtimeHighWater>,
        val optimisticSendBaselines: Map<String, InboxItem>,
        val pendingOptimisticLocalIds: Map<String, List<String>>,
        val lastRowsReadAtEpochMillis: Long?,
    )

    private fun clearRealtimeHighWaterLocked() {
        realtimeHighWater.clear()
        optimisticSendBaselines.clear()
        pendingOptimisticLocalIds.clear()
    }

    /** Test hook: the row keys a realtime patch still holds over lagging served rows. */
    @RaftCoreInternalApi fun realtimeHighWaterKeysForTest(): Set<String> = synchronized(realtimeOwnerLock) { realtimeHighWater.keys.toSet() }
    // One owner for live row patches, version-ledger changes, background reconcile scheduling,
    // and canonical load folds.
    private val realtimeOwnerLock = SynchronizedObject()
    /** Guards [pendingArrivalReads] and [sentArrivalReads] (#proj-mobile:#723); never held while calling out. */
    private val arrivalReadLock = SynchronizedObject()
    /** #proj-mobile:#723: per stream channel, the read on arrival waiting for its burst to go quiet. */
    private val pendingArrivalReads = mutableMapOf<String, PendingArrivalRead>()
    /**
     * #raft-architecture:#67: per stream channel, a read on arrival popped from [pendingArrivalReads]
     * and currently being handed to [ReadReceiptCoordinator.markReadToSeq] or dropped; closes the gap
     * between removing from [pendingArrivalReads] and coordinator enqueue.
     */
    private val flushingArrivalReads = mutableMapOf<String, SentArrivalRead>()
    /** #proj-mobile:#723: per stream channel, the read on arrival queued and not yet answered. */
    private val sentArrivalReads = mutableMapOf<String, SentArrivalRead>()
    // Seqs the summary already counted from realtime (guarded by realtimeOwnerLock). Exact catch-up
    // (slock #10982) can deliver a message twice — live, then in a `sync:resume` batch — and the
    // summary path never patches rows, so the rows alone cannot tell. Seqs are server-global.
    private val realtimeCountedUnreadSeqs = linkedSetOf<Long>()
    /** Reset loads started so far (guarded by realtimeOwnerLock). */
    private var resetLoadsStarted = 0L
    /** A reconcile was asked for while the app was in the background: one read is owed for the return. */
    private var realtimeReconcileOwedOnForeground = false
    /**
     * After a return to the foreground: [resetLoadsStarted] then, and the earliest the owed read may
     * run. Until it runs, every reconcile asked for folds into it, and any reset load started since
     * the return (the page's own resume refresh) answers it: one read per return.
     */
    private var resumeFoldLoads: Long? = null
    private var resumeNotBeforeMillis: Long? = null
    /**
     * [resetLoadsStarted] at the latest reconcile ask made while the surface was hidden; null once a
     * visible ask came. A reset load started after it (the entry Refresh) answers those asks, the same
     * way [resumeFoldLoads] folds the asks made in the background into the return's read.
     */
    private var hiddenFoldLoads: Long? = null
    /**
     * `mobile_inbox_inplace_v0` (guarded by realtimeOwnerLock): [resetLoadsStarted] at the latest
     * live message patched in place, null when none is owed a re-read. A reset load started after it
     * covers it; otherwise [inPlaceReconcileJob] reads once, [inPlaceReconcileIntervalMillis] later.
     */
    private var inPlaceReconcileMark: Long? = null
    private var inPlaceReconcileJob: Job? = null
    /**
     * `#raft-architecture:#67` (Stage 2 Rule 2, guarded by realtimeOwnerLock): expires pending
     * `served_ahead` follow-ups 5 minutes after their initial check if no covering pull arrived.
     */
    private var servedAheadExpiryJob: Job? = null
    /**
     * `mobile_inbox_inplace_v0` (guarded by realtimeOwnerLock): rows patched in place (or found
     * absent) by a live message, judged against the next first-window All answer.
     */
    private val inPlaceDriftCheck = ActivityInPlaceDriftCheck(nowMillis)
    /** `inbox_row_position_v1`: what the position rule keeps per row beyond the row shown. */
    private val rowPositions = ActivityRowPositionLedger(nowMillis = nowMillis)
    /** #proj-mobile:#740 (guarded by realtimeOwnerLock): reads made elsewhere, for the answers of Joint rows. */
    private val jointRemoteReads = ActivityJointRemoteReadLedger(nowMillis = nowMillis)
    /**
     * #raft-architecture:#81: live `message:new`s for rows the list did not show, by conversation, until a sync
     * `inbox_row` change lists the row ([replayAbsentLiveLocked]); under the realtime lock.
     */
    private val absentLive = LinkedHashMap<String, List<ActivityAbsentLive>>()
    /**
     * `inbox_row_position_v1` (guarded by realtimeOwnerLock): rows waiting for their re-read (`?ids=`,
     * by scope id: the first trigger each was asked for with, and how many asks it stands for), the
     * rows of the read in flight, and the one pending flush (web `pendingRows` / `inFlightRows`).
     */
    private val rowRereadPending = LinkedHashMap<String, ActivityRowRereadPending>()
    private val rowRereadInFlight = mutableSetOf<String>()
    private var rowRereadFlushJob: Job? = null
    /**
     * Bumped per row (scope id) by every read this list projects onto it: a row answer sent before one
     * may predate it (web `getActivityReadStateRevision`, here per row so a read of one conversation
     * does not drop the answers of the others).
     */
    private val rowReadRevisions = mutableMapOf<String, Long>()
    /** Live messages applied in place with no re-read; every [ActivityPositionAuditEvery]th is audited (web `liveAppliedCount`). */
    private var liveAppliedCount = 0L
    /** Follow-up audits waiting for their delay (web `followupTimers`): each ends in one check. */
    private val auditFollowups = LinkedHashMap<String, ActivityAuditFollowup>()
    /**
     * `#triage:#245` (guarded by realtimeOwnerLock): pending ~30s convergence follow-ups for
     * `selected=1` `unread=0/N` conflicts, keyed by conversation scope id.
     */
    private class ActivitySelectedReadFollowup(var job: Job? = null, var readStateArrived: Boolean = false)
    private val selectedReadFollowups = LinkedHashMap<String, ActivitySelectedReadFollowup>()
    private var selectedReadFollowupGeneration = 0L
    /**
     * `#raft-architecture:#67` (Tenny 2a490857 / 033d9f4b, guarded by realtimeOwnerLock): active bounded
     * 10s `checkSyncRow` deferrals waiting for a covering arrival read to ack (and be re-compared), drop,
     * or hit the 10s hard cap.
     */
    private class SyncRowArrivalReadDeferral(
        val serverId: String,
        val ownerUserId: String?,
        var targetSeq: Long,
        val deadlineMillis: Long,
        var localRow: InboxItem,
        var servedRow: InboxItem,
        var rawServedReadSeq: String?,
        var jointNoAnchor: Boolean,
        var job: Job? = null,
        var ackRecheckScheduled: Boolean = false,
        var ackRecheckAttempts: Int = 0,
    )
    private val syncRowArrivalReadDeferrals = LinkedHashMap<String, SyncRowArrivalReadDeferral>()
    private var syncRowArrivalReadDeferralGeneration = 0L
    /**
     * `inbox_row_position_v1`: the server whose list a fresh network answer (not the cache-restored
     * page, not a remembered stale one) has loaded in this session; null after a switch or reset.
     * Only such a list can own the badge ([ownsBadgeFor]).
     */
    @Volatile
    private var freshListOwner: Pair<String, String?>? = null

    /**
     * #raft-architecture:#81: why [freshListOwner] is unset, for `;list_fresh=0;not_fresh=`: `failed` (the list's
     * own reset read failed), `remembered` (it answered a remembered `X-Raft-Stale` page), `cache` (no fresh
     * answer in this session yet: a page restored from the cache, or the list since a server switch).
     */
    private var notFreshReason: String = "cache"
    /**
     * Hands 46bd7a6b: per `(serverId, filter)` monotonic timestamp ([nowMillis]) of the last fresh
     * (non-stale) first-window load applied in this session (guarded by [realtimeOwnerLock]).
     * Absent on cold start (disk cache has unknown age), after [reset], or after a server/account switch.
     */
    private val freshFilterReadAtMillis = mutableMapOf<Pair<String, InboxFilter>, Long>()
    /**
     * `inbox_row_position_v1`: the Activity panel is active (shown), from its mount and its
     * Entered / Left edges ([SharedActivityIntent.SurfaceActive]); null until a panel says. Unlike
     * [activitySurfaceHidden], a load the panel asks for (its mount-time LoadInitial, a lifecycle
     * resume Refresh) does not set it.
     */
    @Volatile
    private var panelActive: Boolean? = null
    /** Flips true whenever the Activity panel becomes visible so a deferred background projection wakes immediately. */
    private val panelActiveWake = MutableStateFlow(true)
    /** Why the load in flight reads (for `activity:list_row_lowered`'s fetch reason / trigger). */
    private var loadFetchLabel: Pair<InboxFetchReason?, InboxRefreshTriggerCount?> = null to null
    /** The app came back to the foreground and no reset load has started since (guarded by realtimeOwnerLock). */
    private var foregroundReturnUnread = false
    /** The reset load in flight is the first since a return to the foreground (`activity:inplace_check` `resumed`). */
    private var loadResumed = false
    /** Bumped when the row state goes (server switch, reset): an answer from before is dropped. */
    private var rowRereadGeneration = 0L
    /**
     * Recently seen / Done followed thread rows, keyed by threadChannelId (guarded by realtimeOwnerLock).
     * Enables live in-place insertion when a new `thread:updated` arrives for a followed thread not
     * currently listed in Activity (e.g., previously marked Done or paged out).
     */
    private val knownFollowedThreads = LinkedHashMap<String, ActivityKnownFollowedThread>()

    /**
     * `inbox_row_position_v1`: this list is [owner]'s badge's only writer (Tenny, #triage:#244), shown
     * or hidden: it counts the badge ([derivesBadgeFor]) and a fresh answer loaded it in this session
     * ([freshListOwner]; a cache-restored page, or one whose read failed, does not own it). It
     * keeps itself current for that: the shell hands it every live event while Activity is not shown
     * (the hidden +1 path), an event it cannot count re-reads it, and every return to the foreground
     * re-reads it ([onAppForegroundReturned]). In the background the summary store reads nothing
     * anyway (it defers to the return), so owning the badge there suppresses no read.
     */
    @RaftCoreInternalApi fun ownsBadgeFor(owner: ProcessActivityUnreadOwner): Boolean =
        freshListOwner == (owner.serverId to owner.accountId) && _state.value.derivesBadgeFor(owner)

    /** [ownsBadgeFor] for the list's own server, with both flags on (caller holds realtimeOwnerLock). */
    private fun listOwnsBadgeLocked(): Boolean {
        val current = _state.value
        val serverId = current.ownerServerId ?: return false
        return rowPositionOnLocked() && current.snapshot != null &&
            freshListOwner == (serverId to current.ownerUserId) && !current.ownerUserId.isNullOrBlank()
    }

    /**
     * Nobody sees the list. With `inbox_row_position_v1` on, the panel's own active state when it has
     * said ([panelActive]); otherwise (and flag off) [activitySurfaceHidden], as before.
     */
    private fun surfaceHiddenLocked(): Boolean {
        val active = panelActive
        return if (active != null && rowPositionOnLocked()) !active else activitySurfaceHidden
    }

    /**
     * True whenever the Activity tab is known to be hidden (independent of `inbox_row_position_v1`
     * and selected filter), used to defer background-tab projections while Home is scrolling.
     */
    private fun isBackgroundTabHiddenLocked(): Boolean =
        panelActive == false || (panelActive == null && activitySurfaceHidden)

    /** Test hook: the position state kept for a row's conversation. */
    @RaftCoreInternalApi fun rowPositionStateForTest(scopeId: String): ActivityRowClientState? = rowPositions.keptForTest(scopeId)

    /** Whether the reducer takes the listed row of [scopeId] as mention-only (null: not listed). */
    @RaftCoreInternalApi fun rowPositionMentionOnlyForTest(scopeId: String): Boolean? =
        _state.value.items.firstOrNull { it.activityRowScopeId() == scopeId }?.let { rowPositions.stateOf(it).mentionOnly }

    /** The row's read seq and Mark as Unread ceiling. */
    @RaftCoreInternalApi fun rowPositionReadSeqForTest(scopeId: String): Pair<String?, String?> =
        rowPositions.readSeqForTest(scopeId) to rowPositions.readSeqCeilingForTest(scopeId)

    /** Clears the last recorded read-state fold outcome for [scopeId] before a contract step. */
    @RaftCoreInternalApi fun resetRowPositionFoldForTest(scopeId: String) {
        rowPositions.resetLastFoldForTest(scopeId)
    }

    /** The read-state fold outcome last recorded for [scopeId] (`Events(emptyList())` if none). */
    @RaftCoreInternalApi fun lastRowPositionFoldForTest(scopeId: String): ActivityLedgerFoldOutcome =
        rowPositions.lastFoldForTest(scopeId)

    /** Which Done hold is currently armed for [key] (`Marker`, `Frontier`, or `null` when none). */
    @RaftCoreInternalApi fun doneHoldKindForTest(key: String): ActivityDoneHoldKind? =
        synchronized(realtimeOwnerLock) {
            val owner = overlayOwner() ?: return@synchronized null
            when {
                doneOverlay.contains(owner, key) -> ActivityDoneHoldKind.Marker
                doneFrontierHold.contains(owner, key) -> ActivityDoneHoldKind.Frontier
                else -> null
            }
        }

    init {
        ensureChannelEntityObserver()
        // #proj-mobile:#723: judged on the store scope, after the page's own call returns: a page's visible read
        // takes its stream out and shows it again in one go (ThreadVisibleRead.markVisibleRead), and that is
        // no leave.
        subscribeReadOnSightLeft { stream ->
            scope.launch {
                if (conversationsReadOnSight()?.contains(stream) != true) flushReadOnArrival(stream, reason = "left")
            }
        }
        scope.launch {
            var previous = appForeground.value
            appForeground.collect { foreground ->
                val returned = foreground && !previous
                // The app went to the background: held `local_read` rows go now, as lowerings,
                // and pending `served_ahead` follow-ups expire (`followup_missing`).
                if (previous && !foreground) {
                    // #proj-mobile:#723: reads on arrival waiting for a quiet gap go now: the process may not live
                    // to send them later.
                    flushAllReadsOnArrival(reason = "background")
                    localReadAckHold.flush(ActivityListRowHeldEnd.Background)
                    synchronized(realtimeOwnerLock) { expireServedAheadFollowupsLocked(forceAll = true) }
                }
                previous = foreground
                if (returned) {
                    synchronized(realtimeOwnerLock) {
                        foregroundReturnUnread = true
                        resumeAckedSyncRowDeferralsLocked()
                    }
                    onAppForegroundReturned()
                }
            }
        }
    }

    private fun onAppForegroundReturned() {
        val activeServerId = _state.value.ownerServerId?.trim()?.takeIf { it.isNotEmpty() }
        if (activeServerId != null) {
            val downForMillis = socketDownForMillis(activeServerId)
            if (!shouldRereadWithSocketDown(downForMillis)) {
                diagnosticsLogger(
                    "store_load domain=activity phase=foreground_return reason=socket_down " +
                        "serverId=$activeServerId downForMs=$downForMillis"
                )
                return
            }
        }
        val job =
            synchronized(realtimeOwnerLock) {
                // `inbox_row_position_v1`: a list that owns the badge always reads itself on the
                // return (the summary read it suppresses was the only other one), shown or hidden.
                if (!realtimeReconcileOwedOnForeground && !listOwnsBadgeLocked()) return@synchronized null
                // #proj-mobile:#163: when `sync_inbox_rows_v0` is on for this server,
                // SharedForegroundReconciler triggers `GET /api/sync/changes?capabilities=inbox_row`
                // immediately on foreground return; avoid firing a redundant full `/api/channels/inbox`.
                if (!realtimeReconcileOwedOnForeground && syncInboxRowsOnLocked()) {
                    diagnosticsLogger("store_load domain=activity phase=foreground_return reason=sync_inbox_rows_covered")
                    return@synchronized null
                }
                if (!realtimeReconcileOwedOnForeground) diagnosticsLogger("store_load domain=activity phase=foreground_return reason=list_owns_badge")
                realtimeReconcileOwedOnForeground = false
                resumeFoldLoads = resetLoadsStarted
                resumeNotBeforeMillis = nowMillis() + realtimeBackgroundRefreshIntervalMillis
                scheduleRealtimeBackgroundReconcileLocked(trigger = null)
            }
        job?.start()
    }

    @RaftCoreInternalApi fun knownConversationCandidate(
        accountId: String,
        serverId: ServerId,
        id: String,
    ): SharedConversationDirectoryProjection? =
        _state.value.resolveKnownActivityConversationCandidate(accountId, serverId, id)

    @RaftCoreInternalApi fun updateRuntimeIntegrations(
        authStore: RaftAuthSessionStore = this.authStore,
        inboxRepository: InboxRepository = this.inboxRepository,
        readReceiptRepository: ReadReceiptRepository = this.readReceiptRepository,
        conversationRepository: ConversationRepository = this.conversationRepository,
        memberRepository: MemberRepository? = this.memberRepository,
        serverMembersStore: SharedServerMembersStore? = this.serverMembersStore,
        tasksDataStore: SharedTasksDataStore? = this.tasksDataStore,
        channelRepository: ChannelRepository? = this.channelRepository,
        prewarmReplyThread: (suspend (ActivityReplyThreadPrewarmMarker) -> DataResult<Unit>)? = null,
        replyThreadContentCached: (suspend (ActivityReplyThreadPrewarmMarker) -> Boolean)? = null,
        replyThreadFreshnessLedger: SharedThreadFreshnessLedger? = null,
        foregroundLoadGate: SharedForegroundLoadGate? = null,
        prewarmRateLimitPause: PrewarmRateLimitPause? = null,
        persistSlices: List<MviPersistSlice<SharedActivityState, SharedActivityIntent>> = this.persistSlices,
        readReceiptCoordinator: ReadReceiptCoordinator? = this.readReceiptCoordinator,
        readReceiptOwnerFactory: ((String, String) -> ReadReceiptOwner)? = this.readReceiptOwnerFactory,
        readStateV1Canary: ReadStateV1ProductionCanary? = this.readStateV1Canary,
        viewerStateWriteCoordinator: SyncCoreViewerStateWriteCoordinator? = this.viewerStateWriteCoordinator,
        onUnreadCountsChanged: (() -> Unit)? = null,
        onThreadUnfollowProjection: ((SharedHomeIntent.ProjectThreadUnfollow) -> Unit)? = null,
        onThreadFollowProjection: ((SharedHomeIntent.NoteLoungeThreadFollowed) -> Unit)? = null,
        onSummaryFact: ((ActivityUnreadSummaryFact) -> Unit)? = null,
        onSummaryInvalidated: ((ActivityUnreadSummaryInvalidation) -> Unit)? = null,
        diagnosticsLogger: ((String) -> Unit)? = null
    ) {
        this.authStore = authStore
        this.inboxRepository = inboxRepository
        this.readReceiptRepository = readReceiptRepository
        this.conversationRepository = conversationRepository
        this.memberRepository = memberRepository
        this.serverMembersStore = serverMembersStore
        this.tasksDataStore = tasksDataStore
        this.channelRepository = channelRepository
        if (prewarmReplyThread != null) {
            this.prewarmReplyThread = prewarmReplyThread
        }
        if (replyThreadContentCached != null) {
            this.replyThreadContentCached = replyThreadContentCached
        }
        if (replyThreadFreshnessLedger != null) {
            this.replyThreadFreshnessLedger = replyThreadFreshnessLedger
        }
        if (foregroundLoadGate != null) {
            this.foregroundLoadGate = foregroundLoadGate
        }
        if (prewarmRateLimitPause != null) {
            this.prewarmRateLimitPause = prewarmRateLimitPause
        }
        this.persistSlices = persistSlices
        this.readReceiptCoordinator = readReceiptCoordinator
        this.readReceiptOwnerFactory = readReceiptOwnerFactory
        this.readStateV1Canary = readStateV1Canary
        this.viewerStateWriteCoordinator = viewerStateWriteCoordinator
        if (onUnreadCountsChanged != null) {
            this.onUnreadCountsChanged = onUnreadCountsChanged
        }
        if (onThreadUnfollowProjection != null) {
            this.onThreadUnfollowProjection = onThreadUnfollowProjection
        }
        if (onThreadFollowProjection != null) {
            this.onThreadFollowProjection = onThreadFollowProjection
        }
        if (onSummaryFact != null) {
            this.onSummaryFact = onSummaryFact
        }
        if (onSummaryInvalidated != null) {
            this.onSummaryInvalidated = onSummaryInvalidated
        }
        if (diagnosticsLogger != null) {
            this.diagnosticsLogger = diagnosticsLogger
        }
    }

    fun dispatch(intent: SharedActivityIntent) {
        ensureChannelEntityObserver()
        if (intent is SharedActivityIntent.SurfaceActive) {
            panelActive = intent.active
            panelActiveWake.value = intent.active
            return
        }
        scope.raftRunOnStoreScope {
            dispatchOnStore(intent)
        }
    }

    private fun dispatchOnStore(intent: SharedActivityIntent) {
        when (intent) {
            // On the store scope: the shell dispatches from its UI thread, and the switch writes state.
            is SharedActivityIntent.ServerSelected -> scope.launch { selectServer(intent) }
            SharedActivityIntent.LoadInitial -> {
                activitySurfaceHidden = false
                load(refresh = true, headerIndicator = true, intent = intent, fetchReason = InboxFetchReason.Initial)
            }
            SharedActivityIntent.Refresh -> {
                activitySurfaceHidden = false
                val maybeSkip = synchronized(realtimeOwnerLock) { canSkipVisibilityRefreshForLiveSyncLocked() }
                if (maybeSkip) {
                    scope.launch {
                        val session = authStore.readSession()
                        val stillCovered =
                            synchronized(realtimeOwnerLock) {
                                val current = _state.value
                                session != null &&
                                    session.currentServerId == current.ownerServerId &&
                                    session.user.id == current.ownerUserId &&
                                    canSkipVisibilityRefreshForLiveSyncLocked()
                            }
                        if (stillCovered) {
                            diagnosticsLogger("store_load domain=activity phase=skip reason=sync_inbox_rows_covered")
                        } else {
                            load(
                                refresh = true,
                                pullRefresh = false,
                                headerIndicator = shownRowsAreOld(),
                                visibilityRefresh = true,
                                intent = intent,
                                fetchReason = InboxFetchReason.Visibility
                            )
                        }
                    }
                } else {
                    load(
                        refresh = true,
                        pullRefresh = false,
                        headerIndicator = shownRowsAreOld(),
                        visibilityRefresh = true,
                        intent = intent,
                        fetchReason = InboxFetchReason.Visibility
                    )
                }
            }
            SharedActivityIntent.PullRefresh -> {
                activitySurfaceHidden = false
                // Pull-to-refresh is the user moving on: the rows read this visit leave with it.
                releaseRetainedReadRows(intent)
                load(refresh = true, pullRefresh = true, intent = intent, fetchReason = InboxFetchReason.Manual)
            }
            SharedActivityIntent.SilentPull -> {
                activitySurfaceHidden = false
                // Match PullRefresh: an explicit silent pull moves on and clears rows read this visit.
                releaseRetainedReadRows(intent)
                requestSilentPull()
            }
            SharedActivityIntent.LoadMore -> load(refresh = false, intent = intent)
            SharedActivityIntent.MarkAllRead -> markAllRead()
            is SharedActivityIntent.SetFilter -> setFilter(intent.filter)
            is SharedActivityIntent.MarkDone ->
                if (intent.item.kind == InboxItemKind.Object) markObjectDone(intent) else markDone(intent)
            is SharedActivityIntent.ReportDoneTrace -> {
                val targetServerId =
                    intent.serverId?.trim()?.takeIf { it.isNotBlank() }
                        ?: _state.value.ownerServerId
                        ?: _state.value.snapshot?.server?.id?.value
                if (targetServerId != null) activityDoneTraceSink(targetServerId, intent.event)
            }
            is SharedActivityIntent.UnfollowThread -> unfollowThread(intent)
            is SharedActivityIntent.FollowThread -> followThread(intent.item)
            is SharedActivityIntent.NoteThreadFollowedLocally -> noteThreadFollowedLocally(intent.threadChannelId)
            is SharedActivityIntent.MarkRead ->
                if (intent.item.kind == InboxItemKind.Object) {
                    markObjectRead(intent.item)
                } else {
                    markRead(intent.item, fromOpen = intent.fromOpen)
                }
            // An object row has no Mark as unread (the contract has no such route).
            is SharedActivityIntent.MarkUnread -> if (intent.item.kind != InboxItemKind.Object) markUnread(intent.item)
            is SharedActivityIntent.UndoObjectDone -> undoObjectDone(intent.item)
            is SharedActivityIntent.UnfollowObject -> unfollowObject(intent.item)
            is SharedActivityIntent.ProjectThreadUnfollow ->
                intent.item.threadChannelId?.value?.let { threadId ->
                    onThreadUnfollowProjection(
                        SharedHomeIntent.ProjectThreadUnfollow(
                            threadChannelId = threadId,
                            phase = intent.phase,
                            parentChannelId = intent.item.parentChannelId?.value,
                        )
                    )
                }
            is SharedActivityIntent.ProjectPendingDeferredHide -> projectPendingDeferredHide(intent)
            is SharedActivityIntent.ApplyReadReceiptPrediction -> applyReadReceiptPrediction(intent.prediction)
            is SharedActivityIntent.ApplyReadReceiptFailure -> handleReadReceiptFailure(intent.request)
            is SharedActivityIntent.ApplyReadReceiptResult ->
                handleReadReceiptResult(intent.request, intent.succeeded, intent.maxReadSeq, intent.readSeq, intent.readStateVersion)
            is SharedActivityIntent.PrewarmVisibleReplyThreads -> prewarmVisibleReplyThreads(intent.markers)
            is SharedActivityIntent.PrewarmActivityTail -> prewarmActivityTail(intent.orderedMarkers)
            is SharedActivityIntent.PrewarmPressedRow -> prewarmPressedRow(intent.marker)
            SharedActivityIntent.DetachPrewarmViewport -> prewarmVisibleReplyThreads(emptySet())
            SharedActivityIntent.SurfaceHidden -> {
                if (panelActive == null) panelActiveWake.value = false
                onSurfaceHidden(endsVisit = true)
            }
            SharedActivityIntent.SurfaceCovered -> {
                if (panelActive == null) panelActiveWake.value = false
                onSurfaceHidden(endsVisit = false)
            }
            is SharedActivityIntent.SurfaceActive -> {
                panelActive = intent.active
                panelActiveWake.value = intent.active
                if (!intent.active) {
                    synchronized(realtimeOwnerLock) {
                        if (surfaceHiddenLocked()) expireServedAheadFollowupsLocked(forceAll = true)
                    }
                }
            }
            is SharedActivityIntent.RowOpened -> onRowOpened(intent)
            is SharedActivityIntent.ChannelAccessLost ->
                dropAccessLostHolds(intent, channelIds = intent.channelIds) { item ->
                    item.touchesChannel(intent.channelIds)
                }
            is SharedActivityIntent.ChannelEntitiesOverlaid -> Unit
            is SharedActivityIntent.ApplyRealtimeEvent -> {
                if (intent.event is PerReceiverReadStateChanged) {
                    scope.launch { applyPerReceiverReadStateChanged(intent.event) }
                } else {
                    applyRealtimeEventImmediately(intent)
                }
            }
            is SharedActivityIntent.ApplyRealtimeSummaryEvent ->
                scope.launch { acceptRealtime(intent) }
            is SharedActivityIntent.ApplyRemoteDone ->
                if (applyRemoteDone(intent.channelId, intent.doneFrontierSeq) == ActivityRemoteDoneOutcome.CannotTell) {
                    synchronized(realtimeOwnerLock) {
                        scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.RemoteDoneOffpage)
                    }.start()
                }
            is SharedActivityIntent.ReconcileTaskWaiting -> reconcileTaskWaiting(intent)
            is SharedActivityIntent.ApplyLocalMessageWrite -> applyLocalMessageWrite(intent.write)
        }
    }

    /** Applies a realtime intent and waits until the reconcile / load it may have started has settled. */
    suspend fun acceptRealtime(intent: SharedActivityIntent) {
        applyLiveRealtime(intent)
        if (intent is SharedActivityIntent.ApplyRealtimeEvent) {
            synchronized(realtimeOwnerLock) { realtimeBackgroundReconcileJob }?.join()
            awaitCurrentLoadIdle()
        }
    }

    /**
     * Live realtime ingress for the AppShell domain sink. It applies the realtime patch and returns; a
     * background reconcile or Activity load keeps running in the store scope. The sink runs under the
     * realtime authority registry lock, so waiting for that network work here would hold every later
     * realtime event (feedback bc6e392e: up to 17 s).
     */
    suspend fun applyLiveRealtime(intent: SharedActivityIntent) {
        scope.raftWithStoreScope {
            applyLiveRealtimeOnStore(intent)
        }
    }

    private suspend fun applyLiveRealtimeOnStore(intent: SharedActivityIntent) {
        val event =
            when (intent) {
                is SharedActivityIntent.ApplyRealtimeEvent -> intent.event
                is SharedActivityIntent.ApplyRealtimeSummaryEvent -> intent.event
                else -> error("applyLiveRealtime only accepts realtime intents")
            }
        if (event.notesActivitySilentPullRealtimeSync()) {
            synchronized(realtimeOwnerLock) {
                val ownerServerId = _state.value.ownerServerId?.trim()?.takeIf { it.isNotEmpty() }
                val eventServerId = (event as? PerReceiverReadStateChanged)?.serverId?.value?.trim()?.takeIf { it.isNotEmpty() }
                if (ownerServerId != null && (eventServerId == null || eventServerId == ownerServerId)) {
                    silentPullGate.noteRealtimeSync()
                }
            }
        }
        when (intent) {
            is SharedActivityIntent.ApplyRealtimeEvent -> applyRealtimeEvent(intent)
            is SharedActivityIntent.ApplyRealtimeSummaryEvent ->
                applyRealtimeSummaryEvent(
                    intent.event,
                    intent.activeConversationId,
                    intent.activityMuted,
                    intent.primarySurfaceVisible
                )
            else -> error("applyLiveRealtime only accepts realtime intents")
        }
    }

    private fun onSurfaceHidden(endsVisit: Boolean) {
        activitySurfaceHidden = true
        synchronized(realtimeOwnerLock) {
            foregroundResetLoadStartedAtMillis = null
            expireServedAheadFollowupsLocked(forceAll = true)
        }
        // Leaving the Activity tab or route ends the visit: the rows read in it leave. A page opened
        // over it (the phone's conversation) does not: Back returns to the same visit, the rows read
        // in it still listed, read (web activityVisit: the opened conversation is part of the visit).
        if (endsVisit) releaseRetainedReadRows(SharedActivityIntent.SurfaceHidden)
    }

    private fun onRowOpened(intent: SharedActivityIntent.RowOpened) {
        if (!intent.automatic) {
            unreadFlipTrace.noteOpened(intent.item)
        }
        synchronized(realtimeOwnerLock) {
            retainReadRowLocked(intent, intent.item)
            markLatestRepliesSeenForRowLocked(intent.item, intent)
        }
    }

    /**
     * Access loss (left or removed from a channel, channel deleted, server left or deleted):
     * locally held rows [matching] (retained read rows in Unread, or rows held by an active
     * [realtimeHighWater] patch) cannot stay alive once the user lost access. Each clears its
     * high-water / catch-up state and leaves the list immediately; non-held rows stay for the
     * canonical refresh (see [withRetainedReadRows]).
     */
    private fun dropAccessLostHolds(
        intent: SharedActivityIntent,
        channelIds: Set<String>? = null,
        matching: (InboxItem) -> Boolean,
    ) {
        synchronized(realtimeOwnerLock) {
            val current = _state.value
            val matchingHighWaterKeys = mutableSetOf<String>()
            if (channelIds == null) {
                matchingHighWaterKeys += realtimeHighWater.keys
                clearRealtimeHighWaterLocked()
                resetRealtimeCatchUpLocked()
            } else {
                current.items.forEach { item ->
                    if (item.key in realtimeHighWater && matching(item)) {
                        matchingHighWaterKeys += item.key
                    }
                }
                if (realtimeHighWater.isNotEmpty()) {
                    channelIds.forEach { id ->
                        listOf("channel:$id", "dm:$id", "thread:$id").forEach { key ->
                            if (key in realtimeHighWater) matchingHighWaterKeys += key
                        }
                    }
                }
                matchingHighWaterKeys.forEach { key ->
                    realtimeHighWater.remove(key)
                    optimisticSendBaselines.remove(key)
                    pendingOptimisticLocalIds.remove(key)
                }
                if (realtimeCatchUpTarget?.channelId?.value in channelIds) {
                    resetRealtimeCatchUpLocked()
                }
            }
            val dropKeys =
                current.items
                    .asSequence()
                    .filter { item ->
                        matching(item) &&
                            (item.key in current.retainedReadRowKeys || item.key in matchingHighWaterKeys)
                    }
                    .mapTo(mutableSetOf(), InboxItem::key)
            if (dropKeys.isEmpty()) {
                val hasStaleOtherFilterCache =
                    current.filterSnapshots.any { (filter, snap) ->
                        filter != current.selectedFilter && (channelIds == null || snap.items.any(matching))
                    }
                if (hasStaleOtherFilterCache) {
                    val keepCurrent = current.filterSnapshots[current.selectedFilter]
                    reduceState(
                        intent,
                        current.copy(
                            filterSnapshots = if (keepCurrent != null) mapOf(current.selectedFilter to keepCurrent) else emptyMap(),
                        ),
                    )
                }
                return@synchronized
            }
            val snapshot = current.snapshot
            val leaving = snapshot?.items.orEmpty().filter { it.key in dropKeys }
            val countedLeaving =
                leaving.count { item ->
                    val alreadyLeftCount =
                        !current.selectedFilter.keepsReadActivityRows() &&
                            item.key in current.retainedReadRowKeys &&
                            !item.showsUnread
                    !alreadyLeftCount
                }
            val next =
                current.copy(
                    retainedReadRowKeys = current.retainedReadRowKeys - dropKeys,
                    snapshot =
                        snapshot?.copy(
                            items = snapshot.items.filterNot { it.key in dropKeys },
                            totalCount = (snapshot.totalCount - countedLeaving).coerceAtLeast(0),
                            totalUnreadCount = (snapshot.totalUnreadCount - leaving.sumOf { it.unreadCount }).coerceAtLeast(0),
                        ),
                    pendingDeferredHide = current.pendingDeferredHide?.takeUnless { it.itemKey in dropKeys },
                )
            reduceState(intent, next, invalidateOtherFilters = true)
        }
    }

    private fun ensureChannelEntityObserver() {
        val sharedStore = channelEntityStore ?: return
        synchronized(realtimeOwnerLock) {
            if (channelEntityObserveJob?.isActive == true) return
            channelEntityObserveJob =
                scope.launch {
                    sharedStore.state.collect { entityState ->
                        applyCanonicalChannelEntities(entityState)
                    }
                }
        }
    }

    private fun applyCanonicalChannelEntities(entityState: ChannelEntityStoreState) {
        if (entityState.byChannel.isEmpty() && entityState.pendingPatches.isEmpty()) return
        synchronized(realtimeOwnerLock) {
            val current = _state.value
            val currentServerId =
                current.ownerServerId?.trim()?.takeIf { it.isNotEmpty() }
                    ?: current.snapshot?.server?.id?.value?.trim()?.takeIf { it.isNotEmpty() }
                    ?: return@synchronized
            val nextSnapshot = current.snapshot?.withCanonicalChannelEntities(entityState)
            var filtersChanged = false
            val nextFilterSnapshots =
                if (current.filterSnapshots.isEmpty()) {
                    current.filterSnapshots
                } else {
                    current.filterSnapshots.mapValues { (_, snap) ->
                        val patched = snap.withCanonicalChannelEntities(entityState)
                        if (patched !== snap) filtersChanged = true
                        patched
                    }
                }
            if (nextSnapshot !== current.snapshot || filtersChanged) {
                reduceState(
                    intent = SharedActivityIntent.ChannelEntitiesOverlaid(ServerId(currentServerId)),
                    nextState = current.copy(snapshot = nextSnapshot, filterSnapshots = nextFilterSnapshots),
                )
            }
        }
    }

    /** True when the realtime [event] means the current user lost access to the whole Server. */
    private fun RealtimeEvent.dropsServerAccess(current: SharedActivityState): Boolean =
        when (this) {
            is ServerMembershipRemoved -> serverId.value == current.ownerServerId
            is ServerDeleted -> serverId.value == current.ownerServerId
            is RealtimeRefreshRequired ->
                scope == RealtimeRefreshScope.ServerMembers &&
                    (reason == RealtimeSocketEvents.ServerMemberLeft || reason == RealtimeSocketEvents.ServerMemberRemoved) &&
                    memberId?.value != null && memberId?.value == current.ownerUserId &&
                    (serverId == null || serverId?.value == current.ownerServerId)
            else -> false
        }

    /**
     * `channel:updated` / `channel:members-updated` never mean access loss by themselves (web
     * re-reads the channel on them). For a channel with retained rows, re-read `GET /channels/:id`:
     * the server answers 404 only when the user can no longer read the channel (removed from a
     * private channel, deleted, wrong server). Only a 404 drops that channel's retained rows; a 500,
     * a network failure or any other answer is not access loss. One request per channel at a time;
     * a later event for the channel bumps its generation, so a result that was in flight over it is
     * stale and the check runs again (a stale 404 never drops rows after access was regained).
     */
    private fun checkRetainedChannelReadableLocked(channelId: String) {
        val current = _state.value
        if (!current.hasHeldRowsFor(channelId)) return
        channelAccessGenerations[channelId] = (channelAccessGenerations[channelId] ?: 0L) + 1L
        if (channelAccessChecks[channelId]?.isActive == true) return
        val ownerServerId = current.ownerServerId
        val ownerUserId = current.ownerUserId
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    while (true) {
                        val generation = synchronized(realtimeOwnerLock) { channelAccessGenerations[channelId] ?: 0L }
                        val result = conversationRepository.getConversationDetail(ChannelId(channelId), DataRequestPriority.Background)
                        val lost = result is DataResult.Error && result.error.code == "http_404"
                        val rerun =
                            synchronized(realtimeOwnerLock) {
                                val latest = _state.value
                                when {
                                    latest.ownerServerId != ownerServerId || latest.ownerUserId != ownerUserId -> false
                                    (channelAccessGenerations[channelId] ?: 0L) != generation -> latest.hasHeldRowsFor(channelId)
                                    else -> {
                                        if (lost) {
                                            dropAccessLostHolds(
                                                SharedActivityIntent.ChannelAccessLost(setOf(channelId)),
                                                channelIds = setOf(channelId),
                                            ) { item ->
                                                item.touchesChannel(setOf(channelId))
                                            }
                                        }
                                        false
                                    }
                                }
                            }
                        if (!rerun) break
                    }
                } finally {
                    synchronized(realtimeOwnerLock) {
                        if (channelAccessChecks[channelId] === coroutineContext[Job]) channelAccessChecks.remove(channelId)
                    }
                }
            }
        channelAccessChecks[channelId] = job
        job.start()
    }

    private fun SharedActivityState.hasHeldRowsFor(channelId: String): Boolean =
        hasRetainedRowsFor(channelId) || hasRealtimeHighWaterFor(channelId)

    private fun SharedActivityState.hasRealtimeHighWaterFor(channelId: String): Boolean =
        realtimeHighWater.isNotEmpty() &&
            items.any { item -> item.key in realtimeHighWater && item.touchesChannel(setOf(channelId)) }

    private fun SharedActivityState.hasRetainedRowsFor(channelId: String): Boolean =
        retainedReadRowKeys.isNotEmpty() &&
            items.any { item -> item.key in retainedReadRowKeys && item.touchesChannel(setOf(channelId)) }

    private fun RealtimeEvent.channelUpdatedId(): String? =
        (this as? RealtimeRefreshRequired)
            ?.takeIf { it.scope == RealtimeRefreshScope.Home || it.scope == RealtimeRefreshScope.ChannelMembers }
            ?.takeIf {
                it.reason == RealtimeSocketEvents.ChannelUpdated || it.reason == RealtimeSocketEvents.ChannelMembersUpdated
            }
            ?.channelId?.value?.takeIf { it.isNotBlank() }

    private fun releaseRetainedReadRows(intent: SharedActivityIntent) {
        synchronized(realtimeOwnerLock) {
            val current = _state.value
            if (current.retainedReadRowKeys.isEmpty()) return@synchronized
            reduceState(intent, current.withRetainedReadRowsReleased())
        }
    }

    /**
     * [item] joins the rows retained for this visit when this filter drops read rows and [item] is
     * still unread (it is about to be read). Rows retained earlier in the visit stay. Opening a row
     * that is already read, or already retained, changes nothing.
     */
    private fun retainReadRowLocked(intent: SharedActivityIntent, item: InboxItem) {
        val current = _state.value
        if (current.selectedFilter.keepsReadActivityRows() || !item.showsUnread) return
        if (item.key in current.retainedReadRowKeys) return
        reduceState(intent, current.copy(retainedReadRowKeys = current.retainedReadRowKeys + item.key))
    }

    private val silentPullGate =
        RaftFreshnessGate(
            nowMillis = nowMillis,
            trackOutcome = true,
        )
    private var silentPullGateOwnerToken: Long = 0L
    private var silentPullJob: Job? = null

    /**
     * Evaluates whether a [SharedActivityIntent.SilentPull] should supersede the currently active
     * [loadJob] instead of joining it (#proj-mobile:#650, matching [SharedActivityIntent.PullRefresh]'s
     * [ActivityPullJoinsInFlightRefreshWindowMillis] 10 s stale window).
     */
    private fun silentPullSupersedeDecisionLocked(current: SharedActivityState): Pair<String?, Long?> {
        val inFlightAgeMillis =
            inFlightResetLoadStartedAtMillis?.let { startedAt -> (nowMillis() - startedAt).coerceAtLeast(0L) }
        val supersedeReason =
            when {
                inFlightAgeMillis == null -> "not_refresh"
                current.snapshot == null -> "no_rows"
                inFlightAgeMillis >= ActivityPullJoinsInFlightRefreshWindowMillis -> "stale_in_flight"
                else -> null
            }
        return supersedeReason to inFlightAgeMillis
    }

    /**
     * Dispatches (or joins a fresh in-flight) [SharedActivityIntent.Refresh] and returns whether
     * that network read succeeded (`DataResult.Content` or `DataResult.Empty`). Used by
     * [SharedHomeShellStore]'s outcome-tracked [RaftFreshnessGate] (#wg-mobile-feedback:#274) and
     * silent pull-to-refresh (#proj-mobile:#512).
     */
    suspend fun refreshForFreshness(): Boolean {
        val gateToken: Long =
            synchronized(realtimeOwnerLock) {
                val token = ++silentPullGateOwnerToken
                silentPullJob?.cancel()
                silentPullJob = null
                silentPullGate.onExternalCatchUpStarted(_state.value.ownerServerId)
                token
            }
        var succeeded = false
        var cancelled = false
        try {
            val handle =
                scope.raftWithStoreScope {
                    activitySurfaceHidden = false
                    load(
                        refresh = true,
                        pullRefresh = false,
                        headerIndicator = shownRowsAreOld(),
                        freshnessCatchUp = true,
                        intent = SharedActivityIntent.Refresh,
                        fetchReason = InboxFetchReason.Visibility
                    )
                }
            handle?.first?.join()
            succeeded = handle?.second?.await() ?: false
            return succeeded
        } catch (cancellation: CancellationException) {
            cancelled = true
            throw cancellation
        } finally {
            synchronized(realtimeOwnerLock) {
                if (silentPullGateOwnerToken == gateToken) {
                    silentPullGate.onCatchUpCompleted(
                        succeeded = if (cancelled) false else succeeded,
                        visible = false,
                    )
                }
            }
        }
    }

    /**
     * Silent background refresh for Activity pull-to-refresh (#proj-mobile:#512, #650): joins a
     * fresh in-flight reset load (< [ActivityPullJoinsInFlightRefreshWindowMillis]), supersedes a
     * stale (>= 10 s) / empty-snapshot / non-refresh in-flight load, or starts a `Background` load
     * with `headerIndicator = false` so neither the pull spinner nor the header spinner flashes.
     */
    suspend fun refreshSilentForFreshness(): Boolean {
        val gateToken: Long =
            synchronized(realtimeOwnerLock) {
                val token = ++silentPullGateOwnerToken
                silentPullJob?.cancel()
                silentPullJob = null
                silentPullGate.onExternalCatchUpStarted(_state.value.ownerServerId)
                token
            }
        var succeeded = false
        var cancelled = false
        try {
            succeeded = runSilentRefreshLoad()
            return succeeded
        } catch (cancellation: CancellationException) {
            cancelled = true
            throw cancellation
        } finally {
            synchronized(realtimeOwnerLock) {
                if (silentPullGateOwnerToken == gateToken) {
                    silentPullGate.onCatchUpCompleted(
                        succeeded = if (cancelled) false else succeeded,
                        visible = false,
                    )
                }
            }
        }
    }

    private suspend fun runSilentRefreshLoad(): Boolean {
        val handle =
            scope.raftWithStoreScope {
                load(
                    refresh = true,
                    pullRefresh = false,
                    backgroundRefresh = true,
                    headerIndicator = false,
                    intent = SharedActivityIntent.SilentPull,
                    fetchReason = InboxFetchReason.Visibility,
                )
            }
        handle?.first?.join()
        return handle?.second?.await() ?: false
    }

    /**
     * Silent pull-to-refresh on Activity (#proj-mobile:#512, #650): runs [runSilentRefreshLoad]
     * under a 10 s debounce window counting realtime pushes and foreground/reconnect catch-up, while
     * still allowing a pull to supersede a stale (>= 10 s) in-flight load even if the gate was held.
     */
    fun requestSilentPull() {
        val launched =
            synchronized(realtimeOwnerLock) {
                val current = _state.value
                val inFlightLoad = loadJob?.takeUnless { it.isCompleted }
                val inFlightAgeMillis =
                    if (inFlightLoad != null) {
                        inFlightResetLoadStartedAtMillis?.let { startedAt -> (nowMillis() - startedAt).coerceAtLeast(0L) }
                    } else {
                        null
                    }
                val staleSupersede =
                    inFlightAgeMillis != null && inFlightAgeMillis >= ActivityPullJoinsInFlightRefreshWindowMillis
                val gateToken: Long =
                    if (silentPullGate.tryStartSilentPull(current.ownerServerId)) {
                        ++silentPullGateOwnerToken
                    } else if (staleSupersede) {
                        val token = ++silentPullGateOwnerToken
                        silentPullJob?.cancel()
                        silentPullJob = null
                        silentPullGate.onExternalCatchUpStarted(current.ownerServerId)
                        token
                    } else {
                        val ignoredReason = if (silentPullGate.isInFlight()) "silent_in_flight" else "silent_debounced"
                        diagnosticsLogger(
                            "store_load domain=activity phase=pull_ignored reason=$ignoredReason " +
                                "generation=$loadGeneration"
                        )
                        return
                    }
                scope.launch(start = CoroutineStart.LAZY) {
                    var succeeded = false
                    var cancelled = false
                    try {
                        succeeded = runSilentRefreshLoad()
                    } catch (cancellation: CancellationException) {
                        cancelled = true
                        throw cancellation
                    } finally {
                        synchronized(realtimeOwnerLock) {
                            if (silentPullGateOwnerToken == gateToken) {
                                silentPullGate.onCatchUpCompleted(
                                    succeeded = if (cancelled) false else succeeded,
                                    visible = false,
                                )
                            }
                        }
                    }
                }.also { job ->
                    silentPullJob = job
                }
            }
        launched.start()
    }

    fun clear() {
        // #proj-mobile:#723: before the reset, each with the owner it was read by.
        flushAllReadsOnArrival(reason = "clear")
        val (ownerServerId, clearedGeneration) = synchronized(realtimeOwnerLock) {
            val owner = _state.value.ownerServerId
            loadGeneration += 1L
            loadJob?.cancel()
            loadJob = null
            channelEntityObserveJob?.cancel()
            channelEntityObserveJob = null
            silentPullGateOwnerToken += 1L
            silentPullJob?.cancel()
            silentPullJob = null
            silentPullGate.reset()
            loadOutcome?.complete(false)
            loadOutcome = null
            foregroundResetLoadStartedAtMillis = null
            inFlightResetLoadStartedAtMillis = null
            realtimeBackgroundReconcileJob?.cancel()
            realtimeBackgroundReconcileJob = null
            realtimeBackgroundReconcileDirty = false
            realtimeBackgroundReconcileTrigger = null
            realtimeReconcileOwedOnForeground = false
            resumeFoldLoads = null
            resumeNotBeforeMillis = null
            transientFailureRecovery = false
            listReadFailedAtMillis = null
            recoveryReadPending = false
            failureRetryArmed = false
            failureRetryResult = "none"
            failureRetryAttempts = 0
            listRecoveryRound = null
            staleRecovery.reset()
            channelAccessChecks.values.forEach(Job::cancel)
            channelAccessChecks.clear()
            channelAccessGenerations.clear()
            clearRealtimeHighWaterLocked()
            resetRealtimeCatchUpLocked()
            pressedDoneAwaitingPosition.clear()
            latestLiveActivitySeqByScope.clear()
            resetInPlaceReconcileLocked()
            pendingThreadFollowMutations = emptySet()
            deferredThreadFollows = emptyMap()
            owner to loadGeneration
        }
        scope.raftRunOnStoreScope {
            val shouldClearFlags =
                synchronized(realtimeOwnerLock) {
                    clearedGeneration == loadGeneration &&
                        (
                            _state.value.catchUpRefreshing ||
                                _state.value.silentPullRefreshing ||
                                _state.value.visibilityRefreshing ||
                                _state.value.backgroundRefreshing
                        )
                }
            if (shouldClearFlags) {
                _state.update { state ->
                    state.copy(
                        backgroundRefreshing = false,
                        catchUpRefreshing = false,
                        silentPullRefreshing = false,
                        visibilityRefreshing = false,
                    )
                }
            }
        }
        ownerServerId?.let { serverId -> replyThreadFreshnessLedger.invalidateServer(serverId, cause = "activity_cleared") }
        clearReplyPrewarmState()
        // The shell scope is released (sign-out closes it) or the store is reset: send what is held.
        localReadAckHold.flush(ActivityListRowHeldEnd.Signout)
        cancelReadAllPendingRetry()
        readAllSettledTrace.onOwnerChangedOrReset()
    }

    /**
     * The process session was cleared (sign-out): every held `local_read` lowering goes now, as a
     * lowering ([ActivityListRowHeldEnd.Signout]).
     */
    fun flushHeldListRowsOnSignout() {
        localReadAckHold.flush(ActivityListRowHeldEnd.Signout)
    }

    fun reset() {
        scope.raftRunOnStoreScope {
            resetOnStore()
        }
    }

    private fun resetOnStore() {
        clear()
        presentationStore.clear()
        synchronized(realtimeOwnerLock) {
            readOverlay.clear()
            absentLive.clear()
            doneOverlay.clear()
            pressedDoneAwaitingPosition.clear()
            latestLiveActivitySeqByScope.clear()
            threadFollowOverlay.clear()
            doneFrontierHold.clear()
            unreadFlipTrace.reset()
            doneReappearTrace.reset()
            ownActivityRequests.clear()
            scopedMarkReadPredictionSource = null
            lastResetLoadStartedAtMillis = null
            lastRowsReadAtEpochMillis = null
            freshFilterReadAtMillis.clear()
            warmServerStates.clear()
            readPredictionRevisions = emptyMap()
            readPredictionItemKeys = emptyMap()
            readPredictionHolds = emptyMap()
            readPredictionRemovedUnread = emptyMap()
            offPageReadPredictionRevisions = emptyMap()
            resolvedMentionActionKeys = emptyMap()
            pendingThreadFollowMutations = emptySet()
            deferredThreadFollows = emptyMap()
            // task #399 review: parked ids and the fetch flag belong to the
            // old owner/server; a stale park would suppress hydration for the
            // next session's DM rows.
            unresolvedDmPeerChannelIds = emptySet()
            dmPeerNamesFetchInFlight = false
            _state.value = SharedActivityState()
        }
    }

    private fun prewarmVisibleReplyThreads(markers: Set<ActivityReplyThreadPrewarmMarker>) {
        val nextVisible = markers.map(::stampReplyThreadPrewarmMarker).associateBy { it.key }
        val previousVisible =
            synchronized(replyPrewarmOwnerLock) {
                val previous = visibleReplyPrewarmMarkers
                visibleReplyPrewarmMarkers = nextVisible
                previous
            }

        val activeKeys =
            synchronized(replyPrewarmOwnerLock) { nextVisible.keys + tailReplyPrewarmMarkers.keys }
        cancelReplyPrewarmJobsNotIn(activeKeys)

        nextVisible.values.forEach { marker ->
            val key = marker.key
            val enteredViewport = key !in previousVisible
            val versionChanged = previousVisible[key]?.contentGeneration !== marker.contentGeneration
            val shouldLaunch =
                synchronized(replyPrewarmOwnerLock) {
                    if (completedReplyPrewarmGenerations[key] === marker.contentGeneration) return@synchronized false
                    if (replyPrewarmJobs[key]?.isCompleted == false) return@synchronized false
                    if (
                        !enteredViewport &&
                        !versionChanged &&
                        failedReplyPrewarmGenerations[key] === marker.contentGeneration
                    ) {
                        return@synchronized false
                    }
                    activeReplyPrewarmMarkerLocked(key)?.contentGeneration === marker.contentGeneration
                }
            if (!shouldLaunch) {
                return@forEach
            }
            launchReplyThreadPrewarm(marker)
        }
    }

    private fun launchReplyThreadPrewarm(marker: ActivityReplyThreadPrewarmMarker): Job {
        val key = marker.key
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val enqueuedAtMillis = foregroundLoadGate.nowMillis()
                try {
                    delay(SharedActivityPrewarmSettleMillis)
                    val result: DataResult<Unit>? =
                        withReplyPrewarmPermit(key.serverId) {
                            // A conversation is judged with its anchor message, by the prewarm itself.
                            if (!key.isConversation && replyThreadContentCached(marker)) return@withReplyPrewarmPermit null
                            awaitForegroundLoadIdle(key)
                            if (foregroundOpenOwnsLoad(marker, enqueuedAtMillis)) return@withReplyPrewarmPermit null
                            fetchReplyPrewarm(marker)
                        }
                    if (activeReplyPrewarmMarker(key)?.contentGeneration !== marker.contentGeneration) return@launch
                    when (result) {
                        null -> {
                            // The shared cache already holds the thread's current content (an earlier
                            // open or prewarm, or an open made while this one was queued), so a second
                            // identical request would be pure waste.
                            val accepted =
                                synchronized(replyPrewarmOwnerLock) {
                                    if (activeReplyPrewarmMarkerLocked(key)?.contentGeneration !== marker.contentGeneration) {
                                        return@synchronized false
                                    }
                                    marker.contentGeneration?.let { completedReplyPrewarmGenerations[key] = it }
                                    failedReplyPrewarmGenerations.remove(key)
                                    true
                                }
                            if (!accepted) return@launch
                            diagnosticsLogger(
                                "activity_reply_prewarm_result result=skipped reason=content_cached " +
                                    "serverId=${key.serverId} parentChannelId=${key.parentChannelId} " +
                                    "parentMessageId=${key.parentMessageId} threadChannelId=${key.threadChannelId}"
                            )
                        }
                        is DataResult.Content -> {
                            val accepted =
                                synchronized(replyPrewarmOwnerLock) {
                                    if (activeReplyPrewarmMarkerLocked(key)?.contentGeneration !== marker.contentGeneration) {
                                        return@synchronized false
                                    }
                                    marker.contentGeneration?.let { completedReplyPrewarmGenerations[key] = it }
                                    failedReplyPrewarmGenerations.remove(key)
                                    true
                                }
                            if (!accepted) return@launch
                            diagnosticsLogger(
                                "activity_reply_prewarm_result result=success serverId=${key.serverId} " +
                                    "parentChannelId=${key.parentChannelId} parentMessageId=${key.parentMessageId} " +
                                    "threadChannelId=${key.threadChannelId}"
                            )
                        }
                        is DataResult.Empty -> {
                            val accepted =
                                synchronized(replyPrewarmOwnerLock) {
                                    if (activeReplyPrewarmMarkerLocked(key)?.contentGeneration !== marker.contentGeneration) {
                                        return@synchronized false
                                    }
                                    marker.contentGeneration?.let { failedReplyPrewarmGenerations[key] = it }
                                    true
                                }
                            if (!accepted) return@launch
                            diagnosticsLogger(
                                "activity_reply_prewarm_result result=empty reason=${result.reason.name} " +
                                    "serverId=${key.serverId} parentChannelId=${key.parentChannelId} " +
                                    "parentMessageId=${key.parentMessageId} threadChannelId=${key.threadChannelId}"
                            )
                        }
                        is DataResult.Error -> {
                            val accepted =
                                synchronized(replyPrewarmOwnerLock) {
                                    if (activeReplyPrewarmMarkerLocked(key)?.contentGeneration !== marker.contentGeneration) {
                                        return@synchronized false
                                    }
                                    marker.contentGeneration?.let { failedReplyPrewarmGenerations[key] = it }
                                    true
                                }
                            if (!accepted) return@launch
                            diagnosticsLogger(
                                "activity_reply_prewarm_result result=error code=${result.error.code} " +
                                    "serverId=${key.serverId} parentChannelId=${key.parentChannelId} " +
                                    "parentMessageId=${key.parentMessageId} threadChannelId=${key.threadChannelId}"
                            )
                        }
                        is DataResult.NoPermission -> {
                            val accepted =
                                synchronized(replyPrewarmOwnerLock) {
                                    if (activeReplyPrewarmMarkerLocked(key)?.contentGeneration !== marker.contentGeneration) {
                                        return@synchronized false
                                    }
                                    marker.contentGeneration?.let { failedReplyPrewarmGenerations[key] = it }
                                    true
                                }
                            if (!accepted) return@launch
                            diagnosticsLogger(
                                "activity_reply_prewarm_result result=no_permission code=${result.blocker.code} " +
                                    "serverId=${key.serverId} parentChannelId=${key.parentChannelId} " +
                                    "parentMessageId=${key.parentMessageId} threadChannelId=${key.threadChannelId}"
                            )
                        }
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (throwable: Throwable) {
                    synchronized(replyPrewarmOwnerLock) {
                        if (activeReplyPrewarmMarkerLocked(key)?.contentGeneration === marker.contentGeneration) {
                            marker.contentGeneration?.let { failedReplyPrewarmGenerations[key] = it }
                        }
                    }
                    diagnosticsLogger(
                        "activity_reply_prewarm_result result=exception errorType=${throwable::class.simpleName.orEmpty()} " +
                            "serverId=${key.serverId} parentChannelId=${key.parentChannelId} " +
                            "parentMessageId=${key.parentMessageId} threadChannelId=${key.threadChannelId}"
                    )
                } finally {
                    val currentJob = currentCoroutineContext()[Job]
                    val retryMarker =
                        synchronized(replyPrewarmOwnerLock) {
                            if (replyPrewarmJobs[key] !== currentJob) return@synchronized null
                            replyPrewarmJobs.remove(key)
                            // The row may be back on screen while this job, cancelled when it left, was still
                            // ending (its load had been sent and goes on): it is asked for again, and finds
                            // that load's answer in the slot.
                            visibleReplyPrewarmMarkers[key]
                                ?.takeIf { latest ->
                                    latest.contentGeneration !== marker.contentGeneration || currentJob?.isCancelled == true
                                }
                        }
                    retryMarker?.let(::launchReplyThreadPrewarm)
                }
            }
        val incumbent =
            synchronized(replyPrewarmOwnerLock) {
                if (activeReplyPrewarmMarkerLocked(key)?.contentGeneration !== marker.contentGeneration) {
                    return@synchronized null
                }
                replyPrewarmJobs[key]
                    ?.takeUnless(Job::isCompleted)
                    ?: run {
                        replyPrewarmJobs[key] = job
                        job
                    }
            }
        if (incumbent !== job) {
            job.cancel()
            return incumbent ?: job
        }
        diagnosticsLogger(
            "activity_reply_prewarm_start serverId=${key.serverId} parentChannelId=${key.parentChannelId} " +
                "parentMessageId=${key.parentMessageId} threadChannelId=${key.threadChannelId}"
        )
        job.start()
        return job
    }

    /**
     * Runs [load] on one of the [SharedActivityReplyPrewarmConcurrency] prewarm permits, never while a 429's
     * wait runs (#proj-mobile:#743): what is queued then stays queued, holding no permit, until it is over.
     */
    private suspend fun <T> withReplyPrewarmPermit(serverId: String, load: suspend () -> T): T {
        while (true) {
            val wait = replyPrewarmPausedForMillis(serverId)
            if (wait > 0L) {
                delay(wait)
                continue
            }
            replyPrewarmSemaphore.acquire()
            try {
                if (replyPrewarmPausedForMillis(serverId) <= 0L) return load()
            } finally {
                replyPrewarmSemaphore.release()
            }
        }
    }

    private fun replyPrewarmPausedForMillis(serverId: String): Long =
        prewarmRateLimitPause.remainingMillis(
            accountId = _state.value.ownerUserId?.trim().orEmpty(),
            environmentId = apiEnvironmentId(),
            serverId = serverId,
        )

    /** Returns when the load is over, also for a row that left meanwhile: its permit covers the real request. */
    private suspend fun fetchReplyPrewarm(marker: ActivityReplyThreadPrewarmMarker): DataResult<Unit> {
        synchronized(replyPrewarmOwnerLock) { replyPrewarmFetchingKeys += marker.key }
        return try {
            prewarmReplyThread(marker)
        } finally {
            synchronized(replyPrewarmOwnerLock) { replyPrewarmFetchingKeys -= marker.key }
        }
    }

    /**
     * #proj-mobile:#743: the person pressed a row, so its open is likely a moment away: its message is
     * loaded now, ahead of the visible rows (no settle, no permit, no foreground gate), into the slot
     * the open joins. A load of the row already running is left to finish: the open joins that one, so
     * no second request goes out. A 429's wait holds here too (the open itself still asks). A press leaves
     * the load of the row pressed before it alone: that one still records what came of it. At most
     * [SharedActivityPressedPrewarmConcurrency] run at once.
     */
    private fun prewarmPressedRow(pressed: ActivityReplyThreadPrewarmMarker) {
        val marker = stampReplyThreadPrewarmMarker(pressed).copy(pressed = true)
        val key = marker.key
        if (replyPrewarmPausedForMillis(key.serverId) > 0L) return
        val skip =
            synchronized(replyPrewarmOwnerLock) {
                pressedPrewarmJobs.removeAll(Job::isCompleted)
                key in replyPrewarmFetchingKeys ||
                    completedReplyPrewarmGenerations[key] === marker.contentGeneration ||
                    pressedPrewarmJobs.size >= SharedActivityPressedPrewarmConcurrency
            }
        if (skip) return
        // The row's own queued prewarm, if any, joins this load or finds its content when its turn comes.
        val job =
            scope.launch {
                if (!key.isConversation && replyThreadContentCached(marker)) return@launch
                val result =
                    try {
                        fetchReplyPrewarm(marker)
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (throwable: Throwable) {
                        diagnosticsLogger(
                            "activity_reply_prewarm_result result=exception pressed=true " +
                                "errorType=${throwable::class.simpleName.orEmpty()} threadChannelId=${key.threadChannelId}"
                        )
                        return@launch
                    }
                if (result is DataResult.Content) {
                    synchronized(replyPrewarmOwnerLock) {
                        marker.contentGeneration?.let { completedReplyPrewarmGenerations[key] = it }
                        failedReplyPrewarmGenerations.remove(key)
                    }
                }
                diagnosticsLogger(
                    "activity_reply_prewarm_result pressed=true result=${if (result is DataResult.Content) "success" else "failed"} " +
                        "serverId=${key.serverId} threadChannelId=${key.threadChannelId}"
                )
            }
        synchronized(replyPrewarmOwnerLock) { pressedPrewarmJobs += job }
    }

    /**
     * Foreground priority: a visible conversation / thread page that is loading its first content
     * must not compete with background prewarm. Prewarms already loading finish; this one waits
     * (bounded by the gate's lease timeout) before it starts.
     */
    private suspend fun awaitForegroundLoadIdle(key: ActivityReplyThreadPrewarmKey) {
        val gate = foregroundLoadGate
        val foregroundLoads = gate.activeCount()
        if (foregroundLoads == 0) return
        val startedAt = gate.nowMillis()
        diagnosticsLogger(
            "activity_reply_prewarm_deferred reason=foreground_open queued=${queuedReplyPrewarmCount()} " +
                "foregroundLoads=$foregroundLoads serverId=${key.serverId} parentChannelId=${key.parentChannelId} " +
                "parentMessageId=${key.parentMessageId} threadChannelId=${key.threadChannelId}"
        )
        val outcome = gate.awaitIdle()
        val reason = if (outcome == SharedForegroundGateWait.TimedOut) "timeout" else "released"
        diagnosticsLogger(
            "activity_reply_prewarm_resumed reason=$reason waitedMs=${gate.nowMillis() - startedAt} " +
                "queued=${queuedReplyPrewarmCount()} serverId=${key.serverId} parentChannelId=${key.parentChannelId} " +
                "parentMessageId=${key.parentMessageId} threadChannelId=${key.threadChannelId}"
        )
    }

    /**
     * Drop a queued prewarm only when BOTH hold: the user opened this thread after it was queued, and
     * the shared cache now has that thread's current content. An open that failed or closed before
     * loading leaves no current entry, so the prewarm runs normally.
     */
    private suspend fun foregroundOpenOwnsLoad(marker: ActivityReplyThreadPrewarmMarker, sinceMillis: Long): Boolean {
        val key = marker.key
        val opened =
            foregroundLoadGate.foregroundOpenedSince(
                sinceMillis = sinceMillis,
                serverId = key.serverId,
                threadId = key.threadChannelId,
                parentChannelId = key.parentChannelId,
                parentMessageId = key.parentMessageId,
            )
        return opened && replyThreadContentCached(marker)
    }

    /** Registered prewarms that have not started loading (waiting on the semaphore or the gate). */
    private fun queuedReplyPrewarmCount(): Int =
        synchronized(replyPrewarmOwnerLock) {
            (replyPrewarmJobs.values.count { job -> !job.isCompleted } - replyPrewarmFetchingKeys.size).coerceAtLeast(0)
        }

    // Lower-priority click-progressive "tail": after row N is consumed, warm the remaining
    // eligible rows from N+1 top-first, reusing the exact
    // visible-prewarm machinery (same marker/key, same prewarmReplyThread, same replyPrewarmSemaphore,
    // same completed/active/failed dedup maps, same shared candidate cache). Visible keys are handled
    // by the visible flow and skipped here. A single serialized loop launches one tail item at a
    // time and awaits it, so
    // the tail never holds more than one permit — it can only run when the visible set is not
    // saturating the shared Semaphore, and total concurrency stays bounded by that Semaphore.
    private fun prewarmActivityTail(orderedMarkers: List<ActivityReplyThreadPrewarmMarker>) {
        val nextTail = LinkedHashMap<ActivityReplyThreadPrewarmKey, ActivityReplyThreadPrewarmMarker>()
        orderedMarkers.map(::stampReplyThreadPrewarmMarker).forEach { marker ->
            nextTail.getOrPut(marker.key) { marker }
        }
        synchronized(replyPrewarmOwnerLock) { tailReplyPrewarmMarkers = nextTail }

        tailPrewarmLoopJob?.cancel()
        tailPrewarmLoopJob = null
        // The tail is generation-owned: it holds at most ONE in-flight launched job at a time. That
        // job is launched in the store scope (a sibling of the loop), so cancelling the loop alone
        // would orphan it. On replan we therefore also cancel the still-alive tail job. A version
        // change keeps the same key in nextTail (so the key-based cancelReplyPrewarmJobsNotIn below
        // will NOT reap it), which is exactly the case that would otherwise leave A(v1) running
        // while A(v2) is skipped as "already active". Cancelling this Activity-level waiter drops a
        // load that sent nothing yet; one already sent goes on, and the job ends with it.
        //
        // Persistent drain barrier: rapid consecutive replans (v1 -> v2 -> v3 ...) can arrive while
        // an earlier cancelled job is still unwinding AND the superseded loop is still parked before
        // it published a fresh tailInFlightJob. A plain snapshot of tailInFlightJob would be null in
        // that window, letting the newest generation run alongside the still-draining job. Instead
        // we track the one job that must drain in tailDrainBarrier: the current in-flight job if any,
        // otherwise the barrier already in progress. Every generation cancels and re-joins that SAME
        // job before launching, so all replans serialize behind it and tail concurrency stays <= 1.
        val draining = tailInFlightJob ?: tailDrainBarrier
        draining?.cancel()
        tailDrainBarrier = draining
        tailInFlightJob = null
        val activeKeys =
            synchronized(replyPrewarmOwnerLock) { visibleReplyPrewarmMarkers.keys + nextTail.keys }
        cancelReplyPrewarmJobsNotIn(activeKeys)

        if (nextTail.isEmpty() && draining == null) return
        val ordered = nextTail.values.toList()
        tailPrewarmLoopJob =
            scope.launch {
                // Await the drain barrier (chained across generations) before evaluating this order,
                // so tail concurrency never exceeds one and a re-versioned item is re-launched (not
                // skipped because its old-version job still looked "active"). Clear the barrier by
                // identity only after it has actually completed.
                draining?.join()
                if (tailDrainBarrier === draining) tailDrainBarrier = null
                runReplyPrewarmTail(ordered)
            }
    }

    private suspend fun runReplyPrewarmTail(orderedMarkers: List<ActivityReplyThreadPrewarmMarker>) {
        var launched = 0
        for (marker in orderedMarkers) {
            if (launched >= tailPrewarmDepthCap) return
            if (!shouldLaunchTailPrewarm(marker)) continue
            launched++
            val job = launchReplyThreadPrewarm(marker)
            tailInFlightJob = job
            job.join()
            if (tailInFlightJob === job) tailInFlightJob = null
        }
    }

    private fun shouldLaunchTailPrewarm(marker: ActivityReplyThreadPrewarmMarker): Boolean {
        return synchronized(replyPrewarmOwnerLock) {
            val key = marker.key
            if (key in visibleReplyPrewarmMarkers) return@synchronized false
            if (completedReplyPrewarmGenerations[key] === marker.contentGeneration) return@synchronized false
            if (replyPrewarmJobs[key]?.isCompleted == false) return@synchronized false
            if (failedReplyPrewarmGenerations[key] === marker.contentGeneration) return@synchronized false
            activeReplyPrewarmMarkerLocked(key)?.contentGeneration === marker.contentGeneration
        }
    }

    private fun activeReplyPrewarmMarker(
        key: ActivityReplyThreadPrewarmKey
    ): ActivityReplyThreadPrewarmMarker? =
        synchronized(replyPrewarmOwnerLock) { activeReplyPrewarmMarkerLocked(key) }

    private fun activeReplyPrewarmMarkerLocked(
        key: ActivityReplyThreadPrewarmKey
    ): ActivityReplyThreadPrewarmMarker? =
        visibleReplyPrewarmMarkers[key] ?: tailReplyPrewarmMarkers[key]

    private fun stampReplyThreadPrewarmMarker(
        marker: ActivityReplyThreadPrewarmMarker
    ): ActivityReplyThreadPrewarmMarker {
        _state.value.items
            .firstOrNull { item -> item.matchesPrewarmMarkerKey(marker.key) }
            ?.let { item ->
                replyThreadFreshnessLedger.acceptSummary(
                    marker.key.serverId,
                    marker.key.threadChannelId,
                    item.replyThreadSummaryFact()
                )
            }
        val generation = replyThreadFreshnessLedger.captureContent(marker.key.serverId, marker.key.threadChannelId)
        return marker.copy(contentGeneration = generation)
    }

    private fun advanceReplyThreadContent(existing: InboxItem, patched: InboxItem, realtimeMessageId: String?) {
        val serverId = _state.value.ownerServerId ?: return
        val threadId = existing.activityFreshnessThreadId() ?: return
        replyThreadFreshnessLedger.acceptSummary(
            serverId,
            threadId,
            patched.replyThreadSummaryFact(),
            realtimeMessageId = realtimeMessageId,
        )
    }

    /**
     * Hands 3ebf97ba: any non-echo live `message:new` on the active server invalidates captured
     * prewarm generations for that conversation (channel, joint channel, DM, or reply thread),
     * even when the row is not listed or not patched in place.
     */
    private fun acceptMessageNewFreshness(message: Message) {
        val serverId = _state.value.ownerServerId?.trim()?.takeIf { it.isNotBlank() } ?: return
        val threadId =
            message.threadChannelId?.value?.trim()?.takeIf { it.isNotBlank() }
                ?: message.channelId?.value?.trim()?.takeIf { it.isNotBlank() }
                ?: message.threadId.value.trim().takeIf { it.isNotBlank() }
                ?: return
        replyThreadFreshnessLedger.acceptRealtimeMessage(serverId, threadId, message)
    }

    private fun acceptMessageUpdatedFreshness(message: Message) {
        val serverId = _state.value.ownerServerId?.trim()?.takeIf { it.isNotBlank() } ?: return
        val candidateThreadIds =
            setOfNotNull(
                message.channelId?.value,
                message.threadChannelId?.value,
                message.threadId.value
            )
        val item =
            _state.value.items.firstOrNull { candidate ->
                (candidate.kind == InboxItemKind.Thread || candidate.isChannelOrDmRow()) &&
                    candidateThreadIds.any { threadId ->
                        candidate.threadChannelId?.value == threadId || candidate.channelId.value == threadId
                    }
            }
        val threadId =
            item?.activityFreshnessThreadId()
                ?: message.threadChannelId?.value?.trim()?.takeIf { it.isNotBlank() }
                ?: message.channelId?.value?.trim()?.takeIf { it.isNotBlank() }
                ?: message.threadId.value.trim().takeIf { it.isNotBlank() }
                ?: return
        replyThreadFreshnessLedger.acceptMessageMutation(serverId, threadId, message)
    }

    private fun cancelReplyPrewarmJobsNotIn(activeKeys: Set<ActivityReplyThreadPrewarmKey>) {
        val jobsToCancel =
            synchronized(replyPrewarmOwnerLock) {
                replyPrewarmJobs
                    .filterKeys { key -> key !in activeKeys }
                    .values
                    .toList()
            }
        jobsToCancel.forEach(Job::cancel)
    }

    private fun clearReplyPrewarmState() {
        tailPrewarmLoopJob?.cancel()
        tailPrewarmLoopJob = null
        tailInFlightJob?.cancel()
        tailInFlightJob = null
        tailDrainBarrier?.cancel()
        tailDrainBarrier = null
        val jobsToCancel =
            synchronized(replyPrewarmOwnerLock) {
                val jobs = replyPrewarmJobs.values + pressedPrewarmJobs
                pressedPrewarmJobs.clear()
                replyPrewarmJobs.clear()
                visibleReplyPrewarmMarkers = emptyMap()
                tailReplyPrewarmMarkers = emptyMap()
                completedReplyPrewarmGenerations.clear()
                failedReplyPrewarmGenerations.clear()
                jobs
            }
        jobsToCancel.forEach(Job::cancel)
    }

    private fun rememberedFilter(serverId: String): InboxFilter =
        filterPreferences?.read(serverId, activityPinsEnabled = isActivityPinsEnabled(serverId)) ?: InboxFilter.All

    private fun setFilter(filter: InboxFilter) {
        // The pick is this server's filter from now on (web writeActivityFilterChoice).
        filterPreferences?.write(_state.value.ownerServerId, filter)
        val changed =
            synchronized(realtimeOwnerLock) {
                if (_state.value.selectedFilter == filter) return@synchronized false
                clearRealtimeHighWaterLocked()
                // Switching filter releases the rows read this visit: they leave the filter they
                // were read in, and that filter's cached page too.
                val released = _state.value.withRetainedReadRowsReleased()
                val leftFilterCache =
                    released.snapshot?.let { left -> released.filterSnapshots + (released.selectedFilter to left) }
                        ?: released.filterSnapshots
                val cachedSnapshot = leftFilterCache[filter]
                _state.value =
                    released.copy(
                        filterSnapshots = leftFilterCache,
                        selectedFilter = filter,
                        snapshot = cachedSnapshot,
                        loaded = cachedSnapshot != null,
                        loading = cachedSnapshot == null,
                        refreshing = false,
                        pullRefreshing = false,
                        loadingMore = false,
                        errorCode = null,
                        loadMoreErrorCode = null,
                        pendingDeferredHide = null
                    )
                true
            }
        if (!changed) return
        load(refresh = true, headerIndicator = true, intent = SharedActivityIntent.SetFilter(filter), fetchReason = InboxFetchReason.Manual)
    }

    /**
     * The shell switched to [SharedActivityIntent.ServerSelected.serverId] (Hands 20db9f61).
     *
     * One store serves the shell across server switches and the panel's mount-time LoadInitial
     * does not run again, so the switch owns the feed: the rows cached for that server (persist
     * key = user + server + filter) show at once, or the loading state when there are none, and a
     * load always revalidates them.
     *
     * Repeated intents for the server the store already owns are no-ops; the load started here
     * is the single flight for the switch and a later Refresh joins it.
     */
    private fun selectServer(intent: SharedActivityIntent.ServerSelected) {
        val serverId = intent.serverId.trim().takeIf { it.isNotBlank() } ?: return
        // #proj-mobile:#723: reads on arrival held for the server left go now, with the owner they were read by.
        if (_state.value.ownerServerId != serverId) flushAllReadsOnArrival(reason = "server_switch")
        var warmHit = false
        val switched =
            synchronized(realtimeOwnerLock) {
                val current = _state.value
                if (current.ownerServerId == serverId) return@synchronized false
                // Never bound to a server and nothing loading: the first LoadInitial binds the store.
                if (current.ownerServerId == null && loadJob?.isActive != true) return@synchronized false
                current.ownerServerId?.let { previous ->
                    if (current.snapshot != null) {
                        rememberWarmServerStateLocked(previous, current)
                    }
                    replyThreadFreshnessLedger.invalidateServer(previous, cause = "activity_server_switch")
                }
                clearRealtimeHighWaterLocked()
                resetRealtimeCatchUpLocked()
                pressedDoneAwaitingPosition.clear()
                latestLiveActivitySeqByScope.clear()
                resetInPlaceReconcileLocked()
                // #raft-architecture:#81: a list-recovery round belongs to the server it started on.
                listRecoveryRound = null
                silentPullGateOwnerToken += 1L
                silentPullJob?.cancel()
                silentPullJob = null
                silentPullGate.reset()
                presentationStore.clear()
                lastRowsReadAtEpochMillis = null
                freshFilterReadAtMillis.clear()
                // Web registerServerReset (slock #11383) starts the new server on its last
                // Activity filter (All when none); when warm in-memory state matches `(ownerUserId,
                // serverId, targetFilter)` restore it synchronously at 0ms while revalidating.
                val targetFilter = rememberedFilter(serverId)
                val warm =
                    warmServerStates[serverId]?.takeIf {
                        it.ownerUserId == current.ownerUserId &&
                            it.state.snapshot != null &&
                            it.state.selectedFilter == targetFilter
                    }
                val nextState =
                    if (warm != null) {
                        warmHit = true
                        realtimeHighWater.putAll(warm.realtimeHighWater)
                        optimisticSendBaselines.putAll(warm.optimisticSendBaselines)
                        warm.pendingOptimisticLocalIds.forEach { (key, ids) ->
                            pendingOptimisticLocalIds[key] = ids.toMutableList()
                        }
                        lastRowsReadAtEpochMillis = warm.lastRowsReadAtEpochMillis
                        warm.state.copy(
                            ownerServerId = serverId,
                            ownerUserId = current.ownerUserId,
                            selectedFilter = targetFilter,
                            loading = false,
                            refreshing = true,
                            errorCode = null,
                            loadMoreErrorCode = null,
                            latestRepliesState = ActivityLatestRepliesState(),
                        )
                    } else {
                        SharedActivityState(
                            ownerServerId = serverId,
                            ownerUserId = current.ownerUserId,
                            selectedFilter = targetFilter,
                            loading = true,
                        )
                    }
                reduceState(intent, nextState)
                true
            }
        if (!switched) return
        localReadAckHold.flush(ActivityListRowHeldEnd.ServerSwitch)
        cancelReadAllPendingRetry()
        readAllSettledTrace.onOwnerChangedOrReset()
        diagnosticsLogger(
            "store_load domain=activity phase=server_selected serverId=$serverId " +
                "warmHit=$warmHit cached=${_state.value.snapshot != null}"
        )
        load(refresh = true, headerIndicator = true, intent = SharedActivityIntent.LoadInitial, fetchReason = InboxFetchReason.Initial)
    }

    private fun rememberWarmServerStateLocked(serverId: String, state: SharedActivityState) {
        warmServerStates.remove(serverId)
        warmServerStates[serverId] =
            WarmActivityServerState(
                ownerUserId = state.ownerUserId,
                state =
                    state.copy(
                        loading = false,
                        refreshing = false,
                        pullRefreshing = false,
                        backgroundRefreshing = false,
                        catchUpRefreshing = false,
                        silentPullRefreshing = false,
                        visibilityRefreshing = false,
                        errorCode = null,
                        loadMoreErrorCode = null,
                    ),
                realtimeHighWater = realtimeHighWater.toMap(),
                optimisticSendBaselines = optimisticSendBaselines.toMap(),
                pendingOptimisticLocalIds = pendingOptimisticLocalIds.mapValues { (_, ids) -> ids.toList() },
                lastRowsReadAtEpochMillis = lastRowsReadAtEpochMillis,
            )
        while (warmServerStates.size > MAX_WARM_ACTIVITY_SERVERS) {
            val oldest = warmServerStates.entries.firstOrNull()?.key ?: break
            warmServerStates.remove(oldest)
        }
    }

    private suspend fun applyRealtimeEvent(intent: SharedActivityIntent.ApplyRealtimeEvent) {
        if (intent.event is PerReceiverReadStateChanged) {
            applyPerReceiverReadStateChanged(intent.event)
            return
        }
        applyRealtimeEventImmediately(intent)
    }

    private fun applyRealtimeEventImmediately(intent: SharedActivityIntent.ApplyRealtimeEvent) {
        var preparedArrival: PreparedArrivalRead? = null
        val outcome =
            synchronized(realtimeOwnerLock) {
                val event = intent.event
                val readingOnSight = if (event is MessageNew || event is ThreadUpdated) conversationsReadOnSight() else null
                preparedArrival = enqueueReadOnArrivalLocked(event, readingOnSight)
                if (event is ActivityDoneUpdated) {
                    applyActivityDoneUpdatedLocked(event, intent)
                } else {
                    ActivityDoneUpdatedOutcome(
                        applyRealtimeEventLocked(intent, readingOnSight, arrivalHeld = preparedArrival?.held),
                        settledPressedDone = null,
                    )
                }
            }
        preparedArrival?.start()
        publishSettledPressedDone(outcome.settledPressedDone)
        outcome.reconcileJob?.start()
        ensureDmPeerNames()
    }

    /**
     * `task_waiting_on_you_v0` (botiverse/slock #16759 / #17085): when `task:updated` lands a new
     * waiting-on-you hold on a task whose conversation row is currently listed in Activity, re-read
     * that row (`?ids=`, trigger `task_waiting`) when row-position is on, or schedule a throttled
     * background list reconcile when it is off. Unlisted tasks, flag-off servers, non-waiting updates,
     * and repeat updates under the same hold (`claimedAt` unchanged) make zero requests.
     */
    private fun reconcileTaskWaiting(intent: SharedActivityIntent.ReconcileTaskWaiting) {
        val reconcileJob =
            synchronized(realtimeOwnerLock) {
                val current = _state.value
                val ownerServerId = current.ownerServerId?.takeIf { it.isNotBlank() } ?: return@synchronized null
                if (ownerServerId != intent.serverId) return@synchronized null
                if (!taskWaitingOnYouEnabled(ownerServerId)) return@synchronized null
                val currentUserId = current.ownerUserId?.takeIf { it.isNotBlank() } ?: return@synchronized null
                if (!liveTaskWaitsOn(intent.task, currentUserId)) return@synchronized null
                val row =
                    current.snapshot?.items?.firstOrNull { item ->
                        item.isTaskConversation && item.taskConversation?.taskId == intent.task.id
                    } ?: return@synchronized null
                val previous = intent.previous
                val newHold =
                    row.taskWaiting == null ||
                        (
                            previous != null &&
                                (!liveTaskWaitsOn(previous, currentUserId) || previous.claimedAt != intent.task.claimedAt)
                            )
                if (!newHold) return@synchronized null
                if (rowPositionOnLocked() && row.isActivityPositionRow()) {
                    val scopeId = row.activityRowScopeId()
                    if (scopeId != null) {
                        requestRowRereadLocked(scopeId, InboxRefreshTrigger.TaskWaiting)
                        return@synchronized null
                    }
                }
                scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.TaskWaiting)
            }
        reconcileJob?.start()
    }

    private fun applyRealtimeEventLocked(
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        readingOnSight: Set<String>? = conversationsReadOnSight(),
        arrivalHeld: PendingArrivalRead? = null,
    ): Job? {
        val event = intent.event
        if (event.dropsServerAccess(_state.value)) {
            dropAccessLostHolds(intent, channelIds = null) { true }
        }
        event.channelUpdatedId()?.let(::checkRetainedChannelReadableLocked)
        if (event is NotificationRetracted) {
            requestSyncPullForRetract(event)
            return null
        }
        if (event is ActivityDoneUpdated) {
            return applyActivityDoneUpdatedLocked(event, intent).reconcileJob
        }
        if (event is ThreadFollowersUpdated) {
            // A task conversation row shows the reader's follow state (Unfollow / Follow). The frame
            // (slock threadFollowerRealtimeService, to the conversation's room) does not say whose
            // follow changed — another device, a server auto-follow, or an agent — so only a row
            // for that conversation re-reads Activity, through the debounced single-flight
            // background reconcile. Thread rows keep today's behavior (web refetches agent
            // followers only).
            val threadChannelId = event.threadChannelId
            val hasRow = _state.value.items.any { it.isTaskConversation && it.threadChannelId == threadChannelId }
            return if (hasRow) scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.ThreadFollowers) else null
        }
        if (event is build.raft.app.model.TaskDeleted) {
            val hasTaskRow =
                _state.value.items.any { item ->
                    item.isTaskConversation &&
                        (
                            item.taskConversation?.taskId == event.taskId ||
                                (event.conversationChannelId != null && item.threadChannelId == event.conversationChannelId)
                            )
                }
            return if (hasTaskRow) scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.TaskDeleted) else null
        }
        if (event is RealtimeRefreshRequired && event.scope == RealtimeRefreshScope.Reminders) {
            return scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.Reminders)
        }
        if (event is build.raft.app.model.NotificationLevelChanged || event is build.raft.app.model.PerReceiverNotificationPrefsChanged) {
            val ownerServerId = _state.value.ownerServerId
            val eventServerId =
                when (event) {
                    is build.raft.app.model.NotificationLevelChanged -> event.serverId.value
                    is build.raft.app.model.PerReceiverNotificationPrefsChanged -> event.serverId?.value
                    else -> null
                }
            if (ownerServerId != null && (eventServerId == null || eventServerId == ownerServerId)) {
                return scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.NotificationLevel)
            }
            return null
        }
        if (!event.refreshesActivity()) return null
        // Web socketBridge messageNew: a message the list already shows (a repeat delivery) is an echo.
        val isMessageEcho = event is MessageNew && _state.value.showsMessage(event.message.id)
        val trigger =
            if (isMessageEcho) {
                InboxRefreshTrigger.MessageEcho
            } else {
                event.inboxRefreshTrigger()
            }
        // `mobile_inbox_inplace_v0`: non-null when this live message may patch its row in place.
        val inPlace = inPlaceUnreadContextLocked(intent, readingOnSight)
        when (event) {
            // Not past a mute (the shell's allowLocalPatch): the served row stops there. In place,
            // the shown row a target names is patched instead of re-read, so nothing is caught up.
            is MessageNew -> {
                noteLiveActivitySeqLocked(event)
                releaseDoneFrontierHoldForLiveEvent(event, _state.value)
                if (!isMessageEcho) noteLiveCountedForReadHoldLocked(event.message, event.systemProvenance, intent, readingOnSight)
                if (!isMessageEcho) acceptMessageNewFreshness(event.message)
                if (intent.allowLocalPatch && inPlace == null) {
                    raiseRealtimeCatchUpTargetLocked(event.message, event.systemProvenance)
                }
            }
            is ThreadUpdated -> {
                noteLiveActivitySeqLocked(event)
                releaseDoneFrontierHoldForLiveEvent(event, _state.value)
                applyThreadUpdatedToLatestRepliesLocked(event, intent.activeConversationId, intent, readingOnSight)
                if (intent.allowLocalPatch && inPlace == null) {
                    raiseThreadReopenCatchUpTargetLocked(event)
                }
            }
            is MessageUpdated -> {
                acceptMessageUpdatedFreshness(event.message)
                applyChannelMessageUpdatedPatch(event.message, intent)
            }
            is build.raft.app.model.MessageHidden -> {
                applyHiddenForMeMessagePatch(event.messageId, intent)
            }
            is SyncResumeResponse -> {
                invalidateAllKnownFollowedThreadUnreadBaselinesLocked()
                inPlaceDriftCheck.clearAllPartialReads()
                _state.value.ownerServerId?.let { serverId ->
                    replyThreadFreshnessLedger.invalidateServer(serverId, cause = "activity_sync_resume")
                }
                event.updated?.forEach { updatedMessage ->
                    acceptMessageUpdatedFreshness(updatedMessage)
                    applyChannelMessageUpdatedPatch(updatedMessage, intent)
                }
            }
            // Only a Home refresh (catch-up, horizon reset) can mean missed messages. An Agents /
            // Machines / members / settings refresh changes no timeline; invalidating the server for
            // it superseded every thread fetch in flight on a busy server (Hands 7e198cab: a task
            // conversation opened from Activity refetched round after round and never showed the
            // tapped message).
            is RealtimeRefreshRequired ->
                if (event.scope == RealtimeRefreshScope.Home) {
                    invalidateAllKnownFollowedThreadUnreadBaselinesLocked()
                    inPlaceDriftCheck.clearAllPartialReads()
                    _state.value.ownerServerId?.let { serverId ->
                        replyThreadFreshnessLedger.invalidateServer(serverId, cause = "activity_refresh_required")
                    }
                }
            else -> Unit
        }
        // `activity:changed`, and incremental sync's Activity refetch (a change it could not patch):
        // read this server's list again, like web's ACTIVITY_CHANGED_EVENT -> scheduleInboxRefresh
        // (botiverse/slock bab9dd8c0 socketBridge.ts), through the same throttled single-flight.
        if (event is ActivityChanged) {
            val owner = _state.value.ownerServerId
            if (owner == null || owner != event.serverId.value) return null
            if (ownActivityRequests.take(event.requestId)) {
                diagnosticsLogger("activity_changed_echo_skipped surface=visible cause=${event.cause ?: "none"}")
                return null
            }
            return scheduleRealtimeBackgroundReconcileLocked(trigger)
        }
        if (event is build.raft.app.model.MessageHidden) {
            // Refresh in the background so the server can supply a preceding visible fallback
            // preview if one exists (slock #18123) or confirm `latestHiddenForMe: true`.
            return scheduleRealtimeBackgroundReconcileLocked(trigger)
        }
        // dm:new refreshes like web (channelRealtimeSync.ts dmNew -> scheduleInboxRefresh):
        // with `sync_inbox_rows_v0` on, ask for the coalesced realtime sync pull instead of a full
        // `/api/channels/inbox` reload.
        if (event is DirectMessageCreated && syncInboxRowsOnLocked()) {
            requestSyncPullLocked("dm_new")
            return null
        }
        if (event is MessageNew || event is SyncResumeResponse || event is ThreadUpdated || event is DirectMessageCreated) {
            if (inPlace != null) {
                // Inbox refresh step 4: a row the list shows takes the message in place (preview,
                // unread, mention) and is not re-read; only a row it lacks, or a frame it cannot
                // order, asks for the throttled re-read below.
                // `inbox_row_position_v1`: a listed row is kept by the per-row rule first.
                val byPosition =
                    when (event) {
                        is MessageNew ->
                            applyLiveByPositionLocked(
                                event.message,
                                event.systemProvenance,
                                intent,
                                inPlace,
                                InboxRefreshTrigger.MessageNew,
                                arrivalHeld = arrivalHeld,
                            )
                        is ThreadUpdated -> applyThreadUpdatedByPositionLocked(event, intent, inPlace, arrivalHeld = arrivalHeld)
                        else -> null
                    }
                // A message past the mute the rule did not take: no local patch, as with the flag off.
                if (byPosition == null && !intent.allowLocalPatch) return scheduleRealtimeBackgroundReconcileLocked(trigger)
                val patch =
                    byPosition ?: when (event) {
                        is MessageNew -> applyMessageNewPatch(event.message, intent, inPlace, arrivalHeld = arrivalHeld)
                        is ThreadUpdated -> applyThreadUpdatedInPlace(event, intent, inPlace, arrivalHeld = arrivalHeld)
                        else -> RealtimeRowPatch.NeedsRead
                    }
                diagnosticsLogger(
                    "activity_inplace event=${event::class.simpleName.orEmpty()} result=${patch.name.lowercase()}"
                )
                return when (patch) {
                    RealtimeRowPatch.Patched ->
                        when {
                            // `inbox_row_position_v1`: no minute reconcile; the sampled position audit
                            // checks the rows the rule applied (auditLiveAppliedLocked). A patch the
                            // rule did not take re-reads the list, as web (receiveLiveByPosition false).
                            rowPositionOnLocked() ->
                                if (byPosition == null) scheduleRealtimeBackgroundReconcileLocked(trigger) else null
                            else -> {
                                armInPlaceReconcileLocked()
                                null
                            }
                        }
                    RealtimeRowPatch.Unchanged,
                    RealtimeRowPatch.RowReread -> null
                    RealtimeRowPatch.Absent -> {
                        noteInPlaceAbsentLocked(event)
                        rememberAbsentLiveLocked(intent, readingOnSight)
                        requestSyncPullLocked(if (event is ThreadUpdated) "thread_reply_absent" else "message_absent")
                        if (syncInboxRowsOnLocked()) {
                            null
                        } else {
                            if (intent.allowLocalPatch) noteDoneReopenCatchUpForAbsentLocked(event)
                            scheduleRealtimeBackgroundReconcileLocked(trigger)
                        }
                    }
                    RealtimeRowPatch.NeedsRead -> scheduleRealtimeBackgroundReconcileLocked(trigger)
                    RealtimeRowPatch.ReplyGapRead -> scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.ReplyGap)
                }
            }
            // Non-All filters (Unread / Mentions): skip full reload on unlisted unfollowed thread replies.
            if (
                event is ThreadUpdated &&
                rowPositionFlagEnabledLocked() &&
                _state.value.snapshot?.threadRowIndex(event.threadChannelId)?.let { it < 0 } == true &&
                shouldSkipUnfollowedThreadRereadLocked(event, _state.value, _state.value.snapshot!!)
            ) {
                return null
            }
            // #triage:#244: Unread brings back, unread and on top, a row it kept read this visit.
            if (intent.allowLocalPatch) reviveRetainedReadRowLocked(event, intent, readingOnSight)
            // Only All has stable membership under a message-only payload. Unread
            // and Mentions depend on receiver-specific read/mention facts that are
            // not fully carried by every realtime frame; patching those filters
            // exposes a transient row that the background projection may remove.
            if (intent.allowLocalPatch && _state.value.selectedFilter == InboxFilter.All) {
                when (event) {
                    is MessageNew -> applyMessageNewPatch(event.message, intent)
                    is ThreadUpdated -> applyThreadUpdatedPatch(event, intent)
                    else -> Unit
                }
            }
            // Match Web's Activity ownership: realtime first applies every safe
            // narrow patch, then schedules one debounced background canonical
            // projection. This admits brand-new rows and filter membership
            // changes without showing foreground refresh chrome or requiring a
            // pull gesture. Read-state and broad identity-only events never use
            // this owner.
            return scheduleRealtimeBackgroundReconcileLocked(trigger)
        }
        // Activity is snapshot-on-entry and patch-while-visible. Events whose
        // identity-only payload cannot safely produce a narrow row patch are
        // folded by their domain owners. They must never take full-list refresh
        // ownership while the user is reading Activity.
        return null
    }

    /**
     * #triage:#244 (web activityUnreadRevive.ts, slock #15568): Unread keeps a row read this visit in
     * place, read ([SharedActivityState.retainedReadRowKeys]). A live message that makes that
     * conversation unread again brings the row back as All moves its row: unread, on top, with the
     * new preview, sender and count, and back in the filter's count. Only a message newer (by seq)
     * than the kept copy that counts for the reader ([InPlaceUnreadContext.unreadFor]: not their own,
     * not in the conversation open on screen, not an unfollowed thread, not an uncounted system
     * line); anything else leaves the row to the re-read, as before. The row is patched by the same
     * code as All's ([applyMessageNewPatch], [applyThreadUpdatedInPlace]), so it is never listed
     * twice and a `message:new` + `thread:updated` pair counts once.
     *
     * The re-read that follows often comes before the server has the message and leaves the row
     * out: the row is the catch-up target ([ActivityRealtimeCatchUpTarget.revivedKey]), so that
     * answer is behind and re-read, and the row stays shown (read) meanwhile
     * ([withRetainedReadRows]). Activity on the app has no search or ascending sort, the web
     * condition's other half. Returns whether the row came back.
     */
    private fun reviveRetainedReadRowLocked(
        event: RealtimeEvent,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        readingOnSight: Set<String>? = conversationsReadOnSight(),
    ): Boolean {
        val current = _state.value
        if (current.selectedFilter.keepsReadActivityRows() || current.retainedReadRowKeys.isEmpty()) return false
        val snapshot = current.snapshot ?: return false
        val principalId = current.ownerUserId?.trim()?.takeIf { it.isNotBlank() } ?: return false
        val message =
            when (event) {
                is MessageNew -> event.message
                is ThreadUpdated -> event.latestReply?.toActivityLiveMessage(event)
                else -> null
            } ?: return false
        val streamChannelId = message.channelId ?: message.threadChannelId ?: return false
        // The row applyMessageNewPatch patches: the thread row first, then the channel / DM row.
        val threadIndex = snapshot.threadRowIndex(streamChannelId)
        val index =
            if (threadIndex >= 0) {
                threadIndex
            } else {
                snapshot.items.indexOfFirst { item -> item.isChannelOrDmRow() && item.channelId == message.channelId }
            }
        if (event is ThreadUpdated && threadIndex < 0) return false
        val kept = snapshot.items.getOrNull(index) ?: return false
        if (kept.key !in current.retainedReadRowKeys || kept.showsUnread) return false
        val seq = message.seq?.takeIf { it >= 0L }?.toString() ?: return false
        if (kept.isJointActivityRow()) {
            // #raft-architecture:#67: a joint row's served display pair can name a different message from
            // storage-latest, so unread revival decides by message id + server createdAt, never seq.
            if (kept.lastMessageId == message.id || kept.latestActivityMessageId == message.id) return false
            if (!message.isNewerThanServedLatest(kept.jointLatestMessageAt())) return false
        } else {
            val keptSeq = kept.latestActivitySeq ?: return false
            if (compareActivitySeq(seq, keptSeq) <= 0) return false
        }
        val context =
            InPlaceUnreadContext(
                principalId,
                readOnArrivalConversationId(intent.activeConversationId, snapshot, event, readingOnSight),
                acceptedReadThroughLocked(current),
                readOnArrivalSeqsLocked()
            )
        val unread = context.unreadFor(kept, message, snapshot, (event as? MessageNew)?.systemProvenance)
        if (unread == null || (!unread.counts && !unread.mention)) return false
        val patch =
            if (event is ThreadUpdated) applyThreadUpdatedInPlace(event, intent, context) else applyMessageNewPatch(message, intent, context)
        val revived = _state.value
        val revivedSnapshot = revived.snapshot ?: return false
        val back = revivedSnapshot.items.firstOrNull()
        if (patch != RealtimeRowPatch.Patched || back == null || back.key != kept.key || !back.showsUnread) return false
        // Reading it here took it out of Unread's count (markRead); it is back in.
        reduceState(intent, revived.copy(snapshot = revivedSnapshot.copy(totalCount = revivedSnapshot.totalCount + 1)))
        realtimeCatchUpTarget =
            ActivityRealtimeCatchUpTarget(
                channelId = streamChannelId,
                seq = seq,
                reopen = true,
                thread = kept.kind == InboxItemKind.Thread,
                revivedKey = kept.key,
                messageId = message.id,
                messageAtMillis = parseRaftTimestampEpochMillisOrNull(message.timestampLabel),
                isJoint = kept.isJointActivityRow(),
            )
        realtimeCatchUpRetries = 0
        diagnosticsLogger("activity_unread_revive key=${kept.key} seq=$seq")
        return true
    }

    /**
     * [inPlace] (`mobile_inbox_inplace_v0` on): the row's unread and mention follow the message too,
     * and the result says whether the list still has to be re-read. Null: today's patch (preview
     * only, unread from the reconcile); the result is then unused.
     */
    private fun applyMessageNewPatch(
        message: Message,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        inPlace: InPlaceUnreadContext? = null,
        arrivalHeld: PendingArrivalRead? = null,
    ): RealtimeRowPatch {
        onRealtimePatchOwnerEntered()
        val current = _state.value
        val snapshot = current.snapshot ?: return RealtimeRowPatch.Absent
        val streamChannelId = message.channelId ?: message.threadChannelId ?: return RealtimeRowPatch.Absent
        val existingIndex = snapshot.threadRowIndex(streamChannelId)
        if (existingIndex < 0) return applyChannelMessageNewPatch(message, intent, current, snapshot, inPlace, arrivalHeld)
        return patchThreadRowWithMessage(existingIndex, message, intent, current, snapshot, inPlace, arrivalHeld)
    }

    private fun patchThreadRowWithMessage(
        existingIndex: Int,
        message: Message,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        current: SharedActivityState,
        snapshot: InboxSnapshot,
        inPlace: InPlaceUnreadContext?,
        arrivalHeld: PendingArrivalRead? = null,
    ): RealtimeRowPatch {
        val existing = snapshot.items[existingIndex]
        val viewerId = inPlace?.principalId ?: current.ownerUserId?.trim()?.takeIf { it.isNotBlank() }
        val provenance = (intent.event as? MessageNew)?.systemProvenance
        // Step 2c + #proj-raft-ui:#319 (slock #16837/#17080/#17123): a quiet line leaves this person's
        // task or thread row as it is (place, time, preview, reply count, read state). No re-read.
        if (quietLineLeavesRow(message, provenance, viewerId, existing.activityUnreadRowKind(), fullRule = peopleActivityRowsOn(current.ownerServerId))) {
            return RealtimeRowPatch.Unchanged
        }
        if (existing.lastMessageId == message.id || existing.latestActivityMessageId == message.id) {
            return RealtimeRowPatch.Unchanged
        }
        // Web receiveThreadReply (slock 1bb70cbeb, inboxStore.ts:1712-1777): a row
        // carrying a content frontier advances only on a strictly newer socket
        // seq (fail closed when the frame has none); the canonical refetch
        // supplies the row otherwise. Unread is never touched locally (flag off):
        // the server owns it and the scheduled reconcile brings it.
        val incomingSeq = message.seq?.takeIf { it >= 0L }?.toString()
        if (existing.isJointActivityRow()) {
            // #raft-architecture:#67 (Tenny 9959d843): a joint row's served seq is another sequence than the socket's.
            if (incomingSeq == null || !message.isNewerThanServedLatest(existing.latestActivityAt)) return RealtimeRowPatch.NeedsRead
        } else if (existing.latestActivitySeq != null && compareActivitySeq(incomingSeq, existing.latestActivitySeq) <= 0) {
            return if (incomingSeq == null) RealtimeRowPatch.NeedsRead else RealtimeRowPatch.Unchanged
        }
        // In place: a thread row or reply without a seq is left to the re-read (web
        // liveUnreadFields: its recency guard is by message id only, so a late older reply would
        // count twice).
        val unread = liveUnreadForPatchLocked(existing, message, snapshot, provenance, intent, inPlace, arrivalHeld)

        val patched =
            existing.copy(
                latestActivityMessageId = message.id,
                latestActivityPreview = message.body,
                latestActivityAt = message.timestampLabel,
                latestActivitySenderName = message.shownAuthorName(),
                latestActivitySenderId = message.author.id.value,
                latestActivitySenderKind = message.author.kind,
                latestActivitySenderAvatarWireValue = message.author.avatar?.wireValue,
                // Web inboxStore receiveThreadReply: `latestDelegatedBy` follows the new message.
                latestDelegatedBy = message.delegatedBy,
                latestMessageArtifactIds = extractLatestMessageArtifactIds(message.body),
                replyCount = existing.replyCount + 1,
                latestActivitySeq = incomingSeq ?: existing.latestActivitySeq,
                // Keep the Done/read overlay marker in step with the patched row
                // (legacy Done only; see advancedActivityFrontier).
                readStateLatestActivitySeq = existing.advancedActivityFrontier(message.seq)
            ).withLiveUnread(unread, message.id).withActivityFollowStateProjection()
        advanceReplyThreadContent(existing, patched, realtimeMessageId = message.id.value)
        // #raft-architecture:#67 (slock#19021, web `rememberLocalChannelActivity` `counts`): the patch keeps its unread
        // over an older answer only when the live message raised the count; one that did not takes the answer's count.
        rememberRealtimeHighWater(patched, seq = incomingSeq, inPlaceUnread = unread?.counts == true)
        applyPatchedActivityItem(patched, existingIndex, current, snapshot, intent)
        if (unread?.judged == true) {
            inPlaceDriftCheck.notePatched(
                patched,
                intent.inPlaceTrigger(),
                readBefore = inPlace?.readBefore(existing, message) == true,
                readOnArrival =
                    inPlace?.readsOnArrival(
                        (existing.threadChannelId ?: existing.channelId).value,
                        message.seq,
                        snapshot,
                    ) == true,
            )
        }
        return if (inPlace == null || unread?.judged == true) RealtimeRowPatch.Patched else RealtimeRowPatch.NeedsRead
    }

    /**
     * `message:new` on an ordinary/joint channel or a DM (#triage 84d44d75; web
     * `receiveChannelMessage`, slock #11208). `GET /channels/inbox` is a
     * warehouse view that lags the write by ~1-2 s, so the re-read right after the event is often
     * one message behind. The event moves the EXISTING row's preview, sender and time only, and
     * only on a strictly newer seq than the row's `latestActivitySeq` (fail closed when either side
     * has none, like [applyMessageNewPatch]'s thread rows). Unread, mention, mute and visibility stay
     * with the server answer, and so do the Done frontiers; a channel without a row gets none here.
     * Messages past the channel's Activity mute (a mention included) never arrive here: the shell
     * passes `allowLocalPatch = false` for them (SharedHomeShellStore.allowsLocalActivityPatch).
     */
    private fun applyChannelMessageNewPatch(
        message: Message,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        current: SharedActivityState,
        snapshot: InboxSnapshot,
        inPlace: InPlaceUnreadContext?,
        arrivalHeld: PendingArrivalRead? = null,
    ): RealtimeRowPatch {
        // A thread reply carries its thread channel as `channelId`, which never names a channel row.
        val channelId = message.channelId ?: return RealtimeRowPatch.Absent
        val viewerId = inPlace?.principalId ?: current.ownerUserId?.trim()?.takeIf { it.isNotBlank() }
        val provenance = (intent.event as? MessageNew)?.systemProvenance
        val peopleActivityRows = peopleActivityRowsOn(current.ownerServerId)
        val existingIndex =
            snapshot.items.indexOfFirst { item -> item.isChannelOrDmRow() && item.channelId == channelId }
        if (existingIndex < 0) {
            // #proj-raft-ui:#319 (slock #17080/#17123): a quiet channel/DM line does not bring back a row
            // Done hid and needs no catch-up re-read.
            if (quietLineLeavesRow(message, provenance, viewerId, ActivityUnreadRowKind.Channel, fullRule = peopleActivityRows)) {
                return RealtimeRowPatch.Unchanged
            }
            return RealtimeRowPatch.Absent
        }
        val existing = snapshot.items[existingIndex]
        if (quietLineLeavesRow(message, provenance, viewerId, existing.activityUnreadRowKind(), fullRule = peopleActivityRows)) {
            return RealtimeRowPatch.Unchanged
        }
        if (existing.lastMessageId == message.id) return RealtimeRowPatch.Unchanged
        // Fail closed when either side has no seq: the re-read supplies the row.
        val incomingSeq = message.seq?.takeIf { it >= 0L }?.toString() ?: return RealtimeRowPatch.NeedsRead
        if (existing.isJointActivityRow()) {
            // #raft-architecture:#67 (Tenny 9959d843): a joint row's served seq is another sequence than the socket's.
            if (existing.latestActivityMessageId == message.id) return RealtimeRowPatch.Unchanged
            if (!message.isNewerThanServedLatest(existing.lastMessageAt)) return RealtimeRowPatch.NeedsRead
        } else {
            if (existing.latestActivitySeq == null) return RealtimeRowPatch.NeedsRead
            if (compareActivitySeq(incomingSeq, existing.latestActivitySeq) <= 0) return RealtimeRowPatch.Unchanged
        }
        val unread = liveUnreadForPatchLocked(existing, message, snapshot, provenance, intent, inPlace, arrivalHeld)
        val patched =
            existing.copy(
                lastMessageId = message.id,
                lastMessagePreview = message.body,
                lastMessageAt = message.timestampLabel,
                lastMessageSenderName = message.shownAuthorName(),
                lastMessageSenderId = message.author.id.value,
                lastMessageSenderKind = message.author.kind,
                lastMessageSenderAvatarWireValue = message.author.avatar?.wireValue,
                latestDelegatedBy = message.delegatedBy,
                latestMessageArtifactIds = extractLatestMessageArtifactIds(message.body),
                latestActivitySeq = incomingSeq,
                // `inbox_row_position_v1`: the read/Done marker follows the message like a thread
                // row's (patchThreadRowWithMessage), so a read of the patched row covers it.
                readStateLatestActivitySeq =
                    if (rowPositionOnLocked()) {
                        existing.advancedActivityFrontier(message.seq)
                    } else {
                        existing.readStateLatestActivitySeq
                    }
            ).withLiveUnread(unread, message.id)
        advanceReplyThreadContent(existing, patched, realtimeMessageId = message.id.value)
        realtimeHighWater[patched.key] =
            ActivityRealtimeHighWater(
                marker = patched.lastMessageId,
                replyCount = 0,
                seq = incomingSeq,
                holdUntilMillis = nowMillis() + ActivityLocalMutationHoldMillis,
                // #raft-architecture:#67 (slock#19021, web `rememberLocalChannelActivity` `counts`): the patch keeps its
                // unread over an older answer only while a live raise counted; one that did not takes the answer's count.
                inPlaceUnread = unread?.counts == true || realtimeHighWater[patched.key]?.inPlaceUnread == true
            )
        applyPatchedActivityItem(patched, existingIndex, current, snapshot, intent)
        if (unread?.judged == true) {
            inPlaceDriftCheck.notePatched(
                patched,
                intent.inPlaceTrigger(),
                readBefore = inPlace?.readBefore(existing, message) == true,
                readOnArrival =
                    inPlace?.readsOnArrival(
                        (existing.threadChannelId ?: existing.channelId).value,
                        message.seq,
                        snapshot,
                    ) == true,
            )
        }
        return if (inPlace == null || unread?.judged == true) RealtimeRowPatch.Patched else RealtimeRowPatch.NeedsRead
    }

    /**
     * Judges whether a live message counts on [existing] when patched outside [applyLiveByPositionLocked]:
     * a joint row under `inbox_row_position_v1` uses the shared unread predicate ([activityRowLiveVerdict],
     * matching `reduceActivityJointRow`), leaving unjudged system lines (`counts == null`) uncounted while
     * lighting `@` and requesting a list re-read; the flag-off path keeps [InPlaceUnreadContext.unreadFor].
     */
    private fun liveUnreadForPatchLocked(
        existing: InboxItem,
        message: Message,
        snapshot: InboxSnapshot,
        provenance: MessageSystemProvenance?,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        inPlace: InPlaceUnreadContext?,
        arrivalHeld: PendingArrivalRead? = null,
    ): InPlaceLiveUnread? {
        if (inPlace == null) return null
        val streamChannelId = (message.channelId ?: message.threadChannelId)?.value
        if (!existing.isJointActivityRow() || !rowPositionOnLocked()) {
            val result = inPlace.unreadFor(existing, message, snapshot, provenance)
            if (streamChannelId != null && inPlace.readsOnArrival(streamChannelId, message.seq, snapshot) && !inPlace.readBefore(existing, message)) {
                val withoutArrival =
                    InPlaceUnreadContext(
                        principalId = inPlace.principalId,
                        activeConversationId = null,
                        readThrough = inPlace.readThrough,
                        queuedReadSeqs = emptyMap(),
                    ).unreadFor(existing, message, snapshot, provenance)
                if (withoutArrival != null && (withoutArrival.counts || withoutArrival.mention)) {
                    noteSuppressedArrivalRead(
                        stream = streamChannelId,
                        seq = message.seq ?: -1L,
                        counts = withoutArrival.counts,
                        mention = withoutArrival.mention,
                        messageId = message.id,
                        targetHeld = arrivalHeld,
                    )
                }
            }
            return result
        }
        if (streamChannelId == null) return null
        if (inPlace.readBefore(existing, message)) return InPlaceLiveUnread(counts = false, mention = false)
        val readOnArrival = inPlace.readsOnArrival(streamChannelId, message.seq, snapshot)
        val peopleActivityRows = peopleActivityRowsOn(_state.value.ownerServerId)
        val verdict =
            activityRowLiveVerdict(
                row = existing,
                message = message,
                provenance = provenance,
                principalId = inPlace.principalId,
                activityMuted = intent.activityMuted,
                readOnArrival = readOnArrival,
                peopleActivityRows = peopleActivityRows,
            )
        if (readOnArrival) {
            val withoutArrival =
                activityRowLiveVerdict(
                    row = existing,
                    message = message,
                    provenance = provenance,
                    principalId = inPlace.principalId,
                    activityMuted = intent.activityMuted,
                    readOnArrival = false,
                    peopleActivityRows = peopleActivityRows,
                )
            if (withoutArrival.counts == true || withoutArrival.mention) {
                noteSuppressedArrivalRead(
                    stream = streamChannelId,
                    seq = message.seq ?: -1L,
                    counts = withoutArrival.counts == true,
                    mention = withoutArrival.mention,
                    messageId = message.id,
                    targetHeld = arrivalHeld,
                )
            }
        }
        return InPlaceLiveUnread(counts = verdict.counts == true, mention = verdict.mention, judged = verdict.counts != null)
    }

    /**
     * `message:updated` for the message a channel/DM row shows (`lastMessageId`), usually one
     * [applyChannelMessageNewPatch] put there and the lagging inbox view is still behind. The row's
     * preview follows the updated body in place, like the patch derives it; the held fields
     * ([reconcileRealtimeChannelRow] copies them from the shown row) then keep the new text until
     * the server catches up. Sender, time, seq, counts and order stay: a message's author and
     * creation time never change. A blank body is a sparse update and keeps the preview (thread
     * page merge, `body.ifBlank { body }`). A retraction (RFC 077, `deletedAt` set) goes to
     * [applyRetractedMessagePatch]: the server's placeholder `content` is authoritative there.
     * No filter/mute gate: the update moves no row in or out, it only corrects text already shown.
     */
    private fun applyChannelMessageUpdatedPatch(
        message: Message,
        intent: SharedActivityIntent
    ) {
        if (!message.deletedAt.isNullOrBlank()) {
            applyRetractedMessagePatch(message, intent)
            return
        }
        val body = message.body.takeIf { it.isNotBlank() } ?: return
        applyEditedMessagePreviewPatch(message.id, body, intent)
    }

    /**
     * Patches the preview of an edited message across matching channel/DM rows AND reply-thread/task
     * rows (`lastMessageId`, `latestActivityMessageId`, `parentMessageId`, and `latestReplies`).
     */
    private fun applyEditedMessagePreviewPatch(
        messageId: MessageId,
        body: String,
        intent: SharedActivityIntent,
    ) {
        val current = _state.value
        val snapshot = current.snapshot ?: return
        val items = snapshot.items.map { item -> item.withEditedPreview(messageId, body) }
        if (items.indices.none { index -> items[index] !== snapshot.items[index] }) return
        reduceState(intent, current.copy(snapshot = snapshot.copy(items = items)))
    }

    /**
     * RFC 077 PR 2b, web socketBridge.messageUpdated -> inboxStore.retractPreview: a retracted
     * message's server placeholder replaces every preview of it — a channel/DM row's last message,
     * a thread row's latest reply and its parent, and the thread row's reply window that seeds
     * the thread page. No filter/mute gate, like [applyChannelMessageUpdatedPatch].
     */
    private fun applyRetractedMessagePatch(
        message: Message,
        intent: SharedActivityIntent
    ) {
        applyRetractedMessagePreviewPatch(message.id, message.body, intent)
    }

    private fun applyRetractedMessagePreviewPatch(
        messageId: MessageId,
        placeholder: String,
        intent: SharedActivityIntent,
    ) {
        val current = _state.value
        val snapshot = current.snapshot ?: return
        val items = snapshot.items.map { item -> item.withRetractedPreview(messageId, placeholder) }
        val itemsChanged = items.indices.any { index -> items[index] !== snapshot.items[index] }
        val nextReplies =
            if (activityReplyLineOnLocked()) {
                current.latestRepliesState.applyMessageRetracted(snapshot.items, messageId)
            } else {
                current.latestRepliesState
            }
        val repliesChanged = nextReplies !== current.latestRepliesState
        if (!itemsChanged && !repliesChanged) return
        reduceState(
            intent,
            current.copy(
                snapshot = if (itemsChanged) snapshot.copy(items = items) else snapshot,
                latestRepliesState = nextReplies,
            )
        )
    }

    /**
     * Delete for me (slock #18123): immediately clears previews and sender of a personally hidden
     * message on matching Activity rows until the server's next read provides either a preceding
     * visible fallback preview or `latestHiddenForMe: true`.
     */
    private fun applyHiddenForMeMessagePatch(
        messageId: MessageId,
        intent: SharedActivityIntent,
    ) {
        val current = _state.value
        val snapshot = current.snapshot ?: return
        val items = snapshot.items.map { item -> item.withHiddenForMePreview(messageId) }
        val itemsChanged = items.indices.any { index -> items[index] !== snapshot.items[index] }
        val nextReplies =
            if (activityReplyLineOnLocked()) {
                current.latestRepliesState.applyMessageHiddenForMe(messageId)
            } else {
                current.latestRepliesState
            }
        val repliesChanged = nextReplies !== current.latestRepliesState
        if (!itemsChanged && !repliesChanged) return
        reduceState(
            intent,
            current.copy(
                snapshot = if (itemsChanged) snapshot.copy(items = items) else snapshot,
                latestRepliesState = nextReplies,
            )
        )
    }

    /**
     * Sync Core local-write projection (`dm:@artin:#188`): reflects optimistic sends, HTTP 200
     * confirmed sends, cancelled/dismissed sends, edits, retractions, and delete-for-me actions on
     * Activity synchronously before Back navigation starts — independent of whether Activity was
     * visible or covered, and holding high-water against lagging warehouse `GET /api/channels/inbox`
     * responses until the server catches up.
     */
    fun applyLocalMessageWrite(write: SyncCoreLocalMessageWrite) {
        scope.raftRunOnStoreScope {
            val reconcileJob =
                synchronized(realtimeOwnerLock) {
                    applyLocalMessageWriteLocked(write)
                }
            reconcileJob?.start()
        }
    }

    /**
     * Synchronous Sync Core ViewerState local-write projection into Activity (`dm:@artin:#191`).
     *
     * Projects cross-surface `MarkedUnread` (e.g. from Home) onto the matching `(serverId,
     * principalId)` Activity row at 0ms without waiting for WebSocket echo.
     */
    @RaftCoreInternalApi fun applyLocalViewerStateWrite(write: SyncCoreViewerStateWrite) {
        scope.raftRunOnStoreScope {
            synchronized(realtimeOwnerLock) {
                applyLocalViewerStateWriteLocked(write)
            }
        }
    }

    private fun applyLocalViewerStateWriteLocked(write: SyncCoreViewerStateWrite) {
        val current = _state.value
        val ownerServer = current.ownerServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val ownerUser = current.ownerUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (ownerServer != write.owner.serverId || ownerUser != write.owner.principalId) return
        when (write) {
            is SyncCoreViewerStateWrite.MarkedUnread -> {
                if (write.source == SyncCoreViewerWriteSource.Activity) return
                forgetUnreadClearedForScopeLocked(write.channelId.value)
                readAllSettledTrace.noteMarkedUnread(
                    owner = ActivityOverlayOwner(ownerServer, ownerUser),
                    scopeId = write.channelId.value,
                )
                val snapshot = current.snapshot ?: return
                val floorUnread = write.unreadCount.coerceAtLeast(1)
                var delta = 0
                var changed = false
                var matchedItem: InboxItem? = null
                val nextItems =
                    snapshot.items.map { item ->
                        val matches =
                            item.readReceiptChannelId() == write.channelId ||
                                item.threadChannelId == write.channelId ||
                                item.channelId == write.channelId
                        if (!matches) {
                            item
                        } else {
                            matchedItem = item
                            if (write.markedUnread) {
                                if (!item.markedUnread) {
                                    changed = true
                                    item.copy(markedUnread = true)
                                } else {
                                    item
                                }
                            } else {
                                val nextUnread = maxOf(item.unreadCount, floorUnread)
                                val rowDelta = (nextUnread - item.unreadCount).coerceAtLeast(0)
                                if (rowDelta > 0) {
                                    delta += rowDelta
                                    changed = true
                                    item.copy(unreadCount = nextUnread)
                                } else {
                                    item
                                }
                            }
                        }
                    }
                val itemForIntent = matchedItem ?: return
                if (!changed) return
                foldLedgerRead(write.channelId.value, markedUnread = write.markedUnread)
                rowPositions.forgetRead(write.channelId.value)
                inPlaceDriftCheck.clearPartialReadPending(write.channelId.value)
                reduceState(
                    SharedActivityIntent.MarkUnread(itemForIntent),
                    current.copy(
                        snapshot =
                            snapshot.copy(
                                items = nextItems,
                                totalUnreadCount = (snapshot.totalUnreadCount + delta).coerceAtLeast(0),
                            )
                    ),
                )
            }
            is SyncCoreViewerStateWrite.ReadPredicted,
            is SyncCoreViewerStateWrite.ReadAcknowledged,
            is SyncCoreViewerStateWrite.ReadFailed,
            is SyncCoreViewerStateWrite.MarkedDone -> return
            is SyncCoreViewerStateWrite.ThreadFollowChanged -> {
                overlayOwner(current)?.let { owner ->
                    threadFollowOverlay.noteExternalFollowWrite(owner, write.channelId.value, write.following)
                }
                return
            }
        }
    }

    private fun publishLocalViewerStateWrite(
        serverId: String?,
        userId: String?,
        build: (SyncCoreLocalWriteOwner) -> SyncCoreViewerStateWrite,
    ) {
        val coordinator = viewerStateWriteCoordinator ?: return
        val cleanServer = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val cleanUser = userId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val readOwner = readReceiptOwnerFactory?.invoke(cleanServer, cleanUser) ?: return
        val writeOwner =
            SyncCoreLocalWriteOwner.orNull(
                environmentId = readOwner.environmentId,
                serverId = readOwner.serverId,
                principalId = readOwner.accountId,
            ) ?: return
        coordinator.publish(build(writeOwner))
    }

    private fun applyLocalMessageWriteLocked(write: SyncCoreLocalMessageWrite): Job? {
        val current = _state.value
        val ownerServerId = current.ownerServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val ownerUserId = current.ownerUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (ownerServerId != write.owner.serverId || ownerUserId != write.owner.principalId) return null
        val snapshot = current.snapshot ?: return null
        val intent = SharedActivityIntent.ApplyLocalMessageWrite(write)

        return when (write) {
            is SyncCoreLocalMessageWrite.OptimisticSendStaged -> {
                if (current.selectedFilter != InboxFilter.All) return null
                val existingIndex = snapshot.localWriteRowIndex(write.streamChannelId)
                if (existingIndex < 0) return null
                val existing = snapshot.items[existingIndex]
                val localId = MessageId(write.localMessageId)
                if (existing.lastMessageId == localId || existing.latestActivityMessageId == localId) return null
                val baseline = optimisticSendBaselines.getOrPut(existing.key) { existing }
                val pendingList = pendingOptimisticLocalIds.getOrPut(existing.key) { mutableListOf() }
                if (write.localMessageId !in pendingList) pendingList += write.localMessageId
                val authorName = write.author.displayName.takeIf { it.isNotBlank() }
                val patched =
                    if (existing.kind == InboxItemKind.Thread) {
                        existing.copy(
                            latestActivityMessageId = localId,
                            latestActivityPreview = write.body,
                            latestActivityAt = write.timestampLabel,
                            latestActivitySenderName = authorName,
                            latestActivitySenderId = write.author.id.value,
                            latestActivitySenderKind = write.author.kind,
                            latestActivitySenderAvatarWireValue = write.author.avatar?.wireValue,
                            latestDelegatedBy = null,
                            latestRetracted = false,
                            latestHiddenForMe = false,
                            latestMessageArtifactIds = extractLatestMessageArtifactIds(write.body),
                            replyCount = existing.replyCount + 1,
                            unreadCount = 0,
                            firstUnreadMessageId = null,
                            hasMention = false,
                            firstMentionMessageId = null,
                        ).withActivityFollowStateProjection()
                    } else {
                        existing.copy(
                            lastMessageId = localId,
                            lastMessagePreview = write.body,
                            lastMessageAt = write.timestampLabel,
                            lastMessageSenderName = authorName,
                            lastMessageSenderId = write.author.id.value,
                            lastMessageSenderKind = write.author.kind,
                            lastMessageSenderAvatarWireValue = write.author.avatar?.wireValue,
                            latestDelegatedBy = null,
                            latestRetracted = false,
                            latestHiddenForMe = false,
                            latestMessageArtifactIds = extractLatestMessageArtifactIds(write.body),
                            unreadCount = 0,
                            firstUnreadMessageId = null,
                            hasMention = false,
                            firstMentionMessageId = null,
                        )
                    }
                realtimeHighWater[patched.key] =
                    ActivityRealtimeHighWater(
                        marker = localId,
                        replyCount = if (patched.kind == InboxItemKind.Thread) patched.replyCount else 0,
                        seq = existing.latestActivitySeq,
                        holdUntilMillis = nowMillis() + ActivityLocalMutationHoldMillis,
                        inPlaceUnread = true,
                        optimisticLocalMessageId = write.localMessageId,
                        baselineSeq = baseline.latestActivitySeq,
                    )
                applyPatchedActivityItem(
                    patched = patched,
                    existingIndex = existingIndex,
                    current = current,
                    snapshot = snapshot,
                    intent = intent,
                    unreadFlipSource = ActivityUnreadFlipSource.LocalRead,
                )
                null
            }
            is SyncCoreLocalMessageWrite.SendConfirmed -> {
                val message = write.message
                releaseDoneFrontierHoldForLiveEvent(MessageNew(message), current)
                acceptMessageNewFreshness(message)
                val existingIndex = snapshot.localWriteRowIndex(write.streamChannelId)
                if (existingIndex < 0) {
                    return if (syncInboxRowsOnLocked()) {
                        requestSyncPullLocked("local_send_absent")
                        null
                    } else {
                        scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.MessageNew)
                    }
                }
                val existing = snapshot.items[existingIndex]
                val pendingList = pendingOptimisticLocalIds[existing.key]
                val hadOptimistic =
                    write.localMessageId != null &&
                        pendingList != null &&
                        pendingList.remove(write.localMessageId)
                if (pendingList != null && pendingList.isEmpty()) {
                    pendingOptimisticLocalIds.remove(existing.key)
                    optimisticSendBaselines.remove(existing.key)
                }
                if (current.selectedFilter != InboxFilter.All) return null
                val incomingSeq = message.seq?.takeIf { it >= 0L }?.toString()
                val alreadyShowingCanonical =
                    existing.lastMessageId == message.id || existing.latestActivityMessageId == message.id
                if (!hadOptimistic && alreadyShowingCanonical) {
                    if (incomingSeq != null) {
                        realtimeHighWater[existing.key] =
                            ActivityRealtimeHighWater(
                                marker = message.id,
                                replyCount = if (existing.kind == InboxItemKind.Thread) existing.replyCount else 0,
                                seq = incomingSeq,
                                holdUntilMillis = nowMillis() + ActivityLocalMutationHoldMillis,
                                inPlaceUnread = true,
                            )
                    }
                    return null
                }
                if (!hadOptimistic) {
                    if (existing.isJointActivityRow()) {
                        // alreadyShowingCanonical was checked above, so message.id differs from existing's latest.
                        // Reject only when both server timestamps parse and this confirmed send is strictly older;
                        // same-ms sends or rows lacking a served timestamp pass through (matching null-seq non-joint rows).
                        val messageAt = parseRaftTimestampEpochMillisOrNull(message.timestampLabel)
                        val servedAt = parseRaftTimestampEpochMillisOrNull(existing.jointLatestMessageAt())
                        if (messageAt != null && servedAt != null && messageAt < servedAt) return null
                    } else if (
                        incomingSeq != null &&
                        existing.latestActivitySeq != null &&
                        isCanonicalActivitySeq(existing.latestActivitySeq) &&
                        compareActivitySeq(incomingSeq, existing.latestActivitySeq) <= 0
                    ) {
                        return null
                    }
                }
                val patched =
                    if (existing.kind == InboxItemKind.Thread) {
                        existing.copy(
                            latestActivityMessageId = message.id,
                            latestActivityPreview = message.body,
                            latestActivityAt = message.timestampLabel,
                            latestActivitySenderName = message.shownAuthorName(),
                            latestActivitySenderId = message.author.id.value,
                            latestActivitySenderKind = message.author.kind,
                            latestActivitySenderAvatarWireValue = message.author.avatar?.wireValue,
                            latestDelegatedBy = message.delegatedBy,
                            latestRetracted = false,
                            latestHiddenForMe = false,
                            latestMessageArtifactIds = extractLatestMessageArtifactIds(message.body),
                            replyCount = if (hadOptimistic) existing.replyCount else existing.replyCount + 1,
                            latestActivitySeq = incomingSeq ?: existing.latestActivitySeq,
                            readStateLatestActivitySeq = existing.advancedActivityFrontier(message.seq),
                            unreadCount = 0,
                            firstUnreadMessageId = null,
                            hasMention = false,
                            firstMentionMessageId = null,
                        ).withActivityFollowStateProjection()
                    } else {
                        existing.copy(
                            lastMessageId = message.id,
                            lastMessagePreview = message.body,
                            lastMessageAt = message.timestampLabel,
                            lastMessageSenderName = message.shownAuthorName(),
                            lastMessageSenderId = message.author.id.value,
                            lastMessageSenderKind = message.author.kind,
                            lastMessageSenderAvatarWireValue = message.author.avatar?.wireValue,
                            latestDelegatedBy = message.delegatedBy,
                            latestRetracted = false,
                            latestHiddenForMe = false,
                            latestMessageArtifactIds = extractLatestMessageArtifactIds(message.body),
                            latestActivitySeq = incomingSeq ?: existing.latestActivitySeq,
                            readStateLatestActivitySeq =
                                if (rowPositionOnLocked()) {
                                    existing.advancedActivityFrontier(message.seq)
                                } else {
                                    existing.readStateLatestActivitySeq
                                },
                            unreadCount = 0,
                            firstUnreadMessageId = null,
                            hasMention = false,
                            firstMentionMessageId = null,
                        )
                    }
                if (rowPositionOnLocked() && incomingSeq != null && existing.isActivityPositionRow()) {
                    val scopeId = existing.activityRowScopeId()
                    if (scopeId != null) {
                        val before = rowPositions.stateOf(existing)
                        val live = reduceActivityRow(before, ActivityRowEvent.Live(incomingSeq, counts = false, mentionsViewer = false, moves = true))
                        if (!live.reread) {
                            val read = reduceActivityRow(live.row, ActivityRowEvent.Read(incomingSeq))
                            val baseline = if (before.liveMovedSeq == null) before.unreadCount else null
                            rowPositions.keep(scopeId, if (read.reread) live.row else read.row, baseline = baseline)
                        }
                    }
                }
                advanceReplyThreadContent(existing, patched, realtimeMessageId = message.id.value)
                realtimeHighWater[patched.key] =
                    ActivityRealtimeHighWater(
                        marker = message.id,
                        replyCount = if (patched.kind == InboxItemKind.Thread) patched.replyCount else 0,
                        seq = incomingSeq,
                        holdUntilMillis = nowMillis() + ActivityLocalMutationHoldMillis,
                        inPlaceUnread = true,
                    )
                applyPatchedActivityItem(
                    patched = patched,
                    existingIndex = existingIndex,
                    current = current,
                    snapshot = snapshot,
                    intent = intent,
                    unreadFlipSource = ActivityUnreadFlipSource.LocalRead,
                )
                null
            }
            is SyncCoreLocalMessageWrite.OptimisticSendReverted -> {
                val existingIndex = snapshot.localWriteRowIndex(write.streamChannelId)
                if (existingIndex < 0) return null
                val existing = snapshot.items[existingIndex]
                val pendingList = pendingOptimisticLocalIds[existing.key]
                pendingList?.remove(write.localMessageId)
                if (pendingList != null && pendingList.isNotEmpty()) return null
                pendingOptimisticLocalIds.remove(existing.key)
                val baseline = optimisticSendBaselines.remove(existing.key) ?: return null
                val localId = MessageId(write.localMessageId)
                if (existing.lastMessageId != localId && existing.latestActivityMessageId != localId) {
                    return null
                }
                if (realtimeHighWater[existing.key]?.optimisticLocalMessageId == write.localMessageId) {
                    realtimeHighWater.remove(existing.key)
                }
                replaceActivityItemInPlace(baseline, existingIndex, current, snapshot, intent)
                null
            }
            is SyncCoreLocalMessageWrite.MessageEdited -> {
                val body = write.body.takeIf { it.isNotBlank() } ?: return null
                applyEditedMessagePreviewPatch(write.messageId, body, intent)
                null
            }
            is SyncCoreLocalMessageWrite.MessageRetracted -> {
                applyRetractedMessagePreviewPatch(write.messageId, write.tombstoneBody, intent)
                null
            }
            is SyncCoreLocalMessageWrite.MessageHiddenForMe -> {
                applyHiddenForMeMessagePatch(write.messageId, intent)
                scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.Other)
            }
            is SyncCoreLocalMessageWrite.ActionCardUpdated -> null
        }
    }

    private fun InboxSnapshot.localWriteRowIndex(streamChannelId: ChannelId): Int {
        val threadIndex = threadRowIndex(streamChannelId)
        if (threadIndex >= 0) return threadIndex
        return items.indexOfFirst { item -> item.isChannelOrDmRow() && item.channelId == streamChannelId }
    }

    /**
     * `thread:updated` with `mobile_inbox_inplace_v0` on (web socketBridge threadUpdated:
     * `receiveThreadReply(latestReply, live)` then `updateThreadActivityMeta`): the frame's latest
     * reply patches the row like its `message:new` would (seq-guarded, so whichever of the two comes
     * second changes nothing), then the reply count and time move. A frame without its reply says
     * nothing about unread: the row is re-read.
     */
    private fun applyThreadUpdatedInPlace(
        event: ThreadUpdated,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        inPlace: InPlaceUnreadContext,
        arrivalHeld: PendingArrivalRead? = null,
    ): RealtimeRowPatch {
        val current = _state.value
        val snapshot = current.snapshot ?: return RealtimeRowPatch.Absent
        val existingIndex = snapshot.threadRowIndex(event.threadChannelId)
        if (existingIndex < 0) {
            val unlistedReply = event.latestReply?.toActivityLiveMessage(event)
            if (
                unlistedReply != null &&
                    quietLineLeavesRow(
                        unlistedReply,
                        provenance = null,
                        viewerId = inPlace.principalId,
                        rowKind = ActivityUnreadRowKind.Thread,
                        fullRule = peopleActivityRowsOn(current.ownerServerId),
                    )
            ) {
                return RealtimeRowPatch.Unchanged
            }
            return RealtimeRowPatch.Absent
        }
        val reply =
            event.latestReply?.toActivityLiveMessage(event)
                ?: return RealtimeRowPatch.NeedsRead.also { applyThreadUpdatedPatch(event, intent) }
        // #raft-architecture:#81: a reply count more than one past the listed row's means replies this
        // client never saw (web isThreadReplyGap). The frame counts one of them; the others only the
        // server can count, so the list is read again, as the position path re-reads the row
        // (`row_reply_gap`); the read says `reply_gap`. Before, this path took the one reply and kept
        // the rest uncounted until some later read.
        val existing = snapshot.items[existingIndex]
        val replyGap = event.replyCount - existing.replyCount > 1
        val replyPatch = patchThreadRowWithMessage(existingIndex, reply, intent, current, snapshot, inPlace, arrivalHeld)
        val metaPatched = applyThreadUpdatedPatch(event, intent)
        if (replyGap) {
            diagnosticsLogger(
                "activity_inplace event=reply_gap key=${existing.key} replyCount=${event.replyCount}/${existing.replyCount}"
            )
            return RealtimeRowPatch.ReplyGapRead
        }
        return if (replyPatch == RealtimeRowPatch.Unchanged && metaPatched) RealtimeRowPatch.Patched else replyPatch
    }

    /** True when the row's reply count or time moved. */
    private fun applyThreadUpdatedPatch(
        event: ThreadUpdated,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        /** False under `inbox_row_position_v1`: the row's position, not a timed hold, keeps it. */
        rememberHighWater: Boolean = true
    ): Boolean {
        val current = _state.value
        val snapshot = current.snapshot ?: return false
        val existingIndex = snapshot.threadRowIndex(event.threadChannelId)
        if (existingIndex < 0) return false
        val existing = snapshot.items[existingIndex]
        val viewerId = current.ownerUserId?.trim()?.takeIf { it.isNotBlank() }
        if (
            event.latestReply != null &&
                quietLineLeavesRow(
                    event.latestReply.toActivityLiveMessage(event),
                    provenance = null,
                    viewerId = viewerId,
                    rowKind = existing.activityUnreadRowKind(),
                    fullRule = peopleActivityRowsOn(current.ownerServerId),
                )
        ) {
            return false
        }
        if (event.replyCount < existing.replyCount) return false
        // Web updateThreadActivityMeta (inboxStore.ts:1779-1795) moves only the
        // reply count and time; the event's unread never overwrites the row.
        val patched =
            existing.copy(
                replyCount = event.replyCount,
                latestActivityAt =
                    if (event.replyCount > existing.replyCount && event.lastReplyAt != null) {
                        event.lastReplyAt
                    } else {
                        existing.latestActivityAt
                    },
                // The reply this event counts carries its seq: keep the overlay
                // marker in step so a Done on the patched row covers it.
                readStateLatestActivitySeq =
                    if (event.replyCount > existing.replyCount) {
                        existing.advancedActivityFrontier(event.latestReply?.seq)
                    } else {
                        existing.readStateLatestActivitySeq
                    }
            ).withActivityFollowStateProjection()
        if (patched == existing) return false
        advanceReplyThreadContent(existing, patched, realtimeMessageId = event.latestReply?.messageId)
        if (rememberHighWater) rememberRealtimeHighWater(patched)
        applyPatchedActivityItem(
            patched,
            existingIndex,
            current,
            snapshot,
            intent,
            unreadFlipSource = ActivityUnreadFlipSource.RealtimeEvent,
        )
        return true
    }

    /**
     * Advances the row's authority frontier with a realtime message seq, but only
     * when the row already carries one: a row served without `readState` (old
     * server) keeps its anchor/reply-count overlay comparison, and a socket seq
     * must not turn it into a half-seq marker the next served copy cannot match.
     */
    /**
     * #raft-architecture:#67 (Tenny 9959d843), a joint row's gate: the message (another one than the row's latest, by
     * id) was created strictly after the row's latest message as served ([servedLatestAt]: a channel row's
     * `lastMessageAt`, a thread row's `latestActivityAt`). Both are the server's stored `created_at`; either missing
     * is not newer. Never the client clock or the time it was received.
     */
    private fun Message.isNewerThanServedLatest(servedLatestAt: String?): Boolean {
        val created = parseRaftTimestampEpochMillisOrNull(timestampLabel) ?: return false
        val served = parseRaftTimestampEpochMillisOrNull(servedLatestAt) ?: return false
        return created > served
    }

    private fun InboxItem.advancedActivityFrontier(realtimeSeq: Long?): String? {
        val existing = readStateLatestActivitySeq ?: return null
        // #raft-architecture:#67: a joint row's frontier is the served (storage) sequence; a socket seq is another
        // one. The marker stays served, and its read/Done hold knows the live message by id (activityOverlayMarker).
        if (isJointActivityRow()) return existing
        // A storage-frontier Done (`doneFrontierSeq` present) covers only the
        // served frontier, so the marker stays on the served row (web never
        // moves it on a socket patch); legacy Done covers latest-at-request.
        if (doneFrontierSeqPresent) return existing
        val candidate = realtimeSeq?.takeIf { it >= 0L }?.toString() ?: return existing
        return if (compareActivitySeq(candidate, existing) > 0) candidate else existing
    }

    private fun applyPatchedActivityItem(
        patched: InboxItem,
        existingIndex: Int,
        current: SharedActivityState,
        snapshot: InboxSnapshot,
        intent: SharedActivityIntent,
        unreadFlipSource: ActivityUnreadFlipSource = ActivityUnreadFlipSource.InPlacePatch,
    ) {
        val previous = snapshot.items[existingIndex]
        val projected = patched.withActivityFollowStateProjection()
        val items = listOf(projected) + snapshot.items.filterIndexed { index, _ -> index != existingIndex }
        reduceState(
            intent,
            current.copy(
                snapshot =
                    snapshot.copy(
                        items = items,
                        totalUnreadCount =
                            maxOf(0, snapshot.totalUnreadCount + projected.unreadCount - previous.unreadCount)
                    ),
                errorCode = null
            ),
            unreadFlipSource = unreadFlipSource,
        )
    }

    /** [seq] is the `message:new` seq of the patched reply; a `thread:updated` patch keeps the one it has. */
    private fun rememberRealtimeHighWater(item: InboxItem, seq: String? = null, inPlaceUnread: Boolean = false) {
        val previous = realtimeHighWater[item.key]
        if (previous != null && item.replyCount < previous.replyCount) return
        realtimeHighWater[item.key] =
            ActivityRealtimeHighWater(
                marker = item.latestActivityMessageId,
                replyCount = item.replyCount,
                seq = seq ?: previous?.seq?.takeIf { previous.marker == item.latestActivityMessageId },
                holdUntilMillis = nowMillis() + ActivityLocalMutationHoldMillis,
                // A later `thread:updated` meta patch keeps the unread the reply put there.
                inPlaceUnread = inPlaceUnread || previous?.inPlaceUnread == true
            )
    }

    /**
     * [trigger] names the ask for the read's `X-Raft-Fetch-Trigger` (#13126); null only for the
     * return's own read, which is a `visibility` read and carries none.
     */
    private fun scheduleRealtimeBackgroundReconcileLocked(trigger: InboxRefreshTrigger?): Job {
        if (!appForeground.value) {
            // In the background nothing reads: the return reads once (onAppForegroundReturned).
            realtimeReconcileOwedOnForeground = true
            return realtimeBackgroundReconcileJob ?: Job().apply { complete() }
        }
        if (surfaceHiddenLocked() && inboxInPlaceOnLocked() && !listOwnsBadgeLocked()) {
            // Inbox refresh step 4, rule 3: nobody sees the list, so nothing reads it; the Refresh
            // that shows it again reads it once (`visibility`). A list that owns the badge
            // (`inbox_row_position_v1`) keeps reading, throttled: the badge is its count.
            diagnosticsLogger("store_load domain=activity phase=deferred reason=surface_hidden trigger=${trigger?.wireValue}")
            return realtimeBackgroundReconcileJob ?: Job().apply { complete() }
        }
        realtimeBackgroundReconcileDirty = true
        if (trigger != null) realtimeBackgroundReconcileTrigger = realtimeBackgroundReconcileTrigger.foldWith(trigger)
        // Only with a hidden window configured: without one the store behaves exactly as before.
        hiddenFoldLoads =
            if (surfaceHiddenLocked() && hiddenRealtimeBackgroundRefreshIntervalMillis != null) resetLoadsStarted else null
        realtimeBackgroundReconcileJob?.let { return it }
        // Leading + trailing throttle (web requestInboxBackgroundRefresh): the
        // first request after a quiet window fetches immediately; requests inside
        // the window coalesce into one trailing fetch at its end, so the latest
        // state still arrives. The window is measured from the last reset load of
        // ANY kind, and user-initiated loads never wait on it.
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                while (true) {
                    // Waits in steps of the visible window, so a hidden (longer) wait ends soon after
                    // the surface shows again.
                    while (true) {
                        val waitMillis =
                            synchronized(realtimeOwnerLock) {
                                val resumeWait = resumeNotBeforeMillis?.let { it - nowMillis() } ?: 0L
                                maxOf(realtimeBackgroundRefreshWaitMillisLocked(), resumeWait)
                            }
                        if (waitMillis <= 0L) break
                        delay(minOf(waitMillis, realtimeBackgroundRefreshIntervalMillis.coerceAtLeast(1L)))
                    }
                    // The asks this round answers; asks made from here on count for the next round.
                    var roundTrigger: InboxRefreshTriggerCount? = null
                    val shouldReconcile =
                        synchronized(realtimeOwnerLock) {
                            roundTrigger = realtimeBackgroundReconcileTrigger
                            realtimeBackgroundReconcileTrigger = null
                            if (realtimeBackgroundReconcileDirty) {
                                realtimeBackgroundReconcileDirty = false
                                true
                            } else {
                                realtimeBackgroundReconcileJob = null
                                false
                            }
                        }
                    if (!shouldReconcile) return@launch
                    awaitCurrentLoadIdle()
                    var returnRead = false
                    val next =
                        synchronized(realtimeOwnerLock) {
                            val foldBase = resumeFoldLoads
                            resumeFoldLoads = null
                            resumeNotBeforeMillis = null
                            when {
                                !appForeground.value -> {
                                    // Went to the background while waiting: no read now, one on the return.
                                    realtimeReconcileOwedOnForeground = true
                                    realtimeBackgroundReconcileDirty = false
                                    realtimeBackgroundReconcileTrigger = null
                                    realtimeBackgroundReconcileJob = null
                                    ReconcileStep.Stop
                                }
                                // Step 4: hidden while waiting; the Refresh that shows it reads.
                                surfaceHiddenLocked() && inboxInPlaceOnLocked() && !listOwnsBadgeLocked() -> {
                                    realtimeBackgroundReconcileDirty = false
                                    realtimeBackgroundReconcileTrigger = null
                                    realtimeBackgroundReconcileJob = null
                                    ReconcileStep.Stop
                                }
                                // The return's one read: a reset load started since the return (the
                                // visible page's resume refresh) already was it; asks folded into it.
                                foldBase != null ->
                                    if (resetLoadsStarted > foldBase) {
                                        realtimeBackgroundReconcileDirty = false
                                        realtimeBackgroundReconcileTrigger = null
                                        ReconcileStep.Again
                                    } else {
                                        // The one read owed for the return to the foreground.
                                        returnRead = true
                                        ReconcileStep.Load
                                    }
                                // Asked only while hidden, and the entry Refresh (a reset load) started
                                // since: that read was it.
                                hiddenFoldLoads?.let { fold -> resetLoadsStarted > fold } == true -> {
                                    hiddenFoldLoads = null
                                    realtimeBackgroundReconcileDirty = false
                                    realtimeBackgroundReconcileTrigger = null
                                    ReconcileStep.Again
                                }
                                realtimeBackgroundRefreshWaitMillisLocked() > 0L -> {
                                    // A load started while we waited; fetch on that window's trailing edge.
                                    realtimeBackgroundReconcileDirty = true
                                    // Still owed: this round's asks stay first in the next one.
                                    realtimeBackgroundReconcileTrigger = roundTrigger.foldWith(realtimeBackgroundReconcileTrigger)
                                    ReconcileStep.Again
                                }
                                else -> ReconcileStep.Load
                            }
                        }
                    if (next == ReconcileStep.Stop) return@launch
                    if (next == ReconcileStep.Again) continue
                    load(
                        refresh = true,
                        pullRefresh = false,
                        backgroundRefresh = true,
                        intent = SharedActivityIntent.Refresh,
                        fetchReason =
                            if (returnRead) InboxFetchReason.Visibility else InboxFetchReason.RealtimeFallback,
                        fetchTrigger = roundTrigger
                    )
                    awaitCurrentLoadIdle()
                }
            }
        realtimeBackgroundReconcileJob = job
        return job
    }

    private enum class ReconcileStep { Load, Again, Stop }

    /**
     * #proj-mobile:#722 (web slock#19544, Tenny #raft-architecture:#67): a live message on a stream a page
     * reads on sight ([conversationsReadOnSight]) is read on arrival here, so its read is sent from here, in
     * the process [ReadReceiptCoordinator] (saved before the POST, replayed until it lands), up to that
     * message's seq, whether or not the page ever renders it. The registry holds a stream only while its
     * page shows it at the live tail, following the latest message, in use and not held unread
     * ([build.raft.app.thread.ThreadVisibleRead]), so nothing above what the person could see is read.
     * The reader's own message is not read here: the server reads through it on send.
     *
     * #proj-mobile:#723 (web: Scout 62c9247a, Tenny 0c533cc3, #raft-architecture:#67): not queued at once. A
     * burst would send a POST per in-flight slot; the read waits for [ActivityReadOnArrivalQuietMillis] with
     * no newer arrival on the stream, at most [ActivityReadOnArrivalMaxWaitMillis] from the burst's first,
     * then ONE read goes to the highest seq ([holdReadOnArrival]). It goes at once when the app goes to the
     * background, the stream leaves the registry, or the store is cleared or switches server. The row shows
     * the message read from its arrival meanwhile ([readOnArrivalSeqsLocked], #7043's noted read).
     *
     * #wg-mobile-sync:#582: a message that came past others the page missed is not read before those are there
     * ([readOnSightThrough]). Its read waits for them past its timers, at most [ActivityReadOnArrivalUnfilledMillis],
     * and is dropped when they do not come or the page goes first ([dropUnfilledReadOnArrival]).
     */
    /**
     * #raft-architecture:#67: prepared arrival-read work captured under [realtimeOwnerLock] (using the same
     * [conversationsReadOnSight] snapshot as the live row patch) and started immediately after releasing the lock.
     */
    private inner class PreparedArrivalRead(
        private val stream: String,
        val held: PendingArrivalRead,
        private val replaced: PendingArrivalRead?,
        private val toStart: List<Job>,
    ) {
        fun start() {
            // Another owner's held read (none in practice: a switch sends it first) goes as it would have.
            replaced?.let { sendHeldReadOnArrival(stream, it, reason = "replaced") }
            toStart.forEach(Job::start)
        }
    }

    private fun enqueueReadOnArrivalLocked(event: RealtimeEvent, readingOnSight: Set<String>?): PreparedArrivalRead? {
        val current = _state.value
        val arrival =
            when (event) {
                is MessageNew -> {
                    val message = event.message
                    val stream = (message.channelId ?: message.threadChannelId)?.value
                    val readsAsOwnSend =
                        message.author.kind == MemberKind.Human &&
                            message.author.id.value == current.ownerUserId &&
                            message.delegatedBy == null &&
                            message.countsUnread &&
                            event.systemProvenance?.countsUnread != false
                    if (readsAsOwnSend) null else stream?.let { it to message.seq }
                }
                is ThreadUpdated -> {
                    val reply = event.latestReply ?: return null
                    val readsAsOwnSend =
                        reply.senderType.equals("user", ignoreCase = true) &&
                            reply.senderId == current.ownerUserId &&
                            event.latestReplyDelegatedBy == null &&
                            event.latestReplyCountsUnread
                    if (readsAsOwnSend) null else event.threadChannelId.value to reply.seq
                }
                else -> null
            } ?: return null
        val stream = arrival.first.trim().takeIf { it.isNotEmpty() } ?: return null
        val seq = arrival.second?.takeIf { it > 0L } ?: return null
        val reading = readingOnSight ?: return null
        if (stream !in reading) return null
        val coordinator = readReceiptCoordinator ?: return null
        val serverId = current.ownerServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val userId = current.ownerUserId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val owner = readReceiptOwnerFactory?.invoke(serverId, userId) ?: return null
        val channelId = ChannelId(stream)
        val queued = coordinator.queuedReadSeqs(owner)[channelId]
        if (queued != null && queued >= seq) return null
        return holdReadOnArrivalLocked(coordinator, owner, channelId, seq)
    }

    /**
     * #proj-mobile:#723: holds the read of [seq] on [channelId] for the burst. Its timers run on the store's
     * [scope], not a page's. The owner (and coordinator) are the ones the message was read by, kept for the
     * send whatever the store reads by then. A Mark as Unread since the held read began
     * ([ReadReceiptCoordinator.unreadMark]) replaces it: that read is dropped at its send.
     */
    private fun holdReadOnArrivalLocked(
        coordinator: ReadReceiptCoordinator,
        owner: ReadReceiptOwner,
        channelId: ChannelId,
        seq: Long,
    ): PreparedArrivalRead {
        val stream = channelId.value
        val mark = coordinator.unreadMark(owner, channelId)
        val toStart = mutableListOf<Job>()
        lateinit var activePending: PendingArrivalRead
        val replaced =
            synchronized(arrivalReadLock) {
                val held = pendingArrivalReads[stream]
                val same = held != null && held.owner == owner && held.coordinator === coordinator && held.unreadMark == mark
                val previous = if (held != null && !same) pendingArrivalReads.remove(stream) else null
                val pending =
                    pendingArrivalReads.getOrPut(stream) {
                        val cap =
                            scope.launch(start = CoroutineStart.LAZY) {
                                delay(ActivityReadOnArrivalMaxWaitMillis)
                                sendReadOnArrivalOnceFilled(stream, reason = "max_wait")
                            }
                        toStart += cap
                        PendingArrivalRead(coordinator, owner, mark, seq, cap)
                    }
                pending.seq = maxOf(pending.seq, seq)
                pending.quietJob?.cancel()
                val quiet =
                    scope.launch(start = CoroutineStart.LAZY) {
                        delay(ActivityReadOnArrivalQuietMillis)
                        sendReadOnArrivalOnceFilled(stream, reason = "quiet")
                    }
                pending.quietJob = quiet
                toStart += quiet
                activePending = pending
                previous
            }
        return PreparedArrivalRead(stream = stream, held = activePending, replaced = replaced, toStart = toStart)
    }

    /**
     * #raft-architecture:#67: records a live message whose unread/mention was suppressed because of a held
     * read on arrival for [stream], so dropping that held read can immediately retract local read state.
     * Writing directly to [targetHeld] (still under [realtimeOwnerLock]) prevents a concurrent flush on
     * another thread from observing zero suppressed count before this patch finishes.
     */
    private fun noteSuppressedArrivalRead(
        stream: String,
        seq: Long,
        counts: Boolean,
        mention: Boolean,
        messageId: MessageId,
        targetHeld: PendingArrivalRead? = null,
    ) {
        if (seq <= 0L || (!counts && !mention)) return
        synchronized(arrivalReadLock) {
            val held = targetHeld ?: pendingArrivalReads[stream] ?: return
            if (seq > held.seq) return
            val existing = held.suppressedSeqs[seq]
            val newCounts = counts && existing?.first != true
            val newMention = mention && existing?.second != true
            if (!newCounts && !newMention) return
            held.suppressedSeqs[seq] = ((existing?.first == true) || counts) to ((existing?.second == true) || mention)
            if (newCounts) {
                held.suppressedUnreadCount += 1
                if (held.firstSuppressedUnreadId == null) held.firstSuppressedUnreadId = messageId
            }
            if (newMention) {
                held.suppressedMention = true
                if (held.firstSuppressedMentionId == null) held.firstSuppressedMentionId = messageId
            }
        }
    }

    /** A held read's timer ran out: it goes now, or as soon as nothing below it is missing. */
    private suspend fun sendReadOnArrivalOnceFilled(stream: String, reason: String) {
        while (readOnArrivalWaitsForMissed(stream)) delay(ActivityReadOnArrivalQuietMillis)
        flushReadOnArrival(stream, reason)
    }

    /** Whether [stream]'s held read is past what its page misses; starts the limit on that wait. */
    private fun readOnArrivalWaitsForMissed(stream: String): Boolean {
        val through = readOnSightThrough(stream) ?: return false
        val giveUp =
            synchronized(arrivalReadLock) {
                val held = pendingArrivalReads[stream] ?: return false
                if (held.seq <= through) return false
                // A hole that moved is being filled: the wait starts over.
                if (held.waitsPast == through) return true
                held.waitsPast = through
                held.unfilledJob?.cancel()
                scope
                    .launch(start = CoroutineStart.LAZY) {
                        delay(ActivityReadOnArrivalUnfilledMillis)
                        flushReadOnArrival(stream, reason = "unfilled")
                    }.also { held.unfilledJob = it }
            }
        giveUp.start()
        return true
    }

    /** #proj-mobile:#723: sends the read held for [stream] now, if one is. */
    private fun flushReadOnArrival(stream: String, reason: String) {
        val held =
            synchronized(arrivalReadLock) {
                pendingArrivalReads.remove(stream)?.also { pending ->
                    val existing = flushingArrivalReads[stream]
                    if (existing == null || existing.owner != pending.owner || existing.seq <= pending.seq) {
                        flushingArrivalReads[stream] = SentArrivalRead(pending.owner, pending.seq)
                    }
                }
            } ?: return
        sendHeldReadOnArrival(stream, held, reason)
    }

    private fun flushAllReadsOnArrival(reason: String) {
        val held =
            synchronized(arrivalReadLock) {
                pendingArrivalReads.toMap().also { snapshot ->
                    pendingArrivalReads.clear()
                    snapshot.forEach { (stream, pending) ->
                        val existing = flushingArrivalReads[stream]
                        if (existing == null || existing.owner != pending.owner || existing.seq <= pending.seq) {
                            flushingArrivalReads[stream] = SentArrivalRead(pending.owner, pending.seq)
                        }
                    }
                }
            }
        held.forEach { (stream, pending) -> sendHeldReadOnArrival(stream, pending, reason) }
    }

    private fun sendHeldReadOnArrival(stream: String, held: PendingArrivalRead, reason: String) {
        try {
            held.capJob.cancel()
            held.quietJob?.cancel()
            held.unfilledJob?.cancel()
            val channelId = ChannelId(stream)
            if (held.coordinator.unreadMark(held.owner, channelId) != held.unreadMark) {
                // Marked unread meanwhile: the mark wins, and the read it would undo is not sent.
                diagnosticsLogger("activity_read_on_arrival_dropped channelId=$stream seq=${held.seq} reason=marked_unread")
                synchronized(realtimeOwnerLock) {
                    retractDroppedReadOnArrivalLocked(stream, held, ActivityArrivalReadDroppedMarkedUnread)
                }
                return
            }
            val through = readOnSightThrough(stream)
            if (through != null && held.seq > through) {
                dropUnfilledReadOnArrival(stream, held, through, reason)
                return
            }
            diagnosticsLogger("activity_read_on_arrival_queued channelId=$stream seq=${held.seq} reason=$reason")
            synchronized(arrivalReadLock) {
                val sent = sentArrivalReads[stream]
                if (sent == null || sent.owner != held.owner || sent.seq <= held.seq) {
                    sentArrivalReads[stream] = SentArrivalRead(held.owner, held.seq)
                }
            }
            held.coordinator.markReadToSeq(held.owner, channelId, held.seq)
        } finally {
            synchronized(arrivalReadLock) {
                val flushing = flushingArrivalReads[stream]
                if (flushing != null && flushing.owner == held.owner && flushing.seq <= held.seq) {
                    flushingArrivalReads.remove(stream)
                }
            }
        }
    }

    /**
     * #wg-mobile-sync:#582: a held read past messages its page never got would read those too, so it is not sent:
     * the server keeps them unread, and the page reads them once it has them. The row showed the message read from
     * its arrival, so that goes as after a read the server refused ([settleArrivalRead]). Read again at once only
     * while the app is in use on this server: a return to the app, or the next server, reads the list anyway.
     */
    private fun dropUnfilledReadOnArrival(stream: String, held: PendingArrivalRead, through: Long, reason: String) {
        diagnosticsLogger(
            "activity_read_on_arrival_dropped channelId=$stream seq=${held.seq} through=$through reason=missed_messages after=$reason"
        )
        synchronized(realtimeOwnerLock) {
            retractDroppedReadOnArrivalLocked(stream, held, ActivityArrivalReadDroppedMissedMessages)
        }
        if (reason == "left" || reason == "unfilled") {
            load(refresh = true, pullRefresh = false, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
        }
    }

    /**
     * #raft-architecture:#67 (Tenny condition 3): when a held read on arrival is voluntarily dropped before
     * sending (`missed_messages` or `marked_unread`), withdraw the speculative read seq, mark pending drift
     * expectations and audits with `;arrival_read_dropped=<dropReason>`, and immediately retract local suppressed
     * unread state unless another read already covers it.
     */
    private fun retractDroppedReadOnArrivalLocked(
        stream: String,
        held: PendingArrivalRead,
        dropReason: String,
    ) {
        val current = _state.value
        if (!current.matchesReadReceiptOwner(held.owner)) return
        val channelId = ChannelId(stream)
        val currentMark = held.coordinator.unreadMark(held.owner, channelId)
        val activeReplacement =
            synchronized(arrivalReadLock) {
                val active = pendingArrivalReads[stream]
                active != null &&
                    active !== held &&
                    active.owner == held.owner &&
                    active.coordinator === held.coordinator &&
                    active.unreadMark == currentMark &&
                    active.seq >= held.seq
            }
        val coveredByOtherRead =
            activeReplacement ||
                (held.coordinator.sentReadSeqSnapshot(held.owner, channelId).seq ?: -1L) >= held.seq ||
                (dropReason == ActivityArrivalReadDroppedMissedMessages &&
                    (acceptedReadThroughLocked(current)(stream) ?: -1L) >= held.seq)
        if (coveredByOtherRead) return
        val heldSeqStr = held.seq.toString()
        rowPositions.withdrawRead(stream, heldSeqStr)
        inPlaceDriftCheck.noteArrivalReadDropped(stream, dropReason)
        settleDeferredSyncRowDropLocked(stream)
        rowRereadPending[stream]?.let { pending ->
            if (pending.audit != null && ";arrival_read_dropped=" !in pending.cause) {
                rowRereadPending[stream] =
                    pending.copy(
                        readWait = null,
                        cause = pending.cause + ";arrival_read_dropped=$dropReason",
                    )
            }
        }
        auditFollowups[stream]?.let { followup ->
            if (";arrival_read_dropped=" !in followup.cause) {
                followup.cause += ";arrival_read_dropped=$dropReason"
            }
        }
        absentLive[stream]?.let { entries ->
            absentLive[stream] =
                entries.map { entry ->
                    if (compareActivitySeq(entry.seq, heldSeqStr) <= 0) {
                        ActivityAbsentLive(
                            intent = entry.intent.copy(activeConversationId = null),
                            seq = entry.seq,
                            atMillis = entry.atMillis,
                            readingOnSight = emptySet(),
                        )
                    } else {
                        entry
                    }
                }
        }
        var suppressedUnread = 0
        var suppressedMention = false
        var firstUnreadId: MessageId? = null
        var firstMentionId: MessageId? = null
        var suppressedBySeq: Map<String, Pair<Boolean, Boolean>> = emptyMap()
        synchronized(arrivalReadLock) {
            suppressedUnread = held.suppressedUnreadCount
            suppressedMention = held.suppressedMention
            firstUnreadId = held.firstSuppressedUnreadId
            firstMentionId = held.firstSuppressedMentionId
            suppressedBySeq = held.suppressedSeqs.entries.associate { (seq, flags) -> seq.toString() to flags }
        }
        if (suppressedUnread <= 0 && !suppressedMention) return
        val snapshot = current.snapshot ?: return
        val index =
            snapshot.items.indexOfFirst { item ->
                item.kind != InboxItemKind.Object &&
                    item.kind != InboxItemKind.MentionAction &&
                    item.readReceiptChannelId()?.value == stream
            }
        if (index < 0) return
        val existing = snapshot.items[index]
        val existingPosition = if (existing.isActivityPositionRow()) rowPositions.stateOf(existing).position else null
        // A server answer strictly past held.seq was never masked by the speculative readSeq at held.seq,
        // so its unreadCount already includes the messages in this held burst.
        if (existingPosition != null &&
            isCanonicalActivitySeq(existingPosition) &&
            compareActivitySeq(existingPosition, heldSeqStr) > 0
        ) {
            return
        }
        if (existing.isActivityPositionRow()) {
            rowPositions.restoreSuppressedApplied(stream, suppressedBySeq)
        }
        if (dropReason == ActivityArrivalReadDroppedMarkedUnread && (existing.unreadCount > 0 || existing.markedUnread)) {
            return
        }
        val nextUnread = existing.unreadCount + suppressedUnread
        val nextMention = existing.hasMention || suppressedMention
        val updated =
            existing.copy(
                unreadCount = nextUnread,
                firstUnreadMessageId = existing.firstUnreadMessageId ?: firstUnreadId,
                hasMention = nextMention,
                firstMentionMessageId = existing.firstMentionMessageId ?: firstMentionId,
            )
        if (updated == existing) return
        val items = snapshot.items.toMutableList().apply { this[index] = updated }
        rowRereadPending[stream]?.let { pending ->
            if (pending.audit?.key == updated.key && pending.audit.latestActivitySeq == updated.latestActivitySeq) {
                rowRereadPending[stream] = pending.copy(audit = updated)
            }
        }
        reduceState(
            SharedActivityIntent.Refresh,
            current.copy(
                snapshot =
                    snapshot.copy(
                        items = items,
                        totalUnreadCount = maxOf(0, snapshot.totalUnreadCount + suppressedUnread),
                    ),
            ),
            summarySource = "activity_arrival_read_dropped",
            invalidateOtherFilters = true,
            unreadFlipSource = ActivityUnreadFlipSource.RealtimeEvent,
        )
    }

    /**
     * #proj-mobile:#723: the seqs a live message is read on arrival at or below, by stream channel: a read
     * queued or in flight ([queuedReadSeqsLocked]) or one held for its burst. Not "sent" ([sentReadSeqLocked]):
     * a held read has not left; audits wait for the ack anyway.
     */
    private fun readOnArrivalSeqsLocked(): Map<String, Long> {
        val queued = queuedReadSeqsLocked()
        val held = synchronized(arrivalReadLock) { pendingArrivalReads.toMap() }
        if (held.isEmpty()) return queued
        val merged = queued.toMutableMap()
        held.forEach { (stream, pending) ->
            if (pending.coordinator.unreadMark(pending.owner, ChannelId(stream)) != pending.unreadMark) return@forEach
            merged[stream] = maxOf(merged[stream] ?: pending.seq, pending.seq)
        }
        return merged
    }

    /**
     * #proj-mobile:#723: the coordinator answered a read of [request]'s channel. A read on arrival it covers is
     * settled: on success nothing more to do; on a final failure (a refusal, the owner lost; a transient one is
     * replayed and not reported) the message was never read on the server, so the read noted for its row goes
     * and the row is read again, showing it unread as the server counts it. True: such a read failed.
     */
    private fun settleArrivalRead(request: ReadReceiptRequest, succeeded: Boolean): Boolean {
        val stream = request.channelId.value
        val sent =
            synchronized(arrivalReadLock) {
                val sent = sentArrivalReads[stream] ?: return false
                if (sent.owner != request.owner) return false
                val covers =
                    when (request) {
                        is ReadReceiptRequest.ToSeq -> request.seq >= sent.seq
                        is ReadReceiptRequest.All -> true
                    }
                if (!covers) return false
                sentArrivalReads.remove(stream)
                sent
            }
        if (succeeded) return false
        diagnosticsLogger("activity_read_on_arrival_failed channelId=$stream seq=${sent.seq} revision=${request.revision}")
        rowPositions.withdrawRead(stream, sent.seq.toString())
        return true
    }

    /** #raft-architecture:#67: the reads queued or in flight for the list's reader ([ReadReceiptCoordinator.queuedReadSeqs]). */
    private fun queuedReadSeqsLocked(): Map<String, Long> {
        val current = _state.value
        val serverId = current.ownerServerId ?: return emptyMap()
        val userId = current.ownerUserId ?: return emptyMap()
        val owner = readReceiptOwnerFactory?.invoke(serverId, userId) ?: return emptyMap()
        return readReceiptCoordinator?.queuedReadSeqs(owner).orEmpty().mapKeys { (channelId, _) -> channelId.value }
    }

    /**
     * The shell's selected conversation ([activeConversationId]) as the one whose live messages are
     * read on arrival: only while a page reads it on sight ([conversationsReadOnSight]). Selected
     * but not read (its page covered by one opened from it, scrolled up, held unread, loading, or
     * left before the selection cleared) it sends no read, so its messages count here as the
     * server counts them; otherwise the row shows read while the server keeps them unread
     * (`activity:inplace_check` `unread=0/N`, trigger `thread_reply`).
     *
     * With the registry, a live message ([event]) is read on arrival when its own stream is read on
     * sight while the shell shows a conversation, whatever id the selection names it by (web
     * `liveActivityUnread`: by the message's channel). A reply
     * thread opened from an Activity row or a push is selected as `parentChannelId:parentMessageId`
     * ([threadIdentity]), which no id of its row equals, so its replies counted here while the
     * server read them (#raft-architecture:#67). The selection alone decides only without the registry.
     */
    private fun readOnArrivalConversationId(
        activeConversationId: String?,
        snapshot: InboxSnapshot?,
        event: RealtimeEvent? = null,
        readingOnSight: Set<String>? = conversationsReadOnSight(),
    ): String? {
        val active = activeConversationId?.takeIf { it.isNotBlank() } ?: return null
        val reading = readingOnSight ?: return active
        event?.liveStreamChannelId()?.let { stream -> return stream.takeIf { it in reading } }
        val read =
            active in reading ||
                (snapshot != null && reading.any { channelId -> isActiveActivityConversation(channelId, active, snapshot) })
        return active.takeIf { read }
    }

    /** `mobile_inbox_inplace_v0` for the server the list shows. */
    private fun inboxInPlaceOnLocked(): Boolean =
        _state.value.ownerServerId?.let(inboxInPlaceEnabled) == true

    /**
     * Non-null when [intent]'s live message may patch its row in place: the flag is on, it is a
     * `message:new` / `thread:updated`, not past a mute, on the All list (the only one whose
     * membership a message alone decides) and the reader is known.
     */
    private fun inPlaceUnreadContextLocked(
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        readingOnSight: Set<String>? = conversationsReadOnSight(),
    ): InPlaceUnreadContext? {
        if (intent.event !is MessageNew && intent.event !is ThreadUpdated) return null
        // `inbox_row_position_v1`: a message past the Activity mute is judged in place by the per-row rule.
        if (!intent.allowLocalPatch && !(intent.activityMuted && rowPositionOnLocked())) return null
        val current = _state.value
        if (current.selectedFilter != InboxFilter.All || current.snapshot == null) return null
        if (!inboxInPlaceOnLocked()) return null
        val principalId = current.ownerUserId?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return InPlaceUnreadContext(
            principalId,
            readOnArrivalConversationId(intent.activeConversationId, current.snapshot, intent.event, readingOnSight),
            acceptedReadThroughLocked(current),
            readOnArrivalSeqsLocked()
        )
    }

    /**
     * Rule 5: rows patched in place are re-read once, [inPlaceReconcileIntervalMillis] after the
     * patch, while the list is visible; a reset load of any kind started after the latest patch
     * covers it, and a hidden or backgrounded list is read by its `visibility` read instead.
     */
    private fun armInPlaceReconcileLocked() {
        inPlaceReconcileMark = resetLoadsStarted
        if (inPlaceReconcileJob != null) return
        inPlaceReconcileJob =
            scope.launch {
                val self = currentCoroutineContext()[Job]
                while (true) {
                    delay(inPlaceReconcileIntervalMillis)
                    awaitCurrentLoadIdle()
                    val read =
                        synchronized(realtimeOwnerLock) {
                            if (inPlaceReconcileJob !== self) return@synchronized false
                            val mark = inPlaceReconcileMark
                            val owed = mark != null && resetLoadsStarted <= mark
                            inPlaceReconcileMark = null
                            val visible = appForeground.value && !activitySurfaceHidden
                            if (!owed || !visible) inPlaceReconcileJob = null
                            owed && visible
                        }
                    if (!read) return@launch
                    diagnosticsLogger("store_load domain=activity phase=inplace_reconcile")
                    load(
                        refresh = true,
                        pullRefresh = false,
                        backgroundRefresh = true,
                        intent = SharedActivityIntent.Refresh,
                        fetchReason = InboxFetchReason.InPlaceReconcile
                    )
                }
            }
    }

    private fun expireServedAheadFollowupsLocked(forceAll: Boolean) {
        val expired = inPlaceDriftCheck.expireServedAheadFollowups(forceAll = forceAll)
        val serverId = _state.value.ownerServerId
        if (serverId != null) {
            for (check in expired) emitInPlaceCheckLocked(serverId, check)
        }
        syncServedAheadExpiryTimerLocked()
    }

    private fun syncServedAheadExpiryTimerLocked() {
        val nextExpiry = inPlaceDriftCheck.nextServedAheadExpiryAtMillis()
        if (nextExpiry == null) {
            servedAheadExpiryJob?.cancel()
            servedAheadExpiryJob = null
            return
        }
        if (servedAheadExpiryJob?.isActive == true) return
        val delayMillis = ((nextExpiry - nowMillis()) + 1L).coerceAtLeast(1L)
        servedAheadExpiryJob =
            scope.launch {
                val self = currentCoroutineContext()[Job]
                delay(delayMillis)
                synchronized(realtimeOwnerLock) {
                    if (servedAheadExpiryJob !== self) return@synchronized
                    servedAheadExpiryJob = null
                    expireServedAheadFollowupsLocked(forceAll = false)
                }
            }
    }

    private fun resetInPlaceReconcileLocked() {
        inPlaceReconcileJob?.cancel()
        inPlaceReconcileJob = null
        inPlaceReconcileMark = null
        servedAheadExpiryJob?.cancel()
        servedAheadExpiryJob = null
        inPlaceDriftCheck.clear()
        resetSelectedReadFollowupsLocked()
        resetSyncRowArrivalReadDeferralsLocked()
        resetRowPositionLocked()
    }

    private fun resetSelectedReadFollowupsLocked() {
        selectedReadFollowupGeneration += 1L
        selectedReadFollowups.values.forEach { it.job?.cancel() }
        selectedReadFollowups.clear()
    }

    // ---- `inbox_row_position_v1` (#triage:#244, web inboxRowPosition.ts) ---------------------------

    /** The position rule keeps the rows of the list shown: both flags on for its server, All, rows read. */
    private fun rowPositionOnLocked(): Boolean {
        val current = _state.value
        val serverId = current.ownerServerId ?: return false
        return current.selectedFilter == InboxFilter.All &&
            inboxInPlaceEnabled(serverId) &&
            inboxRowPositionEnabled(serverId)
    }

    /** Both in-place and per-row position flags are enabled for the bound server (filter-independent). */
    private fun rowPositionFlagEnabledLocked(): Boolean {
        val serverId = _state.value.ownerServerId ?: return false
        return inboxInPlaceEnabled(serverId) && inboxRowPositionEnabled(serverId)
    }

    /** `people_activity_rows_v0` (slock #17123) for [serverId]; off when unbound or unresolved. */
    private fun peopleActivityRowsOn(serverId: String?): Boolean =
        serverId?.let(peopleActivityRowsEnabled) == true

    /** `activity_reply_line_v0` (#wg-mobile-sync:#556, slock #19397) for the bound server. */
    private fun activityReplyLineOnLocked(): Boolean =
        _state.value.ownerServerId?.let(activityReplyLineEnabled) == true

    /** Moves a channel/DM row's reply line on from a live `thread:updated` frame (zero work when flag OFF). */
    private fun applyThreadUpdatedToLatestRepliesLocked(
        event: ThreadUpdated,
        activeConversationId: String?,
        intent: SharedActivityIntent,
        readingOnSight: Set<String>? = conversationsReadOnSight(),
    ) {
        if (!activityReplyLineOnLocked()) return
        val current = _state.value
        val items = current.snapshot?.items.orEmpty()
        if (items.isEmpty()) return
        val reply = event.latestReply
        val ownerUserId = current.ownerUserId?.trim().orEmpty()
        val isOwnReply =
            reply != null &&
                reply.senderType.equals("user", ignoreCase = true) &&
                ownerUserId.isNotEmpty() &&
                reply.senderId == ownerUserId
        val readingThread =
            event.threadChannelId.value == activeConversationId ||
                readingOnSight?.contains(event.threadChannelId.value) == true
        val unread = reply != null && !isOwnReply && !readingThread
        val nextReplies = current.latestRepliesState.applyThreadUpdated(items, event, unread)
        if (nextReplies !== current.latestRepliesState) {
            reduceState(intent, current.copy(latestRepliesState = nextReplies))
        }
    }

    /** Settles the bold/unread state of [row]'s reply line up to the latest reply currently shown. */
    private fun markLatestRepliesSeenForRowLocked(row: InboxItem, intent: SharedActivityIntent) {
        if (!activityReplyLineOnLocked()) return
        val current = _state.value
        val nextReplies = current.latestRepliesState.markSeenForRow(row)
        if (nextReplies !== current.latestRepliesState) {
            reduceState(intent, current.copy(latestRepliesState = nextReplies))
        }
    }

    /** Settles the bold/unread state of any channel/DM row whose channel or thread [channelId] was read. */
    private fun markLatestRepliesSeenForChannelLocked(channelId: ChannelId, intent: SharedActivityIntent) {
        if (!activityReplyLineOnLocked()) return
        val current = _state.value
        val items = current.snapshot?.items.orEmpty()
        if (items.isEmpty()) return
        val nextReplies = current.latestRepliesState.markSeenForChannel(items, channelId)
        if (nextReplies !== current.latestRepliesState) {
            reduceState(intent, current.copy(latestRepliesState = nextReplies))
        }
    }

    /**
     * `sync_inbox_rows_v0` covers absent rows, new DMs, and foreground returns for this list:
     * requires a fresh All list kept by the per-row position rule and `sync_inbox_rows_v0` enabled.
     */
    private fun syncInboxRowsOnLocked(): Boolean {
        val current = _state.value
        val serverId = current.ownerServerId ?: return false
        return rowPositionOnLocked() &&
            freshListOwner == (serverId to current.ownerUserId) &&
            syncInboxRowsEnabled(serverId)
    }

    /**
     * `#raft-architecture:01d79dc0` / Hands `3b977610`: when `sync_inbox_rows_v0` keeps a fresh
     * All list current over a healthy realtime connection, normal navigation returns to Activity
     * (`SharedActivityIntent.Refresh` / visibility) skip firing a redundant `/api/channels/inbox`
     * reload (matching Web). Cold start (`LoadInitial`), manual pull (`PullRefresh` / `SilentPull`),
     * filter switches, error/stale recovery, reconnect/foreground gaps, and `refreshForFreshness()`
     * still read normally.
     */
    private fun canSkipVisibilityRefreshForLiveSyncLocked(): Boolean {
        val current = _state.value
        val serverId = current.ownerServerId ?: return false
        val inFlightLoad = loadJob?.takeUnless { job -> job.isCompleted }
        return inFlightLoad == null &&
            syncInboxRowsOnLocked() &&
            current.snapshot != null &&
            current.errorCode == null &&
            !current.stale &&
            !current.unavailable &&
            !realtimeReconcileOwedOnForeground &&
            socketDownForMillis(serverId) == null
    }

    private fun resetRowPositionLocked() {
        // Web resetRowPosition: the audits still waiting are not judged (one in flight records itself
        // on its answer).
        rowRereadPending.values.forEach { entry -> recordAuditNotJudgedLocked(entry, ActivityAuditNotJudgedCause.ServerSwitched) }
        auditFollowups.values.forEach { followup ->
            followup.job.cancel()
            emitInPlaceCheckLocked(
                followup.serverId,
                inPlaceDriftCheck.notJudged(
                    followup.row,
                    ActivityAuditNotJudgedCause.ServerSwitched,
                    detail = activityAuditFollowupDetail(followup.origin) + followup.cause
                )
            )
        }
        auditFollowups.clear()
        liveAppliedCount = 0L
        rowRereadGeneration += 1L
        rowPositions.clear()
        jointRemoteReads.clear()
        rowRereadPending.clear()
        rowRereadInFlight.clear()
        rowReadRevisions.clear()
        rowRereadFlushJob?.cancel()
        rowRereadFlushJob = null
        freshListOwner = null
        notFreshReason = "cache"
        knownFollowedThreads.clear()
    }

    /** One `activity:inplace_check` to [serverId]'s trace stream (web `emitStateTransitionTrace`). */
    private fun emitInPlaceCheckLocked(
        serverId: String?,
        unmarked: ActivityInPlaceCheck,
        allowSelectedFollowup: Boolean = true,
    ) {
        val check = unmarked.copy(selected = inPlaceCheckSelectedLocked(unmarked.entityId))
        diagnosticsLogger(
            "activity_inplace_check entity=${check.entityId} trigger=${check.trigger.wireValue} " +
                "outcome=${check.outcome.wireValue} result=${check.result} scope=${check.scope ?: "-"}" +
                " selected=${check.selected?.let { if (it) 1 else 0 } ?: "-"}" +
                (check.notJudgedCause?.let { " cause=${it.wireValue}" } ?: "")
        )
        if (serverId != null) {
            inPlaceCheckSink(serverId, check)
            if (allowSelectedFollowup) {
                check.conflictRecheckServedUnreadOrNull()?.let { initialServedUnread ->
                    scheduleSelectedReadFollowupLocked(serverId, check, initialServedUnread)
                }
            }
        }
    }

    /**
     * `#triage:#245`: schedules a one-shot ~30s single-row re-check after an unread/@ conflict (any, selected or not,
     * since #raft-architecture:#67 Tenny ba1ec0e9) so observability can confirm whether the server converges to the
     * row shown here once the in-flight read lands. Deduplicated and capped per scope, cancelled
     * on store clear / server switch, skipped when backgrounded, never triggers list-read
     * fallbacks, and never chains a follow-up of a follow-up.
     */
    private fun scheduleSelectedReadFollowupLocked(
        serverId: String,
        triggerCheck: ActivityInPlaceCheck,
        initialServedUnread: Int,
        /** #raft-architecture:#67 (Tenny c8f9177b): which re-check this is; one behind the sent read asks for the next. */
        attempt: Int = 1,
    ) {
        if (!inboxInPlaceEnabled(serverId)) return
        val row = _state.value.snapshot?.items?.firstOrNull { it.key == triggerCheck.entityId }
        val scopeId = row?.takeIf { it.isActivityPositionRow() }?.activityRowScopeId() ?: return
        if (scopeId in selectedReadFollowups || selectedReadFollowups.size >= ActivitySelectedReadFollowupsCap) return
        val generation = selectedReadFollowupGeneration
        val initialPosition = row.latestActivitySeq
        val scheduledAtMillis = nowMillis()
        val followupTrigger =
            if (triggerCheck.trigger == InboxRefreshTrigger.PositionAudit) {
                InboxRefreshTrigger.Other
            } else {
                triggerCheck.trigger
            }
        val followupReason = if (triggerCheck.selected == true) ActivitySelectedReadFollowupReason else ActivityConflictRecheckReason
        val entry = ActivitySelectedReadFollowup()
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    delay(selectedReadFollowupDelayMillis)
                    val shouldFetch =
                        synchronized(realtimeOwnerLock) {
                            if (generation != selectedReadFollowupGeneration) return@synchronized false
                            if (_state.value.ownerServerId != serverId || !inboxInPlaceEnabled(serverId)) {
                                return@synchronized false
                            }
                            if (!appForeground.value) {
                                diagnosticsLogger("activity_selected_followup phase=skip reason=background")
                                return@synchronized false
                            }
                            true
                        }
                    if (!shouldFetch) return@launch
                    diagnosticsLogger(
                        "activity_selected_followup phase=start trigger=${followupTrigger.wireValue} " +
                            "initial_served_unread=$initialServedUnread"
                    )
                    val result =
                        try {
                            withInboxFetchReason(
                                InboxFetchReason.PositionReread,
                                InboxRefreshTriggerCount(followupTrigger)
                            ) {
                                inboxRepository.loadRows(ServerId(serverId), listOf(scopeId))
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            diagnosticsLogger(
                                "activity_selected_followup phase=finish result=exception type=${failure::class.simpleName}"
                            )
                            DataResult.Error(ScreenError(code = "inbox_rows_exception", retryable = true))
                        }
                    synchronized(realtimeOwnerLock) {
                        if (generation != selectedReadFollowupGeneration ||
                            _state.value.ownerServerId != serverId ||
                            !inboxInPlaceEnabled(serverId)
                        ) {
                            return@launch
                        }
                        if (result !is DataResult.Content || result.data.staleReason != null) {
                            diagnosticsLogger(
                                "activity_selected_followup phase=finish result=${result.activityDiagnosticsResult()}"
                            )
                            return@launch
                        }
                        val rawServed =
                            result.data.items.firstOrNull {
                                it.isActivityPositionRow() && it.activityRowScopeId() == scopeId
                            }
                        if (rawServed == null) {
                            diagnosticsLogger("activity_selected_followup phase=finish result=row_missing")
                            return@launch
                        }
                        val now = nowMillis()
                        val currentRow =
                            _state.value.snapshot?.items?.firstOrNull {
                                it.isActivityPositionRow() && it.activityRowScopeId() == scopeId
                            }
                        val jointNoAnchor =
                            scopeId in servedJointNoAnchorScopes(listOf(rawServed), acceptedReadStateLookupLocked(_state.value))
                        val sentRead = sentReadSeqSnapshotLocked(scopeId)
                        val followupCheck =
                            buildSelectedReadFollowupCheck(
                                entityId = triggerCheck.entityId,
                                trigger = followupTrigger,
                                reread = triggerCheck.reread,
                                initialScope = triggerCheck.scope,
                                initialPosition = initialPosition,
                                initialServedUnread = initialServedUnread,
                                served = rawServed,
                                localUnreadNow = currentRow?.unreadCount,
                                backend = result.data.inboxBackend,
                                readStateArrived = entry.readStateArrived,
                                ageMillis = now - scheduledAtMillis,
                                nowMillis = now,
                                jointNoAnchor = jointNoAnchor,
                                localMentionNow = currentRow?.hasMention,
                                localPositionNow = currentRow?.latestActivitySeq,
                                sentReadSeq = sentRead.seq,
                                pendingReplay = sentRead.pendingReplay,
                                followupReason = followupReason,
                                recheckAttempt = attempt,
                            )
                        emitInPlaceCheckLocked(serverId, followupCheck, allowSelectedFollowup = false)
                        // #raft-architecture:#67 (Tenny c8f9177b, web MAX_BEHIND): behind the read sent here: read again,
                        // up to ActivityRecheckBehindMax re-checks (the last is `behind_exhausted`), within the same caps.
                        if (followupCheck.notJudgedCause == ActivityAuditNotJudgedCause.ReadModelBehind) {
                            if (selectedReadFollowups[scopeId] === entry) selectedReadFollowups.remove(scopeId)
                            scheduleSelectedReadFollowupLocked(serverId, triggerCheck, initialServedUnread, attempt + 1)
                        }
                    }
                } finally {
                    synchronized(realtimeOwnerLock) {
                        if (selectedReadFollowups[scopeId] === entry) {
                            selectedReadFollowups.remove(scopeId)
                        }
                    }
                }
            }
        entry.job = job
        selectedReadFollowups[scopeId] = entry
        job.start()
    }

    private fun resetSyncRowArrivalReadDeferralsLocked() {
        syncRowArrivalReadDeferralGeneration += 1L
        syncRowArrivalReadDeferrals.values.forEach { it.job?.cancel() }
        syncRowArrivalReadDeferrals.clear()
    }

    private fun cancelDeferredSyncRowCheckLocked(scopeId: String) {
        syncRowArrivalReadDeferrals.remove(scopeId)?.job?.cancel()
    }

    private fun resumeAckedSyncRowDeferralsLocked() {
        val current = _state.value
        val activeServerId = current.ownerServerId
        val activeUserId = current.ownerUserId
        val entries = syncRowArrivalReadDeferrals.entries.toList()
        for ((scopeId, entry) in entries) {
            if (syncRowArrivalReadDeferrals[scopeId] !== entry) continue
            if (entry.serverId != activeServerId || entry.ownerUserId != activeUserId) continue
            if (!inPlaceDriftCheck.hasPendingExpectation(scopeId)) {
                syncRowArrivalReadDeferrals.remove(scopeId)
                entry.job?.cancel()
                continue
            }
            if (nowMillis() >= entry.deadlineMillis) {
                settleDeferredSyncRowTimeoutLocked(scopeId, entry)
            } else if (!entry.ackRecheckScheduled && isArrivalReadAckedLocked(scopeId, entry.targetSeq)) {
                triggerDeferredSyncRowAckRecheckLocked(scopeId, entry.targetSeq)
            }
        }
    }

    /**
     * #raft-architecture:#67 (Tenny 2a490857 / 033d9f4b): highest read seq of an active arrival read covering
     * [targetSeq] for [scopeId] — held in `pendingArrivalReads`, mid-flush in `flushingArrivalReads`,
     * in-memory queued/in-flight in [ReadReceiptCoordinator], in the persisted retry outbox, or already acked
     * while the server answer's [servedReadSeq] is still behind that ack. Returns null when no covering
     * arrival read is pending (so a genuine never-enqueued miss is never deferred).
     */
    private fun pendingArrivalReadSeqLocked(
        scopeId: String,
        targetSeq: Long,
        servedReadSeq: String?,
    ): Long? {
        val current = _state.value
        val serverId = current.ownerServerId ?: return null
        val userId = current.ownerUserId ?: return null
        val owner = readReceiptOwnerFactory?.invoke(serverId, userId)
        val channelId = ChannelId(scopeId)
        val (heldPending, flushing) =
            synchronized(arrivalReadLock) {
                pendingArrivalReads[scopeId] to flushingArrivalReads[scopeId]
            }
        val coordinator = readReceiptCoordinator
        val coordSnapshot =
            if (coordinator != null && owner != null) coordinator.channelStateSnapshot(owner, channelId) else null
        val heldSeq =
            heldPending
                ?.takeIf { pending ->
                    (owner == null || pending.owner == owner) &&
                        (if (pending.coordinator === coordinator && coordSnapshot != null) {
                            coordSnapshot.unreadMark == pending.unreadMark
                        } else {
                            pending.coordinator.unreadMark(pending.owner, channelId) == pending.unreadMark
                        })
                }
                ?.seq
        val flushingSeq = flushing?.takeIf { owner == null || it.owner == owner }?.seq
        val unackedMax = listOfNotNull(heldSeq, flushingSeq, coordSnapshot?.queuedSeq, coordSnapshot?.replaySeq).maxOrNull()
        if (unackedMax != null && unackedMax >= targetSeq) return unackedMax
        val ackedSeq = coordSnapshot?.ackedSeq
        if (ackedSeq != null && ackedSeq >= targetSeq &&
            activityReadModelBehind(ackedSeq, servedReadSeq, targetSeq.toString())
        ) {
            return ackedSeq
        }
        return null
    }

    private fun isArrivalReadAckedLocked(scopeId: String, targetSeq: Long): Boolean {
        val acked = acknowledgedReadSeqsLocked()?.get(scopeId)
        if (acked != null && acked >= targetSeq) return true
        val readThrough = acceptedReadThroughLocked(_state.value)(scopeId)
        return readThrough != null && readThrough >= targetSeq
    }

    private fun scheduleDeferredSyncRowCheckLocked(
        serverId: String,
        scopeId: String,
        targetSeq: Long,
        deadlineMillis: Long,
        localRow: InboxItem,
        servedRow: InboxItem,
        rawServedReadSeq: String?,
        jointNoAnchor: Boolean,
    ) {
        val ownerUserId = _state.value.ownerUserId
        val existing = syncRowArrivalReadDeferrals[scopeId]
        if (existing != null && existing.serverId == serverId && existing.ownerUserId == ownerUserId) {
            val advancedTarget = maxOf(existing.targetSeq, targetSeq)
            val targetRaised = advancedTarget > existing.targetSeq
            existing.targetSeq = advancedTarget
            if (targetRaised) existing.ackRecheckAttempts = 0
            existing.localRow = localRow
            existing.servedRow = servedRow
            existing.rawServedReadSeq = rawServedReadSeq
            existing.jointNoAnchor = jointNoAnchor
            if (isArrivalReadAckedLocked(scopeId, advancedTarget)) {
                if (!existing.ackRecheckScheduled) {
                    triggerDeferredSyncRowAckRecheckLocked(scopeId, advancedTarget)
                }
            } else if (targetRaised && existing.ackRecheckScheduled) {
                // Newer live message raised targetSeq past the previously acked seq: cancel the stale
                // ack-recheck and re-arm the original unextended 10s deadline.
                existing.job?.cancel()
                existing.ackRecheckScheduled = false
                armDeferredSyncRowDeadlineLocked(scopeId, existing)
            }
            return
        }
        existing?.job?.cancel()
        val entry =
            SyncRowArrivalReadDeferral(
                serverId = serverId,
                ownerUserId = ownerUserId,
                targetSeq = targetSeq,
                deadlineMillis = deadlineMillis,
                localRow = localRow,
                servedRow = servedRow,
                rawServedReadSeq = rawServedReadSeq,
                jointNoAnchor = jointNoAnchor,
            )
        syncRowArrivalReadDeferrals[scopeId] = entry
        if (isArrivalReadAckedLocked(scopeId, targetSeq)) {
            triggerDeferredSyncRowAckRecheckLocked(scopeId, targetSeq)
        } else {
            armDeferredSyncRowDeadlineLocked(scopeId, entry)
        }
    }

    private fun armDeferredSyncRowDeadlineLocked(
        scopeId: String,
        entry: SyncRowArrivalReadDeferral,
    ) {
        val generation = syncRowArrivalReadDeferralGeneration
        entry.job?.cancel()
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val waitMillis = (entry.deadlineMillis - nowMillis()).coerceAtLeast(0L)
                if (waitMillis > 0L) delay(waitMillis)
                synchronized(realtimeOwnerLock) {
                    if (generation != syncRowArrivalReadDeferralGeneration ||
                        syncRowArrivalReadDeferrals[scopeId] !== entry ||
                        _state.value.ownerServerId != entry.serverId ||
                        _state.value.ownerUserId != entry.ownerUserId
                    ) {
                        return@launch
                    }
                    if (!inPlaceDriftCheck.hasPendingExpectation(scopeId)) {
                        syncRowArrivalReadDeferrals.remove(scopeId)
                        return@launch
                    }
                    // Hard 10s cap: once deadlineMillis is reached, settle immediately as timeout
                    // rather than starting a fresh network read past the 10s boundary.
                    settleDeferredSyncRowTimeoutLocked(scopeId, entry)
                }
            }
        entry.job = job
        job.start()
    }

    private fun triggerDeferredSyncRowAckRecheckLocked(
        scopeId: String,
        ackedSeq: Long,
        delayMillisOverride: Long? = null,
    ) {
        val entry = syncRowArrivalReadDeferrals[scopeId] ?: return
        if (ackedSeq < entry.targetSeq || entry.ackRecheckScheduled) return
        val remainingNow = entry.deadlineMillis - nowMillis()
        if (remainingNow <= 0L) {
            settleDeferredSyncRowTimeoutLocked(scopeId, entry)
            return
        }
        val isRetry = entry.ackRecheckAttempts > 0
        val retryDelay = delayMillisOverride ?: ActivityRowRereadDelayMillis
        if (isRetry && remainingNow <= retryDelay) {
            // Not enough budget left before the 10s hard cap for another retry interval; wait cleanly for deadline.
            armDeferredSyncRowDeadlineLocked(scopeId, entry)
            return
        }
        entry.ackRecheckScheduled = true
        entry.ackRecheckAttempts += 1
        entry.job?.cancel()
        val generation = syncRowArrivalReadDeferralGeneration
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val remainingBeforeDelay = (entry.deadlineMillis - nowMillis()).coerceAtLeast(0L)
                val waitMillis =
                    if (isRetry) {
                        minOf(retryDelay, remainingBeforeDelay)
                    } else if (remainingBeforeDelay <= 1L) {
                        0L
                    } else {
                        minOf(retryDelay, remainingBeforeDelay / 2L)
                    }
                if (waitMillis > 0L) delay(waitMillis)
                val remainingForFetch =
                    synchronized(realtimeOwnerLock) {
                        if (generation != syncRowArrivalReadDeferralGeneration ||
                            syncRowArrivalReadDeferrals[scopeId] !== entry ||
                            _state.value.ownerServerId != entry.serverId ||
                            _state.value.ownerUserId != entry.ownerUserId
                        ) {
                            return@synchronized -1L
                        }
                        if (!inPlaceDriftCheck.hasPendingExpectation(scopeId)) {
                            syncRowArrivalReadDeferrals.remove(scopeId)
                            return@synchronized -1L
                        }
                        val remaining = entry.deadlineMillis - nowMillis()
                        if (remaining <= 0L) {
                            settleDeferredSyncRowTimeoutLocked(scopeId, entry)
                            return@synchronized -1L
                        }
                        if (!appForeground.value) {
                            entry.ackRecheckScheduled = false
                            entry.ackRecheckAttempts = maxOf(0, entry.ackRecheckAttempts - 1)
                            armDeferredSyncRowDeadlineLocked(scopeId, entry)
                            return@synchronized -1L
                        }
                        remaining
                    }
                if (remainingForFetch <= 0L) return@launch
                var timedOutInFetch = false
                val result =
                    try {
                        withTimeoutOrNull(remainingForFetch) {
                            withInboxFetchReason(
                                InboxFetchReason.PositionReread,
                                InboxRefreshTriggerCount(InboxRefreshTrigger.ReadPersisted),
                            ) {
                                inboxRepository.loadRows(ServerId(entry.serverId), listOf(scopeId))
                            }
                        } ?: run {
                            timedOutInFetch = true
                            null
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        DataResult.Error(ScreenError(code = "inbox_rows_exception", retryable = true))
                    }
                synchronized(realtimeOwnerLock) {
                    if (generation != syncRowArrivalReadDeferralGeneration ||
                        syncRowArrivalReadDeferrals[scopeId] !== entry ||
                        _state.value.ownerServerId != entry.serverId ||
                        _state.value.ownerUserId != entry.ownerUserId
                    ) {
                        return@launch
                    }
                    if (!inPlaceDriftCheck.hasPendingExpectation(scopeId)) {
                        syncRowArrivalReadDeferrals.remove(scopeId)
                        return@launch
                    }
                    if (timedOutInFetch || nowMillis() >= entry.deadlineMillis) {
                        settleDeferredSyncRowTimeoutLocked(scopeId, entry)
                        return@launch
                    }
                    val rawServed =
                        (result as? DataResult.Content)
                            ?.takeIf { it.data.staleReason == null }
                            ?.data
                            ?.items
                            ?.firstOrNull { it.isActivityPositionRow() && it.activityRowScopeId() == scopeId }
                    if (rawServed == null) {
                        if (nowMillis() < entry.deadlineMillis) {
                            entry.ackRecheckScheduled = false
                            triggerDeferredSyncRowAckRecheckLocked(scopeId, entry.targetSeq)
                        } else {
                            settleDeferredSyncRowTimeoutLocked(scopeId, entry)
                        }
                        return@launch
                    }
                    val current = _state.value
                    val owner = overlayOwner(current)
                    val taskProjected =
                        listOf(rawServed)
                            .withActivityThreadTaskProjection(entry.serverId, tasksDataStore)
                            .single()
                    val heldServed =
                        listOf(taskProjected)
                            .reconcileLocallyFollowedThreads(InboxFilter.All, owner, fresh = true)
                            .items
                            .reconcileLocallyClearedUnreadItems(InboxFilter.All, owner)
                            .reconcileLocallyDoneItems(owner)
                            .items
                            .singleOrNull()
                    if (heldServed == null) {
                        syncRowArrivalReadDeferrals.remove(scopeId)
                        inPlaceDriftCheck.noteSyncRowDeleted(scopeId)
                        return@launch
                    }
                    val ledgerOf = acceptedReadStateLookupLocked(current)
                    val judged = ledgerAdjudicated(listOf(heldServed), ledgerOf).single()
                    val jointNoAnchor = scopeId in servedJointNoAnchorScopes(listOf(rawServed), ledgerOf)
                    val allItems =
                        if (current.selectedFilter == InboxFilter.All) {
                            current.snapshot?.items
                        } else {
                            current.filterSnapshots[InboxFilter.All]?.items
                        }
                    val currentRow =
                        allItems?.firstOrNull {
                            it.isActivityPositionRow() && it.activityRowScopeId() == scopeId
                        }
                    val sentRead = sentReadSeqSnapshotLocked(scopeId)
                    val localForCheck = currentRow ?: entry.localRow
                    val disagrees =
                        judged.unreadCount != localForCheck.unreadCount || judged.hasMention != localForCheck.hasMention
                    val laggingSeq =
                        localForCheck.latestActivitySeq != null &&
                            judged.latestActivitySeq != null &&
                            compareActivitySeq(judged.latestActivitySeq, localForCheck.latestActivitySeq) < 0
                    val behindOwnRead =
                        disagrees && activityReadModelBehind(sentRead.seq, rawServed.readStateMaxReadSeq, localForCheck.latestActivitySeq)
                    if (behindOwnRead || laggingSeq) {
                        if (nowMillis() < entry.deadlineMillis) {
                            entry.ackRecheckScheduled = false
                            triggerDeferredSyncRowAckRecheckLocked(scopeId, entry.targetSeq)
                        } else {
                            settleDeferredSyncRowTimeoutLocked(scopeId, entry)
                        }
                        return@launch
                    }
                    syncRowArrivalReadDeferrals.remove(scopeId)
                    val outcome =
                        inPlaceDriftCheck.checkSyncRowWithDeferral(
                            scopeId = scopeId,
                            localRow = localForCheck,
                            servedRow = judged,
                            adoptedRow = localForCheck,
                            servedReadSeq = rawServed.readStateMaxReadSeq,
                            readBehind = false,
                            jointNoAnchor = jointNoAnchor,
                            readSeqs =
                                activityReadSeqDetail(
                                    sentRead.seq,
                                    rawServed.readStateMaxReadSeq,
                                    pendingReplay = sentRead.pendingReplay,
                                ),
                            pendingArrivalReadSeq = null,
                            allowDeferral = false,
                        )
                    if (outcome is ActivitySyncRowCheckOutcome.Emit) {
                        emitInPlaceCheckLocked(entry.serverId, outcome.check)
                    }
                }
            }
        entry.job = job
        job.start()
    }

    private fun settleDeferredSyncRowDropLocked(scopeId: String) {
        val entry = syncRowArrivalReadDeferrals.remove(scopeId) ?: return
        entry.job?.cancel()
        val sentRead = sentReadSeqSnapshotLocked(scopeId)
        val outcome =
            inPlaceDriftCheck.checkSyncRowWithDeferral(
                scopeId = scopeId,
                localRow = entry.localRow,
                servedRow = entry.servedRow,
                adoptedRow = entry.localRow,
                servedReadSeq = entry.rawServedReadSeq,
                readBehind = false,
                jointNoAnchor = entry.jointNoAnchor,
                readSeqs =
                    activityReadSeqDetail(
                        sentRead.seq,
                        entry.rawServedReadSeq,
                        pendingReplay = sentRead.pendingReplay,
                    ),
                pendingArrivalReadSeq = null,
                allowDeferral = false,
                deferOutcomeOverride = ActivityArrivalReadDeferDropped,
            )
        if (outcome is ActivitySyncRowCheckOutcome.Emit) {
            emitInPlaceCheckLocked(entry.serverId, outcome.check)
        }
    }

    private fun settleDeferredSyncRowTimeoutLocked(scopeId: String, entry: SyncRowArrivalReadDeferral) {
        if (syncRowArrivalReadDeferrals[scopeId] === entry) {
            syncRowArrivalReadDeferrals.remove(scopeId)
        }
        entry.job?.cancel()
        val sentRead = sentReadSeqSnapshotLocked(scopeId)
        val pendingSeq = pendingArrivalReadSeqLocked(scopeId, entry.targetSeq, entry.rawServedReadSeq)
        val outcome =
            inPlaceDriftCheck.checkSyncRowWithDeferral(
                scopeId = scopeId,
                localRow = entry.localRow,
                servedRow = entry.servedRow,
                adoptedRow = entry.localRow,
                servedReadSeq = entry.rawServedReadSeq,
                readBehind = false,
                jointNoAnchor = entry.jointNoAnchor,
                readSeqs =
                    activityReadSeqDetail(
                        sentRead.seq,
                        entry.rawServedReadSeq,
                        pendingReplay = sentRead.pendingReplay,
                    ),
                pendingArrivalReadSeq = pendingSeq,
                allowDeferral = false,
                deferOutcomeOverride = ActivityArrivalReadDeferTimeout,
            )
        if (outcome is ActivitySyncRowCheckOutcome.Emit) {
            emitInPlaceCheckLocked(entry.serverId, outcome.check)
        }
    }

    /**
     * `inbox.inplace.selected`: whether the checked row's conversation is open on screen now (a page
     * reads its stream on sight, [conversationsReadOnSight]); null without that registry. The row
     * is found by its key in the list shown; a row no longer listed reads its key's own id.
     */
    private fun inPlaceCheckSelectedLocked(rowKey: String): Boolean? {
        val reading = conversationsReadOnSight() ?: return null
        val item = _state.value.snapshot?.items?.firstOrNull { it.key == rowKey }
        val streamId =
            item?.let { it.threadChannelId?.value ?: it.channelId.value }
                ?: rowKey.substringAfter(':', "").takeIf { it.isNotBlank() }
                ?: return false
        return streamId in reading
    }

    /** Web `recordAuditNotJudged` for a waiting entry that is an audit (no-op otherwise). */
    private fun recordAuditNotJudgedLocked(entry: ActivityRowRereadPending, cause: ActivityAuditNotJudgedCause, backend: String? = null) {
        val audit = entry.audit ?: return
        emitInPlaceCheckLocked(
            entry.serverId,
            inPlaceDriftCheck.notJudged(audit, cause, backend, activityAuditFollowupDetail(entry.followup) + entry.cause)
        )
    }

    /**
     * Flag on: a live message for a listed row, by the per-row rule (web `receiveLiveByPosition`).
     * Non-null: taken (applied, a repeat, or its row re-read), no list re-read. Null: not this path's
     * (no row listed, a joint row); the caller goes on as before. [reply] is a `thread:updated` frame's
     * latest reply. The reader's own message is judged here with or without mentions, as web's
     * `receiveLiveByPosition` does: the old patch path never applies "an own send reads through", so
     * an own @-message left the row's earlier unread on the phone while the server read it. The
     * server produces no `mention_action` row from a message (its pending mention actions come with
     * the send's answer; web `inboxInsertedThreadRow.ts`), so there is no row for a list re-read to bring.
     */
    private fun applyLiveByPositionLocked(
        message: Message,
        provenance: MessageSystemProvenance?,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        inPlace: InPlaceUnreadContext,
        trigger: InboxRefreshTrigger,
        arrivalHeld: PendingArrivalRead? = null,
    ): RealtimeRowPatch? {
        if (!rowPositionOnLocked()) return null
        val current = _state.value
        val snapshot = current.snapshot ?: return null
        val streamChannelId = message.channelId ?: message.threadChannelId ?: return null
        val threadIndex = snapshot.threadRowIndex(streamChannelId)
        val index =
            if (threadIndex >= 0) {
                threadIndex
            } else {
                snapshot.items.indexOfFirst { item -> item.isChannelOrDmRow() && item.channelId == message.channelId }
            }
        if (index < 0) return null
        val existing = snapshot.items[index]
        if (!existing.isActivityPositionRow()) return null
        val scopeId = existing.activityRowScopeId() ?: return null
        val own = message.author.kind == MemberKind.Human && message.author.id.value == inPlace.principalId
        val readOnArrival = inPlace.readsOnArrival(streamChannelId.value, message.seq, snapshot)
        val verdict =
            activityRowLiveVerdict(
                row = existing,
                message = message,
                provenance = provenance,
                principalId = inPlace.principalId,
                activityMuted = intent.activityMuted,
                readOnArrival = readOnArrival,
                peopleActivityRows = peopleActivityRowsOn(current.ownerServerId),
            )
        val seq = message.seq?.takeIf { it >= 0L }?.toString()
        // The read seq first: a read accepted before this message (another device's) makes it read (web, #raft-architecture:#67).
        foldLedgerRead(scopeId)
        val before = rowPositions.stateOf(existing)
        val live = reduceActivityRow(before, ActivityRowEvent.Live(seq.orEmpty(), verdict.counts, verdict.mention, verdict.moves))
        if (live.reread) {
            diagnosticsLogger(
                "activity_row_position event=live scopeId=$scopeId seq=${seq ?: "-"} " +
                    "result=reread reason=${live.rereadReason?.name?.lowercase()}"
            )
            requestRowRereadLocked(scopeId, live.rereadReason.rereadTrigger())
            return RealtimeRowPatch.RowReread
        }
        var after = live.row
        var rereadAsked = false
        // The reader's own send reads the conversation on the server, and no read state comes to say so: a row
        // already shown read notes the read too, so an answer from before it does not bring the unread back. Not a
        // message an agent sent for the reader, nor a silent record (`countsUnread: false`): the server takes
        // neither as their read (slock#19541, #raft-architecture:#94).
        val readsAsOwnSend = own && message.delegatedBy == null && message.countsUnread && provenance?.countsUnread != false
        if (seq != null && readsAsOwnSend) {
            val read = reduceActivityRow(after, ActivityRowEvent.Read(seq))
            rereadAsked = read.reread
            if (read.reread) {
                rowPositions.noteRead(scopeId, seq)
                requestRowRereadLocked(scopeId, read.rereadReason.rereadTrigger())
            } else {
                after = read.row
            }
        }
        // #raft-architecture:#81: read on arrival, the page that shows the conversation sends its read, which may
        // leave seconds later (its coalesce window) and land later still. Until then the server still counts the
        // message: an answer computed before the read lands (a list, row re-read or sync row at this position) must
        // not bring it back, as it would not after the read's ack.
        if (seq != null && readOnArrival) rowPositions.noteRead(scopeId, seq)
        if (after == before) return RealtimeRowPatch.Unchanged
        if (seq != null && readOnArrival) {
            val alreadyReadBefore =
                before.readSeq != null &&
                    isCanonicalActivitySeq(before.readSeq) &&
                    compareActivitySeq(seq, before.readSeq) <= 0
            if (!alreadyReadBefore) {
                val withoutArrivalRead =
                    activityRowLiveVerdict(
                        row = existing,
                        message = message,
                        provenance = provenance,
                        principalId = inPlace.principalId,
                        activityMuted = intent.activityMuted,
                        readOnArrival = false,
                        peopleActivityRows = peopleActivityRowsOn(current.ownerServerId),
                    )
                if (withoutArrivalRead.counts == true || withoutArrivalRead.mention) {
                    noteSuppressedArrivalRead(
                        stream = streamChannelId.value,
                        seq = message.seq ?: -1L,
                        counts = withoutArrivalRead.counts == true,
                        mention = withoutArrivalRead.mention,
                        messageId = message.id,
                        targetHeld = arrivalHeld,
                    )
                }
            }
        }
        // #raft-architecture:#66: a live move starts from the unread the row had before it
        // (what the server's totals count for it until they catch up); one already outstanding keeps its own.
        rowPositions.keep(scopeId, after, baseline = if (before.liveMovedSeq == null) before.unreadCount else null)
        val shown = existing.latestActivitySeq
        // Not past a mute, or a mention-only row: the row's shown position is now this message (web).
        val advances =
            seq != null && activityRowDisplayPosition(live.row) == seq &&
                (shown == null || !isCanonicalActivitySeq(shown) || compareActivitySeq(seq, shown) > 0)
        val moved = if (advances) existing.advancedTo(message, seq!!) else existing
        val patched = moved.withActivityRowUnread(after, message.id).withActivityFollowStateProjection()
        diagnosticsLogger(
            "activity_row_position event=live scopeId=$scopeId seq=${seq ?: "-"} result=applied " +
                "advances=$advances unread=${patched.unreadCount} mention=${patched.hasMention}"
        )
        if (advances) {
            advanceReplyThreadContent(existing, patched, realtimeMessageId = message.id.value)
            applyPatchedActivityItem(patched, index, current, snapshot, intent)
        } else {
            replaceActivityItemInPlace(patched, index, current, snapshot, intent)
        }
        inPlaceDriftCheck.notePatched(
            patched,
            trigger,
            ActivityInPlaceRereadPosition,
            existing.inPlaceCauseDetail(message, own, readOnArrival, provenance, verdict),
            readBefore = inPlace.readBefore(existing, message),
            readOnArrival = readOnArrival,
        )
        if (!rereadAsked) {
            auditLiveAppliedLocked(
                scopeId,
                patched,
                readWait = message.seq?.takeIf { readOnArrival && it >= 0L }?.let { auditReadWait(streamChannelId.value, it) },
                cause = auditCauseDetail(readOnArrival, own),
            )
        }
        return RealtimeRowPatch.Patched
    }

    /**
     * Web `auditLiveApplied`: a live message applied in place with no re-read. One in
     * [ActivityPositionAuditEvery] (a counter: 1 in 1 from 1.47.0) reads its row once after the
     * usual delay (`X-Raft-Fetch-Reason: position_audit`, trigger `position_audit`), and the answer
     * judges the row as the patch left it ([patched]): scope=row. Not when a row read is already in
     * flight, nor when a non-audit re-read or audit follow-up already waits, nor when the patched row
     * is no longer the one listed. When a non-followup pending audit is still waiting in
     * [rowRereadPending] (not yet dispatched), a burst on the same conversation advances its audited
     * snapshot and read-wait seq in place instead of causing a spurious `moved` follow-up.
     *
     * #raft-architecture:#67 (Tenny 590bd425): a message read on arrival ([readWait]) is audited as any other,
     * but its row read waits for the page's read of the conversation to be acked ([flushRowRereads]); the
     * page coalesces that read ~2 s, longer than the row read delay, so the answer would otherwise still count
     * the message. [cause]: `;read_on_arrival=0|1;own=0|1`, on every check of the audit.
     */
    private fun auditLiveAppliedLocked(
        scopeId: String,
        patched: InboxItem,
        readWait: ActivityAuditReadWait? = null,
        cause: String = "",
    ) {
        // #raft-architecture:#67 (Stage 2 Rule 1): only sample while Activity is visible in
        // the foreground; hidden/background patches must not consume sampling budget or emit
        // `page_hidden` before a read even schedules.
        if (!appForeground.value || surfaceHiddenLocked()) return
        val listed = _state.value.snapshot?.items?.firstOrNull { it.key == patched.key } ?: return
        if (listed.latestActivitySeq != patched.latestActivitySeq) return
        if (scopeId in rowRereadInFlight) return
        val existingPending = rowRereadPending[scopeId]
        if (existingPending != null) {
            if (existingPending.audit != null && existingPending.followup == null) {
                val mergedWait =
                    when {
                        existingPending.readWait == null -> readWait
                        readWait == null -> existingPending.readWait
                        else ->
                            existingPending.readWait.copy(
                                seq = maxOf(existingPending.readWait.seq, readWait.seq),
                                ackedAtMillis = if (readWait.seq > existingPending.readWait.seq) null else existingPending.readWait.ackedAtMillis,
                            )
                    }
                val droppedSuffix =
                    if (readWait == null) {
                        ArrivalReadDroppedSuffixRegex.find(existingPending.cause)?.value.orEmpty()
                    } else {
                        ""
                    }
                val nextCause =
                    if (droppedSuffix.isNotEmpty() && ";arrival_read_dropped=" !in cause) {
                        cause + droppedSuffix
                    } else {
                        cause
                    }
                rowRereadPending[scopeId] =
                    existingPending.copy(
                        audit = listed,
                        readWait = mergedWait,
                        cause = nextCause,
                    )
            }
            return
        }
        if (++liveAppliedCount % ActivityPositionAuditEvery != 0L) return
        rowRereadPending[scopeId] =
            ActivityRowRereadPending(
                trigger = InboxRefreshTriggerCount(InboxRefreshTrigger.PositionAudit),
                audit = listed,
                serverId = _state.value.ownerServerId,
                readWait = readWait,
                cause = cause,
            )
        diagnosticsLogger(
            "activity_row_position event=audit scopeId=$scopeId applied=$liveAppliedCount read_on_arrival=${if (readWait != null) 1 else 0}"
        )
        scheduleRowRereadFlushLocked()
    }

    private fun auditReadWait(streamChannelId: String, seq: Long): ActivityAuditReadWait =
        ActivityAuditReadWait(channelId = streamChannelId, seq = seq, sinceMillis = nowMillis())

    /** #raft-architecture:#67 (report §5f): an audit's checks say whether its message was read on arrival, and whose it was. */
    private fun auditCauseDetail(readOnArrival: Boolean, own: Boolean): String =
        ";read_on_arrival=${if (readOnArrival) 1 else 0};own=${if (own) 1 else 0}"

    /**
     * #raft-architecture:#67: the reads of the list's reader this process has had acked, by stream channel
     * ([ReadReceiptCoordinator.acknowledgedReadSeqs]); null when no read coordinator or owner is known here
     * (an audit then cannot wait for its read).
     */
    private fun acknowledgedReadSeqsLocked(): Map<String, Long>? {
        val current = _state.value
        val serverId = current.ownerServerId ?: return null
        val userId = current.ownerUserId ?: return null
        val coordinator = readReceiptCoordinator ?: return null
        val owner = readReceiptOwnerFactory?.invoke(serverId, userId) ?: return null
        return coordinator.acknowledgedReadSeqs(owner).mapKeys { (channelId, _) -> channelId.value }
    }

    /**
     * #raft-architecture:#67 (Tenny 8797581b / 033d9f4b): atomic per-channel snapshot of the highest read seq
     * this device has sent for [scopeId]'s stream across acked reads, in-memory queued/in-flight reads, and
     * persisted outbox reads ([ReadReceiptCoordinator.sentReadSeqSnapshot]), plus whether that highest seq sits
     * in the outbox awaiting 5s / 15s / 45s retry backoff replay (`;pending_replay=1`).
     */
    private fun sentReadSeqSnapshotLocked(scopeId: String): ReadReceiptSentSeqSnapshot {
        val current = _state.value
        val serverId = current.ownerServerId ?: return ReadReceiptSentSeqSnapshot(seq = null)
        val userId = current.ownerUserId ?: return ReadReceiptSentSeqSnapshot(seq = null)
        val coordinator = readReceiptCoordinator ?: return ReadReceiptSentSeqSnapshot(seq = null)
        val owner = readReceiptOwnerFactory?.invoke(serverId, userId) ?: return ReadReceiptSentSeqSnapshot(seq = null)
        return coordinator.sentReadSeqSnapshot(owner, ChannelId(scopeId))
    }

    /**
     * #raft-architecture:#67 (Tenny 8797581b): the highest read seq this device has sent for [scopeId]'s stream: the
     * read coordinator's acked seq, queued/in-flight seq, or persisted outbox seq, whichever is higher. A read of the
     * whole conversation has no seq and is not counted. Null: none known.
     */
    private fun sentReadSeqLocked(scopeId: String): Long? = sentReadSeqSnapshotLocked(scopeId).seq

    /**
     * #raft-architecture:#67 (Tenny 590bd425): an audit of a message read on arrival ([ActivityRowRereadPending.readWait])
     * at a row read flush. Null: it keeps waiting. Otherwise the entry to read now:
     * - its read was seen acked at an earlier flush (one row read delay ago, for the view's lag): read, judged as usual;
     * - no read can be seen here (no coordinator), or none acked within [ActivityAuditReadAckWaitMaxMillis]: read, and
     *   a drift is judged by the [ActivityAuditReadAckFollowupDelayMillis] re-check (`readUnacked`).
     * Its read seen acked now (or the accepted read state already covers the message) keeps it one more delay.
     */
    private fun releaseAuditReadWaitLocked(
        scopeId: String,
        entry: ActivityRowRereadPending,
        acked: Map<String, Long>?,
        now: Long,
    ): ActivityRowRereadPending? {
        val wait = entry.readWait ?: return entry
        if (wait.ackedAtMillis != null) {
            diagnosticsLogger("activity_row_position event=audit_read_wait scopeId=$scopeId result=acked waited_ms=${now - wait.sinceMillis}")
            return entry.copy(readWait = null)
        }
        val readThrough = acceptedReadThroughLocked(_state.value)(scopeId)
        val landed = (acked?.get(wait.channelId) ?: -1L) >= wait.seq || (readThrough != null && readThrough >= wait.seq)
        if (landed) {
            rowRereadPending[scopeId] = entry.copy(readWait = wait.copy(ackedAtMillis = now))
            return null
        }
        if (acked != null && now - wait.sinceMillis < ActivityAuditReadAckWaitMaxMillis) return null
        diagnosticsLogger(
            "activity_row_position event=audit_read_wait scopeId=$scopeId " +
                "result=${if (acked == null) "unreachable" else "timeout"} waited_ms=${now - wait.sinceMillis}"
        )
        return entry.copy(readWait = null, readUnacked = true)
    }

    /**
     * Web `causeDetail`: the event, for classifying a drift: `own`, `sender_type`, `message_type`, and on
     * a thread row `following` (1 / 0). `read_on_arrival=1` (#raft-architecture:#67, class B) when the
     * conversation was read as the message arrived: the check's `sel` is worked out when it is emitted, so a
     * conversation closed by then would otherwise read as an unselected row the server counts.
     */
    private fun InboxItem.inPlaceCauseDetail(
        message: Message,
        own: Boolean,
        readOnArrival: Boolean,
        provenance: MessageSystemProvenance? = null,
        verdict: ActivityUnreadVerdict? = null,
    ): String {
        val following = if (kind != InboxItemKind.Thread) "" else ";following=${if (isUnfollowedActivityThread) 0 else 1}"
        val messageType = if (message.messageType == MessageType.System) "system" else "chat"
        val arrival = if (readOnArrival) ";read_on_arrival=1" else ""
        // #raft-architecture:#81: a patch on a list that is not fresh (its last reset read failed or was a
        // remembered page, or it came from the cache) builds on rows that may already be behind.
        val current = _state.value
        val fresh = current.ownerServerId != null && freshListOwner == (current.ownerServerId to current.ownerUserId)
        val failedAt = listReadFailedAtMillis
        val failure =
            if (notFreshReason != "failed" || failedAt == null) {
                ""
            } else {
                ";failed_ago_ms=${nowMillis() - failedAt};failed_class=$listReadFailureClass" +
                    ";retry=$failureRetryResult;retry_attempts=$failureRetryAttempts"
            }
        val listFresh = if (fresh) "" else ";list_fresh=0;not_fresh=$notFreshReason$failure"
        return ";own=${if (own) 1 else 0};sender_type=${message.author.kind.activitySenderType()};message_type=$messageType$following$arrival$listFresh" +
            activityLiveMessageRuleDetail(message, provenance, verdict)
    }

    /** The row at a newer message: its preview, sender and seq, not its unread (web `advancedRow` + `movedFrontiers`). */
    private fun InboxItem.advancedTo(message: Message, seq: String): InboxItem {
        val frontiers = withActivityFrontiersMovedTo(seq)
        return if (kind == InboxItemKind.Thread) {
            frontiers.copy(
                latestActivityMessageId = message.id,
                latestActivityPreview = message.body,
                latestActivityAt = message.timestampLabel,
                latestActivitySenderName = message.shownAuthorName(),
                latestActivitySenderId = message.author.id.value,
                latestActivitySenderKind = message.author.kind,
                latestActivitySenderAvatarWireValue = message.author.avatar?.wireValue,
                latestDelegatedBy = message.delegatedBy,
                latestMessageArtifactIds = extractLatestMessageArtifactIds(message.body),
                replyCount = replyCount + 1,
                latestActivitySeq = seq
            )
        } else {
            frontiers.copy(
                lastMessageId = message.id,
                lastMessagePreview = message.body,
                lastMessageAt = message.timestampLabel,
                lastMessageSenderName = message.shownAuthorName(),
                lastMessageSenderId = message.author.id.value,
                lastMessageSenderKind = message.author.kind,
                lastMessageSenderAvatarWireValue = message.author.avatar?.wireValue,
                latestDelegatedBy = message.delegatedBy,
                latestMessageArtifactIds = extractLatestMessageArtifactIds(message.body),
                latestActivitySeq = seq
            )
        }
    }

    /** A row changed where it is (its unread or @ only): no move to the top. */
    private fun replaceActivityItemInPlace(
        patched: InboxItem,
        index: Int,
        current: SharedActivityState,
        snapshot: InboxSnapshot,
        intent: SharedActivityIntent
    ) {
        val previous = snapshot.items[index]
        val items = snapshot.items.toMutableList().apply { set(index, patched) }
        reduceState(
            intent,
            current.copy(
                snapshot =
                    snapshot.copy(
                        items = items,
                        totalUnreadCount = maxOf(0, snapshot.totalUnreadCount + patched.unreadCount - previous.unreadCount)
                    ),
                errorCode = null
            )
        )
    }

    /**
     * Flag on: `thread:updated` for a listed thread row (web socketBridge threadUpdated:
     * `receiveThreadReply(latestReply)` then `updateThreadActivityMeta`). The frame's latest reply goes
     * through the per-row rule like its `message:new` (whichever comes second is a repeat); then the
     * reply count and time move, with no realtime hold. A frame without its reply cannot be judged:
     * the row is re-read. Null: not this path's.
     */
    private fun applyThreadUpdatedByPositionLocked(
        event: ThreadUpdated,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        inPlace: InPlaceUnreadContext,
        arrivalHeld: PendingArrivalRead? = null,
    ): RealtimeRowPatch? {
        if (!rowPositionOnLocked()) return null
        val current = _state.value
        val snapshot = current.snapshot ?: return null
        val index = snapshot.threadRowIndex(event.threadChannelId)
        if (index < 0) {
            val unlistedReply = event.latestReply?.toActivityLiveMessage(event)
            if (
                unlistedReply != null &&
                    quietLineLeavesRow(
                        unlistedReply,
                        provenance = null,
                        viewerId = inPlace.principalId,
                        rowKind = ActivityUnreadRowKind.Thread,
                        fullRule = peopleActivityRowsOn(current.ownerServerId),
                    )
            ) {
                return RealtimeRowPatch.Unchanged
            }
            return handleUnlistedThreadUpdatedLocked(event, intent, inPlace, arrivalHeld = arrivalHeld)
        }
        val existing = snapshot.items[index]
        if (!existing.isActivityPositionRow()) return null
        val scopeId = existing.activityRowScopeId() ?: return null
        // Web isThreadReplyGap: a reply count more than one past the listed row's means replies this
        // client never saw.
        val replyGap = event.replyCount - existing.replyCount > 1
        val reply = event.latestReply?.toActivityLiveMessage(event)
        val replyPatch =
            if (reply == null) {
                requestRowRereadLocked(scopeId, InboxRefreshTrigger.RowUnjudged)
                RealtimeRowPatch.RowReread
            } else {
                // A reply frame carries no system provenance: a system reply cannot be judged.
                applyLiveByPositionLocked(
                    reply,
                    provenance = null,
                    intent,
                    inPlace,
                    InboxRefreshTrigger.ThreadReply,
                    arrivalHeld = arrivalHeld,
                )
                    ?: return null
            }
        val metaPatched = applyThreadUpdatedPatch(event, intent, rememberHighWater = false)
        // Web rereadThreadRowOnGap: that row is re-read (`row_reply_gap`), not the list.
        if (replyGap) {
            diagnosticsLogger("activity_row_position event=reply_gap scopeId=$scopeId replyCount=${event.replyCount}/${existing.replyCount}")
            requestRowRereadLocked(scopeId, InboxRefreshTrigger.RowReplyGap)
            return RealtimeRowPatch.RowReread
        }
        return if (replyPatch == RealtimeRowPatch.Unchanged && metaPatched) RealtimeRowPatch.Patched else replyPatch
    }

    /**
     * Web `receiveUnlistedThreadReply` + `skipUnfollowedThreadReread` (#proj-mobile:#163):
     * 1. If the thread is followed and local metadata is sufficient, insert the row in place.
     * 2. If the thread is unfollowed and cannot list for this viewer, skip the re-read cleanly.
     * 3. Otherwise return [RealtimeRowPatch.Absent] so sync pull (or fallback list read) handles it.
     */
    private enum class UnlistedThreadInsertOutcome { Inserted, FetchRow, NotInserted }

    private fun handleUnlistedThreadUpdatedLocked(
        event: ThreadUpdated,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        inPlace: InPlaceUnreadContext,
        arrivalHeld: PendingArrivalRead? = null,
    ): RealtimeRowPatch {
        val current = _state.value
        val snapshot = current.snapshot ?: return RealtimeRowPatch.Absent
        when (tryInsertUnlistedThreadLocked(event, intent, inPlace, current, snapshot, arrivalHeld = arrivalHeld)) {
            UnlistedThreadInsertOutcome.Inserted -> return RealtimeRowPatch.Patched
            UnlistedThreadInsertOutcome.FetchRow -> return RealtimeRowPatch.RowReread
            UnlistedThreadInsertOutcome.NotInserted -> Unit
        }
        if (shouldSkipUnfollowedThreadRereadLocked(event, current, snapshot)) {
            return RealtimeRowPatch.Unchanged
        }
        return RealtimeRowPatch.Absent
    }

    private fun tryInsertUnlistedThreadLocked(
        event: ThreadUpdated,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        inPlace: InPlaceUnreadContext,
        current: SharedActivityState,
        snapshot: InboxSnapshot,
        arrivalHeld: PendingArrivalRead? = null,
    ): UnlistedThreadInsertOutcome {
        val serverId = current.ownerServerId ?: return UnlistedThreadInsertOutcome.NotInserted
        if (!rowPositionOnLocked()) return UnlistedThreadInsertOutcome.NotInserted
        if (freshListOwner != (serverId to current.ownerUserId)) return UnlistedThreadInsertOutcome.NotInserted
        if (loadJob?.isActive == true || realtimeBackgroundReconcileJob?.isActive == true) return UnlistedThreadInsertOutcome.NotInserted
        val key = "thread:${event.threadChannelId.value}"
        val reply = event.latestReply?.toActivityLiveMessage(event)
        if (hasLocalRowHoldLocked(current, key) && !replyPassesReadHoldLocked(current, key, reply)) return UnlistedThreadInsertOutcome.NotInserted
        val context = resolveUnlistedThreadContextLocked(serverId, event)
        if (context.follow != ActivityKnownThreadFollow.Followed) return UnlistedThreadInsertOutcome.NotInserted
        val readOnArrival = inPlace.readsOnArrival(event.threadChannelId.value, reply?.seq, snapshot)
        val peopleActivityRows = peopleActivityRowsOn(serverId)
        val built =
            buildInsertedThreadRow(
                event = event,
                reply = reply,
                viewerId = inPlace.principalId,
                readOnArrival = readOnArrival,
                followed = context.followed,
                parentChannel = context.parentChannel,
                peopleActivityRows = peopleActivityRows,
            )
        if (built !is ActivityThreadInsertResult.Inserted) {
            // #raft-architecture:#67 (Tenny 033d9f4b): when the cached unread baseline is untrustworthy
            // (e.g. cleared by Done or stale across read-state changes), do not guess 0+1=1; fetch the
            // authoritative row from the server via sync_inbox_rows (Absent) or single-row ?ids= (RowReread).
            if (built is ActivityThreadInsertResult.Refused &&
                built.reason == "unread_baseline_untrusted" &&
                !syncInboxRowsOnLocked()
            ) {
                requestRowInsertLocked(event.threadChannelId.value, InboxRefreshTrigger.ThreadReply)
                diagnosticsLogger(
                    "activity_live_row_insert_refused scopeId=${event.threadChannelId.value} reason=${built.reason} fallback=row_insert"
                )
                return UnlistedThreadInsertOutcome.FetchRow
            }
            return UnlistedThreadInsertOutcome.NotInserted
        }
        val index = insertedActivityRowIndex(snapshot.items, built.row, snapshot.hasMore) ?: return UnlistedThreadInsertOutcome.NotInserted
        val scopeId = event.threadChannelId.value
        val baseline =
            if (snapshot.hasMore && context.followed != null && context.followed.unreadCount > 0) {
                context.followed.unreadCount
            } else {
                0
            }
        // #raft-architecture:#66: a live move — a first-window answer that leaves it out is silent on it
        // until an answer delivers this position (mergeAnswerByPositionLocked).
        rowPositions.keep(scopeId, built.state.copy(liveMovedSeq = built.row.latestActivitySeq), baseline = baseline)
        if (readOnArrival && reply?.seq != null) {
            rowPositions.noteRead(scopeId, reply.seq.toString())
            if (!inPlace.readBefore(built.row, reply)) {
                val withoutArrival =
                    activityLiveUnread(
                        message = reply.toActivityUnreadMessage(provenance = null),
                        viewer = ActivityUnreadViewer(type = "user", id = inPlace.principalId),
                        scope =
                            ActivityUnreadScope(
                                rowKind = ActivityUnreadRowKind.Thread,
                                threadFollowed = true,
                                activityMuted = false,
                                readOnArrival = false,
                            ),
                        rules = ActivityUnreadRules(peopleActivityRows = peopleActivityRows),
                    )
                if (withoutArrival.counts == true || withoutArrival.mention) {
                    noteSuppressedArrivalRead(
                        stream = scopeId,
                        seq = reply.seq,
                        counts = withoutArrival.counts == true,
                        mention = withoutArrival.mention,
                        messageId = reply.id,
                        targetHeld = arrivalHeld,
                    )
                }
            }
        }
        val unreadDelta = built.row.unreadCount - baseline
        val items = snapshot.items.toMutableList().apply { add(index, built.row) }
        reduceState(
            intent,
            current.copy(
                snapshot =
                    snapshot.copy(
                        items = items,
                        totalCount = snapshot.totalCount + 1,
                        totalUnreadCount = maxOf(0, snapshot.totalUnreadCount + unreadDelta),
                    ),
                errorCode = null,
            ),
        )
        rememberFollowedThreadLocked(built.row, unreadBaselineConfirmed = false)
        val own = reply != null && reply.author.kind == MemberKind.Human && reply.author.id.value == inPlace.principalId
        inPlaceDriftCheck.noteInserted(
            row = built.row,
            trigger = InboxRefreshTrigger.ThreadReply,
            cause = if (reply != null) built.row.inPlaceCauseDetail(reply, own, readOnArrival) else "",
            readOnArrival = readOnArrival,
        )
        auditLiveAppliedLocked(
            scopeId,
            built.row,
            readWait = reply?.seq?.takeIf { readOnArrival && it >= 0L }?.let { auditReadWait(scopeId, it) },
            cause = auditCauseDetail(readOnArrival, own),
        )
        diagnosticsLogger(
            "activity_live_row_inserted scopeId=$scopeId index=$index unread=${built.row.unreadCount} mention=${built.row.hasMention}"
        )
        return UnlistedThreadInsertOutcome.Inserted
    }

    private fun shouldSkipUnfollowedThreadRereadLocked(
        event: ThreadUpdated,
        current: SharedActivityState,
        snapshot: InboxSnapshot,
    ): Boolean {
        val serverId = current.ownerServerId ?: return false
        if (!rowPositionFlagEnabledLocked()) return false
        if (current.selectedFilter == InboxFilter.All && freshListOwner != (serverId to current.ownerUserId)) return false
        if (loadJob?.isActive == true) return false
        val key = "thread:${event.threadChannelId.value}"
        if (hasLocalRowHoldLocked(current, key)) return false
        val reply = event.latestReply?.toActivityLiveMessage(event) ?: return false
        if (reply.channelId != event.threadChannelId) return false
        val context = resolveUnlistedThreadContextLocked(serverId, event)
        val cause =
            threadReplyMayListUnfollowed(
                viewerId = current.ownerUserId,
                reply = reply,
                follow = context.follow,
                parentChannelType = event.parentChannelType,
                replyChannelType = event.latestReplyChannelType,
                parentMessage = context.parentMessage,
                filter = current.selectedFilter,
                listComplete = !snapshot.hasMore,
            )
        if (cause != null) return false
        inPlaceDriftCheck.noteAbsentRereadSkipped(
            scopeId = event.threadChannelId.value,
            trigger = InboxRefreshTrigger.ThreadReply,
            seq = reply.seq?.takeIf { it >= 0L }?.toString(),
        )
        diagnosticsLogger(
            "activity_unfollowed_reread_skipped scopeId=${event.threadChannelId.value} " +
                "follow=${context.follow.wireValue} filter=${current.selectedFilter.wireValue} complete=${!snapshot.hasMore}"
        )
        return true
    }

    /**
     * #raft-architecture:#67 (class A): a reply newer than a read hold's reach is activity after the read (web releases
     * the hold on it, `releaseActivityReadHoldForMessage`): only a read hold, no Done hold, and for non-joint rows the
     * reply's seq above what the read covered (for joint rows, by message id + server createdAt, never seq).
     */
    private fun replyPassesReadHoldLocked(current: SharedActivityState, key: String, reply: Message?): Boolean {
        val owner = overlayOwner(current) ?: return false
        if (doneOverlay.hasEntries(owner) && doneOverlay.contains(owner, key)) return false
        return readOverlay.replyPassesReadHold(owner, key, reply)
    }

    private fun hasLocalRowHoldLocked(current: SharedActivityState, key: String): Boolean {
        val owner = overlayOwner(current) ?: return false
        return (doneOverlay.hasEntries(owner) && doneOverlay.contains(owner, key)) ||
            (readOverlay.hasEntries(owner) && readOverlay.contains(owner, key))
    }

    private fun resolveUnlistedThreadContextLocked(serverId: String, event: ThreadUpdated): ActivityUnlistedThreadContext {
        val external =
            knownThreadContext(
                serverId,
                event.threadChannelId.value,
                event.parentMessageId.value,
                event.parentChannelId?.value,
            )
        val cachedFollowed = knownFollowedThreads[event.threadChannelId.value]
        val localOverride =
            threadFollowOverlay.overrideForThread(
                owner = _state.value.takeIf { it.ownerServerId == serverId }?.let(::overlayOwner),
                threadChannelId = event.threadChannelId.value,
                parentMessageId = event.parentMessageId.value,
            )
        val follow =
            when {
                localOverride == true -> ActivityKnownThreadFollow.Followed
                localOverride == false -> ActivityKnownThreadFollow.UnfollowedHere
                external.follow != ActivityKnownThreadFollow.Unknown -> external.follow
                cachedFollowed != null -> ActivityKnownThreadFollow.Followed
                else -> ActivityKnownThreadFollow.Unknown
            }
        val followed = external.followed ?: cachedFollowed
        val parentMessage =
            external.parentMessage
                ?: followed?.let { known ->
                    val senderId = known.parentMessageSenderId?.takeIf { it.isNotBlank() } ?: return@let null
                    val senderKind = known.parentMessageSenderKind ?: return@let null
                    ActivityKnownParentMessage(senderId = senderId, senderKind = senderKind)
                }
        return external.copy(follow = follow, followed = followed, parentMessage = parentMessage)
    }

    private fun rememberFollowedThreadLocked(
        item: InboxItem,
        unreadCleared: Boolean = false,
        unreadBaselineConfirmed: Boolean = !unreadCleared,
    ) {
        val owner = overlayOwner()
        val threadId = item.threadChannelId?.value
        if (owner != null &&
            threadFollowOverlay.overrideForThread(owner, threadId, item.parentMessageId?.value) == false
        ) {
            threadId?.let(knownFollowedThreads::remove)
            return
        }
        val current = _state.value
        val heldByDone =
            owner != null &&
                ((doneOverlay.hasEntries(owner) && doneOverlay.contains(owner, item.key)) ||
                    (doneFrontierHold.hasEntries(owner) && doneFrontierHold.contains(owner, item.key)))
        val confirmed =
            unreadBaselineConfirmed &&
                !unreadCleared &&
                !heldByDone &&
                (threadId == null || !hasLocalReadOverlayForChannelLocked(current, threadId))
        val known = item.toActivityKnownFollowedThread(unreadCleared = unreadCleared, unreadBaselineConfirmed = confirmed) ?: return
        knownFollowedThreads.remove(known.threadChannelId)
        knownFollowedThreads[known.threadChannelId] = known
        while (knownFollowedThreads.size > ActivityInPlaceExpectationsCap) {
            knownFollowedThreads.remove(knownFollowedThreads.keys.first())
        }
    }

    private fun invalidateKnownFollowedThreadUnreadBaselineLocked(scopeId: String?) {
        val cleanId = scopeId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val existing = knownFollowedThreads[cleanId] ?: return
        if (existing.unreadBaselineConfirmed) {
            knownFollowedThreads[cleanId] = existing.copy(unreadBaselineConfirmed = false)
        }
    }

    private fun invalidateAllKnownFollowedThreadUnreadBaselinesLocked() {
        if (knownFollowedThreads.isEmpty()) return
        for (entry in knownFollowedThreads.entries) {
            if (entry.value.unreadBaselineConfirmed) {
                entry.setValue(entry.value.copy(unreadBaselineConfirmed = false))
            }
        }
    }

    private fun forgetKnownFollowedThreadLocked(item: InboxItem) {
        item.threadChannelId?.value?.takeIf { it.isNotBlank() }?.let(knownFollowedThreads::remove)
    }

    /**
     * Re-read this one row (`?ids=`), never the list: batched with the rows waiting, never twice in
     * flight (web `requestRowReread`). Each waits [rowRereadDelayMillis] first, so a row the view is a
     * moment behind on comes back with the message, and the two deliveries of one reply ask once. A
     * re-read supersedes an audit waiting for the row (the row is no longer as the patch left it).
     */
    private fun requestRowRereadLocked(scopeId: String, trigger: InboxRefreshTrigger) {
        val pending = rowRereadPending[scopeId]
        rowRereadPending[scopeId] =
            if (pending?.audit != null) {
                recordAuditNotJudgedLocked(pending.copy(followup = null), ActivityAuditNotJudgedCause.SupersededByReread)
                ActivityRowRereadPending(InboxRefreshTriggerCount(trigger), serverId = _state.value.ownerServerId)
            } else {
                ActivityRowRereadPending(
                    trigger = pending?.trigger.foldWith(trigger),
                    serverId = _state.value.ownerServerId,
                    insertRetries = pending?.insertRetries,
                    leftOutRetries = pending?.leftOutRetries,
                    jointRemoteRead = pending?.jointRemoteRead,
                )
            }
        scheduleRowRereadFlushLocked()
    }

    /**
     * #raft-architecture:#81 (case 4): re-read the Joint row [scopeId] a read made elsewhere named (`?ids=`, trigger
     * `remote_read_offpage`), batched with the rows waiting; a repeat before the read goes out is the same read.
     */
    private fun requestJointRemoteReadRereadLocked(
        scopeId: String,
        ask: ActivityJointRemoteReadAsk,
        trigger: InboxRefreshTrigger = InboxRefreshTrigger.RemoteReadOffpage,
    ) {
        val pending = rowRereadPending[scopeId]
        if (pending?.audit != null) recordAuditNotJudgedLocked(pending.copy(followup = null), ActivityAuditNotJudgedCause.SupersededByReread)
        rowRereadPending[scopeId] =
            ActivityRowRereadPending(
                trigger = (if (pending?.audit != null) null else pending?.trigger).foldWith(trigger),
                serverId = _state.value.ownerServerId,
                insertRetries = pending?.insertRetries.takeIf { pending?.audit == null },
                leftOutRetries = pending?.leftOutRetries.takeIf { pending?.audit == null },
                jointRemoteRead = ask,
            )
        scheduleRowRereadFlushLocked()
    }

    /**
     * #proj-mobile:#740 (web `rereadJointBehindLedger`): [row], a Joint row as an answer left it, is still unread and
     * that answer is behind a read made elsewhere: read it again (trigger `catch_up_retry`), up to
     * [ActivityJointBehindRereadsMax] times per read-state version. A read already waiting or out judges the row itself.
     */
    private fun rereadJointBehindReadLocked(row: InboxItem): Boolean {
        val scopeId = row.activityRowScopeId() ?: return false
        if (rowRereadPending[scopeId]?.jointRemoteRead != null || scopeId in rowRereadInFlight) return false
        val ask = jointRemoteReads.askAgain(row) ?: return false
        requestJointRemoteReadRereadLocked(scopeId, ask, InboxRefreshTrigger.CatchUpRetry)
        return true
    }

    /**
     * #raft-architecture:#81: sync `inbox_row` changes a list that is not fresh could not take. Each listed
     * row of the position rule they name is re-read once (`?ids=`, batched, trigger `other`), marked
     * [ActivityRowRereadPending.notFreshSync] so a hidden list reads it too (in the foreground). Bounded
     * (Tenny): only when they fit one read ([ActivityRowRereadIdsMax]); more (a long time away) are left to
     * the one list read on the show, as before, so a hidden list never sends a train of row reads.
     */
    private fun requestNotFreshSyncRowRereadsLocked(snapshot: InboxSnapshot, changes: List<RaftSyncInboxRowChange>) {
        val listed = snapshot.items.filter { it.isActivityPositionRow() }.mapNotNullTo(mutableSetOf()) { it.activityRowScopeId() }
        val named = changes.map { it.id }.filter { it in listed }.distinct()
        if (named.isEmpty()) return
        if (named.size > ActivityRowRereadIdsMax) {
            diagnosticsLogger("activity_sync_rows event=not_fresh_reread_skipped rows=${named.size} max=$ActivityRowRereadIdsMax")
            return
        }
        for (scopeId in named) {
            requestRowRereadLocked(scopeId, InboxRefreshTrigger.Other)
            rowRereadPending[scopeId]?.let { entry -> rowRereadPending[scopeId] = entry.copy(notFreshSync = true) }
        }
        diagnosticsLogger("activity_sync_rows event=not_fresh_reread rows=${named.size}")
    }

    /** #raft-architecture:#66 (web `requestLeftOutReread`): re-ask a live-moved row [omitted] row reads left out. */
    private fun requestLeftOutRereadLocked(scopeId: String, trigger: InboxRefreshTrigger, omitted: Int) {
        val priorOmitted = rowRereadPending[scopeId]?.leftOutRetries
        requestRowRereadLocked(scopeId, trigger)
        rowRereadPending[scopeId]?.let { entry ->
            rowRereadPending[scopeId] = entry.copy(leftOutRetries = maxOf(omitted, priorOmitted ?: 0))
        }
    }

    /**
     * #triage:#618 / #632 (web `requestRowInsert`): re-read this one row (`?ids=`) and, when the
     * answer has it and the loaded list does not, insert it at its place instead of reloading the
     * whole list. Runs even when `inbox_row_position_v1` is off (for `row_undone`).
     */
    private fun requestRowInsertLocked(scopeId: String, trigger: InboxRefreshTrigger, retries: Int = 0) {
        val priorRetries = rowRereadPending[scopeId]?.insertRetries
        requestRowRereadLocked(scopeId, trigger)
        rowRereadPending[scopeId]?.let { entry ->
            // Asks merged into one read: the one that may still ask again wins (a no-retry ask must not end it; slock #19779).
            rowRereadPending[scopeId] = entry.copy(insertRetries = minOf(retries, priorRetries ?: retries))
        }
    }

    private fun scheduleRowRereadFlushLocked() {
        if (rowRereadFlushJob != null) return
        val generation = rowRereadGeneration
        rowRereadFlushJob =
            scope.launch {
                delay(rowRereadDelayMillis)
                flushRowRereads(generation)
            }
    }

    private class ActivityRowReadRequest(
        val serverId: String,
        val ready: List<Pair<String, ActivityRowRereadPending>>,
        val trigger: InboxRefreshTriggerCount,
        val audit: Boolean,
        val revisions: Map<String, Long>,
        /** [PerReceiverStateVersionStore.readStateAcceptMark] when the read started. */
        val readMark: Long
    ) {
        val ids: List<String> get() = ready.map { it.first }
    }

    private suspend fun flushRowRereads(generation: Long) {
        val jobs = mutableListOf<Job>()
        var request: ActivityRowReadRequest? = null
        synchronized(realtimeOwnerLock) {
            if (generation != rowRereadGeneration) return
            rowRereadFlushJob = null
            val rowPositionOn = rowPositionOnLocked()
            // #raft-architecture:#67: audits of messages read on arrival whose read has not been acked yet wait.
            val holding = mutableSetOf<String>()
            val waitingAudits = rowRereadPending.entries.filter { (scopeId, entry) -> entry.readWait != null && scopeId !in rowRereadInFlight }
            if (waitingAudits.isNotEmpty()) {
                val acked = acknowledgedReadSeqsLocked()
                val now = nowMillis()
                waitingAudits.map { it.key to it.value }.forEach { (scopeId, entry) ->
                    val released = releaseAuditReadWaitLocked(scopeId, entry, acked, now)
                    if (released == null) holding += scopeId else rowRereadPending[scopeId] = released
                }
            }
            val waiting =
                rowRereadPending.entries.filter { (scopeId, entry) ->
                    scopeId !in rowRereadInFlight && scopeId !in holding &&
                        (rowPositionOn || entry.insertRetries != null || entry.jointRemoteRead != null)
                }
            // Audits and re-reads go in reads of their own, so each read's reason says which (web).
            val audit = waiting.firstOrNull()?.value?.audit != null
            val ready =
                waiting
                    .filter { (it.value.audit != null) == audit }
                    // #raft-architecture:#81: a sync page's not-fresh asks (at most one read's worth) go in one read.
                    .sortedByDescending { it.value.notFreshSync }
                    .take(ActivityRowRereadIdsMax)
                    .map { it.key to it.value }
            if (ready.isEmpty()) {
                if (holding.isNotEmpty()) scheduleRowRereadFlushLocked()
                return
            }
            ready.forEach { (scopeId, _) -> rowRereadPending.remove(scopeId) }
            val trigger = ready.map { it.second.trigger }.reduce { folded, next -> folded.foldWith(next)!! }
            val serverId = _state.value.ownerServerId
            if (serverId == null) {
                if (rowRereadPending.keys.any { it !in rowRereadInFlight }) scheduleRowRereadFlushLocked()
                return
            }
            // Nobody can see the list (the background, or a hidden list that does not own the badge):
            // the list read it owes on the return or the show stands for these rows; an audit is not
            // judged (web: a hidden page reads nothing).
            val hidden = surfaceHiddenLocked()
            val gated = !appForeground.value || (hidden && (audit || !listOwnsBadgeLocked()))
            // #raft-architecture:#81: rows a sync page changed while the list was not fresh are read even
            // hidden (in the foreground): nothing else brings their changes before the show.
            val (readNow, deferred) =
                when {
                    !gated -> ready to emptyList()
                    appForeground.value && !audit -> ready.partition { (_, entry) -> entry.notFreshSync }
                    else -> emptyList<Pair<String, ActivityRowRereadPending>>() to ready
                }
            if (deferred.isNotEmpty()) {
                if (audit) {
                    deferred.forEach { (_, entry) -> recordAuditNotJudgedLocked(entry, ActivityAuditNotJudgedCause.PageHidden) }
                } else {
                    val deferredTrigger = deferred.map { it.second.trigger }.reduce { folded, next -> folded.foldWith(next)!! }
                    jobs += scheduleRealtimeBackgroundReconcileLocked(deferredTrigger.trigger)
                }
            }
            if (readNow.isEmpty()) {
                if (rowRereadPending.isNotEmpty()) scheduleRowRereadFlushLocked()
            } else {
                if (rowRereadPending.entries.any { (id, entry) -> id !in rowRereadInFlight && (rowPositionOn || entry.insertRetries != null || entry.jointRemoteRead != null) }) {
                    scheduleRowRereadFlushLocked()
                }
                val ids = readNow.map { it.first }
                rowRereadInFlight += ids
                request =
                    ActivityRowReadRequest(
                        serverId = serverId,
                        ready = readNow,
                        trigger = if (readNow.size == ready.size) trigger else readNow.map { it.second.trigger }.reduce { folded, next -> folded.foldWith(next)!! },
                        audit = audit,
                        revisions = ids.associateWith { rowReadRevisions[it] ?: 0L },
                        readMark = perReceiverStateVersionStore.readStateAcceptMark()
                    )
            }
        }
        jobs.forEach(Job::start)
        val read = request ?: return
        diagnosticsLogger(
            "activity_row_reread phase=start ids=${read.ids.size} trigger=${read.trigger.trigger.wireValue} " +
                "asks=${read.trigger.coalesced} audit=${read.audit}"
        )
        val result =
            try {
                withInboxFetchReason(
                    if (read.audit) InboxFetchReason.PositionAudit else InboxFetchReason.PositionReread,
                    read.trigger
                ) {
                    inboxRepository.loadRows(ServerId(read.serverId), read.ids)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // A thrown read is a failed one: the audits in it are not judged, a re-read falls back.
                diagnosticsLogger("activity_row_reread phase=finish result=exception type=${failure::class.simpleName}")
                DataResult.Error(ScreenError(code = "inbox_rows_exception", retryable = true))
            } finally {
                synchronized(realtimeOwnerLock) {
                    if (generation == rowRereadGeneration) rowRereadInFlight -= read.ids.toSet()
                }
            }
        synchronized(realtimeOwnerLock) {
            val backend = (result as? DataResult.Content)?.data?.inboxBackend
            if (generation != rowRereadGeneration || _state.value.ownerServerId != read.serverId) {
                read.ready.forEach { (_, entry) -> recordAuditNotJudgedLocked(entry, ActivityAuditNotJudgedCause.ServerSwitched, backend) }
                return
            }
            diagnosticsLogger(
                "activity_row_reread phase=finish ids=${read.ids.size} result=${result.activityDiagnosticsResult()} " +
                    "backend=${backend ?: "-"}"
            )
            // A read of a row changed under it: that row's answer may predate it; ask again (an audit is
            // not judged). The other rows' answers stand.
            val changed = read.ids.filterTo(mutableSetOf()) { (rowReadRevisions[it] ?: 0L) != read.revisions[it] }
            val asked = read.ready.filter { (scopeId, _) -> scopeId !in changed }
            read.ready.filter { (scopeId, _) -> scopeId in changed }.forEach { (scopeId, entry) ->
                if (entry.audit != null) {
                    recordAuditNotJudgedLocked(entry, ActivityAuditNotJudgedCause.ReadChanged, backend)
                } else if (entry.insertRetries != null) {
                    requestRowInsertLocked(scopeId, entry.trigger.trigger, entry.insertRetries)
                } else if (entry.leftOutRetries != null) {
                    requestLeftOutRereadLocked(scopeId, entry.trigger.trigger, entry.leftOutRetries)
                } else {
                    requestRowRereadLocked(scopeId, entry.trigger.trigger)
                }
            }
            val rowPositionOn = rowPositionOnLocked()
            val applicable = asked.filter { (_, entry) -> rowPositionOn || entry.insertRetries != null || entry.jointRemoteRead != null }
            when {
                applicable.isEmpty() -> Unit
                result is DataResult.Content -> {
                    val ownerUserId = _state.value.ownerUserId
                    val normalizedItems = result.data.items.map(InboxItem::applyReadAllCoveredMark)
                    if (ownerUserId != null && normalizedItems.isNotEmpty() && result.data.staleReason == null) {
                        onIngestActivityPreviews?.invoke(read.serverId, ownerUserId, normalizedItems)
                    }
                    withAnsweredRowsForFlips(normalizedItems, backend) {
                        applyRowAnswerLocked(applicable, normalizedItems, backend, read.readMark.takeIf { result.data.staleReason == null })
                    }?.let(jobs::add)
                }
                result is DataResult.Empty -> applyRowAnswerLocked(applicable, emptyList(), backend, null)?.let(jobs::add)
                // A failed row read falls back to the list read (an audit is not judged).
                read.audit -> applicable.forEach { (_, entry) -> recordAuditNotJudgedLocked(entry, ActivityAuditNotJudgedCause.RequestFailed) }
                else -> jobs += scheduleRealtimeBackgroundReconcileLocked(read.trigger.trigger)
            }
            if (rowRereadPending.entries.any { (id, entry) -> id !in rowRereadInFlight && (rowPositionOnLocked() || entry.insertRetries != null || entry.jointRemoteRead != null) }) {
                scheduleRowRereadFlushLocked()
            }
        }
        jobs.forEach(Job::start)
    }

    /**
     * Web `auditRowMoved`: an audited row moved before its answer only if what the audit judges changed
     * (its position, unread count or @). A refresh that rebuilds the row with the same values is not a move.
     */
    private fun InboxItem.auditMovedFrom(audited: InboxItem): Boolean =
        audited.latestActivitySeq != latestActivitySeq || audited.unreadCount != unreadCount || audited.hasMention != hasMention

    /**
     * A row re-read's answer (web `applyRowAnswer` + `insertAnsweredRows`):
     * - Each asked row still listed merges by the per-row rule when `inbox_row_position_v1` is on.
     * - An asked-for listed row left out of the answer triggers a list re-read (`row_missing`).
     * - An insert ask (`requestRowInsertLocked`, e.g. `row_undone`) answered for a row not listed
     *   here inserts it at its time-sorted place (even when `inbox_row_position_v1` is off); if left
     *   out by a lagging view, it retries up to [ActivityRowInsertMaxRetries] times before stopping;
     *   if refused (`row_joint`, `below_window`, `list_not_settled`), falls back to a list read.
     */
    private fun applyRowAnswerLocked(
        asked: List<Pair<String, ActivityRowRereadPending>>,
        answered: List<InboxItem>,
        backend: String?,
        /** [PerReceiverStateVersionStore.readStateAcceptMark] when the read started; null: a stale answer, it judges no read state. */
        readMark: Long?
    ): Job? {
        val current = _state.value
        val snapshot = current.snapshot ?: return null
        val serverId = current.ownerServerId ?: return null
        val rowPositionOn = rowPositionOnLocked()
        val askedByScope = asked.toMap()
        if (readMark != null) forgetAbsentReadStatesLocked(current, answered.filter { it.activityRowScopeId() in askedByScope }, readMark)
        val owner = overlayOwner(current)
        val rawTaskProjectedByKey =
            answered
                .filter { item ->
                    item.kind != InboxItemKind.Object &&
                        item.kind != InboxItemKind.MentionAction &&
                        item.activityRowScopeId() in askedByScope
                }
                .withActivityThreadTaskProjection(serverId, tasksDataStore)
                .associateBy(InboxItem::key)
        val heldConversations =
            rawTaskProjectedByKey.values.toList()
                .reconcileLocallyFollowedThreads(current.selectedFilter, owner, fresh = true)
                .items
                .reconcileLocallyClearedUnreadItems(current.selectedFilter, owner)
                .reconcileLocallyDoneItems(owner)
                .items
        val returned = answered.mapNotNullTo(mutableSetOf()) { it.activityRowScopeId() }
        val listed = snapshot.items.mapNotNullTo(mutableSetOf()) { it.activityRowScopeId() }
        val listedPositionByScope =
            snapshot.items
                .filter { it.isActivityPositionRow() }
                .mapNotNull { item -> item.activityRowScopeId()?.let { it to item } }
                .toMap()
        val missingScopes = askedByScope.keys.filter { it !in returned && it in listed }
        // #raft-architecture:#66 (web applyRowAnswer): an asked-for listed row left out of the answer —
        // one a live message moved forward is asked again while the view may be behind the write
        // (ActivityRowInsertMaxRetries), then removed (activityRowLeftOut RowRead) with no list re-read;
        // any other re-reads the list (`row_missing`).
        val movedMissingScopes =
            if (rowPositionOn) {
                missingScopes.filter { scopeId ->
                    listedPositionByScope[scopeId]?.let { rowPositions.stateOf(it).liveMovedSeq != null } == true
                }
            } else {
                emptyList()
            }
        val removedLeftOutScopes = mutableSetOf<String>()
        for (scopeId in movedMissingScopes) {
            val entry = askedByScope[scopeId] ?: continue
            val omitted = entry.leftOutRetries ?: 0
            if (omitted < ActivityRowInsertMaxRetries) {
                requestLeftOutRereadLocked(scopeId, entry.trigger.trigger, omitted + 1)
            } else {
                val row = listedPositionByScope[scopeId] ?: continue
                if (activityRowLeftOut(rowPositions.stateOf(row), ActivityRowLeftOutBy.RowRead).row == null) {
                    removedLeftOutScopes += scopeId
                }
            }
        }
        val missing = movedMissingScopes.size < missingScopes.size
        // An insert ask left out by a lagging view: retry up to ActivityRowInsertMaxRetries times, then stop.
        for ((scopeId, entry) in asked) {
            val retries = entry.insertRetries
            if (retries != null && retries < ActivityRowInsertMaxRetries && scopeId !in returned && scopeId !in listed) {
                requestRowInsertLocked(scopeId, entry.trigger.trigger, retries + 1)
            }
        }
        val servedByKey = heldConversations.filter { it.isActivityPositionRow() }.associateBy(InboxItem::key)
        val ledgerOf = acceptedReadStateLookupLocked(current)
        // #triage:#880 (slock#19257): computed on the unheld answer rows before local holds, as list checks do.
        val readBehindScopes = servedReadBehindScopes(answered, ledgerOf)
        val jointNoAnchor = servedJointNoAnchorScopes(answered, ledgerOf)
        val judged = mutableSetOf<String>()
        val followups = mutableListOf<ActivityAuditFollowupDue>()
        var delta = 0
        val moved = mutableSetOf<String>()
        var keptCount = 0
        var mergedCount = 0
        var newerCount = 0
        var rereadCount = 0
        val updatedListed =
            if (!rowPositionOn) {
                snapshot.items
            } else {
                snapshot.items.map { item ->
                    val row = servedByKey[item.key]
                    if (row == null || !item.isActivityPositionRow()) return@map item
                    val scopeId = item.activityRowScopeId() ?: return@map item
                    val entry = askedByScope[scopeId] ?: return@map item
                    judged += scopeId
                    if (optimisticSendHeldOverLocked(item, row)) {
                        keptCount += 1
                        return@map item
                    }
                    val next = mergeServedRowLocked(item, row, base = row, emitLog = false)
                    if (next.kept && !next.newer) keptCount += 1 else mergedCount += 1
                    if (next.newer) newerCount += 1
                    if (next.reread) rereadCount += 1
                    val audit =
                        entry.audit?.let { audited ->
                            ActivityRowAudit(
                                moved = item.auditMovedFrom(audited),
                                followup = entry.followup,
                                readUnacked = entry.readUnacked,
                                cause = entry.cause,
                                recheckAttempt = entry.recheckAttempt,
                            )
                        }
                    // #raft-architecture:#67 (class B1), web: the served row as the ledger adjudicates it.
                    val judgedRow = ledgerAdjudicated(listOf(row), ledgerOf).single()
                    val rowJointNoAnchor = scopeId in jointNoAnchor
                    inPlaceDriftCheck.settleServedAheadFollowupForRow(
                        scopeId = scopeId,
                        localRow = item,
                        servedRow = judgedRow,
                        readBehind = false,
                        scope = ActivityInPlaceScopeRow,
                        backend = backend,
                        read = null,
                        jointNoAnchor = rowJointNoAnchor,
                    )?.let { emitInPlaceCheckLocked(serverId, it) }
                    val sentRead = sentReadSeqSnapshotLocked(scopeId)
                    val (check, followup) =
                        inPlaceDriftCheck.checkRow(
                            item,
                            judgedRow,
                            entry.trigger.trigger,
                            backend,
                            audit,
                            next.row,
                            next.note,
                            jointNoAnchor = rowJointNoAnchor,
                            sentReadSeq = sentRead.seq,
                            servedReadSeq = row.readStateMaxReadSeq,
                            pendingReplay = sentRead.pendingReplay,
                        )
                    rawTaskProjectedByKey[row.key]?.let { raw ->
                        rememberFollowedThreadLocked(raw, unreadBaselineConfirmed = readMark != null && scopeId !in readBehindScopes)
                    }
                    check?.let { emitInPlaceCheckLocked(serverId, it) }
                    if (check == null) {
                        inPlaceDriftCheck.reconcilePartialReadSettled(
                            scopeId = scopeId,
                            servedUnreadCount = judgedRow.unreadCount,
                            servedHasMention = judgedRow.hasMention,
                            servedReadSeq = row.readStateMaxReadSeq,
                        )
                    }
                    if (followup != null) {
                        followups += ActivityAuditFollowupDue(scopeId, next.row, audited = item, followup, entry.cause, attempt = entry.recheckAttempt + 1)
                    }
                    delta += next.row.unreadCount - item.unreadCount
                    // A served row at a newer message than shown moves to its place by time.
                    if (!next.kept && next.row.activityRowTimeValue() != item.activityRowTimeValue()) moved += next.row.key
                    next.row
                }
            }
        expireServedAheadFollowupsLocked(forceAll = false)
        // #raft-architecture:#81 (case 4): a Joint row re-read for a read made elsewhere takes its answer, after the
        // read and Done holds, and keeps a live message the answer does not carry yet, as a list answer's fold does
        // (the row is not the position rule's: no seq of it is compared with the read).
        val jointAsks =
            asked.mapNotNull { (scopeId, entry) -> entry.jointRemoteRead?.let { scopeId to it } }.toMap()
        val withJointAnswers =
            if (jointAsks.isEmpty()) {
                updatedListed
            } else {
                val jointServed =
                    heldConversations.filter { it.isJointActivityRow() }.mapNotNull { row -> row.activityRowScopeId()?.let { it to row } }.toMap()
                updatedListed.map { item ->
                    if (!item.isJointActivityRow()) return@map item
                    val scopeId = item.activityRowScopeId() ?: return@map item
                    val ask = jointAsks[scopeId] ?: return@map item
                    val served = jointServed[scopeId] ?: return@map item
                    val next =
                        reconcileRealtimeHighWater(listOf(served), append = false, preservePendingRealtimeUnread = false, pruneUnlisted = false)
                            .items.singleOrNull() ?: return@map item
                    val raw = answered.firstOrNull { it.key == served.key } ?: served
                    val behind = jointRemoteReads.isBehind(raw)
                    val rereads = rereadJointBehindReadLocked(next)
                    traceJointRemoteReadLocked(
                        item,
                        ActivityJointRemoteReadOutcome.Applied,
                        ask.source,
                        ask.readSeq,
                        reason = null,
                        unreadAfter = next.unreadCount,
                        answer =
                            ActivityJointRemoteReadAnswer(
                                servedUnread = raw.unreadCount,
                                servedMessageId = raw.activityOverlayMarker().anchor?.value,
                                servedSeq = raw.latestActivitySeq,
                                servedReadVersion = raw.readStateVersion,
                                servedReadSeq = raw.readStateMaxReadSeq,
                                knownReadVersion = jointRemoteReads.versionOf(scopeId),
                                shownMessageId = next.activityOverlayMarker().anchor?.value,
                                behind = behind,
                                rereads = rereads,
                            ),
                    )
                    delta += next.unreadCount - item.unreadCount
                    next
                }
            }
        val evaluated = keptCount + mergedCount
        if (evaluated > 0) {
            diagnosticsLogger(
                "activity_row_position event=answer_batch source=reread rows=$evaluated " +
                    "kept=$keptCount merged=$mergedCount newer=$newerCount reread=$rereadCount"
            )
        }
        val orderedAfterUpdate =
            if (moved.isEmpty()) {
                withJointAnswers
            } else {
                activityRowsWithHeldRowsAtTheirTime(
                    served = withJointAnswers.filterNot { it.key in moved },
                    held = withJointAnswers.filter { it.key in moved }
                )
            }
        val workingItems = orderedAfterUpdate.toMutableList()
        var insertedCount = 0
        var insertedOffPageCandidate = false
        var insertedOffPageUnreadUncertain = false
        var insertFallbackTrigger: InboxRefreshTrigger? = null
        val insertCandidates =
            heldConversations.filter { row ->
                val scopeId = row.activityRowScopeId()
                scopeId != null && scopeId !in listed && askedByScope[scopeId]?.insertRetries != null
            }
        val settledForInsert =
            current.selectedFilter == InboxFilter.All &&
                current.loaded &&
                !current.loading &&
                loadJob?.isActive != true &&
                realtimeBackgroundReconcileJob?.isActive != true &&
                !realtimeBackgroundReconcileDirty
        for (row in insertCandidates) {
            val scopeId = row.activityRowScopeId() ?: continue
            val entry = askedByScope[scopeId] ?: continue
            if (workingItems.any { it.key == row.key }) continue
            val refusal: String? =
                when {
                    row.isJointActivityRow() -> "row_joint"
                    !settledForInsert -> "list_not_settled"
                    hasLocalRowHoldLocked(current, row.key) -> "row_held"
                    else -> null
                }
            val insertIndex =
                if (refusal == null) insertedActivityRowIndex(workingItems, row, snapshot.hasMore) else null
            if (refusal != null || insertIndex == null) {
                val reason = refusal ?: "below_window"
                diagnosticsLogger(
                    "activity_row_reread_insert_refused scopeId=$scopeId trigger=${entry.trigger.trigger.wireValue} reason=$reason"
                )
                if (insertFallbackTrigger == null) {
                    insertFallbackTrigger = entry.trigger.trigger
                }
                continue
            }
            workingItems.add(insertIndex, row)
            if (snapshot.hasMore) {
                // While more pages wait, an unlisted row inserted into page 1 may already have
                // been counted on an unloaded page; avoid blindly double-counting its unreadCount
                // and schedule an authoritative unread-count reconcile instead.
                insertedOffPageCandidate = true
                if (row.unreadCount > 0 || snapshot.totalUnreadCount > 0) {
                    insertedOffPageUnreadUncertain = true
                }
            } else {
                insertedCount += 1
                delta += row.unreadCount
            }
            if (rowPositionOn) {
                rowPositions.start(scopeId, row.latestActivitySeq)
                foldLedgerRead(scopeId)
                rowPositions.noteRead(scopeId, row.readStateMaxReadSeq)
            }
            val rawInserted = rawTaskProjectedByKey[row.key]
            rememberFollowedThreadLocked(
                rawInserted ?: row,
                unreadBaselineConfirmed = readMark != null && rawInserted != null && scopeId !in readBehindScopes,
            )
            diagnosticsLogger(
                "activity_row_reread_inserted scopeId=$scopeId trigger=${entry.trigger.trigger.wireValue} " +
                    "index=$insertIndex unread=${row.unreadCount} mention=${row.hasMention}"
            )
        }
        var removedCount = 0
        val removedKeys = mutableSetOf<String>()
        if (removedLeftOutScopes.isNotEmpty()) {
            val removedBaselines = removedLeftOutScopes.associateWith { rowPositions.liveMovedBaseline(it) }
            removedLeftOutScopes.forEach(rowPositions::forget)
            val iterator = workingItems.iterator()
            while (iterator.hasNext()) {
                val row = iterator.next()
                val scopeId = if (row.isActivityPositionRow()) row.activityRowScopeId() else null
                if (scopeId != null && scopeId in removedLeftOutScopes) {
                    iterator.remove()
                    removedCount += 1
                    removedKeys += row.key
                    delta -= maxOf(0, row.unreadCount - (removedBaselines[scopeId] ?: 0))
                }
            }
        }
        if (workingItems != snapshot.items) {
            val loadedConversationCount =
                if (insertedOffPageCandidate) {
                    workingItems.count { it.kind != InboxItemKind.Object && it.kind != InboxItemKind.MentionAction }
                } else {
                    0
                }
            val loadedConversationUnread =
                if (insertedOffPageCandidate) {
                    workingItems
                        .filter { it.kind != InboxItemKind.Object && it.kind != InboxItemKind.MentionAction }
                        .sumOf(InboxItem::unreadCount)
                } else {
                    0
                }
            reduceState(
                SharedActivityIntent.Refresh,
                current.copy(
                    snapshot =
                        snapshot.copy(
                            items = workingItems,
                            totalCount = maxOf(0, snapshot.totalCount + insertedCount - removedCount, loadedConversationCount),
                            totalUnreadCount = maxOf(0, snapshot.totalUnreadCount + delta, loadedConversationUnread)
                        ),
                    retainedReadRowKeys = current.retainedReadRowKeys - removedKeys,
                    pendingDeferredHide = current.pendingDeferredHide?.takeUnless { it.itemKey in removedKeys },
                ),
                summarySource = "activity_row_reread",
                invalidateOtherFilters = insertedCount > 0 || removedCount > 0 || insertedOffPageCandidate,
                unreadFlipSource = ActivityUnreadFlipSource.BackgroundReread,
            )
        }
        asked.forEach { (scopeId, entry) ->
            if (entry.audit != null && scopeId !in judged) {
                recordAuditNotJudgedLocked(
                    entry,
                    if (scopeId in returned) ActivityAuditNotJudgedCause.RowUnlisted else ActivityAuditNotJudgedCause.RowMissing,
                    backend
                )
            }
        }
        // A follow-up already waiting for the row (an earlier audit's): a moved audit, which sent nothing
        // yet, ends not judged now so it is still one check; a behind one has already sent its check.
        // #raft-architecture:#67: so does a read-ack one (its verdict was left to the re-check).
        followups.forEach { (scopeId, row, audited, ask, cause, attempt) ->
            if (!scheduleAuditFollowupLocked(scopeId, row, ask.origin, cause, attempt)) {
                val droppedCause =
                    when (ask.origin) {
                        ActivityAuditFollowupOrigin.Moved -> ActivityAuditNotJudgedCause.Moved
                        ActivityAuditFollowupOrigin.ReadAck -> ActivityAuditNotJudgedCause.ReadPending
                        ActivityAuditFollowupOrigin.Behind -> null
                    }
                if (droppedCause != null) {
                    emitInPlaceCheckLocked(
                        serverId,
                        inPlaceDriftCheck.notJudged(audited, droppedCause, backend, "${ask.detail};followup_dropped=1")
                    )
                }
            }
        }
        return when {
            missing -> scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.RowMissing)
            insertFallbackTrigger != null -> scheduleRealtimeBackgroundReconcileLocked(insertFallbackTrigger)
            insertedOffPageUnreadUncertain -> scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.OffpageUnreadUncertain)
            else -> null
        }
    }

    /** An audit's answer that asks for a follow-up: its row's scope, the row once taken, the row judged. */
    private data class ActivityAuditFollowupDue(
        val scopeId: String,
        val row: InboxItem,
        val audited: InboxItem,
        val ask: ActivityAuditFollowupAsk,
        val cause: String = "",
        /** The follow-up's number for a read-ack re-check (`recheckAttempt`). */
        val attempt: Int = 1,
    )

    /**
     * Web `scheduleAuditFollowup`: an audit whose answer was behind [row] (`behind`), or whose row
     * moved before its answer (`moved`), reads it once more, [ActivityAuditFollowupDelayMillis] later
     * (then the usual row read delay), judged in full. An audit of a message read on arrival whose read was
     * not seen acked and whose answer disagreed (`read_ack`, #raft-architecture:#67) waits
     * [ActivityAuditReadAckFollowupDelayMillis] instead. False when one already waits for the row.
     */
    private fun scheduleAuditFollowupLocked(
        scopeId: String,
        row: InboxItem,
        origin: ActivityAuditFollowupOrigin,
        cause: String = "",
        attempt: Int = 1,
    ): Boolean {
        if (scopeId in auditFollowups) return false
        val generation = rowRereadGeneration
        val serverId = _state.value.ownerServerId
        val delayMillis = if (origin == ActivityAuditFollowupOrigin.ReadAck) ActivityAuditReadAckFollowupDelayMillis else ActivityAuditFollowupDelayMillis
        val job =
            scope.launch {
                delay(delayMillis)
                synchronized(realtimeOwnerLock) {
                    if (generation != rowRereadGeneration) return@launch
                    val effectiveCause = auditFollowups.remove(scopeId)?.cause ?: cause
                    val current =
                        _state.value.snapshot?.items?.firstOrNull { it.isActivityPositionRow() && it.activityRowScopeId() == scopeId }
                    when {
                        current == null ->
                            emitInPlaceCheckLocked(
                                serverId,
                                inPlaceDriftCheck.notJudged(row, ActivityAuditNotJudgedCause.RowUnlisted, detail = activityAuditFollowupDetail(origin) + effectiveCause)
                            )
                        // A re-read already waiting for the row stands in for the follow-up.
                        scopeId in rowRereadPending ->
                            emitInPlaceCheckLocked(
                                serverId,
                                inPlaceDriftCheck.notJudged(
                                    current,
                                    ActivityAuditNotJudgedCause.SupersededByReread,
                                    detail = activityAuditFollowupDetail(origin) + effectiveCause
                                )
                            )
                        else -> {
                            rowRereadPending[scopeId] =
                                ActivityRowRereadPending(
                                    trigger = InboxRefreshTriggerCount(InboxRefreshTrigger.PositionAudit),
                                    audit = current,
                                    followup = origin,
                                    serverId = serverId,
                                    cause = effectiveCause,
                                    recheckAttempt = if (origin == ActivityAuditFollowupOrigin.ReadAck) attempt else 0,
                                )
                            scheduleRowRereadFlushLocked()
                        }
                    }
                }
            }
        auditFollowups[scopeId] = ActivityAuditFollowup(job, row, serverId, origin, cause)
        return true
    }

    /** [note]: web `mergeServedRow`'s note, what the merge started from (the audit detail's `;merged=`). */
    private data class ActivityRowMerge(
        val row: InboxItem,
        val kept: Boolean,
        val note: String = "",
        val newer: Boolean = false,
        val reread: Boolean = false
    )


    /**
     * One answered row ([served], after the store's read and Done holds) against the row shown
     * ([current]), by the reducer's merge (web `mergeServedRow`): the row to show. The answer's
     * position is [served]'s own `latestActivitySeq`. An answer older than the row's delivered
     * position keeps [current] whole; a row shown at a newer message than the answer keeps what it
     * shows ([kept]) with the merged unread; otherwise [base] (the served row as the list fold left
     * it) with the merged unread.
     */
    private fun mergeServedRowLocked(
        current: InboxItem,
        served: InboxItem,
        base: InboxItem,
        /** The read seq served with the row (a sync `inbox_row` upsert's `maxReadSeq`), merged as a read is. */
        readSeq: String? = null,
        emitLog: Boolean = true
    ): ActivityRowMerge {
        val scopeId = current.activityRowScopeId() ?: return ActivityRowMerge(base, kept = false)
        val pa = served.latestActivitySeq?.takeIf(::isCanonicalActivitySeq)
        // Web: the ledger's read state accepted since the last fold, before every answer merge.
        foldLedgerRead(scopeId)
        val state = rowPositions.stateOf(current)
        // A local read hold on the row: the applied seqs it covers do not count again (web `withReadApplied`);
        // a live seq above the read still counts (#raft-architecture:#67, class A).
        val owner = overlayOwner()
        val held = if (owner == null) ActivityHeldRead.None else readOverlay.heldRead(owner, current.key)
        val before = state.withHeldReadApplied(held)
        // Web `mergeServedRow`'s note (#triage:#244): what the merge started from, for the audit detail.
        fun above(row: ActivityRowState) =
            if (pa == null) emptyList() else row.applied.filter { isCanonicalActivitySeq(it.seq) && compareActivitySeq(it.seq, pa) > 0 }
        val note =
            ";kept_state=${if (rowPositions.keptStateValid(current)) 1 else 0};row_position=${state.position ?: "-"}" +
                ";applied=${state.applied.size};above=${above(state).size}" +
                ";above_counts=${above(state).count { it.counts }}/${above(before).count { it.counts }}" +
                ";read_through=${held.auditValue()}"
        val answer =
            ActivityRowAnswer(
                unreadCount = served.unreadCount,
                hasMention = served.hasMention,
                position = pa,
                mentionOnly = served.unreadCount == 0 && served.hasMention,
                readSeq = readSeq?.takeIf(::isCanonicalActivitySeq)
            )
        val result = reduceActivityRow(before, ActivityRowEvent.Answer(answer))
        if (result.reread) requestRowRereadLocked(scopeId, result.rereadReason.rereadTrigger())
        // The reducer hands the row back as it was only when the answer is older than its position
        // (identity, as web's `result.row === before`: an answer equal to it is still taken).
        if (result.row === before) {
            if (emitLog) {
                diagnosticsLogger("activity_row_position event=answer scopeId=$scopeId pa=${pa ?: "-"} result=kept")
            }
            return ActivityRowMerge(
                current.withServedTaskWaiting(served).withServedLoungeAgent(served).withServedChannelNames(served),
                kept = true,
                note = note,
                reread = result.reread
            )
        }
        rowPositions.keep(scopeId, result.row)
        val shown = current.latestActivitySeq?.takeIf(::isCanonicalActivitySeq)
        val newer = shown != null && pa != null && compareActivitySeq(shown, pa) > 0
        val from = if (newer) current.withServedTaskWaiting(served).withServedLoungeAgent(served).withServedChannelNames(served) else base
        val extra = result.row.unreadCount != served.unreadCount || result.row.hasMention != served.hasMention
        val merged =
            from.copy(
                unreadCount = result.row.unreadCount,
                hasMention = result.row.hasMention,
                firstUnreadMessageId =
                    when {
                        result.row.unreadCount == 0 -> null
                        extra -> served.firstUnreadMessageId ?: current.firstUnreadMessageId
                        else -> served.firstUnreadMessageId
                    },
                firstMentionMessageId =
                    when {
                        !result.row.hasMention -> null
                        extra -> served.firstMentionMessageId ?: current.firstMentionMessageId
                        else -> served.firstMentionMessageId
                    }
            ).withActivityFollowStateProjection()
        if (emitLog) {
            diagnosticsLogger(
                "activity_row_position event=answer scopeId=$scopeId pa=${pa ?: "-"} result=merged " +
                    "newer=$newer unread=${merged.unreadCount} mention=${merged.hasMention} reread=${result.reread}"
            )
        }
        return ActivityRowMerge(merged, kept = newer, note = note, newer = newer, reread = result.reread)
    }

    /**
     * Flag on: a list answer's rows ([folded]: after the store's holds and the realtime fold), each
     * answered row that is listed ([shown]) merged by the per-row rule; one first listed by this
     * answer starts its state (web `mergeAnswerByPosition`). [served]: the answer's rows after the
     * read and Done holds, for each row's delivered position and counts. Returns the rows and the
     * unread they add over [served].
     */
    private fun mergeAnswerByPositionLocked(
        folded: List<InboxItem>,
        served: List<InboxItem>,
        shown: List<InboxItem>,
        /** A later page: a row it repeats stays as shown (the list keeps the shown copy). */
        append: Boolean
    ): Pair<List<InboxItem>, Int> {
        val servedByKey = served.filter { it.isActivityPositionRow() }.associateBy(InboxItem::key)
        val shownByKey = shown.filter { it.isActivityPositionRow() }.associateBy(InboxItem::key)
        var delta = 0
        val kept = mutableSetOf<String>()
        var startedCount = 0
        var keptCount = 0
        var mergedCount = 0
        var newerCount = 0
        var rereadCount = 0
        val items =
            folded.map { item ->
                val answered = servedByKey[item.key] ?: return@map item
                val scopeId = answered.activityRowScopeId() ?: return@map item
                val before = shownByKey[item.key]
                if (before == null) {
                    rowPositions.start(scopeId, answered.latestActivitySeq)
                    foldLedgerRead(scopeId)
                    startedCount += 1
                    return@map item
                }
                if (append) return@map item
                // #raft-architecture:#81: an in-flight optimistic local send that `reconcileRealtimeHighWater` kept
                // has no canonical seq yet; keep the optimistic row until confirmation or a newer canonical seq.
                if (realtimeHighWater[item.key]?.optimisticLocalMessageId != null) {
                    keptCount += 1
                    kept += item.key
                    delta += item.unreadCount - answered.unreadCount
                    return@map item
                }
                // The realtime hold does not judge these rows: the merged unread replaces what it kept.
                realtimeHighWater.remove(item.key)
                val next = mergeServedRowLocked(before, answered, base = answered, emitLog = false)
                if (next.kept && !next.newer) keptCount += 1 else mergedCount += 1
                if (next.newer) newerCount += 1
                if (next.reread) rereadCount += 1
                delta += next.row.unreadCount - answered.unreadCount
                if (next.kept) kept += next.row.key
                next.row
            }.toMutableList()
        if (!append) {
            // #raft-architecture:#66 (web mergeAnswerByPosition): a row a live message moved forward
            // that a first-window answer leaves out is one the answer is silent on (view lags write).
            // Kept as shown, at its place by time, and re-read alone (`catch_up_retry`); its row read
            // decides (`applyRowAnswerLocked`). Only a first window answers for the top of the list.
            for (row in shown) {
                if (!row.isActivityPositionRow() || row.key in servedByKey) continue
                val scopeId = row.activityRowScopeId() ?: continue
                val left = activityRowLeftOut(rowPositions.leftOutStateOf(row), ActivityRowLeftOutBy.FirstWindow)
                if (left.row == null) continue
                items.removeAll { it.key == row.key }
                items += row
                kept += row.key
                delta += row.unreadCount - rowPositions.liveMovedBaseline(scopeId)
                if (left.reread) {
                    requestRowRereadLocked(scopeId, left.rereadReason.rereadTrigger())
                }
            }
        }
        val evaluated = keptCount + mergedCount
        if (evaluated > 0 || startedCount > 0) {
            diagnosticsLogger(
                "activity_row_position event=answer_batch source=list rows=$evaluated started=$startedCount " +
                    "kept=$keptCount merged=$mergedCount newer=$newerCount reread=$rereadCount"
            )
        }
        if (kept.isEmpty()) return items to delta
        // Rows kept at a newer message than the answer go back to their place by time.
        val shownOrder = shown.withIndex().associate { (index, item) -> item.key to index }
        return activityRowsWithHeldRowsAtTheirTime(
            served = items.filterNot { it.key in kept },
            held = items.filter { it.key in kept }.sortedBy { shownOrder[it.key] ?: Int.MAX_VALUE }
        ) to delta
    }

    /**
     * Flag on: a persisted read of the listed rows of [channelId] (web `readPersistedByPosition`): the
     * reducer clears a row the read covers, or re-reads the row when the read cannot be split here (a
     * read below the row's shown position, a mention-only row). Returns the rows the read cleared (for
     * the read hold) and those whose @ it left lit, or null when no row is the position rule's (the caller
     * goes on as before).
     */
    private fun projectRemoteReadByPositionLocked(
        channelId: String,
        maxReadSeq: Long,
        intent: SharedActivityIntent
    ): ActivityRemoteReadCleared? {
        if (!rowPositionOnLocked()) return null
        val current = _state.value
        val snapshot = current.snapshot ?: return null
        val rows = snapshot.items.filter { it.activityRowScopeId() == channelId && it.isActivityPositionRow() }
        if (rows.isEmpty()) return null
        rowReadRevisions[channelId] = (rowReadRevisions[channelId] ?: 0L) + 1L
        val seq = maxReadSeq.takeIf { it >= 0L }?.toString().orEmpty()
        val cleared = mutableListOf<InboxItem>()
        val replaced = mutableMapOf<String, InboxItem>()
        val owner = overlayOwner(current)
        val mentionKept = mutableSetOf<String>()
        rows.forEach { row ->
            val state = rowPositions.stateOf(row)
            val before = if (owner == null) state else state.withHeldReadApplied(readOverlay.heldRead(owner, row.key))
            val result = reduceActivityRow(before, ActivityRowEvent.Read(seq))
            diagnosticsLogger(
                "activity_row_position event=read scopeId=$channelId seq=$seq " +
                    "result=${if (result.reread) "reread" else "applied"}"
            )
            if (result.reread) {
                if (row.showsUnread && isCanonicalActivitySeq(seq) && row.latestActivitySeq != null &&
                    compareActivitySeq(seq, row.latestActivitySeq) < 0
                ) {
                    inPlaceDriftCheck.notePartialReadPending(channelId, maxReadSeq)
                }
                requestRowRereadLocked(channelId, result.rereadReason.rereadTrigger())
                return@forEach
            }
            rowPositions.keep(channelId, result.row)
            if (result.row.unreadCount == 0 && !result.row.hasMention) {
                inPlaceDriftCheck.clearPartialReadPending(channelId)
            }
            if (result.row.unreadCount == row.unreadCount && result.row.hasMention == row.hasMention) return@forEach
            if (row.unreadCount > 0) cleared += row
            if (result.row.hasMention) mentionKept += row.key
            replaced[row.key] = row.withActivityRowUnread(result.row, messageId = null)
        }
        if (replaced.isNotEmpty()) {
            val dropsRead = !current.selectedFilter.keepsReadActivityRows()
            var removed = 0
            val items =
                snapshot.items.mapNotNull { item ->
                    val next = replaced[item.key] ?: return@mapNotNull item
                    if (dropsRead && next.unreadCount <= 0 && !next.markedUnread && !current.keepsReadRow(item.key)) {
                        removed += 1
                        null
                    } else {
                        next
                    }
                }
            val delta = replaced.entries.sumOf { (key, next) -> next.unreadCount - (snapshot.items.first { it.key == key }.unreadCount) }
            reduceState(
                intent,
                current.copy(
                    snapshot =
                        snapshot.copy(
                            items = items,
                            totalCount = maxOf(0, snapshot.totalCount - removed),
                            totalUnreadCount = maxOf(0, snapshot.totalUnreadCount + delta)
                        )
                )
            )
        }
        return ActivityRemoteReadCleared(cleared, mentionKept)
    }

    /** What a remote read cleared by the position rule: the rows (for the read hold) and the ones whose @ it left lit. */
    private class ActivityRemoteReadCleared(val rows: List<InboxItem>, val mentionKeptKeys: Set<String>)

    /** The trigger of a row a live message patched in place (web `InPlaceTrigger`). */
    private fun SharedActivityIntent.ApplyRealtimeEvent.inPlaceTrigger(): InboxRefreshTrigger =
        if (event is ThreadUpdated) InboxRefreshTrigger.ThreadReply else InboxRefreshTrigger.MessageNew

    /** See [onSyncPullHint]. */
    private fun requestSyncPullLocked(reason: String) {
        _state.value.ownerServerId?.let { serverId -> onSyncPullHint(serverId, reason) }
    }

    /**
     * `notification:retract` for this list's server: the conversation was read or done in some
     * session. No read of the list brings that (the frame names no row); the sync pull does.
     */
    private fun requestSyncPullForRetract(event: NotificationRetracted) {
        val owner = _state.value.ownerServerId ?: return
        if (owner == event.serverId.value) onSyncPullHint(owner, "notification_retract")
    }

    /**
     * #raft-architecture:#81: a live `message:new` for a row the list does not show (the position rule on), kept for
     * the sync change that lists the row: a view behind the write can list it at a position before this message,
     * not counting it, and no later live message brings it back (AndyLok: two messages 465 ms apart, the row
     * listed between them, shown 1 while the server counted 2 until the next sync row, 15 s on).
     */
    private fun rememberAbsentLiveLocked(
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        readingOnSight: Set<String>? = conversationsReadOnSight(),
    ) {
        if (!rowPositionOnLocked()) return
        val message = (intent.event as? MessageNew)?.message ?: return
        val scopeId = (message.channelId ?: message.threadChannelId)?.value ?: return
        val seq = message.seq?.takeIf { it >= 0L }?.toString() ?: return
        val now = nowMillis()
        val kept = absentLive.remove(scopeId).orEmpty().filter { it.seq != seq && now - it.atMillis <= ActivityLiveMovedKeepMillis }
        absentLive[scopeId] = (kept + ActivityAbsentLive(intent, seq, now, readingOnSight)).takeLast(ActivityAbsentLivePerRowCap)
        while (absentLive.size > ActivityRowPositionStateCap) absentLive.remove(absentLive.keys.first())
    }

    /**
     * #raft-architecture:#81: the row a sync change just listed ([scopeId]) takes the live messages that came for it
     * while it was not listed and are past the position it was listed at, by the per-row rule as if they arrived
     * now (counted when they count). Messages at or before that position were counted by the answer.
     */
    private fun replayAbsentLiveLocked(scopeId: String) {
        val pending = absentLive.remove(scopeId) ?: return
        val now = nowMillis()
        val row = _state.value.snapshot?.items?.firstOrNull { it.isActivityPositionRow() && it.activityRowScopeId() == scopeId } ?: return
        val position = row.latestActivitySeq?.takeIf(::isCanonicalActivitySeq) ?: return
        pending
            .filter { now - it.atMillis <= ActivityLiveMovedKeepMillis && compareActivitySeq(it.seq, position) > 0 }
            .sortedWith { a, b -> compareActivitySeq(a.seq, b.seq) }
            .forEach { live ->
                val event = live.intent.event as? MessageNew ?: return@forEach
                val inPlace = inPlaceUnreadContextLocked(live.intent, live.readingOnSight) ?: return@forEach
                diagnosticsLogger("activity_row_position event=absent_live_replay scopeId=$scopeId seq=${live.seq} position=$position")
                applyLiveByPositionLocked(event.message, event.systemProvenance, live.intent, inPlace, InboxRefreshTrigger.MessageNew)
            }
    }

    /** A live message for a row the list lacks: the check notes whether the re-read brings it. */
    private fun noteInPlaceAbsentLocked(event: RealtimeEvent) {
        when (event) {
            is MessageNew -> {
                val scopeId = (event.message.channelId ?: event.message.threadChannelId)?.value ?: return
                inPlaceDriftCheck.noteAbsent(
                    scopeId,
                    InboxRefreshTrigger.MessageNew,
                    event.message.seq?.takeIf { it >= 0L }?.toString()
                )
            }
            is ThreadUpdated ->
                inPlaceDriftCheck.noteAbsent(
                    event.threadChannelId.value,
                    InboxRefreshTrigger.ThreadReply,
                    event.latestReply?.seq?.takeIf { it >= 0L }?.toString()
                )
            else -> Unit
        }
    }

    /**
     * Web `checkInPlaceDrift` (inboxStore.ts: a reset answer of the All list, before the local
     * holds of newer rows): judges the rows patched in place against [served] and sends the checks.
     * [answered]: the rows as the server sent them (their read frontiers, for
     * [servedReadBehindScopes]). Flag off, nothing was noted and nothing is sent.
     *
     * Web `requestReadStateRevision` (inboxStore.ts): an answer a read state was accepted under
     * (since the load started) may predate that read; it judges nothing and the rows wait for the
     * next answer (or expire).
     */
    private fun checkInPlaceDriftLocked(
        current: SharedActivityState,
        served: List<InboxItem>,
        answered: List<InboxItem>,
        backend: String? = null,
        adopted: List<InboxItem>? = null,
        liveMovedKeys: Set<String>? = null,
    ) {
        if (!inPlaceDriftCheck.hasPendingWork || current.selectedFilter != InboxFilter.All) {
            if (current.selectedFilter == InboxFilter.All) {
                for (row in answered) {
                    val scopeId = row.activityRowScopeId() ?: continue
                    inPlaceDriftCheck.reconcilePartialReadSettled(
                        scopeId = scopeId,
                        servedUnreadCount = row.unreadCount,
                        servedHasMention = row.hasMention,
                        servedReadSeq = row.readStateMaxReadSeq,
                    )
                }
            }
            return
        }
        val serverId = current.ownerServerId
        if (serverId == null || !inboxInPlaceEnabled(serverId)) {
            inPlaceDriftCheck.clear()
            resetSyncRowArrivalReadDeferralsLocked()
            syncServedAheadExpiryTimerLocked()
            return
        }
        if (perReceiverStateVersionStore.readStateAcceptMark() != listReadMark) {
            diagnosticsLogger("activity_inplace_check_skipped reason=read_changed")
            return
        }
        val ledgerOf = acceptedReadStateLookupLocked(current)
        val readBehind = servedReadBehindScopes(answered, ledgerOf)
        val jointNoAnchor = servedJointNoAnchorScopes(answered, ledgerOf)
        val read = ActivityInPlaceRead(fetchReason = loadFetchLabel.first?.wireValue, resumed = loadResumed)
        val liveMoved: (InboxItem) -> Boolean =
            if (liveMovedKeys != null) {
                { it.key in liveMovedKeys }
            } else {
                { it.isActivityPositionRow() && rowPositions.isLiveMovedRow(it) }
            }
        val readSeqsFor: (String, String?) -> String = { scopeId, servedReadSeq ->
            val sentRead = sentReadSeqSnapshotLocked(scopeId)
            if (sentRead.pendingReplay || inPlaceDriftCheck.isDeferredExpectation(scopeId)) {
                activityReadSeqDetail(sentRead.seq, servedReadSeq, pendingReplay = sentRead.pendingReplay)
            } else {
                ""
            }
        }
        val deferredPendingArrival: (String, Long, String?) -> Long? = { scopeId, targetSeq, servedReadSeq ->
            pendingArrivalReadSeqLocked(scopeId, targetSeq, servedReadSeq)
        }
        for (
            check in inPlaceDriftCheck.check(
                local = current.items,
                served = served,
                readBehind = readBehind,
                backend = backend,
                read = read,
                liveMoved = liveMoved,
                jointNoAnchor = jointNoAnchor,
                readSeqsFor = readSeqsFor,
                adopted = adopted,
                deferredPendingArrival = deferredPendingArrival,
            )
        ) {
            emitInPlaceCheckLocked(serverId, check)
        }
        for (row in answered) {
            val scopeId = row.activityRowScopeId() ?: continue
            if (!inPlaceDriftCheck.hasPendingExpectation(scopeId)) {
                inPlaceDriftCheck.reconcilePartialReadSettled(
                    scopeId = scopeId,
                    servedUnreadCount = row.unreadCount,
                    servedHasMention = row.hasMention,
                    servedReadSeq = row.readStateMaxReadSeq,
                )
            }
        }
        if (syncRowArrivalReadDeferrals.isNotEmpty()) {
            syncRowArrivalReadDeferrals.keys
                .filter { !inPlaceDriftCheck.hasPendingExpectation(it) }
                .forEach(::cancelDeferredSyncRowCheckLocked)
        }
        syncServedAheadExpiryTimerLocked()
    }

    /**
     * `inbox_row_position_v1`, web `reportListRowsLowered` (inboxListRowLowered.ts, #triage:#244): a
     * list answer that leaves a row's unread below what the answer served for it sends one
     * `activity:list_row_lowered` naming the first step of the answer's application that lowered it
     * (`activity:list_row_corrected` when the ledger step did it with a newer read that covers it).
     */
    private fun reportListRowsLoweredLocked(
        served: List<InboxItem>,
        before: List<InboxItem>,
        ledgerOf: (scopeId: String) -> ActivityLedgerReadState?,
        stages: List<Pair<ActivityListRowStep, List<InboxItem>>>
    ) {
        val serverId = _state.value.ownerServerId ?: return
        val (reason, trigger) = loadFetchLabel
        listRowsLowered(
            served = served,
            before = before,
            stages = stages,
            reason = reason?.wireValue,
            trigger = trigger?.trigger?.wireValue,
            rowPosition = true,
            nowMillis = nowEpochMillis(),
            ledgerOf = ledgerOf
        ).forEach { found ->
            // Web #15560: the same lowering of a row is reported once per window (a local read's hold
            // re-lowers its row on every re-read); the next one after it says how many were not sent.
            val lowered =
                listRowLoweredDedupe.admit(found, nowMillis()) ?: run {
                    diagnosticsLogger("activity_list_row_lowered_suppressed step=${found.step.wireValue} served=${found.served} after=${found.after}")
                    return@forEach
                }
            // Web (slock #15197): a `local_read` lowering waits up to 5 s for this client's read ack.
            // Only queued here (its own lock and a timer on the store's scope), never sent.
            if (lowered.step == ActivityListRowStep.LocalRead && lowered.scopeId != null) {
                diagnosticsLogger(
                    "activity_list_row_held step=${lowered.step.wireValue} " +
                        "before=${lowered.before} served=${lowered.served} after=${lowered.after}"
                )
                localReadAckHold.hold(serverId, lowered)
                return@forEach
            }
            diagnosticsLogger(
                "activity_list_row_${if (lowered.corrected) "corrected" else "lowered"} step=${lowered.step.wireValue} " +
                    "before=${lowered.before} served=${lowered.served} after=${lowered.after}"
            )
            listRowLoweredSink(serverId, lowered)
        }
    }

    /**
     * Web `getAcceptedReadState`: this account's accepted read state per scope (the per-receiver
     * read checkpoint), null where none was accepted. Read once per scope for one answer.
     */
    private fun acceptedReadStateLookupLocked(current: SharedActivityState): (String) -> ActivityLedgerReadState? {
        val serverId = current.ownerServerId?.takeIf { it.isNotBlank() }?.let(::ServerId) ?: return { null }
        val memberId = current.ownerUserId?.takeIf { it.isNotBlank() }?.let(::MemberId) ?: return { null }
        val read = mutableMapOf<String, ActivityLedgerReadState?>()
        return { scopeId ->
            read.getOrPut(scopeId) {
                perReceiverStateVersionStore.readReadStateCheckpoint(serverId, memberId, ChannelId(scopeId))
                    .takeIf { it.version > 0L }
                    ?.let { ActivityLedgerReadState(maxReadSeq = it.maxReadSeq, readStateVersion = it.version) }
            }
        }
    }

    /** [InPlaceUnreadContext.readThrough]: the accepted read seq per scope (acceptedReadStateLookupLocked). */
    private fun acceptedReadThroughLocked(current: SharedActivityState): (String) -> Long? {
        val lookup = acceptedReadStateLookupLocked(current)
        return { scopeId -> lookup(scopeId)?.maxReadSeq }
    }

    /**
     * #raft-architecture:#81: whether [current] is showing an in-flight optimistic local send that should
     * survive a lagging row re-read or sync upsert ([served]) until confirmation, revert, or a canonical seq
     * strictly past the optimistic baseline. Clears the stale optimistic hold when [served] supersedes it.
     */
    private fun optimisticSendHeldOverLocked(current: InboxItem, served: InboxItem): Boolean {
        val localVersion = realtimeHighWater[current.key] ?: return false
        val localId = localVersion.optimisticLocalMessageId ?: return false
        val holdLapsed = localVersion.holdUntilMillis?.let { until -> nowMillis() > until } ?: true
        val stillShowingOptimistic =
            if (current.kind == InboxItemKind.Thread) {
                current.latestActivityMessageId?.value == localId
            } else {
                current.lastMessageId?.value == localId
            }
        val canonicalPassedBaseline =
            if (served.isJointActivityRow()) {
                served.jointOptimisticPassedBaseline(optimisticSendBaselines[current.key])
            } else {
                localVersion.baselineSeq != null &&
                    served.latestActivitySeq != null &&
                    isCanonicalActivitySeq(localVersion.baselineSeq) &&
                    isCanonicalActivitySeq(served.latestActivitySeq) &&
                    compareActivitySeq(served.latestActivitySeq, localVersion.baselineSeq) > 0
            }
        if (holdLapsed || !stillShowingOptimistic || served.latestHiddenForMe || canonicalPassedBaseline) {
            realtimeHighWater.remove(current.key)
            optimisticSendBaselines.remove(current.key)
            pendingOptimisticLocalIds.remove(current.key)
            return false
        }
        return true
    }

    private fun hasPendingLocalReadLocked(scopeId: String): Boolean {
        if (ChannelId(scopeId) in readPredictionHolds) return true
        val arrivalPending =
            synchronized(arrivalReadLock) { scopeId in pendingArrivalReads || scopeId in sentArrivalReads }
        if (arrivalPending) return true
        val owner = overlayOwner() ?: return false
        return readOverlay.hasPendingLocalRead(owner, "channel:$scopeId") ||
            readOverlay.hasPendingLocalRead(owner, "dm:$scopeId") ||
            readOverlay.hasPendingLocalRead(owner, "thread:$scopeId")
    }

    /**
     * Web `foldLedgerReadByPosition` (botiverse/slock #15307): the read state the ledger holds for the
     * conversation, accepted since the last fold by any path, into its row's read seq
     * ([ActivityRowPositionLedger.foldLedgerRead]). [markedUnread]: the held state is a mark.
     *
     * The checkpoint does not keep the mark, so a fold here (an answer, Mark as Unread) takes a marked state
     * as a read at its cursor. Safe: a mark is saved only when nothing countable is unread (botiverse/slock
     * #11795), so the cursor covers every counted message and the read seq hides none; a mention-only answer
     * keeps its @ past the read seq; the row's dot follows `markedUnread` on the row, not the read seq. The
     * realtime fact and the Mark as Unread answer carry the flag and fold with it.
     */
    private fun foldLedgerRead(
        scopeId: String,
        markedUnread: Boolean = false,
        deferPendingLocalRead: Boolean = !markedUnread && hasPendingLocalReadLocked(scopeId),
    ): ActivityLedgerFoldOutcome {
        val outcome =
            rowPositions.foldLedgerRead(
                scopeId,
                acceptedReadStateLookupLocked(_state.value)(scopeId),
                markedUnread = markedUnread,
                deferRewindForPendingLocalRead = deferPendingLocalRead,
            )
        if (markedUnread || outcome.dropsReadHold()) {
            forgetUnreadClearedForScopeLocked(scopeId)
        }
        return outcome
    }

    // #raft-architecture:#81: only an explicit or rewound Mark as Unread drops an active local read hold.
    // `ActivityLedgerFoldOutcome.Forget` (from a lagging `readState: { kind: "absent" }` answer right after
    // a conversation's very first v1 read) clears the ledger checkpoint and readSeq without wiping out an
    // active `readOverlay` hold (matching web `readStateSync.ts` `consumeReadStateSnapshot` on `absent`).
    private fun ActivityLedgerFoldOutcome.dropsReadHold(): Boolean =
        this is ActivityLedgerFoldOutcome.Events && ActivityLedgerFoldEvent.MarkUnread in events

    /**
     * #raft-architecture:#67 (Tenny f9020bd2): a live message that counts as unread on a listed row and is past what
     * the read held here covered is activity after the read: a served answer that has it ends the read hold (web
     * `inFlightReadHoldsAnswer`). Other served answers before the read's ack never do, so without this a newer
     * message would stay hidden behind the hold.
     */
    private fun noteLiveCountedForReadHoldLocked(
        message: Message,
        provenance: MessageSystemProvenance?,
        intent: SharedActivityIntent.ApplyRealtimeEvent,
        readingOnSight: Set<String>? = conversationsReadOnSight(),
    ) {
        val current = _state.value
        val owner = overlayOwner(current) ?: return
        if (!readOverlay.hasEntries(owner)) return
        val principalId = current.ownerUserId?.trim()?.takeIf { it.isNotBlank() } ?: return
        val snapshot = current.snapshot ?: return
        val seq = message.seq?.takeIf { it >= 0L }?.toString() ?: return
        val streamChannelId = message.channelId ?: message.threadChannelId ?: return
        val threadIndex = snapshot.threadRowIndex(streamChannelId)
        val row =
            if (threadIndex >= 0) {
                snapshot.items[threadIndex]
            } else {
                snapshot.items.firstOrNull { item -> item.isChannelOrDmRow() && item.channelId == message.channelId }
            } ?: return
        if (!readOverlay.contains(owner, row.key)) return
        val verdict =
            activityRowLiveVerdict(
                row = row,
                message = message,
                provenance = provenance,
                principalId = principalId,
                activityMuted = intent.activityMuted,
                readOnArrival =
                    isActiveActivityConversation(
                        streamChannelId.value,
                        readOnArrivalConversationId(intent.activeConversationId, snapshot, intent.event, readingOnSight),
                        snapshot,
                    ),
                peopleActivityRows = peopleActivityRowsOn(current.ownerServerId),
            )
        if (verdict.counts != true) return
        if (readOverlay.noteLiveCounted(owner, row.key, seq)) {
            diagnosticsLogger("activity_read_hold_live_counted key=${row.key} seq=$seq")
        }
    }

    private fun forgetUnreadClearedForScopeLocked(scopeId: String) {
        val owner = overlayOwner() ?: return
        readOverlay.forget(owner, "channel:$scopeId")
        readOverlay.forget(owner, "dm:$scopeId")
        readOverlay.forget(owner, "thread:$scopeId")
        jointRemoteReads.forget(scopeId)
    }

    /**
     * Web `consumeReadStateSnapshot` on an `absent` frontier: a served row says the server holds no read state
     * for its conversation (the cursor row deleted, e.g. access lost; the next one starts again from v1). The
     * checkpoint goes, so that v1 is accepted, and the row's read seq with it at the next fold. A stale
     * (`X-Raft-Stale`) answer judges nothing, nor does one for a conversation a newer read-state version was
     * accepted for (by any store) after the read started ([readMark]; web `supersededBySocket`): a first read
     * made meanwhile is not undone. A local read ack or send alone accepts no version: it does not stop the
     * clear. Flag off, nothing here: the checkpoint is Home's too.
     */
    private fun forgetAbsentReadStatesLocked(current: SharedActivityState, served: List<InboxItem>, readMark: Long) {
        if (!rowPositionOnLocked()) return
        val serverId = current.ownerServerId?.takeIf { it.isNotBlank() }?.let(::ServerId) ?: return
        val memberId = current.ownerUserId?.takeIf { it.isNotBlank() }?.let(::MemberId) ?: return
        served.forEach { item ->
            if (!item.readStateAbsent || !item.isActivityPositionRow()) return@forEach
            val scopeId = item.activityRowScopeId() ?: return@forEach
            if (perReceiverStateVersionStore.readStateAcceptedSince(serverId, memberId, ChannelId(scopeId), readMark)) return@forEach
            if (perReceiverStateVersionStore.clearReadStateCheckpoint(serverId, memberId, ChannelId(scopeId))) {
                diagnosticsLogger("activity_read_state_absent scopeId=$scopeId result=checkpoint_cleared")
            }
            rowPositions.forgetReadAck(scopeId)
            foldLedgerRead(scopeId, deferPendingLocalRead = false)
        }
    }

    private fun realtimeBackgroundRefreshWaitMillisLocked(): Long {
        val lastStartedAt = lastResetLoadStartedAtMillis ?: return 0L
        val interval =
            if (surfaceHiddenLocked()) {
                hiddenRealtimeBackgroundRefreshIntervalMillis ?: realtimeBackgroundRefreshIntervalMillis
            } else {
                realtimeBackgroundRefreshIntervalMillis
            }
        return (lastStartedAt + interval - nowMillis()).coerceAtLeast(0L)
    }

    private suspend fun awaitCurrentLoadIdle() {
        while (true) {
            val observed = synchronized(realtimeOwnerLock) { loadJob }
            observed?.join()
            if (synchronized(realtimeOwnerLock) { loadJob === observed }) return
        }
    }

    private suspend fun applyRealtimeSummaryEvent(
        event: RealtimeEvent,
        activeConversationId: String?,
        activityMuted: Boolean = false,
        primarySurfaceVisible: Boolean = true
    ) {
        if (event is PerReceiverReadStateChanged) {
            applyPerReceiverReadStateChanged(event)
            return
        }
        // A list off screen keeps the row too: the pull reaches it there as well.
        if (event is NotificationRetracted) {
            requestSyncPullForRetract(event)
            return
        }
        if (event is ActivityDoneUpdated) {
            val summaryIntent =
                SharedActivityIntent.ApplyRealtimeSummaryEvent(
                    event = event,
                    activeConversationId = activeConversationId,
                    activityMuted = activityMuted,
                    primarySurfaceVisible = primarySurfaceVisible,
                )
            val outcome = synchronized(realtimeOwnerLock) { applyActivityDoneUpdatedLocked(event, summaryIntent) }
            publishSettledPressedDone(outcome.settledPressedDone)
            outcome.reconcileJob?.start()
            return
        }
        if (event is MessageNew || event is ThreadUpdated) {
            // #raft-architecture:#67: resolve userId before locking, then run arrival-read enqueue,
            // single conversationsReadOnSight() snapshot, and hidden in-place / summary updates in ONE
            // realtimeOwnerLock critical section so a concurrent flush cannot drop before suppression records.
            val resolvedUserId = currentUserId()
            var preparedArrival: PreparedArrivalRead? = null
            synchronized(realtimeOwnerLock) {
                val readingOnSight = conversationsReadOnSight()
                preparedArrival = enqueueReadOnArrivalLocked(event, readingOnSight)
                val resolvedActiveConversationId =
                    readOnArrivalConversationId(activeConversationId, _state.value.snapshot, event, readingOnSight)
                noteLiveActivitySeqLocked(event)
                releaseDoneFrontierHoldForLiveEvent(event, _state.value)
                if (event is ThreadUpdated) {
                    val summaryIntent =
                        SharedActivityIntent.ApplyRealtimeSummaryEvent(
                            event = event,
                            activeConversationId = resolvedActiveConversationId,
                            activityMuted = activityMuted,
                            primarySurfaceVisible = primarySurfaceVisible,
                        )
                    applyThreadUpdatedToLatestRepliesLocked(event, resolvedActiveConversationId, summaryIntent, readingOnSight)
                }
                val ownsBadge = listOwnsBadgeLocked()
                if (primarySurfaceVisible || ownsBadge) {
                    val current = _state.value
                    val snapshot = current.snapshot
                    val currentUserId = resolvedUserId ?: current.ownerUserId?.trim()?.takeIf { it.isNotBlank() }
                    if (snapshot != null && currentUserId != null) {
                        val handledInPlace =
                            applyHiddenRealtimeInPlaceLocked(
                                event = event,
                                activeConversationId = activeConversationId,
                                resolvedActiveConversationId = resolvedActiveConversationId,
                                readingOnSight = readingOnSight,
                                activityMuted = activityMuted,
                                currentUserId = currentUserId,
                                arrivalHeld = preparedArrival?.held,
                            )
                        if (!handledInPlace) {
                            val rowPosition =
                                current.ownerServerId?.let { serverId -> inboxInPlaceEnabled(serverId) && inboxRowPositionEnabled(serverId) } == true
                            val peopleActivityRows = peopleActivityRowsOn(current.ownerServerId)
                            val sharedRule: ((Message) -> Boolean)? =
                                if (!rowPosition) {
                                    null
                                } else {
                                    { message ->
                                        snapshot.hiddenListMessageCounts(
                                            message = message,
                                            provenance = (event as? MessageNew)?.systemProvenance,
                                            principalId = currentUserId,
                                            activityMuted = activityMuted && event is MessageNew,
                                            activeConversationId = resolvedActiveConversationId,
                                            peopleActivityRows = peopleActivityRows,
                                        )
                                    }
                                }
                            val increment =
                                event.activitySummaryUnreadIncrement(snapshot, resolvedActiveConversationId, currentUserId, sharedRule) { seq ->
                                    realtimeCountedUnreadSeqs.add(seq).also {
                                        while (realtimeCountedUnreadSeqs.size > ActivityRealtimeCountedSeqLimit) {
                                            realtimeCountedUnreadSeqs.remove(realtimeCountedUnreadSeqs.first())
                                        }
                                    }
                                }
                            if (increment > 0) {
                                reduceState(
                                    SharedActivityIntent.ApplyRealtimeSummaryEvent(event, resolvedActiveConversationId, activityMuted, primarySurfaceVisible),
                                    current.copy(
                                        snapshot =
                                            snapshot.copy(
                                                totalUnreadCount = snapshot.totalUnreadCount + increment
                                            ),
                                        errorCode = null
                                    )
                                )
                            }
                        }
                    }
                }
            }
            preparedArrival?.start()
            return
        }
        if (
            event is SyncResumeResponse ||
            (event is RealtimeRefreshRequired && event.scope == RealtimeRefreshScope.Home)
        ) {
            synchronized(realtimeOwnerLock) {
                invalidateAllKnownFollowedThreadUnreadBaselinesLocked()
                inPlaceDriftCheck.clearAllPartialReads()
            }
        }
        val ownsBadge = synchronized(realtimeOwnerLock) { listOwnsBadgeLocked() }
        // Off the primary surface the shell used to send nothing; it still does nothing here unless
        // this list owns the badge (`inbox_row_position_v1`): then every live event reaches it.
        if (!primarySurfaceVisible && !ownsBadge) return
        if (ownsBadge && event is DirectMessageCreated && synchronized(realtimeOwnerLock) { syncInboxRowsOnLocked() }) {
            synchronized(realtimeOwnerLock) { requestSyncPullLocked("dm_new") }
            return
        }
        if (ownsBadge && event.rereadsHiddenOwnedList(_state.value.ownerServerId)) {
            if (event is ActivityChanged && ownActivityRequests.take(event.requestId)) {
                diagnosticsLogger("activity_changed_echo_skipped surface=hidden cause=${event.cause ?: "none"}")
                return
            }
            // An event the +1 path cannot count (the summary read it used to make is suppressed):
            // the list re-reads itself, throttled (hidden: the hidden window).
            synchronized(realtimeOwnerLock) { scheduleRealtimeBackgroundReconcileLocked(event.inboxRefreshTrigger()) }.start()
            return
        }
        val current = _state.value
        val snapshot = current.snapshot ?: return
        val currentUserId = currentUserId() ?: return
        val resolvedActiveConversationId =
            synchronized(realtimeOwnerLock) { readOnArrivalConversationId(activeConversationId, snapshot, event) }
        val rowPosition =
            current.ownerServerId?.let { serverId -> inboxInPlaceEnabled(serverId) && inboxRowPositionEnabled(serverId) } == true
        val peopleActivityRows = peopleActivityRowsOn(current.ownerServerId)
        val sharedRule: ((Message) -> Boolean)? =
            if (!rowPosition) {
                null
            } else {
                { message ->
                    snapshot.hiddenListMessageCounts(
                        message = message,
                        provenance = null,
                        principalId = currentUserId,
                        activityMuted = false,
                        activeConversationId = resolvedActiveConversationId,
                        peopleActivityRows = peopleActivityRows,
                    )
                }
            }
        val increment =
            synchronized(realtimeOwnerLock) {
                event.activitySummaryUnreadIncrement(snapshot, resolvedActiveConversationId, currentUserId, sharedRule) { seq ->
                    realtimeCountedUnreadSeqs.add(seq).also {
                        while (realtimeCountedUnreadSeqs.size > ActivityRealtimeCountedSeqLimit) {
                            realtimeCountedUnreadSeqs.remove(realtimeCountedUnreadSeqs.first())
                        }
                    }
                }
            }
        if (increment <= 0) return
        reduceState(
            SharedActivityIntent.ApplyRealtimeSummaryEvent(event, resolvedActiveConversationId, activityMuted, primarySurfaceVisible),
            current.copy(
                snapshot =
                    snapshot.copy(
                        totalUnreadCount = snapshot.totalUnreadCount + increment
                    ),
                errorCode = null
            )
        )
    }

    /**
     * Applies a live `message:new` / `thread:updated` directly to the loaded All list while
     * Activity is hidden (on Home/Chat tab), using the same per-row position rule as when visible.
     * Returns true when handled (patched in place, unchanged/skipped, single-row reread, or
     * deferred to coalesced `sync_inbox_rows` pull); false falls back to the legacy summary +1 path.
     */
    private fun applyHiddenRealtimeInPlaceLocked(
        event: RealtimeEvent,
        activeConversationId: String?,
        resolvedActiveConversationId: String?,
        readingOnSight: Set<String>?,
        activityMuted: Boolean,
        currentUserId: String,
        arrivalHeld: PendingArrivalRead? = null,
    ): Boolean {
        if (!rowPositionOnLocked()) return false
        val snapshot = _state.value.snapshot ?: return false
        val intent =
            SharedActivityIntent.ApplyRealtimeEvent(
                event = event,
                allowLocalPatch = !activityMuted,
                activeConversationId = activeConversationId,
                activityMuted = activityMuted,
            )
        val inPlace =
            InPlaceUnreadContext(
                currentUserId,
                resolvedActiveConversationId,
                acceptedReadThroughLocked(_state.value),
                readOnArrivalSeqsLocked()
            )
        val patch =
            when (event) {
                is MessageNew ->
                    applyLiveByPositionLocked(
                        event.message,
                        event.systemProvenance,
                        intent,
                        inPlace,
                        InboxRefreshTrigger.MessageNew,
                        arrivalHeld = arrivalHeld,
                    )
                is ThreadUpdated -> applyThreadUpdatedByPositionLocked(event, intent, inPlace, arrivalHeld = arrivalHeld)
                else -> null
            }
        return when (patch) {
            RealtimeRowPatch.Patched,
            RealtimeRowPatch.Unchanged,
            RealtimeRowPatch.RowReread -> {
                val seq =
                    when (event) {
                        is MessageNew -> event.message.seq
                        is ThreadUpdated -> event.latestReply?.seq
                        else -> null
                    }
                if (seq != null && seq >= 0L) {
                    realtimeCountedUnreadSeqs.add(seq)
                    while (realtimeCountedUnreadSeqs.size > ActivityRealtimeCountedSeqLimit) {
                        realtimeCountedUnreadSeqs.remove(realtimeCountedUnreadSeqs.first())
                    }
                }
                true
            }
            RealtimeRowPatch.Absent,
            null -> {
                if (!syncInboxRowsOnLocked()) return false
                noteInPlaceAbsentLocked(event)
                rememberAbsentLiveLocked(intent, readingOnSight)
                requestSyncPullLocked(if (event is ThreadUpdated) "thread_reply_absent" else "message_absent")
                true
            }
            RealtimeRowPatch.NeedsRead,
            RealtimeRowPatch.ReplyGapRead -> false
        }
    }

    private suspend fun applyPerReceiverReadStateChanged(event: PerReceiverReadStateChanged) {
        val session = authStore.readSession() ?: return
        val serverId = session.currentServerId?.takeIf { it.isNotBlank() }?.let(::ServerId) ?: return
        if (event.serverId != null && event.serverId != serverId) return
        val memberId = session.user.id.trim().takeIf { it.isNotBlank() }?.let(::MemberId) ?: return
        var acceptedHere = false
        val reconcileJobs = mutableListOf<Job>()
        // Web noteInPlaceReadState: the next drift check of these rows says a read state came.
        synchronized(realtimeOwnerLock) {
            event.scopes.forEach {
                inPlaceDriftCheck.noteReadState(it.scopeId.value, it.maxReadSeq)
                selectedReadFollowups[it.scopeId.value]?.readStateArrived = true
                if (!it.markedUnread) {
                    it.maxReadSeq?.let { seq ->
                        triggerDeferredSyncRowAckRecheckLocked(it.scopeId.value, seq)
                        traceJointRemoteReadReceivedLocked(it.scopeId.value, seq, ActivityJointRemoteReadSource.Realtime)
                    }
                }
            }
        }
        event.scopes.forEach { readScope ->
            val productionOwner =
                readReceiptOwnerFactory
                    ?.invoke(serverId.value, memberId.value)
                    ?.toReadStateV1ProductionOwner()
            if (productionOwner != null) {
                val disposition =
                    readStateV1Canary?.applyOwnerRealtime(
                        owner = productionOwner,
                        channelId = readScope.scopeId.value,
                        readStateVersion = readScope.readStateVersion,
                        maxReadSeq = readScope.maxReadSeq,
                    )
                if (disposition != null && disposition !is ReadStateV1ProductionDisposition.Legacy) {
                    return@forEach
                }
            }
            synchronized(realtimeOwnerLock) {
                val maxReadSeq = readScope.maxReadSeq ?: return@forEach
                val result =
                    perReceiverStateVersionStore.applyOrObserveReadStateFact(
                        serverId = serverId,
                        memberId = memberId,
                        scopeId = readScope.scopeId,
                        incomingVersion = readScope.readStateVersion,
                        incomingMaxReadSeq = maxReadSeq
                    )
                diagnosticsLogger(
                    "activity_read_state_apply serverId=${serverId.value} scopeId=${readScope.scopeId.value} " +
                        "version=${readScope.readStateVersion} maxReadSeq=$maxReadSeq result=${result.name.lowercase()}"
                )
                // Web foldLedgerReadByPosition (botiverse/slock #15307): the row's read seq follows the read state
                // the ledger holds, also when Home took the fact first; a cursor moved back with no flag (a
                // counted Mark as Unread elsewhere) is a Mark as Unread too.
                if (result == PerReceiverReadStateFactResult.Accepted || result == PerReceiverReadStateFactResult.Current) {
                    invalidateKnownFollowedThreadUnreadBaselineLocked(readScope.scopeId.value)
                    if (result == PerReceiverReadStateFactResult.Accepted) {
                        acceptedHere = true
                    }
                    val foldOutcome =
                        rowPositions.foldLedgerRead(
                            readScope.scopeId.value,
                            perReceiverStateVersionStore.readReadStateCheckpoint(serverId, memberId, readScope.scopeId)
                                .takeIf { it.version > 0L }
                                ?.let { ActivityLedgerReadState(maxReadSeq = it.maxReadSeq, readStateVersion = it.version) },
                            markedUnread = readScope.markedUnread,
                            deferRewindForPendingLocalRead =
                                !readScope.markedUnread && hasPendingLocalReadLocked(readScope.scopeId.value),
                        )
                    if (readScope.markedUnread || foldOutcome.dropsReadHold()) {
                        forgetUnreadClearedForScopeLocked(readScope.scopeId.value)
                    }
                    // Home and Activity share PerReceiverStateVersionStore and SharedHomeShellStore
                    // dispatches to Home first, so Activity regularly observes Current for a fresh
                    // remote read. Project the read locally on Current too (projectRemoteReadLocked
                    // is idempotent when the row is already cleared). A marked-unread fact is a mark,
                    // not a read, so it must not project a read over the row.
                    if (!readScope.markedUnread) {
                        markLatestRepliesSeenForChannelLocked(
                            channelId = readScope.scopeId,
                            intent = SharedActivityIntent.ApplyRealtimeEvent(event),
                        )
                        noteJointRemoteReadLocked(
                            readScope.scopeId.value,
                            maxReadSeq,
                            readScope.readStateVersion,
                            ActivityJointRemoteReadSource.Realtime
                        )
                        projectRemoteReadLocked(
                            channelId = readScope.scopeId.value,
                            maxReadSeq = maxReadSeq,
                            intent = SharedActivityIntent.ApplyRealtimeEvent(event),
                            markedUnread = false,
                        )?.let(reconcileJobs::add)
                    }
                    // botiverse/slock #11795: the fact's "marked unread" flag, also at the version already
                    // held (Home shares these checkpoints and may have taken the fact first).
                    projectRemoteMarkedUnreadLocked(
                        channelId = readScope.scopeId.value,
                        markedUnread = readScope.markedUnread,
                        intent = SharedActivityIntent.ApplyRealtimeEvent(event)
                    )?.let(reconcileJobs::add)
                }
            }
        }
        reconcileJobs.forEach(Job::start)
        if (acceptedHere) onUnreadCountsChanged()
    }

    /**
     * Cross-device / cross-tab read (web applyReadStateUpdate ->
     * inboxStore.applyReadStateProjection, botiverse/slock 1bb70cbeb
     * applyReadStateUpdate.ts:8-30, inboxStore.ts:1666-1707). Web projects a
     * read only when it can prove what it covers; here that proof is the row's
     * own authority frontier (`readState.latestActivity.seq`, same read-state
     * domain as `maxReadSeq`). A covered row is cleared (and leaves Unread)
     * with a read hold so a lagging refresh cannot resurrect it; a row the read
     * may not fully cover gets a throttled canonical reconcile instead.
     */
    private fun projectRemoteReadLocked(
        channelId: String,
        maxReadSeq: Long,
        intent: SharedActivityIntent,
        markedUnread: Boolean = false,
        source: ActivityJointRemoteReadSource = ActivityJointRemoteReadSource.Realtime,
    ): Job? {
        projectRemoteReadByPositionLocked(channelId, maxReadSeq, intent)?.let { cleared ->
            // The read is persisted: the hold keeps a lagging answer from bringing the rows back, up to the read's
            // own seq only (an @ applied past it stays lit through the next answers, #raft-architecture:#67).
            val remoteReadOwner = overlayOwner()
            readOverlay.confirmAll(
                remoteReadOwner,
                rememberUnreadCleared(remoteReadOwner, cleared.rows, readSeq = maxReadSeq, mentionKeptKeys = cleared.mentionKeptKeys)
            )
            return null
        }
        val current = _state.value
        val snapshot = current.snapshot ?: return null
        // #raft-architecture:#67: a row with only an @ on a line the unread does not count is read too: a
        // read that reaches the @ clears it (web conversationReadInboxItem `uncountedMention`).
        val matching =
            snapshot.items.filter { item ->
                (item.unreadCount > 0 || item.hasUncountedMention) && item.readReceiptChannelId()?.value == channelId
            }
        if (matching.isEmpty()) {
            val unlisted = snapshot.items.none { item -> item.readReceiptChannelId()?.value == channelId }
            return if (
                !markedUnread &&
                unlisted &&
                !hasLocalReadOverlayForChannelLocked(current, channelId) &&
                current.mayHaveUnlistedUnread(snapshot)
            ) {
                scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.RemoteReadOffpage)
            } else {
                null
            }
        }
        val readSeq = maxReadSeq.takeIf { it >= 0L }?.toString()
        val (covered, uncovered) =
            matching.partition { item ->
                // #raft-architecture:#67 (Tenny 0fef0874 / 7cdd3eae, slock#19239): a remote read carries
                // only maxReadSeq (no message id or time), so a joint row is never cleared by seq; it stays
                // uncovered and is re-read so the server answer settles both unreadCount and @.
                if (item.isJointActivityRow()) {
                    false
                } else {
                    val frontier = item.readStateLatestActivitySeq?.takeIf(::isCanonicalActivitySeq)
                    frontier != null && compareActivitySeq(readSeq, frontier) >= 0
                }
            }
        if (covered.isNotEmpty()) {
            val coveredKeys = covered.mapTo(mutableSetOf(), InboxItem::key)
            // #raft-architecture:#67: the read clears the count; it clears the @ only when it reaches the
            // newest message the row is known to hold (a live @ applied past its frontier stays lit).
            val mentionKeptKeys =
                covered.filterNot { item -> coversRowMentionThroughLocked(maxReadSeq, item) }.mapTo(mutableSetOf(), InboxItem::key)
            // The read is already persisted server-side: start the hold now. It reaches no further than the read
            // went, and keeps the @ it left lit: a later answer does not take that @ (#raft-architecture:#67).
            val remoteReadOwner = overlayOwner(current)
            covered.forEach { item ->
                item.activityRowScopeId()?.let(inPlaceDriftCheck::clearPartialReadPending)
            }
            readOverlay.confirmAll(
                remoteReadOwner,
                rememberUnreadCleared(remoteReadOwner, covered, readSeq = maxReadSeq, mentionKeptKeys = mentionKeptKeys)
            )
            val keepsRows = current.selectedFilter.keepsReadActivityRows()
            val items =
                snapshot.items.mapNotNull { item ->
                    when {
                        item.key !in coveredKeys -> item
                        item.key in mentionKeptKeys ->
                            item.copy(unreadCount = 0, firstUnreadMessageId = null)
                        current.keepsReadRow(item.key) ->
                            item.copy(unreadCount = 0, firstUnreadMessageId = null, hasMention = false)
                        else -> null
                    }
                }
            reduceState(
                intent,
                current.copy(
                    snapshot =
                        snapshot.copy(
                            items = items,
                            totalCount = if (keepsRows) snapshot.totalCount else maxOf(0, snapshot.totalCount - (covered.size - mentionKeptKeys.size)),
                            totalUnreadCount = maxOf(0, snapshot.totalUnreadCount - covered.sumOf(InboxItem::unreadCount))
                        )
                )
            )
        }
        // #raft-architecture:#81 (case 4): a Joint row the read names is re-read alone (`?ids=`), repeats coalesced, not
        // left to the throttled list re-read (2.5 s window, 30 s while the list is hidden; AndyLok: read on iOS, the
        // Android row stayed unread 13.7 s past the sync that brought the read). It is still never cleared by seq.
        val listReread =
            uncovered.filter { item ->
                val scopeId = item.activityRowScopeId()
                if (!item.isJointActivityRow()) {
                    val frontier = item.readStateLatestActivitySeq?.takeIf(::isCanonicalActivitySeq)
                    if (scopeId != null && item.unreadCount > 0 && readSeq != null &&
                        frontier != null && compareActivitySeq(readSeq, frontier) < 0
                    ) {
                        inPlaceDriftCheck.notePartialReadPending(scopeId, maxReadSeq)
                    }
                    return@filter true
                }
                if (scopeId == null) {
                    traceJointRemoteReadLocked(item, ActivityJointRemoteReadOutcome.Deferred, source, maxReadSeq, ActivityJointRemoteReadDeferReason.ListReconcile)
                    return@filter true
                }
                traceJointRemoteReadLocked(item, ActivityJointRemoteReadOutcome.Deferred, source, maxReadSeq, ActivityJointRemoteReadDeferReason.RowReread)
                requestJointRemoteReadRereadLocked(scopeId, ActivityJointRemoteReadAsk(maxReadSeq, source))
                false
            }
        diagnosticsLogger(
            "activity_read_state_patch scopeId=$channelId maxReadSeq=$maxReadSeq " +
                "projected=${covered.size} reconcile=${listReread.isNotEmpty()} joint_reread=${uncovered.size - listReread.size}"
        )
        return if (listReread.isNotEmpty()) scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.RemoteReadOffpage) else null
    }

    /** #proj-mobile:#740: keeps the read for the answers to come, unless [scopeId] is listed as a row that is not Joint. */
    private fun noteJointRemoteReadLocked(scopeId: String, maxReadSeq: Long, version: Long, source: ActivityJointRemoteReadSource) {
        val row = _state.value.snapshot?.items?.firstOrNull { it.activityRowScopeId() == scopeId }
        if (row == null || row.isJointActivityRow()) jointRemoteReads.note(scopeId, maxReadSeq, version, source)
    }

    /** #raft-architecture:#81 (case 4): a remote read for [scopeId] reached this client: one `received` per listed Joint row. */
    private fun traceJointRemoteReadReceivedLocked(scopeId: String, maxReadSeq: Long, source: ActivityJointRemoteReadSource) {
        val rows = _state.value.snapshot?.items ?: return
        rows.filter { it.isJointActivityRow() && it.readReceiptChannelId()?.value == scopeId }
            .forEach { row -> traceJointRemoteReadLocked(row, ActivityJointRemoteReadOutcome.Received, source, maxReadSeq, reason = null) }
    }

    private fun traceJointRemoteReadLocked(
        row: InboxItem,
        outcome: ActivityJointRemoteReadOutcome,
        source: ActivityJointRemoteReadSource,
        maxReadSeq: Long,
        reason: ActivityJointRemoteReadDeferReason?,
        unreadAfter: Int? = null,
        answer: ActivityJointRemoteReadAnswer? = null,
    ) {
        val serverId = _state.value.ownerServerId ?: return
        val event =
            ActivityJointRemoteRead(
                entityId = row.key,
                outcome = outcome,
                source = source,
                readSeq = maxReadSeq,
                rowFrontier = row.readStateLatestActivitySeq?.takeIf(::isCanonicalActivitySeq),
                unreadBefore = row.unreadCount,
                reason = reason,
                unreadAfter = unreadAfter,
                answer = answer,
                timestampMillis = nowEpochMillis(),
            )
        // The row as shown when this happened (#proj-mobile:#740); `applied` adds the answer as served.
        diagnosticsLogger(
            "activity_joint_remote_read entity=${row.key} outcome=${outcome.wireValue} ${event.outcomeDetail()} " +
                "row_msg=${row.activityOverlayMarker().anchor?.value ?: "-"} row_seq=${row.latestActivitySeq ?: "-"} " +
                "row_read_version=${row.readStateVersion ?: "-"}"
        )
        jointRemoteReadSink(serverId, event)
    }

    /**
     * botiverse/slock #11795: an accepted read state's "marked unread" flag on this scope's rows. A mark
     * shows the dot on a row with no count; a newer read state without it clears the dot, and in a
     * filter that drops read rows a row left with nothing unread leaves (unless retained this visit).
     * A mark for a scope Unread does not list yet asks for a background reconcile.
     */
    private fun projectRemoteMarkedUnreadLocked(
        channelId: String,
        markedUnread: Boolean,
        intent: SharedActivityIntent
    ): Job? {
        val current = _state.value
        val snapshot = current.snapshot ?: return null
        val matching = snapshot.items.filter { item -> item.readReceiptChannelId()?.value == channelId }
        if (matching.isEmpty()) {
            return if (markedUnread && current.selectedFilter == InboxFilter.Unread) {
                scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.RemoteReadOffpage)
            } else {
                null
            }
        }
        if (matching.all { it.markedUnread == markedUnread }) return null
        var removed = 0
        val items =
            snapshot.items.mapNotNull { item ->
                when {
                    item.readReceiptChannelId()?.value != channelId || item.markedUnread == markedUnread -> item
                    !markedUnread && item.unreadCount <= 0 && !current.keepsReadRow(item.key) -> {
                        removed += 1
                        null
                    }
                    else -> item.copy(markedUnread = markedUnread)
                }
            }
        diagnosticsLogger("activity_marked_unread_patch scopeId=$channelId marked=$markedUnread removed=$removed")
        reduceState(
            intent,
            current.copy(
                snapshot =
                    snapshot.copy(
                        items = items,
                        totalCount = (snapshot.totalCount - removed).coerceAtLeast(0)
                    )
            )
        )
        return null
    }

    @RaftCoreInternalApi fun applyReadStateV1Projection(owner: ReadStateV1ProductionOwner, fact: ReadStateV1Fact) {
        scope.raftRunOnStoreScope {
            applyReadStateV1ProjectionOnStore(owner, fact)
        }
    }

    private fun applyReadStateV1ProjectionOnStore(owner: ReadStateV1ProductionOwner, fact: ReadStateV1Fact) {
        val reconcileJob = synchronized(realtimeOwnerLock) {
            val current = _state.value
            val serverId = current.ownerServerId ?: return@synchronized null
            val userId = current.ownerUserId ?: return@synchronized null
            val currentOwner =
                readReceiptOwnerFactory
                    ?.invoke(serverId, userId)
                    ?.toReadStateV1ProductionOwner()
                    ?: return@synchronized null
            if (currentOwner != owner) return@synchronized null
            diagnosticsLogger(
                "activity_read_state_patch result=durable_v1_projection scopeId=${fact.channelId} " +
                    "version=${fact.readStateVersion} maxReadSeq=${fact.maxReadSeq}"
            )
            invalidateKnownFollowedThreadUnreadBaselineLocked(fact.channelId)
            // This path keeps its own versions (not the checkpoint the ledger fold reads): its cursor is the
            // conversation's read seq, lower too.
            selectedReadFollowups[fact.channelId]?.readStateArrived = true
            triggerDeferredSyncRowAckRecheckLocked(fact.channelId, fact.maxReadSeq)
            rowPositions.setReadCursor(fact.channelId, fact.maxReadSeq.takeIf { it >= 0L }?.toString())
            traceJointRemoteReadReceivedLocked(fact.channelId, fact.maxReadSeq, ActivityJointRemoteReadSource.DurableV1)
            noteJointRemoteReadLocked(fact.channelId, fact.maxReadSeq, fact.readStateVersion, ActivityJointRemoteReadSource.DurableV1)
            projectRemoteReadLocked(
                channelId = fact.channelId,
                maxReadSeq = fact.maxReadSeq,
                source = ActivityJointRemoteReadSource.DurableV1,
                intent =
                    SharedActivityIntent.ApplyRealtimeEvent(
                        PerReceiverReadStateChanged(
                            serverId = ServerId(serverId),
                            scopes =
                                listOf(
                                    PerReceiverReadStateScope(
                                        scopeId = ChannelId(fact.channelId),
                                        maxReadSeq = fact.maxReadSeq,
                                        readStateVersion = fact.readStateVersion
                                    )
                                )
                        )
                    )
            )
        }
        // ReadStateV1ProductionCanary already fans every durable projection out directly to Home
        // stores alongside Activity; calling onUnreadCountsChanged() here loops Home hydrates
        // (`Current` -> completePreparedPublication -> Activity projection -> ForegroundRefresh).
        reconcileJob?.start()
    }

    @RaftCoreInternalApi fun requestReadStateV1Rebaseline(owner: ReadStateV1ProductionOwner, channelId: String) {
        val reconcileJob = synchronized(realtimeOwnerLock) {
            val current = _state.value
            val serverId = current.ownerServerId ?: return@synchronized null
            val userId = current.ownerUserId ?: return@synchronized null
            val currentOwner =
                readReceiptOwnerFactory
                    ?.invoke(serverId, userId)
                    ?.toReadStateV1ProductionOwner()
                    ?: return@synchronized null
            if (currentOwner != owner) return@synchronized null
            invalidateKnownFollowedThreadUnreadBaselineLocked(channelId)
            diagnosticsLogger("activity_read_state_patch result=rebaseline_requested scopeId=$channelId")
            // Home receives SharedHomeIntent.ForegroundRefresh directly from onRebaseline; reconcile
            // Activity's own inbox snapshot instead of bouncing onUnreadCountsChanged() back to Home.
            scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.Other)
        }
        reconcileJob?.start()
    }

    /**
     * Ticket 67609860: a visible-route Refresh (resume, re-entry, page did appear) shows the header
     * indicator only when the rows shown were last read [ActivityHeaderRefreshStaleAfterMillis]
     * ago or never; a re-entry right after a load or realtime refresh revalidates silently.
     */
    private fun shownRowsAreOld(): Boolean {
        val lastReadAt = synchronized(realtimeOwnerLock) { lastRowsReadAtEpochMillis } ?: return true
        return nowEpochMillis() - lastReadAt >= ActivityHeaderRefreshStaleAfterMillis
    }

    /**
     * [headerIndicator]: this refresh may show the header's top-right indicator
     * ([SharedActivityState.headerRefreshing]). Only the open / server or filter switch / visible
     * Refresh over old rows pass it; background loads (realtime, sync, stale recovery) and the
     * store's own corrective refreshes never show it, and a pull shows only the pull spinner.
     */
    private fun load(
        refresh: Boolean,
        pullRefresh: Boolean = false,
        backgroundRefresh: Boolean = false,
        headerIndicator: Boolean = false,
        freshnessCatchUp: Boolean = false,
        visibilityRefresh: Boolean = false,
        supersedeInFlight: Boolean = false,
        intent: SharedActivityIntent,
        /** Why the first page is read; sent as `X-Raft-Fetch-Reason` (see [InboxFetchReason]). */
        fetchReason: InboxFetchReason? = null,
        /** What asked for a realtime-fallback read; sent as `X-Raft-Fetch-Trigger` (see [InboxRefreshTrigger]). */
        fetchTrigger: InboxRefreshTriggerCount? = null
    ): Pair<Job, CompletableDeferred<Boolean>>? {
        var shouldStart = false
        val handle =
            synchronized(realtimeOwnerLock) {
                val current = _state.value
                val inFlightLoad = loadJob?.takeUnless { job -> job.isCompleted }
                val isSilentPull = intent == SharedActivityIntent.SilentPull
                if (!isSilentPull && !supersedeInFlight && backgroundRefresh && inFlightLoad != null) return@synchronized null
                if (backgroundRefresh && !appForeground.value) {
                    // No inbox read in the background (stale recovery, reconcile): one is owed for the return.
                    realtimeReconcileOwedOnForeground = true
                    diagnosticsLogger("store_load domain=activity phase=deferred reason=app_background")
                    return@synchronized null
                }
                var silentPullSupersededInFlight = false
                if (isSilentPull && inFlightLoad != null) {
                    val (supersedeReason, inFlightAgeMillis) = silentPullSupersedeDecisionLocked(current)
                    if (supersedeReason == null) {
                        if (current.snapshot != null && !current.silentPullRefreshing) {
                            _state.update { state -> state.copy(silentPullRefreshing = true) }
                        }
                        diagnosticsLogger(
                            "store_load domain=activity phase=silent_pull_joined generation=$loadGeneration " +
                                "inFlightAgeMs=$inFlightAgeMillis"
                        )
                        return@synchronized loadOutcome?.let { inFlightLoad to it }
                    }
                    silentPullSupersededInFlight = true
                    diagnosticsLogger(
                        "store_load domain=activity phase=silent_pull_supersedes reason=$supersedeReason " +
                            "generation=$loadGeneration inFlightAgeMs=${inFlightAgeMillis ?: -1}"
                    )
                }
                if (pullRefresh && inFlightLoad != null) {
                    // Hands f6c3f3a6: a pull over a visible refresh still in flight joins it and
                    // shows the pull spinner, instead of throwing the pages it already read away.
                    val inFlightAgeMillis = foregroundResetLoadStartedAtMillis?.let { startedAt -> nowMillis() - startedAt }
                    val supersedeReason =
                        when {
                            inFlightAgeMillis == null -> "not_visible_refresh"
                            current.snapshot == null -> "no_rows"
                            inFlightAgeMillis >= ActivityPullJoinsInFlightRefreshWindowMillis -> "stale_in_flight"
                            else -> null
                        }
                    if (supersedeReason == null) {
                        pullJoinedGeneration = loadGeneration
                        reduceState(intent, current.copy(refreshing = true, pullRefreshing = true))
                        diagnosticsLogger(
                            "store_load domain=activity phase=pull_joined generation=$loadGeneration " +
                                "inFlightAgeMs=$inFlightAgeMillis"
                        )
                        return@synchronized loadOutcome?.let { inFlightLoad to it }
                    }
                    diagnosticsLogger(
                        "store_load domain=activity phase=pull_supersedes reason=$supersedeReason " +
                            "generation=$loadGeneration inFlightAgeMs=${inFlightAgeMillis ?: -1}"
                    )
                }
                if (refresh && !pullRefresh && !supersedeInFlight && intent == SharedActivityIntent.Refresh && inFlightLoad != null) {
                    // Keyed on the job, not on loading/refreshing: those flags are only set once
                    // the launched load has read the session, so a same-frame second Refresh used
                    // to cancel and restart the first.
                    val inFlightAgeMillis = foregroundResetLoadStartedAtMillis?.let { startedAt -> nowMillis() - startedAt }
                    if (activityRefreshJoinsInFlightLoad(inFlightAgeMillis, refreshCoalesceWindowMillis)) {
                        val needsCatchUp = freshnessCatchUp && current.snapshot != null && !current.catchUpRefreshing
                        val needsVisibility = visibilityRefresh && current.snapshot != null && !current.visibilityRefreshing
                        if (needsCatchUp || needsVisibility) {
                            _state.update { state ->
                                state.copy(
                                    catchUpRefreshing = state.catchUpRefreshing || needsCatchUp,
                                    visibilityRefreshing = state.visibilityRefreshing || needsVisibility,
                                )
                            }
                        }
                        diagnosticsLogger(
                            "store_load domain=activity phase=coalesced intent=refresh " +
                                "generation=$loadGeneration inFlightAgeMs=$inFlightAgeMillis"
                        )
                        return@synchronized loadOutcome?.let { inFlightLoad to it }
                    }
                    if (inFlightAgeMillis != null) {
                        diagnosticsLogger(
                            "store_load domain=activity phase=supersede_stale intent=refresh " +
                                "generation=$loadGeneration inFlightAgeMs=$inFlightAgeMillis"
                        )
                    }
                }
                if (!refresh && (current.loading || current.refreshing || current.loadingMore || !current.hasMore)) {
                    return@synchronized null
                }
                val effectiveBackgroundRefresh =
                    backgroundRefresh && !(isSilentPull && current.snapshot == null)
                val generation = ++loadGeneration
                listReadMark = perReceiverStateVersionStore.readStateAcceptMark()
                loadFetchLabel = fetchReason to fetchTrigger
                val startedAtMillis = nowMillis()
                if (refresh) {
                    loadResumed = foregroundReturnUnread
                    foregroundReturnUnread = false
                    lastResetLoadStartedAtMillis = startedAtMillis
                    resetLoadsStarted += 1
                }
                foregroundResetLoadStartedAtMillis = startedAtMillis.takeIf { refresh && !effectiveBackgroundRefresh }
                inFlightResetLoadStartedAtMillis = startedAtMillis.takeIf { refresh }
                if (
                    (silentPullSupersededInFlight || (supersedeInFlight && inFlightLoad != null)) &&
                    effectiveBackgroundRefresh &&
                    (current.loading || current.refreshing || current.headerRefreshAllowed || current.pullRefreshing || current.loadingMore)
                ) {
                    reduceState(
                        intent,
                        current.copy(
                            loading = false,
                            refreshing = false,
                            headerRefreshAllowed = false,
                            pullRefreshing = false,
                            loadingMore = false,
                        ),
                    )
                }
                loadJob?.cancel()
                loadOutcome?.complete(false)
                val outcome = CompletableDeferred<Boolean>()
                loadOutcome = outcome
                // This load owns the background, catch-up, silent-pull, and visibility flags now:
                // a superseded load's clean-up below is fenced off by the generation.
                val backgroundRefreshing = refresh && effectiveBackgroundRefresh && _state.value.snapshot != null
                val catchUpRefreshing = refresh && freshnessCatchUp && _state.value.snapshot != null
                val silentPullRefreshing = refresh && isSilentPull && _state.value.snapshot != null
                val visibilityRefreshing =
                    refresh && visibilityRefresh && !pullRefresh && !effectiveBackgroundRefresh && _state.value.snapshot != null
                if (
                    _state.value.backgroundRefreshing != backgroundRefreshing ||
                    _state.value.catchUpRefreshing != catchUpRefreshing ||
                    _state.value.silentPullRefreshing != silentPullRefreshing ||
                    _state.value.visibilityRefreshing != visibilityRefreshing
                ) {
                    _state.update { state ->
                        state.copy(
                            backgroundRefreshing = backgroundRefreshing,
                            catchUpRefreshing = catchUpRefreshing,
                            silentPullRefreshing = silentPullRefreshing,
                            visibilityRefreshing = visibilityRefreshing,
                        )
                    }
                }
                val showsHeaderIndicator = refresh && headerIndicator && !pullRefresh && !effectiveBackgroundRefresh
                shouldStart = true
                scope.launch(start = CoroutineStart.LAZY) {
                    var loadSucceeded = false
                    val startedAt = TimeSource.Monotonic.markNow()
                    val previous = _state.value
                    var filter = previous.selectedFilter
                    var refreshLimit = SharedActivityPageSize
                    var ownerChangedForLoad = false
                    try {
                        logActivityLoadStart(
                            refresh = refresh,
                            pullRefresh = pullRefresh,
                            backgroundRefresh = effectiveBackgroundRefresh,
                            headerIndicator = showsHeaderIndicator,
                            filter = filter,
                            generation = generation
                        )
                        val session = authStore.readSession()
                        if (session == null) {
                            synchronized(realtimeOwnerLock) {
                                if (!effectiveBackgroundRefresh) setLoadError("unauthenticated", append = !refresh)
                            }
                            logActivityLoad(
                                result = "error",
                                code = "unauthenticated",
                                refresh = refresh,
                                append = !refresh,
                                filter = filter,
                                backgroundRefresh = effectiveBackgroundRefresh,
                                durationMs = startedAt.elapsedNow().inWholeMilliseconds,
                                generation = generation,
                                pullRefresh = pullRefresh
                            )
                            return@launch
                        }
                        val serverId = session.currentServerId?.let(::ServerId)
                        if (serverId == null) {
                            synchronized(realtimeOwnerLock) {
                                if (!effectiveBackgroundRefresh) setLoadError("server_missing", append = !refresh)
                            }
                            logActivityLoad(
                                result = "error",
                                code = "server_missing",
                                refresh = refresh,
                                append = !refresh,
                                filter = filter,
                                backgroundRefresh = effectiveBackgroundRefresh,
                                durationMs = startedAt.elapsedNow().inWholeMilliseconds,
                                generation = generation,
                                pullRefresh = pullRefresh
                            )
                            return@launch
                        }
                        val userId = session.user.id
                        val server = session.servers.firstOrNull { it.id == serverId.value }?.toServerSummary()
                        if (server == null) {
                            synchronized(realtimeOwnerLock) {
                                if (!effectiveBackgroundRefresh) setLoadError("server_missing", append = !refresh)
                            }
                            // task #436: this exit previously logged nothing. After a start
                            // line, silence is read as "never terminated" — the stuck
                            // signature — so an unlogged exit makes the diagnostic
                            // manufacture the very false positive it exists to rule out.
                            logActivityLoad(
                                result = "error",
                                code = "server_missing",
                                refresh = refresh,
                                append = !refresh,
                                filter = filter,
                                backgroundRefresh = effectiveBackgroundRefresh,
                                durationMs = startedAt.elapsedNow().inWholeMilliseconds,
                                generation = generation,
                                pullRefresh = pullRefresh
                            )
                            return@launch
                        }
                        synchronized(realtimeOwnerLock) {
                            val stateBeforeOwner = _state.value
                            val ownerChanged =
                                stateBeforeOwner.ownerServerId?.let { it != serverId.value } == true ||
                                    stateBeforeOwner.ownerUserId?.let { it != userId } == true
                            ownerChangedForLoad = ownerChanged
                            if (ownerChanged) {
                                stateBeforeOwner.ownerServerId?.let { previousServerId ->
                                    replyThreadFreshnessLedger.invalidateServer(
                                        previousServerId,
                                        cause = "activity_server_switch",
                                    )
                                }
                                clearRealtimeHighWaterLocked()
                                resetRealtimeCatchUpLocked()
                                pressedDoneAwaitingPosition.clear()
                                latestLiveActivitySeqByScope.clear()
                                resetSelectedReadFollowupsLocked()
                                resetSyncRowArrivalReadDeferralsLocked()
                                inPlaceDriftCheck.clear()
                                silentPullGateOwnerToken += 1L
                                silentPullJob?.cancel()
                                silentPullJob = null
                                silentPullGate.reset()
                                presentationStore.clear()
                                freshFilterReadAtMillis.clear()
                            }
                            val stateForOwner =
                                if (ownerChanged) {
                                    // Web registerServerReset (slock #11383) starts the new
                                    // server on its last Activity filter (All when none).
                                    filter = rememberedFilter(serverId.value)
                                    SharedActivityState(selectedFilter = filter)
                                } else if (stateBeforeOwner.isUnboundStart()) {
                                    // The first load binds the store: it opens on the server's
                                    // last Activity filter, not the default All.
                                    filter = rememberedFilter(serverId.value)
                                    stateBeforeOwner.copy(selectedFilter = filter)
                                } else {
                                    stateBeforeOwner
                                }
                            refreshLimit =
                                minOf(
                                    SharedActivityRefreshPageLimit,
                                    maxOf(
                                        SharedActivityPageSize,
                                        stateForOwner.nextOffset ?: 0,
                                        stateForOwner.items.size
                                    )
                                )
                            reduceState(
                                intent,
                                stateForOwner.copy(
                                    ownerServerId = serverId.value,
                                    ownerUserId = userId
                                )
                            )
                            val stateBeforeRequest = _state.value
                            val stateWithLocalProfiles =
                                if (refresh && stateBeforeRequest.snapshot != null) {
                                    stateBeforeRequest.copy(
                                        senderProfiles = stateBeforeRequest.senderProfiles + currentSenderProfiles(serverId)
                                    )
                                } else {
                                    stateBeforeRequest
                                }
                            if (effectiveBackgroundRefresh) {
                                reduceState(intent, stateWithLocalProfiles)
                            } else {
                                reduceState(
                                    intent,
                                    stateWithLocalProfiles.copy(
                                        loading = refresh && stateWithLocalProfiles.snapshot == null,
                                        refreshing = refresh && stateWithLocalProfiles.snapshot != null,
                                        headerRefreshAllowed = showsHeaderIndicator,
                                        pullRefreshing =
                                            refresh &&
                                                (pullRefresh || pullJoinedGeneration == generation) &&
                                                stateWithLocalProfiles.snapshot != null,
                                        loadingMore = !refresh,
                                        errorCode = null,
                                        loadMoreErrorCode = null
                                    )
                                )
                            }
                        }
                        // Hands b91f94e5: the rows never wait for the member list. It runs beside
                        // the inbox read on the store scope (a superseded load does not cancel the
                        // shared members flight); on a server switch it took 11s and held the new
                        // server's rows behind the old server's cached ones.
                        if (ownerChangedForLoad) {
                            cancelReadAllPendingRetry()
                            readAllSettledTrace.onOwnerChangedOrReset()
                        }
                        val readAllTraceTarget =
                            if (refresh && filter.isReadAllWholeListView()) {
                                readAllSettledTrace.captureRequestTarget(serverId = serverId.value, userId = userId)
                            } else {
                                null
                            }
                        val readAllHoldGenerationAtRequest =
                            if (refresh) {
                                currentAppliedReadAllHoldGeneration(overlayOwner(_state.value))
                            } else {
                                null
                            }
                        val senderProfilesLoad = scope.async { loadSenderProfiles(serverId) }
                        val result =
                            if (refresh) {
                                loadCanonicalDepth(serverId, filter, refreshLimit, fetchReason, fetchTrigger)
                            } else {
                                inboxRepository.loadMore(
                                    serverId,
                                    filter,
                                    previous.nextOffset ?: previous.items.size,
                                    SharedActivityPageSize
                                )
                            }
                        if (synchronized(realtimeOwnerLock) { isBackgroundTabHiddenLocked() } && isBackgroundProjectionDeferred()) {
                            awaitBackgroundProjectionWindow(panelActiveWake)
                        }
                        // task #302: guard on identity (user + server), not the access
                        // token. A 401 inside loadCanonicalDepth triggers a token
                        // rotation and the retry already returns fresh data; comparing
                        // tokens here discards that successful result as stale_session
                        // and leaves the visible feed on the pre-refresh snapshot.
                        val currentSession = authStore.readSession()
                        val requestSessionStillCurrent =
                            currentSession != null &&
                                currentSession.user.id == userId &&
                                currentSession.currentServerId == serverId.value
                        if (!requestSessionStillCurrent) {
                            synchronized(realtimeOwnerLock) {
                                if (generation == loadGeneration && !effectiveBackgroundRefresh) {
                                    val current = _state.value
                                    reduceState(
                                        intent,
                                        current.copy(
                                            loading = false,
                                            refreshing = false,
                                            pullRefreshing = false,
                                            loadingMore = false
                                        )
                                    )
                                }
                            }
                            logActivityLoad(
                                result = "stale_session",
                                code = null,
                                refresh = refresh,
                                append = !refresh,
                                filter = filter,
                                backgroundRefresh = effectiveBackgroundRefresh,
                                durationMs = startedAt.elapsedNow().inWholeMilliseconds,
                                generation = generation,
                                pullRefresh = pullRefresh
                            )
                            return@launch
                        }
                        val readySenderProfiles = if (senderProfilesLoad.isCompleted) senderProfilesLoad.await() else null
                        var keptShownOverStale = false
                        val applied =
                            synchronized(realtimeOwnerLock) {
                                if (generation != loadGeneration) {
                                    false
                                } else {
                                    // The owner was reset above when the server changed, so the
                                    // fallback is this server's profiles known so far.
                                    val senderProfiles =
                                        readySenderProfiles
                                            ?: (_state.value.senderProfiles + currentSenderProfiles(serverId))
                                    val preserveLoadedTail =
                                        refresh &&
                                            !ownerChangedForLoad &&
                                            filter == InboxFilter.All &&
                                            result is DataResult.Content &&
                                            result.data.staleReason == null &&
                                            result.data.hasMore
                                    val answeredSnapshot = (result as? DataResult.Content)?.data
                                    if (readAllTraceTarget != null) {
                                        when {
                                            answeredSnapshot != null &&
                                                answeredSnapshot.staleReason == null &&
                                                answeredSnapshot.readAllIncluded != ReadAllIncludedAnswer.Pending ->
                                                readAllSettledTrace.recordServerAnswer(
                                                    target = readAllTraceTarget,
                                                    totalUnreadCount = answeredSnapshot.totalUnreadCount,
                                                    items = answeredSnapshot.items,
                                                )
                                            result is DataResult.Empty ->
                                                readAllSettledTrace.recordServerAnswer(
                                                    target = readAllTraceTarget,
                                                    totalUnreadCount = 0,
                                                    items = emptyList(),
                                                )
                                        }
                                    }
                                    keptShownOverStale =
                                        withAnsweredRowsForFlips(answeredSnapshot?.items.orEmpty(), answeredSnapshot?.inboxBackend) {
                                            applyLoadResult(
                                                result = result,
                                                server = server,
                                                append = !refresh,
                                                senderProfiles = senderProfiles,
                                                intent = intent,
                                                backgroundRefresh = effectiveBackgroundRefresh,
                                                // #raft-architecture:01d79dc0 / Web preserveLoadedInboxTail:
                                                // a reset reads one window (<= 100 rows) and preserves
                                                // the loaded All tail below it instead of chaining
                                                // multi-page offset reads that can drop moving rows.
                                                keepUnfetchedTail = preserveLoadedTail,
                                                readAllHoldGenerationAtRequest = readAllHoldGenerationAtRequest,
                                            )
                                        }
                                    if (refresh && result is DataResult.Content && result.data.staleReason == null) {
                                        lastRowsReadAtEpochMillis = nowEpochMillis()
                                    }
                                    true
                                }
                            }
                        if (!applied) {
                            logActivityLoadAbandoned(
                                reason = "superseded_before_apply",
                                generation = generation,
                                pullRefresh = pullRefresh,
                                backgroundRefresh = effectiveBackgroundRefresh,
                                durationMs = startedAt.elapsedNow().inWholeMilliseconds
                            )
                            return@launch
                        }
                        loadSucceeded = result is DataResult.Content || result is DataResult.Empty
                        if (result is DataResult.Content && result.data.items.isNotEmpty() && result.data.staleReason == null) {
                            onIngestActivityPreviews?.invoke(
                                serverId.value,
                                userId,
                                result.data.items.map(InboxItem::applyReadAllCoveredMark),
                            )
                        }
                        if (readySenderProfiles == null) {
                            applyLateSenderProfiles(intent, serverId, userId, senderProfilesLoad)
                        }
                        ensureDmPeerNames()
                        logActivityLoad(
                            result = result.activityDiagnosticsResult(),
                            code = null,
                            refresh = refresh,
                            append = !refresh,
                            filter = filter,
                            backgroundRefresh = effectiveBackgroundRefresh,
                            durationMs = startedAt.elapsedNow().inWholeMilliseconds,
                            generation = generation,
                            pullRefresh = pullRefresh,
                            staleReason = (result as? DataResult.Content)?.data?.staleReason,
                            keptShown = keptShownOverStale,
                            shownUnread = _state.value.totalUnreadCount
                        )
                    } catch (cancellation: CancellationException) {
                        logActivityLoadAbandoned(
                            reason = "cancelled",
                            generation = generation,
                            pullRefresh = pullRefresh,
                            backgroundRefresh = effectiveBackgroundRefresh,
                            durationMs = startedAt.elapsedNow().inWholeMilliseconds
                        )
                        throw cancellation
                    } catch (_: Throwable) {
                        val handled =
                            synchronized(realtimeOwnerLock) {
                                if (generation != loadGeneration) {
                                    false
                                } else {
                                    if (!effectiveBackgroundRefresh) setLoadError("activity_network", append = !refresh)
                                    // #wg-mobile-sync:#619 (slock #20058): a failed read settles catch-up instead
                                    // of blindly cancelling a Done-reopen chase; ordinary targets still end. When
                                    // stale/transient recovery is active, reschedule staleRecovery so a thrown
                                    // recovery read cannot wedge `readRunning = true` without a timer.
                                    if (refresh) {
                                        val latest = _state.value
                                        val recoveryArmed = latest.stale || transientFailureRecovery
                                        if (recoveryArmed) {
                                            staleRecovery.schedule(null) { recoverStaleActivity() }
                                        }
                                        settleRealtimeCatchUpVerdictLocked(
                                            behind = true,
                                            clean = false,
                                            recoveryArmed = recoveryArmed,
                                            servedSeq = null,
                                            stale = latest.stale,
                                            resultIsContent = false,
                                        )
                                    }
                                    true
                                }
                            }
                        if (!handled) {
                            logActivityLoadAbandoned(
                                reason = "superseded_before_error",
                                generation = generation,
                                pullRefresh = pullRefresh,
                                backgroundRefresh = effectiveBackgroundRefresh,
                                durationMs = startedAt.elapsedNow().inWholeMilliseconds
                            )
                            return@launch
                        }
                        logActivityLoad(
                            result = "exception",
                            code = "activity_network",
                            refresh = refresh,
                            append = !refresh,
                            filter = filter,
                            backgroundRefresh = effectiveBackgroundRefresh,
                            durationMs = startedAt.elapsedNow().inWholeMilliseconds,
                            generation = generation,
                            pullRefresh = pullRefresh
                        )
                    } finally {
                        outcome.complete(loadSucceeded)
                        synchronized(realtimeOwnerLock) {
                            if (pullJoinedGeneration == generation) pullJoinedGeneration = null
                            if (generation == loadGeneration) {
                                inFlightResetLoadStartedAtMillis = null
                            }
                            if (
                                generation == loadGeneration &&
                                (
                                    (effectiveBackgroundRefresh && _state.value.backgroundRefreshing) ||
                                        _state.value.catchUpRefreshing ||
                                        _state.value.silentPullRefreshing ||
                                        _state.value.visibilityRefreshing
                                )
                            ) {
                                _state.update { state ->
                                    state.copy(
                                        backgroundRefreshing = if (effectiveBackgroundRefresh) false else state.backgroundRefreshing,
                                        catchUpRefreshing = false,
                                        silentPullRefreshing = false,
                                        visibilityRefreshing = false,
                                    )
                                }
                            }
                        }
                    }
                }.also { launched ->
                    launched.invokeOnCompletion { outcome.complete(false) }
                    loadJob = launched
                } to outcome
            }
        if (shouldStart) {
            handle?.first?.start()
        }
        return handle
    }

    /**
     * `#raft-architecture:01d79dc0` / Hands `3b977610` (Web `loadInbox` reset parity): a refresh
     * reads one window at `offset = 0` with `limit = min(100, max(PAGE_SIZE, rows loaded))` in a
     * single request. Previously chaining sequential `offset=0 / 100 / 200` pages caused multi-second
     * refreshes and dropped rows that moved across the offset boundary between page 0 and page 1.
     * Rows loaded below that window are preserved via [applyCanonicalLoadResult]'s `keepUnfetchedTail`
     * (matching Web's `preserveLoadedInboxTail`).
     */
    private suspend fun loadCanonicalDepth(
        serverId: ServerId,
        filter: InboxFilter,
        depth: Int,
        fetchReason: InboxFetchReason? = null,
        fetchTrigger: InboxRefreshTriggerCount? = null
    ): DataResult<InboxSnapshot> {
        val targetLimit = minOf(depth.coerceAtLeast(SharedActivityPageSize), SharedActivityRefreshPageLimit)
        val syncReadTicket = syncReloads?.beginListRead(serverId.value, RaftSyncListRead.Activity)
        val initial =
            try {
                withInboxFetchReason(fetchReason, fetchTrigger) {
                    inboxRepository.loadInitial(serverId, filter, targetLimit)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                syncReadTicket?.let { syncReloads?.endListRead(serverId.value, RaftSyncListRead.Activity, it, RaftSyncSnapshotRead.Failed) }
                throw throwable
            }
        syncReadTicket?.let { syncReloads?.endListRead(serverId.value, RaftSyncListRead.Activity, it, initial.syncSnapshotRead()) }
        if (initial !is DataResult.Content) return initial
        return DataResult.Content(initial.data.copy(items = initial.data.items.dedupeActivityItems()))
    }

    private fun logActivityLoad(
        result: String,
        code: String?,
        refresh: Boolean,
        append: Boolean,
        filter: InboxFilter,
        backgroundRefresh: Boolean = false,
        durationMs: Long,
        generation: Long,
        pullRefresh: Boolean,
        staleReason: RaftStaleReason? = null,
        keptShown: Boolean = false,
        shownUnread: Int? = null
    ) {
        val staleSuffix =
            buildString {
                staleReason?.let { append(" staleReason=${it.wireValue ?: it.name.lowercase()}") }
                if (keptShown) append(" keptShown=true")
                if (staleReason != null || keptShown) {
                    shownUnread?.let { append(" shownUnread=$it") }
                }
            }
        diagnosticsLogger(
            "store_load domain=activity refresh=$refresh background=$backgroundRefresh append=$append filter=${filter.name} " +
                "result=$result code=${code.orEmpty()} durationMs=$durationMs " +
                "generation=$generation pullRefresh=$pullRefresh pullRefreshingAfter=${_state.value.pullRefreshing}$staleSuffix"
        )
    }

    /**
     * task #436: a load that never reaches a terminal branch previously left no
     * trace at all, so "no line" could not be told apart from "never started".
     *
     * Every post-start exit must emit exactly one terminal or abandoned line.
     * An unlogged exit is worse than no instrumentation: after a start line,
     * silence is the stuck signature, so a silent return makes this diagnostic
     * manufacture the false positive it exists to rule out.
     *
     * These lines are positive evidence only. A missing line means "not
     * observed" — delivery crosses two bounded queues that drop silently — and
     * never proves the load failed to terminate.
     */
    private fun logActivityLoadStart(
        refresh: Boolean,
        pullRefresh: Boolean,
        backgroundRefresh: Boolean,
        headerIndicator: Boolean,
        filter: InboxFilter,
        generation: Long
    ) {
        diagnosticsLogger(
            "store_load domain=activity phase=start refresh=$refresh background=$backgroundRefresh " +
                "pullRefresh=$pullRefresh headerIndicator=$headerIndicator filter=${filter.name} generation=$generation " +
                "pullRefreshingBefore=${_state.value.pullRefreshing}"
        )
    }

    private fun logActivityLoadAbandoned(
        reason: String,
        generation: Long,
        pullRefresh: Boolean,
        backgroundRefresh: Boolean,
        durationMs: Long
    ) {
        diagnosticsLogger(
            "store_load domain=activity phase=abandoned reason=$reason generation=$generation " +
                "currentGeneration=$loadGeneration pullRefresh=$pullRefresh background=$backgroundRefresh " +
                "durationMs=$durationMs pullRefreshingAfter=${_state.value.pullRefreshing}"
        )
    }

    private fun applyLoadResult(
        result: DataResult<InboxSnapshot>,
        server: ServerSummary,
        append: Boolean,
        senderProfiles: Map<String, SharedActivitySenderProfile>,
        intent: SharedActivityIntent,
        backgroundRefresh: Boolean = false,
        keepUnfetchedTail: Boolean = false,
        settle: Boolean = true,
        readAllHoldGenerationAtRequest: Long? = null,
    ): Boolean {
        val current = _state.value
        val staleReason = (result as? DataResult.Content)?.data?.staleReason
        val staleAgeMillis = (result as? DataResult.Content)?.data?.staleAgeMillis
        val effectiveStaleAgeMillis = staleReason?.effectiveServerCacheAgeMillis(staleAgeMillis)
        val projectedContentData =
            (result as? DataResult.Content)?.data?.projectActivityFilter(current.selectedFilter)
        val currentFreshReadAt = freshFilterReadAtMillis[server.id.value to current.selectedFilter]
        val freshReadAgeMillis = currentFreshReadAt?.let { nowMillis() - it }
        val shownFreshWithinStaleWindow =
            staleReason != null &&
                effectiveStaleAgeMillis != null &&
                freshReadAgeMillis != null &&
                freshReadAgeMillis in 0L until effectiveStaleAgeMillis
        // Task #164 + Hands 46bd7a6b + #wg-rbac:#146: a server-remembered (`X-Raft-Stale`) first page
        // never turns populated rows into an empty list, and never regresses a filter that already got
        // a fresher read than the server's remembered copy (`X-Raft-Stale-Age` when present, else
        // 60s for rw_slow / 5m for rw_overloaded / 30m for rw_unreachable).
        // When the shown rows came from a cold-start disk cache (unknown age) or an older read past
        // that age, apply the non-empty remembered page in memory (without persisting stale to disk)
        // so local read/done/realtime overlays reconcile on top of it.
        val keepShownOverStale =
            !append &&
                result is DataResult.Content &&
                staleReason != null &&
                current.snapshot != null &&
                (
                    (projectedContentData?.items.isNullOrEmpty() && current.items.isNotEmpty()) ||
                        shownFreshWithinStaleWindow
                )
        val owner = overlayOwner(current)
        val nextState =
            when {
                keepShownOverStale ->
                    current.copy(
                        loaded = true,
                        loading = false,
                        refreshing = false,
                        pullRefreshing = false,
                        loadingMore = false,
                        errorCode = null,
                        loadMoreErrorCode = null,
                        stale = true
                    )
                else -> applyCanonicalLoadResult(
                    result = result,
                    current = current,
                    projectedContentData = projectedContentData,
                    owner = owner,
                    server = server,
                    append = append,
                    senderProfiles = senderProfiles,
                    backgroundRefresh = backgroundRefresh,
                    keepUnfetchedTail = keepUnfetchedTail,
                    readAllHoldGenerationAtRequest = readAllHoldGenerationAtRequest,
                )
            }
        acceptCanonicalReplyThreadFacts(nextState)
        val freshAnswer = !keepShownOverStale && staleReason == null
        if (!append && freshAnswer && (result is DataResult.Content || result is DataResult.Empty)) {
            freshFilterReadAtMillis[server.id.value to current.selectedFilter] = nowMillis()
        }
        // `inbox_row_position_v1`: a fresh first-window answer of All is what lets the list own the badge.
        if (!append && freshAnswer && current.selectedFilter == InboxFilter.All &&
            (result is DataResult.Content || result is DataResult.Empty)
        ) {
            freshListOwner = current.ownerServerId?.let { it to current.ownerUserId }
        } else if (!append && current.selectedFilter == InboxFilter.All && freshListOwner != null &&
            freshListOwner?.first == current.ownerServerId &&
            (keepShownOverStale || !freshAnswer || result is DataResult.Error || result is DataResult.NoPermission)
        ) {
            // The list's own reset read failed or answered a remembered page: it no longer owns the
            // badge, and the summary reads it (it was suppressed while the list owned it).
            freshListOwner = null
            notFreshReason = if (result is DataResult.Error || result is DataResult.NoPermission) "failed" else "remembered"
            current.ownerServerId?.let { serverId ->
                diagnosticsLogger("activity_badge_owner result=released serverId=$serverId")
                onBadgeReleased(serverId)
            }
        }
        reduceState(
            intent = intent,
            nextState = nextState,
            summaryAuthoritative =
                !append &&
                    freshAnswer &&
                    current.selectedFilter == InboxFilter.All &&
                    !nextState.hasActivePendingDeferredHide() &&
                    (result is DataResult.Content || result is DataResult.Empty),
            summaryFactCounts =
                if (!append && freshAnswer && current.selectedFilter == InboxFilter.All) {
                    when (result) {
                        // The app badge / Home summary gets exactly the counts the
                        // snapshot shows: overlay-suppressed rows subtracted and the
                        // realtime unread floor respected, so totals do not bounce.
                        is DataResult.Content -> nextState.totalUnreadCount to nextState.totalCount
                        is DataResult.Empty -> 0 to 0
                        is DataResult.Error,
                        is DataResult.NoPermission -> null
                    }
                } else {
                    null
                },
            summarySource = "activity_canonical:${current.selectedFilter.wireValue}",
            unreadFlipSource =
                if (backgroundRefresh) {
                    ActivityUnreadFlipSource.BackgroundReread
                } else {
                    ActivityUnreadFlipSource.ListRefresh
                },
        )
        if (!append && settle) {
            settleStaleRecovery(nextState, result)
            settleRealtimeCatchUpLocked(nextState, result, keepShownOverStale)
            settleReadAllPending(owner, nextState, result, readAllHoldGenerationAtRequest)
            // #proj-mobile:#437: settle any pending Activity-target deferred push open (reminders/notices/tests).
            val landingOk = result is DataResult.Content || result is DataResult.Empty
            val landingUnread =
                when (result) {
                    is DataResult.Empty -> 0
                    is DataResult.Content -> nextState.totalUnreadCount.coerceAtLeast(0)
                    else -> null
                }
            RaftPushDeliveryTrace.completeDeferredOpenForActivity(
                serverId = server.id.value,
                landingLoadOk = landingOk,
                landingUnread = landingUnread,
            )
        }
        return keepShownOverStale
    }

    private fun noteLiveActivitySeqLocked(event: RealtimeEvent) {
        val pair =
            when (event) {
                is MessageNew -> {
                    val scopeId = (event.message.channelId ?: event.message.threadChannelId)?.value
                    val seq = event.message.seq?.takeIf { it >= 0L }?.toString()
                    if (scopeId != null && seq != null) scopeId to seq else null
                }
                is ThreadUpdated -> {
                    val seq = event.latestReply?.seq?.takeIf { it >= 0L }?.toString()
                    if (seq != null) event.threadChannelId.value to seq else null
                }
                else -> null
            } ?: return
        val (scopeId, seq) = pair
        val existing = latestLiveActivitySeqByScope[scopeId]
        if (existing != null && compareActivitySeq(seq, existing) <= 0) return
        latestLiveActivitySeqByScope.remove(scopeId)
        latestLiveActivitySeqByScope[scopeId] = seq
        while (latestLiveActivitySeqByScope.size > 512) {
            val oldest = latestLiveActivitySeqByScope.keys.firstOrNull() ?: break
            latestLiveActivitySeqByScope.remove(oldest)
        }
    }

    private fun noteRealtimeCatchUpTargetLocked(
        channelId: ChannelId,
        seq: String,
        reopen: Boolean,
        thread: Boolean,
        messageId: MessageId?,
        messageAtMillis: Long?,
        isJoint: Boolean,
    ) {
        val target = realtimeCatchUpTarget
        if (target != null) {
            if (isJoint || target.isJoint) {
                if (target.channelId == channelId) {
                    if (target.messageId == messageId) return
                    val targetAt = target.messageAtMillis
                    if (messageAtMillis != null && targetAt != null && messageAtMillis <= targetAt) return
                }
            } else if (compareActivitySeq(seq, target.seq) <= 0) {
                return
            }
        }
        val keptRevivedKey = target?.revivedKey?.takeIf { target.channelId == channelId }
        realtimeCatchUpTarget =
            ActivityRealtimeCatchUpTarget(
                channelId = channelId,
                seq = seq,
                reopen = reopen || keptRevivedKey != null,
                thread = thread || keptRevivedKey?.startsWith("thread:") == true,
                revivedKey = keptRevivedKey,
                messageId = messageId,
                messageAtMillis = messageAtMillis,
                isJoint = isJoint,
            )
        realtimeCatchUpRetries = 0
    }

    private fun raiseRealtimeCatchUpTargetLocked(
        message: Message,
        provenance: MessageSystemProvenance? = null,
    ) {
        val current = _state.value
        val snapshot = current.snapshot ?: return
        val incoming = message.seq?.takeIf { it >= 0L }?.toString() ?: return
        val incomingAtMillis = parseRaftTimestampEpochMillisOrNull(message.timestampLabel)
        val contextKind = message.conversationContext?.channelKind
        val isThreadOrTask =
            contextKind == ConversationKind.Thread ||
                contextKind == ConversationKind.Task ||
                message.conversationContext?.parentMessageId != null ||
                message.parentMessageId != null
        val streamChannelId = message.channelId ?: message.threadChannelId ?: return
        if (isThreadOrTask) {
            if (snapshot.threadRowIndex(streamChannelId) >= 0) return
            val owner = overlayOwner(current) ?: return
            val viewerId = current.ownerUserId?.trim()?.takeIf { it.isNotBlank() }
            val rowKind = if (contextKind == ConversationKind.Task) ActivityUnreadRowKind.Task else ActivityUnreadRowKind.Thread
            if (systemLineLeavesDoneThread(message, provenance, viewerId, rowKind, fullRule = peopleActivityRowsOn(current.ownerServerId))) {
                return
            }
            val match = doneOverlay.reopenedDoneHold(owner, listOf("thread:${streamChannelId.value}"), incoming, message.id, incomingAtMillis)
                ?: return
            noteRealtimeCatchUpTargetLocked(
                channelId = streamChannelId,
                seq = incoming,
                reopen = true,
                thread = true,
                messageId = message.id,
                messageAtMillis = incomingAtMillis,
                isJoint = match.isJoint,
            )
            return
        }
        val channelId = message.channelId ?: return
        val shownRow = snapshot.items.firstOrNull { item -> item.isChannelOrDmRow() && item.channelId == channelId }
        if (shownRow != null) {
            noteRealtimeCatchUpTargetLocked(
                channelId = channelId,
                seq = incoming,
                reopen = false,
                thread = false,
                messageId = message.id,
                messageAtMillis = incomingAtMillis,
                isJoint = shownRow.isJointActivityRow(),
            )
            return
        }
        val owner = overlayOwner(current) ?: return
        val viewerId = current.ownerUserId?.trim()?.takeIf { it.isNotBlank() }
        val fullRule = peopleActivityRowsOn(current.ownerServerId)
        val channelMatch =
            doneOverlay.reopenedDoneHold(
                owner = owner,
                keys = listOf("channel:${channelId.value}", "dm:${channelId.value}"),
                seq = incoming,
                messageId = message.id,
                messageAtMillis = incomingAtMillis,
            )
        if (channelMatch != null) {
            val rowKind =
                if (channelMatch.key.startsWith("dm:") || contextKind == ConversationKind.DirectMessage) {
                    ActivityUnreadRowKind.Dm
                } else {
                    ActivityUnreadRowKind.Channel
                }
            if (quietLineLeavesRow(message, provenance, viewerId, rowKind, fullRule = fullRule)) return
            noteRealtimeCatchUpTargetLocked(
                channelId = channelId,
                seq = incoming,
                reopen = true,
                thread = false,
                messageId = message.id,
                messageAtMillis = incomingAtMillis,
                isJoint = channelMatch.isJoint,
            )
            return
        }
        val threadMatch =
            doneOverlay.reopenedDoneHold(
                owner = owner,
                keys = listOf("thread:${channelId.value}"),
                seq = incoming,
                messageId = message.id,
                messageAtMillis = incomingAtMillis,
            ) ?: return
        if (systemLineLeavesDoneThread(message, provenance, viewerId, ActivityUnreadRowKind.Thread, fullRule = fullRule)) return
        noteRealtimeCatchUpTargetLocked(
            channelId = channelId,
            seq = incoming,
            reopen = true,
            thread = true,
            messageId = message.id,
            messageAtMillis = incomingAtMillis,
            isJoint = threadMatch.isJoint,
        )
    }

    private fun raiseThreadReopenCatchUpTargetLocked(event: ThreadUpdated) {
        val current = _state.value
        val snapshot = current.snapshot ?: return
        if (snapshot.threadRowIndex(event.threadChannelId) >= 0) return
        val owner = overlayOwner(current) ?: return
        val reply = event.latestReply?.toActivityLiveMessage(event) ?: return
        val incoming = reply.seq?.takeIf { it >= 0L }?.toString() ?: return
        val incomingAtMillis = parseRaftTimestampEpochMillisOrNull(reply.timestampLabel)
        val viewerId = current.ownerUserId?.trim()?.takeIf { it.isNotBlank() }
        val rowKind = if (event.latestReplyChannelType == "task") ActivityUnreadRowKind.Task else ActivityUnreadRowKind.Thread
        if (systemLineLeavesDoneThread(reply, provenance = null, viewerId = viewerId, rowKind = rowKind, fullRule = peopleActivityRowsOn(current.ownerServerId))) {
            return
        }
        val match =
            doneOverlay.reopenedDoneHold(
                owner = owner,
                keys = listOf("thread:${event.threadChannelId.value}"),
                seq = incoming,
                messageId = reply.id,
                messageAtMillis = incomingAtMillis,
            ) ?: return
        noteRealtimeCatchUpTargetLocked(
            channelId = event.threadChannelId,
            seq = incoming,
            reopen = true,
            thread = true,
            messageId = reply.id,
            messageAtMillis = incomingAtMillis,
            isJoint = match.isJoint,
        )
    }

    private fun noteDoneReopenCatchUpForAbsentLocked(event: RealtimeEvent) {
        when (event) {
            is MessageNew -> raiseRealtimeCatchUpTargetLocked(event.message, event.systemProvenance)
            is ThreadUpdated -> raiseThreadReopenCatchUpTargetLocked(event)
            else -> Unit
        }
    }

    private fun resetRealtimeCatchUpLocked() {
        realtimeCatchUpRetryJob?.cancel()
        realtimeCatchUpRetryJob = null
        realtimeCatchUpTarget = null
        realtimeCatchUpRetries = 0
    }

    private fun isCatchUpRowBehind(servedRow: InboxItem, target: ActivityRealtimeCatchUpTarget): Boolean =
        if (target.isJoint || servedRow.isJointActivityRow()) {
            val carriesTargetMessage =
                target.messageId != null &&
                    (servedRow.lastMessageId == target.messageId || servedRow.latestActivityMessageId == target.messageId)
            val servedAtMillis = parseRaftTimestampEpochMillisOrNull(servedRow.jointLatestMessageAt())
            val targetAtMillis = target.messageAtMillis
            val passedByTime =
                servedAtMillis != null && targetAtMillis != null && servedAtMillis > targetAtMillis
            !carriesTargetMessage && !passedByTime
        } else {
            compareActivitySeq(servedRow.latestActivitySeq, target.seq) < 0
        }

    /**
     * #triage 84d44d75 + #wg-mobile-sync:#619 (web `settleInboxCatchUp`, slock #11208 / #20039 /
     * #20046 / #20058): `GET /channels/inbox` lags the write by ~1-2 s, so the read a live message
     * triggers can still serve that row behind (or omit a Done-reopened / Unread-revived row).
     * - Ordinary rows: re-read after [ActivityRealtimeCatchUpRetryDelaysMillis] (1.5 s, 3 s); a
     *   stale or failed answer ends it so [settleStaleRecovery] paces recovery.
     * - Reopened / revived rows (`target.reopen`): re-read after
     *   [ActivityReopenCatchUpRetryDelaysMillis] (1.5 s, 3 s, 10 s); another read's answer never
     *   cancels an already-waiting re-read (#20046); a stale/outage answer that arms
     *   [staleRecovery] pauses the wait and gives one attempt back instead of ending it (#20058);
     *   a refusal that does not arm recovery continues on the reopen schedule.
     */
    private fun settleRealtimeCatchUpLocked(
        nextState: SharedActivityState,
        result: DataResult<InboxSnapshot>,
        keptShownOverStale: Boolean,
    ) {
        val target = realtimeCatchUpTarget ?: return
        val revivedKey = target.revivedKey?.takeIf { it in nextState.retainedReadRowKeys }
        val matchRow: (InboxItem) -> Boolean = { item ->
            when {
                revivedKey != null -> item.key == revivedKey
                target.thread -> item.kind == InboxItemKind.Thread && item.threadChannelId == target.channelId
                else -> item.isChannelOrDmRow() && item.channelId == target.channelId
            }
        }
        val clean = !nextState.stale && (result is DataResult.Content || result is DataResult.Empty)
        val servedRow =
            (result as? DataResult.Content)
                ?.takeIf { !keptShownOverStale }
                ?.data?.items
                ?.firstOrNull(matchRow)
        val heldInHighWater =
            nextState.items.any { item -> matchRow(item) && item.key in realtimeHighWater }
        val behind =
            when {
                servedRow != null -> isCatchUpRowBehind(servedRow, target)
                result is DataResult.Content && !keptShownOverStale -> target.reopen || revivedKey != null || heldInHighWater
                result is DataResult.Empty -> target.reopen || revivedKey != null || heldInHighWater
                else -> true
            }
        settleRealtimeCatchUpVerdictLocked(
            behind = behind,
            clean = clean,
            recoveryArmed = nextState.stale || transientFailureRecovery,
            servedSeq = servedRow?.latestActivitySeq,
            stale = nextState.stale,
            resultIsContent = result is DataResult.Content,
        )
    }

    private fun settleRealtimeCatchUpVerdictLocked(
        behind: Boolean,
        clean: Boolean,
        recoveryArmed: Boolean,
        servedSeq: String?,
        stale: Boolean,
        resultIsContent: Boolean,
    ) {
        val target = realtimeCatchUpTarget ?: return
        // slock #20058: recovery's one clean answer may still lack a hidden row; an answer that
        // hands over to staleRecovery only pauses the reopen wait and gives one re-read back.
        if (behind && recoveryArmed && target.reopen) {
            realtimeCatchUpRetries = maxOf(0, realtimeCatchUpRetries - 1)
            realtimeCatchUpRetryJob?.cancel()
            realtimeCatchUpRetryJob = null
            return
        }
        val delays =
            if (target.reopen) ActivityReopenCatchUpRetryDelaysMillis else ActivityRealtimeCatchUpRetryDelaysMillis
        // slock #20046: nothing shows a reopened row meanwhile, so another list read must not
        // cancel its waiting re-read (including the last 10 s re-read).
        val lastReReadWaits = target.reopen && realtimeCatchUpRetryJob != null
        if (!behind || (!clean && !target.reopen) || (realtimeCatchUpRetries >= delays.size && !lastReReadWaits)) {
            if (behind || stale || !resultIsContent) {
                diagnosticsLogger(
                    "store_load domain=activity phase=catch_up_end target=${target.seq} " +
                        "behind=$behind stale=$stale retries=$realtimeCatchUpRetries reopen=${target.reopen}"
                )
            }
            resetRealtimeCatchUpLocked()
            return
        }
        if (realtimeCatchUpRetryJob != null) return
        val waitMillis = delays[realtimeCatchUpRetries]
        realtimeCatchUpRetries += 1
        diagnosticsLogger(
            "store_load domain=activity phase=catch_up_scheduled target=${target.seq} served=$servedSeq " +
                "attempt=$realtimeCatchUpRetries waitMs=$waitMillis reopen=${target.reopen}"
        )
        realtimeCatchUpRetryJob =
            scope.launch {
                delay(waitMillis)
                val self = currentCoroutineContext()[Job]
                val reconcileJob =
                    synchronized(realtimeOwnerLock) {
                        if (realtimeCatchUpRetryJob !== self) return@synchronized null
                        realtimeCatchUpRetryJob = null
                        if (activitySurfaceHidden) {
                            null
                        } else {
                            scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.CatchUpRetry)
                        }
                    }
                reconcileJob?.start()
            }
    }

    /**
     * Task #164: while the shown Activity is stale, one background recovery read is armed (backoff,
     * see [RaftStaleReadRecovery]); a fresh canonical answer (Content or Empty) disarms it.
     * #raft-architecture:#81: a transient failure of the All list's reset read while it shows rows
     * (no network, a timeout, a 5xx that is not the read warehouse's) arms the same read, without a
     * Retry-After. Other failures (401/403/404, a non-retryable 4xx) arm nothing and end a
     * transient-failure recovery.
     */
    private fun settleStaleRecovery(nextState: SharedActivityState, result: DataResult<InboxSnapshot>) {
        recordListReadFailure(nextState, result)
        when {
            nextState.stale -> {
                transientFailureRecovery = false
                val retryAfterMillis =
                    (result as? DataResult.Content)?.data?.staleRetryAfterMillis
                        ?: (result as? DataResult.Error)?.error?.staleRetryAfterMillis
                staleRecovery.schedule(retryAfterMillis) { recoverStaleActivity() }
            }
            result is DataResult.Content || result is DataResult.Empty -> {
                transientFailureRecovery = false
                staleRecovery.reset()
            }
            result is DataResult.Error && result.error.isTransientListReadFailure() &&
                nextState.selectedFilter == InboxFilter.All && nextState.snapshot != null -> {
                transientFailureRecovery = true
                diagnosticsLogger("store_load domain=activity phase=transient_recovery_armed reason=${result.error.code}")
                staleRecovery.schedule(null) { recoverStaleActivity() }
            }
            transientFailureRecovery -> {
                transientFailureRecovery = false
                staleRecovery.reset()
            }
        }
    }

    /**
     * #raft-architecture:#81: a failed list read worth reading again on its own: no answer (no
     * network, a timeout: `http_0`) or a 5xx other than the read warehouse's (`rw_overloaded` and 429
     * mark the list stale instead; `rw_unconfigured` does not catch up). The inbox reads answer
     * 401/403 as NoPermission and other 4xx but 408 as non-retryable; a body it could not parse is
     * not transient either.
     */
    private fun ScreenError.isTransientListReadFailure(): Boolean =
        retryable && !isRwOverloadedOrRateLimited && !isRwUnconfigured && !isLifecycleRetired() &&
            code != "network_parse_failed"

    /**
     * #raft-architecture:#81: the facts `;not_fresh=failed` carries (Tenny bd6923e8): when the All list's
     * last reset read failed, its class, and what its recovery read ([staleRecovery]) has come to:
     * `none` (not retried), `scheduled` (armed, no answer yet), `failed` / `succeeded` (the last
     * recovery read's answer), with the recovery reads answered so far.
     */
    private fun recordListReadFailure(nextState: SharedActivityState, result: DataResult<InboxSnapshot>) {
        val retryAnswer = recoveryReadPending && failureRetryArmed
        recoveryReadPending = false
        if (retryAnswer) failureRetryAttempts += 1
        val failed = result is DataResult.Error || result is DataResult.NoPermission
        if (failed && nextState.selectedFilter == InboxFilter.All) {
            listReadFailedAtMillis = nowMillis()
            listReadFailureClass = result.listReadFailureClass()
        }
        val retried =
            result is DataResult.Error &&
                (nextState.stale || (result.error.isTransientListReadFailure() && nextState.selectedFilter == InboxFilter.All && nextState.snapshot != null))
        when {
            retried -> {
                if (!failureRetryArmed) {
                    failureRetryAttempts = 0
                    failureRetryResult = "scheduled"
                } else if (retryAnswer) {
                    failureRetryResult = "failed"
                }
                failureRetryArmed = true
            }
            failed -> {
                if (retryAnswer) {
                    failureRetryResult = "failed"
                } else {
                    failureRetryResult = "none"
                    failureRetryAttempts = 0
                }
                failureRetryArmed = false
            }
            else -> {
                if (retryAnswer) failureRetryResult = if (nextState.stale) "failed" else "succeeded"
                failureRetryArmed = false
            }
        }
        noteListRecoveryRound(nextState, result, retried = retried, retryAnswer = retryAnswer)
    }

    /**
     * #raft-architecture:#81 ([ActivityListRecovery]): a failed reset read that arms the re-read starts a round (one
     * `armed`, sampled once here); the first answer that disarms it ends the round (one `result`). Further failures
     * on the backoff only count `retry_attempts`. A round of another owner is dropped unreported.
     */
    private fun noteListRecoveryRound(
        nextState: SharedActivityState,
        result: DataResult<InboxSnapshot>,
        retried: Boolean,
        retryAnswer: Boolean,
    ) {
        val serverId = nextState.ownerServerId
        var round = listRecoveryRound?.takeIf { it.serverId == serverId && it.userId == nextState.ownerUserId }
        if (round != null && retryAnswer) round = round.copy(retryAttempts = round.retryAttempts + 1)
        val now = nowMillis()
        when {
            retried && round == null -> {
                if (serverId == null) {
                    listRecoveryRound = null
                    return
                }
                val rate = runCatching { listRecoverySampleRate(serverId) }.getOrDefault(0.0).takeIf { it.isFinite() } ?: 0.0
                val started =
                    ActivityListRecoveryRound(
                        id = listRecoveryRoundId(),
                        serverId = serverId,
                        userId = nextState.ownerUserId,
                        sampled = traceSampled(rate, listRecoverySampleDraw),
                        sampleRate = rate.coerceIn(0.0, 1.0),
                        failedClass = result.listReadFailureClass(),
                        startedAtMillis = now,
                    )
                listRecoveryRound = started
                if (started.sampled) {
                    listRecoverySink(
                        serverId,
                        ActivityListRecovery(
                            roundId = started.id,
                            phase = ActivityListRecoveryPhase.Armed,
                            failedClass = started.failedClass,
                            sampleRate = started.sampleRate,
                            timestampMillis = nowEpochMillis(),
                        ),
                    )
                }
            }
            retried -> listRecoveryRound = round
            round == null -> listRecoveryRound = null
            else -> {
                listRecoveryRound = null
                val succeeded = !nextState.stale && (result is DataResult.Content || result is DataResult.Empty)
                if (!round.sampled) return
                listRecoverySink(
                    round.serverId,
                    ActivityListRecovery(
                        roundId = round.id,
                        phase = ActivityListRecoveryPhase.Result,
                        failedClass = round.failedClass,
                        sampleRate = round.sampleRate,
                        timestampMillis = nowEpochMillis(),
                        result = if (succeeded) ActivityListRecoveryResult.Succeeded else ActivityListRecoveryResult.Failed,
                        endedBy = if (retryAnswer) ActivityListRecoveryEndedBy.Recovery else ActivityListRecoveryEndedBy.Other,
                        retryAttempts = round.retryAttempts,
                        recoveredAfterMillis = if (succeeded) now - round.startedAtMillis else null,
                    ),
                )
            }
        }
    }

    /** `failed_class=` of `;not_fresh=failed`: a short fixed set. */
    private fun DataResult<InboxSnapshot>.listReadFailureClass(): String =
        when (this) {
            is DataResult.NoPermission -> "forbidden"
            is DataResult.Error ->
                when {
                    error.isRwOverloaded -> "rw_overloaded"
                    error.isRateLimited -> "rate_limited"
                    error.serverFields[InboxTransportFailureField] == "timeout" -> "timeout"
                    error.serverFields[InboxTransportFailureField] != null -> "network"
                    error.httpStatus in 500..599 -> "http_5xx"
                    else -> "other"
                }
            else -> "other"
        }

    /**
     * `#triage:#1019` (web `followReadAllTotals` in `inboxReadAllTotals.ts`): while the server
     * answers `X-Raft-Read-All-Included: pending`, keep re-reading until `included` or the
     * 10-minute token expires — up to [ReadAllPendingImmediateRereads] (3) immediate background
     * reads, then 5 s / 10 s / 20 s / 30 s and every 30 s thereafter — continuing even if one of
     * those reads fails.
     */
    private fun settleReadAllPending(
        owner: ActivityOverlayOwner?,
        nextState: SharedActivityState,
        result: DataResult<InboxSnapshot>,
        readAllHoldGenerationAtRequest: Long? = null,
    ) {
        if (owner == null) {
            cancelReadAllPendingRetry()
            return
        }
        // `#triage:#1019`: primary-only / subset scopes (Pinned, Saved, Artifacts, Mentions, etc.)
        // answer for themselves only and never retire or alter the whole-list (`All`/`Unread`) hold
        // or its pending retry loop.
        if (!nextState.selectedFilter.isReadAllWholeListView()) {
            return
        }
        val settledIncludedGeneration: Long? =
            if (result is DataResult.Content && result.data.readAllIncluded == ReadAllIncludedAnswer.Included) {
                synchronized(readAllTotalHoldLock) {
                    val hold = readAllTotalHolds[owner]
                    if (
                        hold != null &&
                        !hold.serverPending &&
                        hold.position != null &&
                        result.data.readAllPositionSent == hold.position &&
                        (hold.resumed || readAllHoldGenerationAtRequest == hold.generation)
                    ) {
                        hold.generation
                    } else {
                        null
                    }
                }
            } else {
                null
            }
        if (settledIncludedGeneration != null) {
            readAllSettledTrace.onHoldSettled(owner, settledIncludedGeneration)
        }
        val now = nowMillis()
        val plan: Pair<Boolean, Long>? =
            synchronized(readAllTotalHoldLock) {
                val hold = readAllTotalHolds[owner] ?: return@synchronized null
                if (!hold.serverPending || hold.position == null || now >= hold.positionExpiresAtMillis) {
                    return@synchronized null
                }
                // An answer from a request sent before the newest press finished (or with an older
                // press's token) never stops or alters the newest press's retry loop.
                if (!hold.resumed && readAllHoldGenerationAtRequest != hold.generation) {
                    return@synchronized null
                }
                when (result) {
                    is DataResult.Content -> {
                        val matchesPress =
                            result.data.readAllPositionSent == hold.position &&
                                result.data.readAllIncluded == ReadAllIncludedAnswer.Pending
                        if (!matchesPress) return@synchronized null
                        val asksNow = hold.immediateRereads < ReadAllPendingImmediateRereads
                        if (asksNow) {
                            readAllTotalHolds[owner] = hold.copy(immediateRereads = hold.immediateRereads + 1)
                            true to nextReadAllPendingRereadDelayMillis(hold.pendingBackoffAttempt)
                        } else {
                            val delayMs = nextReadAllPendingRereadDelayMillis(hold.pendingBackoffAttempt)
                            readAllTotalHolds[owner] = hold.copy(pendingBackoffAttempt = hold.pendingBackoffAttempt + 1)
                            false to delayMs
                        }
                    }
                    is DataResult.Error -> {
                        // A failed retry never stops the pending loop while the token is live.
                        val delayMs = nextReadAllPendingRereadDelayMillis(hold.pendingBackoffAttempt)
                        readAllTotalHolds[owner] = hold.copy(pendingBackoffAttempt = hold.pendingBackoffAttempt + 1)
                        false to delayMs
                    }
                    is DataResult.Empty,
                    is DataResult.NoPermission -> null
                }
            }
        if (plan == null) {
            val keepRunningForNewerPress =
                synchronized(readAllTotalHoldLock) {
                    val hold = readAllTotalHolds[owner]
                    hold != null &&
                        hold.serverPending &&
                        hold.position != null &&
                        now < hold.positionExpiresAtMillis &&
                        readAllHoldGenerationAtRequest != hold.generation
                }
            if (!keepRunningForNewerPress) {
                cancelReadAllPendingRetry()
            }
            return
        }
        val (asksNow, fallbackDelayMillis) = plan
        armReadAllPendingTimer(owner, fallbackDelayMillis)
        if (asksNow && overlayOwner(_state.value) == owner) {
            val reconcileJob =
                synchronized(realtimeOwnerLock) {
                    if (surfaceHiddenLocked()) null else scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.Other)
                }
            reconcileJob?.start()
        }
    }

    private fun armReadAllPendingTimer(owner: ActivityOverlayOwner, delayMillis: Long, callerJob: Job? = null) {
        val previous =
            synchronized(readAllTotalHoldLock) {
                val old = readAllPendingRetryJob
                readAllPendingRetryJob =
                    scope.launch {
                        if (delayMillis > 0L) delay(delayMillis)
                        val self = currentCoroutineContext()[Job]
                        // Single writer: `settleReadAllPending` advances `pendingBackoffAttempt`;
                        // the timer only peeks the current backoff step for its watchdog re-arm.
                        val nextWatchdogDelay =
                            synchronized(readAllTotalHoldLock) {
                                if (readAllPendingRetryJob !== self) return@synchronized null
                                val hold = readAllTotalHolds[owner]
                                val alive =
                                    hold != null &&
                                        hold.serverPending &&
                                        hold.position != null &&
                                        nowMillis() < hold.positionExpiresAtMillis
                                if (!alive) {
                                    readAllPendingRetryJob = null
                                    return@synchronized null
                                }
                                nextReadAllPendingRereadDelayMillis(hold.pendingBackoffAttempt)
                            } ?: return@launch
                        val currentState = _state.value
                        if (overlayOwner(currentState) != owner || !currentState.selectedFilter.isReadAllWholeListView()) {
                            cancelReadAllPendingRetry()
                            return@launch
                        }
                        val reconcileJob =
                            synchronized(realtimeOwnerLock) {
                                if (surfaceHiddenLocked()) null else scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.Other)
                            }
                        if (reconcileJob == null) {
                            // Surface is hidden: pause retries without burning backoff steps; the
                            // visibility refresh on return carries the live token and resumes if needed.
                            cancelReadAllPendingRetry()
                            return@launch
                        }
                        // Re-arm a watchdog before starting so a skipped/dropped reconcile still
                        // wakes again while `serverPending` stays true.
                        armReadAllPendingTimer(owner, nextWatchdogDelay, callerJob = self)
                        reconcileJob.start()
                    }
                old
            }
        if (previous !== callerJob) previous?.cancel()
    }

    /** Returns whether a load runs whose answer settles recovery. */
    private fun recoverStaleActivity(): Boolean {
        val current = _state.value
        if (!current.stale && !transientFailureRecovery) return false
        if (activitySurfaceHidden) {
            // Entering Activity always refreshes; that read settles recovery.
            diagnosticsLogger("store_load domain=activity phase=stale_recovery_skip reason=surface_hidden")
            return false
        }
        // Single-flight: a background load joins nothing while another load runs (that one settles).
        recoveryReadPending = true
        load(
            refresh = true,
            pullRefresh = false,
            backgroundRefresh = true,
            intent = SharedActivityIntent.Refresh,
            fetchReason = InboxFetchReason.RealtimeFallback,
            // A stale answer's recovery, not a realtime event (no shared trigger value).
            fetchTrigger = InboxRefreshTriggerCount(InboxRefreshTrigger.Other)
        )
        return true
    }

    private fun applyCanonicalLoadResult(
        result: DataResult<InboxSnapshot>,
        current: SharedActivityState,
        projectedContentData: InboxSnapshot?,
        owner: ActivityOverlayOwner?,
        server: ServerSummary,
        append: Boolean,
        senderProfiles: Map<String, SharedActivitySenderProfile>,
        backgroundRefresh: Boolean,
        keepUnfetchedTail: Boolean = false,
        readAllHoldGenerationAtRequest: Long? = null,
    ): SharedActivityState =
            when (result) {
                is DataResult.Content -> {
                    val projectedData = projectedContentData
                        ?: error("content projection missing")
                    val readAllHold = activeReadAllTotalHold(owner)
                    val answerPredatesNewestPress =
                        !append &&
                            readAllHold != null &&
                            !readAllHold.resumed &&
                            readAllHold.generation != readAllHoldGenerationAtRequest
                    val sentReadAllPosition = result.data.readAllPositionSent
                    val matchesCurrentReadAllPress =
                        !answerPredatesNewestPress &&
                            readAllHold != null &&
                            !readAllHold.pending &&
                            readAllHold.position != null &&
                            sentReadAllPosition != null &&
                            sentReadAllPosition == readAllHold.position &&
                            nowMillis() < readAllHold.positionExpiresAtMillis
                    val serverReadAllVerdict =
                        if (matchesCurrentReadAllPress) result.data.readAllIncluded else null
                    // `#triage:#1019`: on `pending`, apply server `readAllCovered` marks on
                    // conversation rows (object rows never carry it); on Unread filter, omit
                    // covered rows so they never flash back as unread. Strip the transient mark
                    // unconditionally so it never leaks into persisted state.
                    var readAllCoveredRemovedRows = 0
                    val readAllMarkedItems =
                        projectedData.items.mapNotNull { item ->
                            val isCovered = item.kind != InboxItemKind.Object && item.readAllCovered == true
                            val marked = item.applyReadAllCoveredMark()
                            if (isCovered && current.selectedFilter == InboxFilter.Unread) {
                                readAllCoveredRemovedRows += 1
                                null
                            } else {
                                marked
                            }
                        }
                    val taskProjected =
                        readAllMarkedItems.withActivityThreadTaskProjection(result.data.server.id.value, tasksDataStore)
                    val followReconciled =
                        taskProjected
                            .reconcileLocallyFollowedThreads(
                                filter = current.selectedFilter,
                                owner = owner,
                                fresh = result.data.staleReason == null,
                            )
                    val locallyRead =
                        followReconciled.items
                            .reconcileLocallyClearedUnreadItems(current.selectedFilter, owner)
                    val pageItems = locallyRead.reconcileLocallyDoneItems(owner)
                    if (result.data.staleReason == null) {
                        val readBehind = servedReadBehindScopes(result.data.items, acceptedReadStateLookupLocked(current))
                        taskProjected.forEach { item ->
                            val scopeId = item.activityRowScopeId()
                            rememberFollowedThreadLocked(
                                item,
                                unreadBaselineConfirmed = scopeId == null || scopeId !in readBehind,
                            )
                        }
                    }
                    // Capture live-moved keys before mergeAnswerByPositionLocked clears them so list drift checks
                    // observe the pre-merge live-move state while also seeing the post-merge adopted rows.
                    val preMergeLiveMovedKeys =
                        if (!append && result.data.staleReason == null && inPlaceDriftCheck.hasPendingWork) {
                            current.items
                                .filter { it.isActivityPositionRow() && rowPositions.isLiveMovedRow(it) }
                                .mapTo(HashSet(), InboxItem::key)
                        } else {
                            null
                        }
                    if (result.data.staleReason == null) forgetAbsentReadStatesLocked(current, result.data.items, listReadMark)
                    beforeRealtimeHighWaterFold()
                    val realtimeReconcile =
                        reconcileRealtimeHighWater(
                            canonicalItems = pageItems.items,
                            append = append,
                            preservePendingRealtimeUnread = backgroundRefresh,
                            // Rows below the fetched pages were not answered yet: their realtime
                            // high-water waits for the page that serves them.
                            pruneUnlisted = !keepUnfetchedTail,
                            revivedKey = realtimeCatchUpTarget?.revivedKey,
                        )
                    // `inbox_row_position_v1`: each answered row the list shows merges by the per-row rule.
                    val (answerItems, positionUnreadDelta) =
                        if (rowPositionOnLocked() && result.data.staleReason == null) {
                            mergeAnswerByPositionLocked(
                                folded = realtimeReconcile.items,
                                served = pageItems.items,
                                shown = current.items,
                                append = append
                            )
                        } else {
                            realtimeReconcile.items to 0
                        }
                    // A remembered (`X-Raft-Stale`) answer can be minutes old: it judges nothing.
                    if (!append && result.data.staleReason == null) {
                        // Web (inboxStore.ts:1850-1909): the check judges the answer after the ledger, as the store keeps it.
                        checkInPlaceDriftLocked(
                            current = current,
                            served = ledgerAdjudicated(pageItems.items, acceptedReadStateLookupLocked(current)),
                            answered = result.data.items,
                            backend = result.data.inboxBackend,
                            adopted = answerItems,
                            liveMovedKeys = preMergeLiveMovedKeys,
                        )
                    }
                    // Web adjudicateServedUnreadAgainstLedger: a Joint row a list answer behind the read left unread is read again.
                    if (result.data.staleReason == null) {
                        answerItems.filter { it.isJointActivityRow() }.forEach { rereadJointBehindReadLocked(it) }
                    }
                    if (!append && rowPositionOnLocked() && result.data.staleReason == null) {
                        val ledgerOf = acceptedReadStateLookupLocked(current)
                        reportListRowsLoweredLocked(
                            served = result.data.items,
                            before = current.items,
                            ledgerOf = ledgerOf,
                            stages =
                                listOf(
                                    ActivityListRowStep.Ledger to ledgerAdjudicated(result.data.items, ledgerOf),
                                    ActivityListRowStep.LocalRead to locallyRead.items,
                                    ActivityListRowStep.Done to pageItems.items,
                                    ActivityListRowStep.Merge to answerItems
                                )
                        )
                    }
                    val fetchedItems =
                        if (append) {
                            (current.items + answerItems).dedupeActivityItems()
                        } else {
                            answerItems.withRetainedReadRows(current, realtimeCatchUpTarget?.revivedKey).dedupeActivityItems()
                        }
                    // #raft-architecture:01d79dc0 / Web preserveLoadedInboxTail: a single-window
                    // reset (<= 100 rows) keeps the loaded tail below it in its shown order when
                    // more rows exist past the window; each fetched row is listed once at its
                    // served position.
                    val unfetchedTail =
                        if (append || !keepUnfetchedTail || current.items.size <= fetchedItems.size) {
                            emptyList()
                        } else {
                            val fetchedKeys = fetchedItems.mapTo(mutableSetOf(), InboxItem::key)
                            current.items.filterNot { item -> item.key in fetchedKeys }
                        }
                    val items =
                        (if (unfetchedTail.isEmpty()) fetchedItems else (fetchedItems + unfetchedTail).dedupeActivityItems())
                            // RFC 077: a re-fetched row of the same latest message without
                            // `latestDelegatedBy` keeps the known label.
                            .withKnownLatestDelegatedLabelsFrom(current.items)
                    val adjustedCanonicalUnreadCount =
                        maxOf(
                            0,
                            projectedData.totalUnreadCount -
                                followReconciled.suppressedUnreadCount -
                                pageItems.suppressedUnreadCount -
                                pageItems.suppressedDoneUnreadCount +
                                positionUnreadDelta
                        )
                    val listedConversationUnread =
                        items
                            .asSequence()
                            .filterNot { it.kind == InboxItemKind.Object }
                            .sumOf { it.unreadCount.coerceAtLeast(0) }
                    val legacyHoldActive =
                        readAllHold != null &&
                            !readAllHold.resumed &&
                            nowMillis() < readAllHold.expiresAtMillis
                    val wholeListView = current.selectedFilter.isReadAllWholeListView()
                    val canonicalUnreadCount =
                        when {
                            append && readAllHold != null &&
                                (readAllHold.pending || readAllHold.serverPending || legacyHoldActive) ->
                                // `#triage:#1019`: a later-page (`LoadMore`) response never ends
                                // the first-page read-all hold and must not overwrite held totals
                                // with a lagging page total.
                                current.totalUnreadCount
                            !append && answerPredatesNewestPress && readAllHold != null &&
                                (readAllHold.pending || readAllHold.serverPending || nowMillis() < readAllHold.expiresAtMillis) -> {
                                // Answer came from a request started before the newest press
                                // finished (or carrying an older token): ignore its verdict and
                                // keep the newest press's held totals intact.
                                markReadAllTotalHoldKeptServerAnswer(owner, readAllHold.generation)
                                current.totalUnreadCount
                            }
                            !append && serverReadAllVerdict == ReadAllIncludedAnswer.Included && readAllHold != null -> {
                                // `#triage:#1019`: only a whole-list view (`All` / `Unread`) retires
                                // the whole-list hold; primary-only / subset scopes (`Pinned`,
                                // `Saved`, `Artifacts`, etc.) speak for their own answer only.
                                if (wholeListView) {
                                    markReadAllTotalHoldIncluded(owner, readAllHold.generation)
                                }
                                if (realtimeReconcile.preserveTotalUnreadFloor) {
                                    maxOf(current.totalUnreadCount, adjustedCanonicalUnreadCount)
                                } else {
                                    adjustedCanonicalUnreadCount
                                }
                            }
                            !append && serverReadAllVerdict == ReadAllIncludedAnswer.Pending && readAllHold != null -> {
                                // `#triage:#1019`: the server confirms the read model does not have
                                // the press yet. Hold past 90 s (up to the 10-minute token TTL),
                                // keeping any uncovered post-press rows on top of held totals.
                                val ownBase = if (readAllHold.resumed) 0 else current.totalUnreadCount
                                if (wholeListView) {
                                    markReadAllTotalHoldServerPending(
                                        owner = owner,
                                        generation = readAllHold.generation,
                                        positionExpiresAtMillis = readAllHold.positionExpiresAtMillis,
                                    )
                                }
                                maxOf(ownBase, listedConversationUnread)
                            }
                            !append && legacyHoldActive &&
                                (readAllHold!!.pending || pageItems.suppressedUnreadCount > 0) -> {
                                // Fallback when server flag is off / verdict is `unknown` / older server:
                                // keep the 90 s time-limited hold until the write catches up.
                                if (wholeListView) {
                                    clearReadAllTotalHoldServerPending(owner, readAllHold.generation)
                                }
                                markReadAllTotalHoldKeptServerAnswer(owner, readAllHold.generation)
                                current.totalUnreadCount
                            }
                            else -> {
                                if (!append && wholeListView && readAllHold != null && !answerPredatesNewestPress) {
                                    clearReadAllTotalHoldServerPending(owner, readAllHold.generation)
                                    if (!readAllHold.pending && pageItems.suppressedUnreadCount == 0 && !readAllHold.resumed) {
                                        clearReadAllTotalHold(owner, readAllHold.generation)
                                    }
                                }
                                if (realtimeReconcile.preserveTotalUnreadFloor) {
                                    maxOf(current.totalUnreadCount, adjustedCanonicalUnreadCount)
                                } else {
                                    adjustedCanonicalUnreadCount
                                }
                            }
                        }
                    val adjustedObjectCounts =
                        result.data.objectCounts?.let { counts ->
                            var adjusted = counts
                            for (obj in pageItems.suppressedUnreadObjects) {
                                adjusted = adjusted.withoutUnreadRow(obj, current.selectedFilter)
                            }
                            for (obj in pageItems.suppressedDoneObjects) {
                                adjusted = adjusted.withoutDoneObjectRow(obj)
                            }
                            adjusted
                        }
                    val nextState =
                        current.copy(
                            snapshot =
                                result.data.copy(
                                    items = items,
                                    totalCount =
                                        if (current.selectedFilter == InboxFilter.Unread) {
                                            maxOf(
                                                0,
                                                projectedData.totalCount -
                                                    readAllCoveredRemovedRows -
                                                    followReconciled.removedRows -
                                                    pageItems.removedUnreadRows -
                                                    pageItems.removedDoneRows
                                            )
                                        } else {
                                            maxOf(0, projectedData.totalCount - followReconciled.removedRows - pageItems.removedDoneRows)
                                        },
                                    totalUnreadCount =
                                        canonicalUnreadCount,
                                    objectCounts = adjustedObjectCounts,
                                    hasMore =
                                        if (unfetchedTail.isNotEmpty() && !current.hasMore && result.data.totalCount <= items.size) {
                                            false
                                        } else {
                                            result.data.hasMore
                                        },
                                    // The kept rows below were read up to the shown offset; a
                                    // LoadMore continues after them (an overlap dedupes by key).
                                    nextOffset =
                                        if (unfetchedTail.isEmpty()) {
                                            result.data.nextOffset
                                        } else {
                                            listOfNotNull(result.data.nextOffset, current.nextOffset).maxOrNull()
                                        }
                                ),
                            senderProfiles = if (append) current.senderProfiles + senderProfiles else senderProfiles,
                            loaded = true,
                            loading = false,
                            refreshing = false,
                            pullRefreshing = false,
                            loadingMore = false,
                            errorCode = null,
                            loadMoreErrorCode = null,
                            // A page appended after the first is never remembered by the server.
                            stale = if (append) current.stale else result.data.staleReason != null,
                            unavailable = if (append) current.unavailable else false
                        )
                    nextState
                }
                is DataResult.Empty -> {
                    if (!append) checkInPlaceDriftLocked(current, emptyList(), emptyList())
                    val realtimeReconcile =
                        if (!append) {
                            reconcileRealtimeHighWater(
                                canonicalItems = emptyList(),
                                append = false,
                                preservePendingRealtimeUnread = backgroundRefresh,
                                revivedKey = realtimeCatchUpTarget?.revivedKey,
                            )
                        } else {
                            ActivityRealtimeReconcileResult(items = emptyList())
                        }
                    val keptEmptyRows = realtimeReconcile.preserveTotalUnreadFloor || realtimeReconcile.items.isNotEmpty()
                    if (!append && !keptEmptyRows) {
                        clearRealtimeHighWaterLocked()
                    }
                    val snapshot =
                        if (append) {
                            current.snapshot?.copy(hasMore = false, nextOffset = null)
                                ?: InboxSnapshot(server = server, items = emptyList())
                        } else {
                            InboxSnapshot(
                                server = server,
                                items = realtimeReconcile.items.withRetainedReadRows(current, realtimeCatchUpTarget?.revivedKey),
                                totalCount =
                                    if (keptEmptyRows) {
                                        maxOf(current.totalCount, realtimeReconcile.items.size)
                                    } else {
                                        0
                                    },
                                totalUnreadCount =
                                    if (realtimeReconcile.preserveTotalUnreadFloor) {
                                        current.totalUnreadCount
                                    } else {
                                        0
                                    }
                            )
                        }
                    val nextState =
                        current.copy(
                            snapshot = snapshot,
                            senderProfiles =
                                if (append || keptEmptyRows) {
                                    current.senderProfiles + senderProfiles
                                } else {
                                    senderProfiles
                                },
                            loaded = true,
                            loading = false,
                            refreshing = false,
                            pullRefreshing = false,
                            loadingMore = false,
                            errorCode = null,
                            loadMoreErrorCode = null,
                            stale = if (append) current.stale else false,
                            unavailable = if (append) current.unavailable else false
                        )
                    nextState
                }
                is DataResult.Error -> {
                    // Task #164 & #wg-mobile-sync:#543: an overload (503 rw_overloaded) or rate
                    // limit (429) while rows are shown keeps them and marks them stale; with
                    // nothing shown the page keeps its load-failed state with Retry.
                    val stale = current.stale || (!append && result.error.isRwOverloadedOrRateLimited && current.snapshot != null)
                    // botiverse/slock #12066: a server without the read warehouse (`503 rw_unconfigured`)
                    // will not catch up on its own; the page says Activity is temporarily unavailable.
                    val unavailable = if (append) current.unavailable else result.error.isRwUnconfigured
                    if (backgroundRefresh) {
                        current.copy(stale = stale, unavailable = unavailable)
                    } else {
                        current.copy(
                            loading = false,
                            refreshing = false,
                            pullRefreshing = false,
                            loadingMore = false,
                            errorCode = if (append) null else result.error.code,
                            loadMoreErrorCode = if (append) result.error.code else null,
                            stale = stale,
                            unavailable = unavailable
                        )
                    }
                }
                is DataResult.NoPermission ->
                    if (backgroundRefresh) {
                        current
                    } else {
                        current.copy(
                            loading = false,
                            refreshing = false,
                            pullRefreshing = false,
                            loadingMore = false,
                            errorCode = if (append) null else result.blocker.code,
                            loadMoreErrorCode = if (append) result.blocker.code else null
                        )
                    }
            }

    private fun acceptCanonicalReplyThreadFacts(nextState: SharedActivityState) {
        val serverId = nextState.ownerServerId?.trim()?.takeIf { it.isNotBlank() } ?: return
        nextState.items.forEach { item ->
            val threadId = item.activityFreshnessThreadId() ?: return@forEach
            replyThreadFreshnessLedger.acceptSummary(
                serverId,
                threadId,
                item.replyThreadSummaryFact()
            )
        }
    }

    private fun reconcileRealtimeHighWater(
        canonicalItems: List<InboxItem>,
        append: Boolean,
        preservePendingRealtimeUnread: Boolean,
        pruneUnlisted: Boolean = true,
        revivedKey: String? = null,
    ): ActivityRealtimeReconcileResult {
        if (append || realtimeHighWater.isEmpty()) {
            return ActivityRealtimeReconcileResult(items = canonicalItems)
        }
        val currentState = _state.value
        val now = nowMillis()
        val currentThreads =
            currentState.items
                .asSequence()
                .filter { item -> item.kind == InboxItemKind.Thread }
                .associateBy { item -> item.key }
        val currentChannels =
            currentState.items
                .asSequence()
                .filter { item -> item.isChannelOrDmRow() }
                .associateBy { item -> item.key }
        val keptChannelKeys = mutableSetOf<String>()
        // Thread rows whose served copy lags the realtime patch (they keep the patched reply).
        val keptThreadKeys = mutableSetOf<String>()
        val canonicalKeys = canonicalItems.mapTo(mutableSetOf()) { item -> item.key }
        var preserveTotalUnreadFloor = false
        val reconciled =
            canonicalItems.map { canonical ->
                val localVersion = realtimeHighWater[canonical.key] ?: return@map canonical
                if (canonical.isChannelOrDmRow()) {
                    val reconciledRow = reconcileRealtimeChannelRow(canonical, localVersion, currentChannels[canonical.key])
                    if (reconciledRow !== canonical) {
                        keptChannelKeys += canonical.key
                        // The kept unread is not in the answer's total yet.
                        if (localVersion.inPlaceUnread) preserveTotalUnreadFloor = true
                    }
                    return@map reconciledRow
                }
                val current = currentThreads[canonical.key]
                // Past the stale-list bound the answer is not lag any more: it wins (web
                // preserveNewerThreadActivity `until`, slock #14247).
                val holdLapsed = localVersion.holdUntilMillis?.let { until -> nowMillis() > until } ?: false
                if (current == null || holdLapsed) {
                    realtimeHighWater.remove(canonical.key)
                    return@map canonical
                }
                if (localVersion.optimisticLocalMessageId != null) {
                    val stillShowingOptimistic =
                        current.latestActivityMessageId?.value == localVersion.optimisticLocalMessageId
                    val canonicalPassedBaseline =
                        if (canonical.isJointActivityRow()) {
                            canonical.jointOptimisticPassedBaseline(optimisticSendBaselines[canonical.key])
                        } else {
                            localVersion.baselineSeq != null &&
                                canonical.latestActivitySeq != null &&
                                isCanonicalActivitySeq(localVersion.baselineSeq) &&
                                isCanonicalActivitySeq(canonical.latestActivitySeq) &&
                                compareActivitySeq(canonical.latestActivitySeq, localVersion.baselineSeq) > 0
                        }
                    if (!stillShowingOptimistic || canonicalPassedBaseline) {
                        realtimeHighWater.remove(canonical.key)
                        optimisticSendBaselines.remove(canonical.key)
                        pendingOptimisticLocalIds.remove(canonical.key)
                        return@map canonical
                    }
                    preserveTotalUnreadFloor = true
                    keptThreadKeys += canonical.key
                    return@map canonical.withRealtimeActivityProjection(current).let { held ->
                        if (localVersion.inPlaceUnread) held.withUnreadOf(current) else held
                    }
                }
                // A canonical row that reached (or passed) the local patch wins
                // outright, unread included: patches never invent unread, so
                // there is no local unread to preserve (web takes the incoming
                // row, preserveNewerThreadActivity, inboxStore.ts:813-870).
                // A canonical row whose latest activity is strictly newer (by seq) than the shown
                // row's also wins. A `thread:updated`-only patch (a joint channel's projected
                // thread, whose `message:new` arrives under the origin thread id and is deduped)
                // moves the count and time but keeps the old preview and marker, so the
                // count/marker rule alone never let the served row back in (fb-c04c1199: the row
                // kept a 03:44 reply with a fresh time while newer replies, the reader's own
                // included, were served).
                // #raft-architecture:#67 (Tenny 52bcc443): a joint row's served seq and the socket's are two
                // sequences, never compared. The answer has caught up only when it carries the live message (by
                // id) or more replies; else the stale-list bound decides (web jointThreadKept). The kept count is
                // the live one only where the patch put unread there (inPlaceUnread), as below.
                val caughtUp =
                    if (canonical.isJointActivityRow()) {
                        canonical.replyCount > localVersion.replyCount || canonical.latestActivityMessageId == localVersion.marker
                    } else {
                        canonical.replyCount > localVersion.replyCount ||
                            (
                                canonical.replyCount == localVersion.replyCount &&
                                    canonical.latestActivityMessageId == localVersion.marker
                                ) ||
                            canonical.servesNewerActivityThan(current) ||
                            canonical.reachesRealtimeSeq(localVersion)
                    }
                if (caughtUp) {
                    realtimeHighWater.remove(canonical.key)
                    return@map canonical
                }
                preserveTotalUnreadFloor = true
                keptThreadKeys += canonical.key
                canonical.withRealtimeActivityProjection(current).let { held ->
                    if (localVersion.inPlaceUnread) held.withUnreadOf(current) else held
                }.let { held ->
                    // #raft-architecture:#67: a kept joint thread shows the live reply's display seq, as a kept joint
                    // channel row does (web jointThreadKept keeps the shown row; display-only, never compared).
                    if (canonical.isJointActivityRow()) held.copy(latestActivitySeq = current.latestActivitySeq) else held
                }
            }
        val missingThreads =
            if (preservePendingRealtimeUnread) {
                currentThreads.values.filter { current ->
                    if (current.key in canonicalKeys) return@filter false
                    val localVersion = realtimeHighWater[current.key] ?: return@filter false
                    val holdLapsed = localVersion.holdUntilMillis?.let { until -> now > until } ?: false
                    !holdLapsed
                }
            } else {
                emptyList()
            }
        // #wg-mobile-feedback:#402 (Hands 434798e9): a channel/DM row (notably a joint channel row
        // patched by applyChannelMessageNewPatch outside mergeAnswerByPositionLocked) can be bumped
        // to the top by a live message while a lagging page-1 refresh still omits it. Keep the row
        // inside its bounded hold so it does not appear → disappear → reappear. Revived retained
        // read rows in Unread stay delegated to withRetainedReadRows (web keepRevivedRowShown).
        val missingChannels =
            if (preservePendingRealtimeUnread) {
                currentChannels.values.filter { current ->
                    if (current.key in canonicalKeys) return@filter false
                    if (current.key == revivedKey && current.key in currentState.retainedReadRowKeys) return@filter false
                    if (!currentState.selectedFilter.keepsReadActivityRows() && !current.showsUnread) return@filter false
                    val localVersion = realtimeHighWater[current.key] ?: return@filter false
                    val holdLapsed = localVersion.holdUntilMillis?.let { until -> now > until } ?: true
                    if (holdLapsed) return@filter false
                    if (localVersion.optimisticLocalMessageId != null) {
                        current.lastMessageId?.value == localVersion.optimisticLocalMessageId
                    } else {
                        localVersion.seq != null && current.latestActivitySeq == localVersion.seq
                    }
                }
            } else {
                emptyList()
            }
        val missingCurrent = missingThreads + missingChannels
        val missingKeys = missingCurrent.mapTo(mutableSetOf(), InboxItem::key)
        if (missingThreads.isNotEmpty() || missingChannels.any { it.showsUnread && realtimeHighWater[it.key]?.inPlaceUnread == true }) {
            preserveTotalUnreadFloor = true
        }
        realtimeHighWater.keys.toList().forEach { key ->
            val localVersion = realtimeHighWater[key]
            val holdLapsed = localVersion?.holdUntilMillis?.let { until -> now > until } ?: false
            if (holdLapsed || (pruneUnlisted && key !in canonicalKeys && key !in missingKeys)) {
                realtimeHighWater.remove(key)
                if (localVersion?.optimisticLocalMessageId != null) {
                    optimisticSendBaselines.remove(key)
                    pendingOptimisticLocalIds.remove(key)
                }
            }
        }
        return ActivityRealtimeReconcileResult(
            // A serving-row projection can lag the message event that produced
            // the local high-water. Keep that row in its current position until
            // a canonical response carries the same marker; otherwise the UI
            // exposes an appear→disappear flash between the two stages.
            items =
                (missingCurrent + reconciled).dedupeActivityItems().let { items ->
                    // A kept row holds the newest message, which the served order (the view's,
                    // without it) does not know: it stays on top instead of dropping back (web
                    // preserveNewerChannelActivity / preserveNewerThreadActivity). Rows held from
                    // realtime (kept channel rows, kept thread rows and missing held rows) keep
                    // the order they are shown in now, so a stale answer never flips them.
                    // Hands 62498f69: a thread row patched to the top dropped back under the old
                    // head on the lagging re-read and returned when the server caught up, so the
                    // first row alternated between the two.
                    // A held row goes back above the served rows its time is newer than, not above
                    // all of them: a row held after newer activity reached other rows sat over
                    // them, older rows on top (artin, 1.23.0: three 25-60 min threads over
                    // "just now" rows).
                    if (keptChannelKeys.isEmpty() && keptThreadKeys.isEmpty() && missingChannels.isEmpty()) {
                        items
                    } else {
                        val shownOrder = currentState.items.withIndex().associate { (index, item) -> item.key to index }
                        val heldKeys = keptChannelKeys + keptThreadKeys + missingKeys
                        val held = items.filter { it.key in heldKeys }.sortedBy { shownOrder[it.key] ?: Int.MAX_VALUE }
                        activityRowsWithHeldRowsAtTheirTime(served = items.filterNot { it.key in heldKeys }, held = held)
                    }
                },
            preserveTotalUnreadFloor = preserveTotalUnreadFloor
        )
    }

    /**
     * A channel/DM row patched from `message:new` keeps its newer message until the server's row
     * reaches that seq or the stale-list bound ([ActivityLocalMutationHoldMillis]) lapses (web
     * `preserveNewerChannelActivity`, slock #11208). Only the message fields come from the patch:
     * unread, mention and every other server fact are the answer's.
     */
    private fun reconcileRealtimeChannelRow(
        canonical: InboxItem,
        localVersion: ActivityRealtimeHighWater,
        current: InboxItem?
    ): InboxItem {
        val holdLapsed = localVersion.holdUntilMillis?.let { until -> nowMillis() > until } ?: true
        if (localVersion.optimisticLocalMessageId != null) {
            val stillShowingOptimistic =
                current != null && current.lastMessageId?.value == localVersion.optimisticLocalMessageId
            val canonicalPassedBaseline =
                if (canonical.isJointActivityRow()) {
                    canonical.jointOptimisticPassedBaseline(optimisticSendBaselines[canonical.key])
                } else {
                    localVersion.baselineSeq != null &&
                        canonical.latestActivitySeq != null &&
                        isCanonicalActivitySeq(localVersion.baselineSeq) &&
                        isCanonicalActivitySeq(canonical.latestActivitySeq) &&
                        compareActivitySeq(canonical.latestActivitySeq, localVersion.baselineSeq) > 0
                }
            if (current == null || holdLapsed || !stillShowingOptimistic || canonical.latestHiddenForMe || canonicalPassedBaseline) {
                realtimeHighWater.remove(canonical.key)
                optimisticSendBaselines.remove(canonical.key)
                pendingOptimisticLocalIds.remove(canonical.key)
                return canonical
            }
            return canonical.copy(
                lastMessageId = current.lastMessageId,
                lastMessagePreview = current.lastMessagePreview,
                lastMessageAt = current.lastMessageAt,
                lastMessageSenderName = current.lastMessageSenderName,
                lastMessageSenderId = current.lastMessageSenderId,
                lastMessageSenderKind = current.lastMessageSenderKind,
                lastMessageSenderAvatarWireValue = current.lastMessageSenderAvatarWireValue,
                latestDelegatedBy = current.latestDelegatedBy,
                latestRetracted = current.latestRetracted,
                latestHiddenForMe = current.latestHiddenForMe,
                latestMessageArtifactIds = current.latestMessageArtifactIds,
            ).let { held -> if (localVersion.inPlaceUnread) held.withUnreadOf(current) else held }
        }
        val localSeq = localVersion.seq
        // #raft-architecture:#67 (Tenny 52bcc443): a joint row's served seq is not the socket's sequence. The answer
        // has caught up only when it carries the live message (by id; web jointAnswerCaughtUp).
        val caughtUp =
            if (canonical.isJointActivityRow()) {
                canonical.lastMessageId == localVersion.marker || canonical.latestActivityMessageId == localVersion.marker
            } else {
                canonical.latestActivitySeq == null || compareActivitySeq(canonical.latestActivitySeq, localSeq) >= 0
            }
        if (
            current == null ||
            localSeq == null ||
            current.latestActivitySeq != localSeq ||
            holdLapsed ||
            canonical.latestHiddenForMe ||
            caughtUp
        ) {
            realtimeHighWater.remove(canonical.key)
            return canonical
        }
        return canonical.copy(
            lastMessageId = current.lastMessageId,
            lastMessagePreview = current.lastMessagePreview,
            lastMessageAt = current.lastMessageAt,
            lastMessageSenderName = current.lastMessageSenderName,
            lastMessageSenderId = current.lastMessageSenderId,
            lastMessageSenderKind = current.lastMessageSenderKind,
            lastMessageSenderAvatarWireValue = current.lastMessageSenderAvatarWireValue,
            latestDelegatedBy = current.latestDelegatedBy,
            latestMessageArtifactIds = current.latestMessageArtifactIds,
            latestActivitySeq = current.latestActivitySeq
        ).let { held -> if (localVersion.inPlaceUnread) held.withUnreadOf(current) else held }
    }

    /**
     * #raft-architecture:#67: whether a served joint row [this] has moved past the pre-optimistic-send
     * [baseline] row. Both rows carry server `created_at` (never client clock) and server message IDs,
     * so we decide by reply count (threads), message ID, and server timestamp — never by seq.
     */
    private fun InboxItem.jointOptimisticPassedBaseline(baseline: InboxItem?): Boolean {
        baseline ?: return false
        if (kind == InboxItemKind.Thread && replyCount > baseline.replyCount) return true
        val canonicalId = if (kind == InboxItemKind.Thread) latestActivityMessageId else lastMessageId
        val baselineId = if (baseline.kind == InboxItemKind.Thread) baseline.latestActivityMessageId else baseline.lastMessageId
        if (baselineId == null && canonicalId != null) return true
        if (canonicalId != null && baselineId != null && canonicalId == baselineId) return false
        val canonicalAt = parseRaftTimestampEpochMillisOrNull(jointLatestMessageAt())
        val baselineAt = parseRaftTimestampEpochMillisOrNull(baseline.jointLatestMessageAt())
        return canonicalAt != null && baselineAt != null && canonicalAt > baselineAt
    }

    /** `mobile_inbox_inplace_v0`: a served row behind an in-place patch keeps the patched unread. */
    private fun InboxItem.withUnreadOf(current: InboxItem): InboxItem =
        copy(
            unreadCount = current.unreadCount,
            firstUnreadMessageId = current.firstUnreadMessageId,
            hasMention = current.hasMention,
            firstMentionMessageId = current.firstMentionMessageId
        )

    /**
     * This served row reached the reply a `message:new` patch showed: its seq is past it, or the
     * same reply (web preserveNewerThreadActivity decides by seq when both sides carry one). The
     * reply count does not decide then: a `thread:updated` counted before the `message:new` of the
     * same reply counts it twice, and the higher local count held the row forever.
     */
    private fun InboxItem.reachesRealtimeSeq(localVersion: ActivityRealtimeHighWater): Boolean {
        val local = localVersion.seq ?: return false
        val served = latestActivitySeq ?: return false
        val comparison = compareActivitySeq(served, local)
        return comparison > 0 || (comparison == 0 && (latestActivityMessageId == localVersion.marker || latestHiddenForMe))
    }

    /** Both rows carry a content frontier and this (served) one is strictly past the shown one. */
    private fun InboxItem.servesNewerActivityThan(current: InboxItem): Boolean {
        val served = latestActivitySeq ?: return false
        val shown = current.latestActivitySeq ?: return false
        return compareActivitySeq(served, shown) > 0
    }

    private fun InboxItem.withRealtimeActivityProjection(current: InboxItem): InboxItem =
        // Until the canonical row reaches the same message/reply high-water, it
        // predates the local message fact. Preserve the locally-derived unread
        // range as part of that same atomic projection; otherwise the stale
        // snapshot briefly flips the row back to read before its successor.
        copy(
            latestActivityMessageId = current.latestActivityMessageId,
            latestActivityPreview = current.latestActivityPreview,
            latestActivityAt = current.latestActivityAt,
            latestActivitySenderName = current.latestActivitySenderName,
            latestActivitySenderId = current.latestActivitySenderId,
            latestActivitySenderKind = current.latestActivitySenderKind,
            latestActivitySenderAvatarWireValue = current.latestActivitySenderAvatarWireValue,
            latestDelegatedBy = current.latestDelegatedBy,
            latestMessageArtifactIds = current.latestMessageArtifactIds,
            replyCount = current.replyCount,
            unreadCount = current.unreadCount,
            firstUnreadMessageId = current.firstUnreadMessageId
        ).withActivityFollowStateProjection()

    private fun clearSnapshotForMarkAllRead(
        target: InboxSnapshot,
        keepTargetRows: Boolean,
    ): InboxSnapshot =
        target.copy(
            // The list does not change: every listed row stays, shown read, until the user
            // moves on. In Unread they all join the rows retained for this visit (stdrc 10-23).
            items =
                if (keepTargetRows) {
                    target.items.map {
                        it.copy(
                            unreadCount = 0,
                            firstUnreadMessageId = null,
                            firstMentionMessageId = null,
                            hasMention = false,
                            markedUnread = false,
                        )
                    }
                } else {
                    emptyList()
                },
            totalCount = if (keepTargetRows) target.totalCount else 0,
            totalUnreadCount = 0,
            activeUnreadCount = target.activeUnreadCount?.let { 0 },
            objectCounts = target.objectCounts?.copy(objectUnreadCount = 0, objectMentionUnreadCount = 0),
        )

    private fun markAllRead() {
        val previous = _state.value
        val snapshot = previous.snapshot ?: return
        // A row marked unread with no count (botiverse/slock #11795) is read by it too.
        if (snapshot.totalUnreadCount <= 0 && snapshot.items.none(InboxItem::markedUnread)) return
        synchronized(realtimeOwnerLock) {
            invalidateAllKnownFollowedThreadUnreadBaselinesLocked()
            inPlaceDriftCheck.clearAllPartialReads()
        }
        val keepsRows = previous.selectedFilter.keepsReadActivityRows()
        val updatedSnapshot =
            snapshot.copy(
                // The list does not change: every listed row stays, shown read, until the user
                // moves on. In Unread they all join the rows retained for this visit (stdrc 10-23).
                items =
                    snapshot.items.map {
                        it.copy(
                            unreadCount = 0,
                            firstUnreadMessageId = null,
                            firstMentionMessageId = null,
                            hasMention = false,
                            markedUnread = false,
                        )
                    },
                totalCount = if (keepsRows) snapshot.totalCount else 0,
                totalUnreadCount = 0,
                activeUnreadCount = snapshot.activeUnreadCount?.let { 0 },
                objectCounts = snapshot.objectCounts?.copy(objectUnreadCount = 0, objectMentionUnreadCount = 0),
            )
        // `#triage:#1055`: keep every cached peer filter snapshot (e.g. `filterSnapshots[All]`
        // when Mark all as read is pressed under `Unread`) synchronized with the local read-all so
        // switching back to `All` never flashes pre-press unread counts or row badges before the
        // network refresh returns.
        val updatedFilterSnapshots =
            previous.filterSnapshots.mapValues { (cachedFilter, cachedSnapshot) ->
                clearSnapshotForMarkAllRead(cachedSnapshot, cachedFilter.keepsReadActivityRows())
            }
        val retainedReadRowKeys =
            if (keepsRows) {
                previous.retainedReadRowKeys
            } else {
                snapshot.items.mapTo(previous.retainedReadRowKeys.toMutableSet(), InboxItem::key)
            }
        val overlayOwner = overlayOwner(previous)
        val readGenerations = rememberUnreadCleared(overlayOwner, snapshot.items)
        val pendingHoldTtl =
            maxOf(
                localMutationHoldMillis,
                pendingReadAllPollDelayMillis.coerceAtLeast(0L) * pendingReadAllMaxPolls.coerceAtLeast(1) + 15_000L,
            )
        val readAllHoldGeneration = armReadAllTotalHold(overlayOwner, pending = true, ttlMillis = pendingHoldTtl)
        val traceServerId =
            previous.ownerServerId?.trim()?.takeIf { it.isNotBlank() }
                ?: snapshot.server.id.value.trim().takeIf { it.isNotBlank() }
        val readAllTracePress =
            traceServerId?.let { sid ->
                readAllSettledTrace.beginPress(
                    serverId = sid,
                    owner = overlayOwner,
                    items = snapshot.items,
                    selectedFilter = previous.selectedFilter,
                    holdGeneration = readAllHoldGeneration,
                )
            }
        reduceState(
            SharedActivityIntent.MarkAllRead,
            previous.copy(
                snapshot = updatedSnapshot,
                filterSnapshots = updatedFilterSnapshots,
                errorCode = null,
                retainedReadRowKeys = retainedReadRowKeys,
            )
        )
        activityPinsStore?.applyMarkAllRead(previous.ownerServerId ?: snapshot.server.id.value)
        scope.launch {
            var readAllHoldSettled = false
            var readAllTraceSettled = false
            try {
                withOverlaySettlement(readOverlay, overlayOwner, readGenerations) {
                    val serverId = currentServerId()
                    val clientRequestId = serverId?.let { ownActivityRequests.mint() }
                    val result = serverId?.let { readReceiptRepository.markInboxReadAll(it, clientRequestId) }
                        ?: DataResult.NoPermission(PermissionBlocker(code = "server_missing"))
                    val pendingMutation = (result as? DataResult.Content)?.data?.pendingMutation
                    if (pendingMutation != null && serverId != null) {
                        readAllSettledTrace.markPending(readAllTracePress)
                        // `#triage:#988` / `#triage:#1019`: `202` means the global read-all was admitted
                        // but has not finished applying on Postgres yet. Wait for `GET /api/read-mutations/frontier`
                        // to report terminal (and capture `X-Raft-Read-All-Position`) before refreshing.
                        val frontier = awaitPendingReadAllFrontier(serverId, overlayOwner, pendingMutation)
                        val terminal = frontier.terminal
                        val stillSameOwner = currentServerId() == serverId && overlayOwner(_state.value) == overlayOwner
                        val ackedReadSeq = pendingMutation.authoritySeq.takeIf { terminal && it > 0L }
                        recordReadAllBadgeLowering(serverId, ackedReadSeq)
                        readOverlay.confirmReadAll(overlayOwner, readGenerations) { null }
                        if (terminal) {
                            val recordedPosition =
                                readAllPositionRegistry.record(
                                    accountId = overlayOwner?.userId,
                                    serverId = serverId.value,
                                    position = frontier.readAllPosition,
                                )
                            transitionReadAllTotalHoldToCatchUp(
                                owner = overlayOwner,
                                generation = readAllHoldGeneration,
                                position = recordedPosition?.position,
                                positionExpiresAtMillis = recordedPosition?.expiresAtMillis ?: 0L,
                            )
                        } else {
                            clearReadAllTotalHold(overlayOwner, readAllHoldGeneration)
                        }
                        readAllHoldSettled = true
                        if (stillSameOwner) {
                            readAllSettledTrace.onWriteApplied(readAllTracePress, wasPending = true)
                            readAllTraceSettled = true
                            onUnreadCountsChanged()
                            load(
                                refresh = true,
                                pullRefresh = false,
                                backgroundRefresh = true,
                                supersedeInFlight = true,
                                intent = SharedActivityIntent.Refresh,
                                fetchReason = InboxFetchReason.Manual,
                            )
                        } else {
                            readAllSettledTrace.onWriteAbandoned(readAllTracePress)
                            readAllTraceSettled = true
                        }
                        return@withOverlaySettlement
                    }
                    val owner =
                        readReceiptOwnerFactory
                            ?.invoke(previous.ownerServerId.orEmpty(), previous.ownerUserId.orEmpty())
                            ?.toReadStateV1ProductionOwner()
                    var selected = false
                    if (result is DataResult.Content && owner != null) {
                        result.data.scopes.forEach { ack ->
                            val disposition =
                                readStateV1Canary?.applyMutationAck(
                                    owner = owner,
                                    channelId = ack.channelId.value,
                                    readStateVersion = ack.readStateVersion,
                                    maxReadSeq = ack.maxReadSeq,
                                )
                            selected = selected || (disposition != null && disposition !is ReadStateV1ProductionDisposition.Legacy)
                        }
                    }
                    if (selected || result is DataResult.Content || result is DataResult.Empty) {
                        val cleanReadSeq = (result as? DataResult.Content)?.data?.readSeq?.takeIf { it > 0L }
                        if (serverId != null) {
                            recordReadAllBadgeLowering(serverId, cleanReadSeq)
                        }
                        val readAllPosition = (result as? DataResult.Content)?.data?.readAllPosition
                        val recordedPosition =
                            if (serverId != null) {
                                readAllPositionRegistry.record(
                                    accountId = overlayOwner?.userId,
                                    serverId = serverId.value,
                                    position = readAllPosition,
                                )
                            } else {
                                null
                            }
                        // #raft-architecture:#67: each conversation's ack bounds its rows' holds.
                        val ackByChannel =
                            (result as? DataResult.Content)?.data?.scopes.orEmpty()
                                .mapNotNull { ack -> ack.maxReadSeq?.takeIf { it >= 0L }?.let { ack.channelId.value to it.toString() } }
                                .toMap()
                        val channelByKey = snapshot.items.associate { it.key to it.readReceiptChannelId()?.value }
                        val reread = readOverlay.confirmReadAll(overlayOwner, readGenerations) { key -> channelByKey[key]?.let(ackByChannel::get) }
                        if (reread.isNotEmpty()) {
                            val scopeByKey = snapshot.items.associate { it.key to it.activityRowScopeId() }
                            synchronized(realtimeOwnerLock) {
                                if (rowPositionOnLocked()) rereadRowsPastReadAckLocked(reread.mapNotNull { scopeByKey[it] })
                            }
                        }
                        transitionReadAllTotalHoldToCatchUp(
                            owner = overlayOwner,
                            generation = readAllHoldGeneration,
                            position = recordedPosition?.position,
                            positionExpiresAtMillis = recordedPosition?.expiresAtMillis ?: 0L,
                        )
                        readAllHoldSettled = true
                        val stillSameOwner = serverId != null && currentServerId() == serverId && overlayOwner(_state.value) == overlayOwner
                        if (stillSameOwner) {
                            readAllSettledTrace.onWriteApplied(readAllTracePress, wasPending = false)
                        } else {
                            readAllSettledTrace.onWriteAbandoned(readAllTracePress)
                        }
                        readAllTraceSettled = true
                        onUnreadCountsChanged()
                        // Web refreshes in the background after a successful read-all
                        // (slock 1bb70cbeb, inboxStore.ts:1405-1408); supersede any pre-press
                        // in-flight load so the refresh carries the new read-all position token.
                        load(
                            refresh = true,
                            pullRefresh = false,
                            backgroundRefresh = true,
                            supersedeInFlight = true,
                            intent = SharedActivityIntent.Refresh,
                            fetchReason = InboxFetchReason.Manual,
                        )
                    } else {
                        clearReadAllTotalHold(overlayOwner, readAllHoldGeneration)
                        readAllHoldSettled = true
                        readAllSettledTrace.onWriteFailed(readAllTracePress)
                        readAllTraceSettled = true
                        ownActivityRequests.forget(clientRequestId)
                        readOverlay.forgetAll(overlayOwner, readGenerations)
                        if (serverId != null && _state.value.selectedFilter != InboxFilter.All) {
                            val accountId = _state.value.ownerUserId?.trim()?.takeIf { it.isNotBlank() }
                            if (accountId != null) {
                                runCatching {
                                    onSummaryInvalidated(
                                        ActivityUnreadSummaryInvalidation(
                                            accountId = accountId,
                                            serverId = serverId.value,
                                            source = "activity:mark_all_read_failed",
                                            trigger = null,
                                        )
                                    )
                                }
                            }
                        }
                        onUnreadCountsChanged()
                        refreshAfterFailure(previous, "activity_mark_all_read_failed")
                    }
                }
            } catch (cancellation: CancellationException) {
                if (!readAllTraceSettled) {
                    readAllSettledTrace.onWriteAbandoned(readAllTracePress)
                    readAllTraceSettled = true
                }
                throw cancellation
            } catch (error: Throwable) {
                if (!readAllTraceSettled) {
                    readAllSettledTrace.onWriteFailed(readAllTracePress)
                    readAllTraceSettled = true
                }
                throw error
            } finally {
                if (!readAllHoldSettled) {
                    clearReadAllTotalHold(overlayOwner, readAllHoldGeneration)
                }
                if (!readAllTraceSettled) {
                    readAllSettledTrace.onWriteAbandoned(readAllTracePress)
                }
            }
        }
    }

    private fun recordReadAllBadgeLowering(serverId: ServerId, cleanReadSeq: Long?) {
        val badgeState = RaftVersionedBadgeStore.state.value
        if (badgeState.hasFullSnapshot && badgeState.effectiveByServer.containsKey(serverId.value)) {
            RaftVersionedBadgeStore.recordLocalLoweringWrite(
                serverId = serverId.value,
                newLocalCount = 0,
                readSeq = cleanReadSeq,
                isTimeOnlyAction = false,
            )
        } else if (cleanReadSeq != null) {
            RaftVersionedBadgeStore.recordObservedReadSeq(
                serverId = serverId.value,
                readSeq = cleanReadSeq,
            )
        }
    }

    private suspend fun awaitPendingReadAllFrontier(
        serverId: ServerId,
        expectedOwner: ActivityOverlayOwner?,
        pending: ReadMutationPendingReceipt,
    ): ReadMutationFrontierResult {
        val maxAttempts = pendingReadAllMaxPolls.coerceAtLeast(1)
        var consecutiveErrors = 0
        for (attempt in 0 until maxAttempts) {
            if (currentServerId() != serverId || overlayOwner(_state.value) != expectedOwner) {
                return ReadMutationFrontierResult(terminal = false)
            }
            if (attempt > 0 && pendingReadAllPollDelayMillis > 0L) {
                delay(pendingReadAllPollDelayMillis)
            }
            if (currentServerId() != serverId || overlayOwner(_state.value) != expectedOwner) {
                return ReadMutationFrontierResult(terminal = false)
            }
            val frontier =
                readReceiptRepository.checkReadMutationFrontier(
                    serverId = serverId,
                    mutationId = pending.mutationId,
                    authoritySeq = pending.authoritySeq,
                )
            when (frontier?.terminal) {
                true -> return frontier
                false -> consecutiveErrors = 0
                null -> {
                    consecutiveErrors += 1
                    if (consecutiveErrors >= 5) return ReadMutationFrontierResult(terminal = false)
                }
            }
        }
        return ReadMutationFrontierResult(terminal = false)
    }

    private fun markDone(intent: SharedActivityIntent.MarkDone) {
        val requestedItem = intent.item
        val previous = _state.value
        if (intent.listOwnerUserId != null && previous.ownerUserId != null && intent.listOwnerUserId != previous.ownerUserId) {
            return
        }
        val activeServerId = previous.ownerServerId ?: previous.snapshot?.server?.id?.value
        val sameListAccount =
            intent.listOwnerUserId != null &&
                intent.listOwnerServerId != null &&
                intent.listOwnerUserId == previous.ownerUserId
        val sameListServer =
            intent.listOwnerServerId == null ||
                (sameListAccount && intent.listOwnerServerId == activeServerId)
        val overlayOwner = if (sameListServer) overlayOwner(previous) else null
        val heldItem = if (sameListServer) previous.items.firstOrNull { it.key == requestedItem.key } else null
        if (requestedItem.kind == InboxItemKind.MentionAction) {
            // Local-only resolution: there is no server write and no newer marker
            // that could ever retire it, so it lives outside the expiring overlay
            // (a 90s hold would let the unresolved row come back).
            if (sameListServer && previous.snapshot != null) {
                if (overlayOwner != null) rememberResolvedMentionAction(overlayOwner, requestedItem.key)
                if (heldItem != null) removeItemOptimistically(heldItem)
            }
            return
        }
        if (previous.snapshot == null && !sameListAccount) return
        // Web inboxStore.markDone (slock 1bb70cbeb + #20071): bind Done to the row this store
        // currently holds and name its storage-space frontier — except when `asPressed` is true
        // (a system line arrived during the Undo wait), which writes the pressed row as it was
        // without naming a position the viewer never saw.
        val item =
            if (intent.asPressed) {
                requestedItem.takeIf { heldItem != null || sameListAccount }
            } else {
                heldItem ?: requestedItem.takeIf { sameListAccount }
            }
        val frontier = item?.activityDoneRequestFrontier()?.toInboxDoneFrontier()
        if (item == null || frontier == null) {
            diagnosticsLogger(
                "activity_mark_done result=refused reason=${if (item == null) "row_not_held" else "invalid_done_frontier"} " +
                    "itemKey=${requestedItem.key}"
            )
            if (sameListServer && previous.snapshot != null) {
                load(refresh = true, pullRefresh = false, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
            }
            return
        }
        val targetChannelId = item.readReceiptChannelId()
        if (targetChannelId == null) {
            if (sameListServer && previous.snapshot != null) {
                refreshAfterFailure(previous, "activity_thread_channel_missing")
            }
            return
        }
        // The overlay entry is pending until the server confirms the Done;
        // confirmation starts this row's own hold.
        val commitNow = nowMillis()
        val waitMs = intent.waitMs.coerceAtLeast(0L)
        val clickedAtMillis = commitNow - waitMs
        val rowKind = item.activityDoneTraceRowKind()
        val wasUnreadAtClick = intent.wasUnreadAtClick ?: (item.unreadCount > 0)
        val traceServerId = overlayOwner?.serverId ?: intent.listOwnerServerId ?: activeServerId
        if (rowKind != null && traceServerId != null) {
            activityDoneTraceSink(
                traceServerId,
                ActivityDoneTraceEvent.DoneCommitted(
                    trigger = intent.commitTrigger,
                    rowKind = rowKind,
                    wasUnreadAtClick = wasUnreadAtClick,
                    waitMs = waitMs,
                    frontierCaughtUp = intent.frontierCaughtUp,
                ),
            )
        }
        val localDoneMeta =
            rowKind?.let { kind ->
                ActivityLocalDoneMeta(
                    shownLatestActivitySeq = item.latestActivitySeq?.takeIf(::isCanonicalActivitySeq),
                    isJoint = item.isJointActivityRow(),
                    rowKind = kind,
                    wasUnreadAtClick = wasUnreadAtClick,
                    clickedAtMillis = clickedAtMillis,
                )
            }
        val hasReadStateMarker = item.readStateLatestActivitySeq?.takeIf(::isCanonicalActivitySeq) != null
        val doneGenerations =
            if (overlayOwner != null && hasReadStateMarker) {
                doneFrontierHold.forget(overlayOwner, item.key)
                doneOverlay.remember(overlayOwner, item, localDoneMeta = localDoneMeta, awaitingSend = true)
                    ?.let { generation -> mapOf(item.key to generation) }
                    .orEmpty()
            } else {
                overlayOwner?.let { owner -> doneOverlay.forget(owner, item.key) }
                emptyMap()
            }
        val frontierHoldGeneration =
            if (overlayOwner != null && !hasReadStateMarker) {
                doneFrontierHold.hold(overlayOwner, item, awaitingSend = true)
            } else {
                null
            }
        val markerNullDone = overlayOwner != null && doneGenerations.isEmpty() && localDoneMeta != null
        if (markerNullDone) {
            activityDoneTraceSink(
                overlayOwner.serverId,
                ActivityDoneTraceEvent.ItemReappeared(
                    cause = ActivityReappearCause.MarkerNull,
                    rowKind = localDoneMeta.rowKind,
                    wasUnreadAtClick = wasUnreadAtClick,
                    msSinceClick = nowMillis() - clickedAtMillis,
                    seqChanged = ActivitySeqChange.None,
                ),
            )
            doneReappearTrace.noteUnheld(item.key, item, localDoneMeta)
        } else {
            doneReappearTrace.forgetUnheld(item.key)
        }
        if (heldItem != null) {
            removeItemOptimistically(heldItem, clearFollowedUnread = !intent.asPressed)
        }
        synchronized(realtimeOwnerLock) {
            if (sameListServer) {
                realtimeHighWater.remove(item.key)
                optimisticSendBaselines.remove(item.key)
                pendingOptimisticLocalIds.remove(item.key)
                if (realtimeCatchUpTarget?.channelId?.value == targetChannelId.value) {
                    resetRealtimeCatchUpLocked()
                }
            }
            inPlaceDriftCheck.clearPartialReadPending(targetChannelId.value)
            cancelDeferredSyncRowCheckLocked(targetChannelId.value)
            inPlaceDriftCheck.noteSyncRowDeleted(targetChannelId.value)
            if (intent.asPressed) {
                invalidateKnownFollowedThreadUnreadBaselineLocked(targetChannelId.value)
            }
        }
        val pressedBy = intent.listOwnerUserId ?: previous.ownerUserId
        val queueServerId = intent.listOwnerServerId ?: activeServerId
        val pressedOwner =
            traceServerId?.let { serverId ->
                ActivityOverlayOwner(
                    serverId = serverId,
                    userId = overlayOwner?.userId ?: intent.listOwnerUserId ?: previous.ownerUserId,
                )
            }
        val pressedDoneGeneration =
            if (pressedOwner != null) {
                synchronized(realtimeOwnerLock) {
                    if (intent.asPressed) {
                        val shownRow = if (heldItem != null && heldItem.kind == item.kind) heldItem else item
                        notePressedDoneLocked(
                            owner = pressedOwner,
                            channelId = targetChannelId,
                            shownRow = shownRow,
                            taskId = item.taskConversation?.taskId,
                        )
                    } else {
                        forgetPressedDoneLocked(targetChannelId.value, generation = null)
                        null
                    }
                }
            } else {
                null
            }
        activityPinsStore?.onLocalDoneCommitted(queueServerId, item.key)
        scope.launch {
            withOverlaySettlement(doneOverlay, overlayOwner, doneGenerations) {
                var frontierHoldSettled = false
                var pressedDoneKeptWaiting = false
                try {
                    // #triage:#823 (slock #18914 / #18915): through this server's Done queue, sent
                    // as the person who pressed; the holds' caps run from the send.
                    val outcome =
                        sendThroughDoneQueue(
                            serverId = queueServerId,
                            pressedBy = pressedBy,
                            onSend = {
                                if (overlayOwner != null) {
                                    doneGenerations[item.key]?.let { doneOverlay.startSendCap(overlayOwner, item.key, it) }
                                    if (frontierHoldGeneration != null) {
                                        doneFrontierHold.restart(overlayOwner, item.key, frontierHoldGeneration)
                                    }
                                }
                            },
                        ) {
                            // The row's own server (#wg-mobile-sync:#516): a Done flushed from
                            // another server's list is not sent to the selected server.
                            val writeServerId = queueServerId?.let(::ServerId)
                            if (item.kind == InboxItemKind.Thread) {
                                conversationRepository.markThreadDone(writeServerId, targetChannelId, frontier)
                            } else {
                                inboxRepository.markDone(writeServerId, targetChannelId, frontier)
                            }
                        }
                    val result =
                        when (outcome) {
                            is ActivityDoneWriteOutcome.Sent -> outcome.result
                            ActivityDoneWriteOutcome.NotSentWriterChanged -> {
                                if (pressedDoneGeneration != null) {
                                    synchronized(realtimeOwnerLock) {
                                        forgetPressedDoneLocked(targetChannelId.value, pressedDoneGeneration)
                                    }
                                }
                                doneReappearTrace.forget(item.key)
                                doneOverlay.forgetAll(overlayOwner, doneGenerations)
                                diagnosticsLogger("activity_mark_done result=not_sent reason=writer_changed key=${item.key}")
                                return@withOverlaySettlement
                            }
                        }
                    when {
                        result is DataResult.Content || result is DataResult.Empty -> {
                            doneReappearTrace.forgetCommitted(item.key)
                            val generation = doneGenerations[item.key]
                            val confirmed =
                                overlayOwner != null &&
                                    generation != null &&
                                    doneOverlay.confirm(overlayOwner, item.key, generation)
                            val frontierHeld =
                                overlayOwner != null &&
                                    frontierHoldGeneration != null &&
                                    doneFrontierHold.restart(overlayOwner, item.key, frontierHoldGeneration)
                            frontierHoldSettled = true
                            if (confirmed && localDoneMeta != null) {
                                doneReappearTrace.noteCommitted(item.key, item, localDoneMeta)
                            } else if (markerNullDone) {
                                doneReappearTrace.commitUnheld(item.key, item, frontierHeld = frontierHeld)
                            }
                            if (intent.asPressed) {
                                // slock #20071: an as-pressed Done clears unread only once
                                // `activity_done:updated` names a stored position covering every
                                // message this store knows for the conversation.
                                pressedDoneKeptWaiting = true
                            } else {
                                recordVersionedBadgeLocalLowering(
                                    serverId = traceServerId,
                                    loweredUnreadCount = item.unreadCount,
                                    isTimeOnlyAction = true,
                                )
                                publishLocalViewerStateWrite(
                                    serverId = traceServerId,
                                    userId = overlayOwner?.userId ?: intent.listOwnerUserId ?: previous.ownerUserId,
                                ) { writeOwner ->
                                    SyncCoreViewerStateWrite.MarkedDone(
                                        owner = writeOwner,
                                        channelId = targetChannelId,
                                        taskId = item.taskConversation?.taskId,
                                    )
                                }
                                onUnreadCountsChanged()
                            }
                            if (sameListServer && previous.snapshot != null) {
                                // Web refreshes after a confirmed Done with the hold still armed.
                                load(refresh = true, pullRefresh = false, backgroundRefresh = true, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
                            }
                        }
                        result.isDoneTargetGone404() -> {
                            // botiverse/slock #17352 (9b5c5c4f5): a deleted conversation cannot be marked
                            // Done again; keep the row off Activity with the Done hold armed, skip
                            // done_failed & noteCommitted, and refresh in background.
                            if (pressedDoneGeneration != null) {
                                synchronized(realtimeOwnerLock) {
                                    forgetPressedDoneLocked(targetChannelId.value, pressedDoneGeneration)
                                }
                            }
                            doneReappearTrace.forget(item.key)
                            doneOverlay.confirmAll(overlayOwner, doneGenerations)
                            if (overlayOwner != null && frontierHoldGeneration != null) {
                                doneFrontierHold.restart(overlayOwner, item.key, frontierHoldGeneration)
                            }
                            frontierHoldSettled = true
                            recordVersionedBadgeLocalLowering(
                                serverId = traceServerId,
                                loweredUnreadCount = item.unreadCount,
                                isTimeOnlyAction = true,
                            )
                            publishLocalViewerStateWrite(
                                serverId = traceServerId,
                                userId = overlayOwner?.userId ?: intent.listOwnerUserId ?: previous.ownerUserId,
                            ) { writeOwner ->
                                SyncCoreViewerStateWrite.MarkedDone(
                                    owner = writeOwner,
                                    channelId = targetChannelId,
                                    taskId = item.taskConversation?.taskId,
                                )
                            }
                            onUnreadCountsChanged()
                            if (sameListServer && previous.snapshot != null) {
                                load(refresh = true, pullRefresh = false, backgroundRefresh = true, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
                            }
                        }
                        else -> {
                            // 409/412 (frontier moved / space required) land here too: like
                            // web, drop the hold and take the refreshed row; never replay.
                            if (pressedDoneGeneration != null) {
                                synchronized(realtimeOwnerLock) {
                                    forgetPressedDoneLocked(targetChannelId.value, pressedDoneGeneration)
                                }
                            }
                            doneReappearTrace.forget(item.key)
                            doneOverlay.forgetAll(overlayOwner, doneGenerations)
                            if (overlayOwner != null && frontierHoldGeneration != null) {
                                doneFrontierHold.forget(overlayOwner, item.key, frontierHoldGeneration)
                            }
                            frontierHoldSettled = true
                            if (rowKind != null && traceServerId != null) {
                                activityDoneTraceSink(
                                    traceServerId,
                                    ActivityDoneTraceEvent.ItemReappeared(
                                        cause = ActivityReappearCause.DoneFailed,
                                        rowKind = rowKind,
                                        wasUnreadAtClick = wasUnreadAtClick,
                                        msSinceClick = nowMillis() - clickedAtMillis,
                                        seqChanged = ActivitySeqChange.None,
                                    ),
                                )
                            }
                            if (sameListServer && previous.snapshot != null) {
                                refreshAfterFailure(previous, "activity_mark_done_failed")
                            } else {
                                diagnosticsLogger(
                                    "activity_mark_done_other_owner result=failed serverId=${intent.listOwnerServerId} key=${item.key}"
                                )
                            }
                        }
                    }
                } finally {
                    if (!frontierHoldSettled && overlayOwner != null && frontierHoldGeneration != null) {
                        doneFrontierHold.forget(overlayOwner, item.key, frontierHoldGeneration)
                    }
                    if (!pressedDoneKeptWaiting && pressedDoneGeneration != null) {
                        synchronized(realtimeOwnerLock) {
                            forgetPressedDoneLocked(targetChannelId.value, pressedDoneGeneration)
                        }
                    }
                }
            }
        }
    }

    private fun DataResult<*>.isDoneTargetGone404(): Boolean =
        this is DataResult.Error && error.code == "http_404"

    /**
     * Second Done triggered when a held storage-frontier row's served marker caught up with the
     * in-place realtime activity the user already saw at click time (#proj-o11y:#53, mirrors web
     * `inboxDoneMarkerOnlyCaughtUp` in `slock #16943`).
     */
    private fun scheduleFrontierCatchUpDone(
        owner: ActivityOverlayOwner,
        item: InboxItem,
        meta: ActivityLocalDoneMeta,
    ) {
        val frontier = item.activityDoneRequestFrontier()?.toInboxDoneFrontier() ?: return
        val targetChannelId = item.readReceiptChannelId() ?: return
        scope.launch {
            val current = _state.value
            if (overlayOwner(current) != owner) return@launch
            activityDoneTraceSink(
                owner.serverId,
                ActivityDoneTraceEvent.DoneCommitted(
                    trigger = ActivityDoneCommitTrigger.FrontierCatchUp,
                    rowKind = meta.rowKind,
                    wasUnreadAtClick = meta.wasUnreadAtClick,
                    waitMs = nowMillis() - meta.clickedAtMillis,
                    frontierCaughtUp = true,
                ),
            )
            val doneGenerations =
                doneOverlay.remember(owner, item, localDoneMeta = meta, awaitingSend = true)
                    ?.let { generation -> mapOf(item.key to generation) }
                    .orEmpty()
            withOverlaySettlement(doneOverlay, owner, doneGenerations) {
                val outcome =
                    sendThroughDoneQueue(
                        serverId = owner.serverId,
                        pressedBy = owner.userId,
                        onSend = { doneGenerations[item.key]?.let { doneOverlay.startSendCap(owner, item.key, it) } },
                    ) {
                        val writeServerId = ServerId(owner.serverId)
                        if (item.kind == InboxItemKind.Thread) {
                            conversationRepository.markThreadDone(writeServerId, targetChannelId, frontier)
                        } else {
                            inboxRepository.markDone(writeServerId, targetChannelId, frontier)
                        }
                    }
                val result =
                    when (outcome) {
                        is ActivityDoneWriteOutcome.Sent -> outcome.result
                        ActivityDoneWriteOutcome.NotSentWriterChanged -> {
                            doneReappearTrace.forget(item.key)
                            doneOverlay.forgetAll(owner, doneGenerations)
                            diagnosticsLogger("activity_mark_done_frontier_catch_up result=not_sent reason=writer_changed key=${item.key}")
                            return@withOverlaySettlement
                        }
                    }
                when {
                    result is DataResult.Content || result is DataResult.Empty -> {
                        doneReappearTrace.forget(item.key)
                        val generation = doneGenerations[item.key]
                        val confirmed = generation != null && doneOverlay.confirm(owner, item.key, generation)
                        if (confirmed) {
                            doneReappearTrace.noteCommitted(item.key, item, meta)
                        }
                        onUnreadCountsChanged()
                        val latest = _state.value
                        if (overlayOwner(latest) == owner && latest.snapshot != null) {
                            load(
                                refresh = true,
                                pullRefresh = false,
                                backgroundRefresh = true,
                                intent = SharedActivityIntent.Refresh,
                                fetchReason = InboxFetchReason.Manual,
                            )
                        }
                    }
                    result.isDoneTargetGone404() -> {
                        doneReappearTrace.forget(item.key)
                        doneOverlay.confirmAll(owner, doneGenerations)
                        onUnreadCountsChanged()
                        val latest = _state.value
                        if (overlayOwner(latest) == owner && latest.snapshot != null) {
                            load(
                                refresh = true,
                                pullRefresh = false,
                                backgroundRefresh = true,
                                intent = SharedActivityIntent.Refresh,
                                fetchReason = InboxFetchReason.Manual,
                            )
                        }
                    }
                    else -> {
                        doneReappearTrace.forget(item.key)
                        doneOverlay.forgetAll(owner, doneGenerations)
                        activityDoneTraceSink(
                            owner.serverId,
                            ActivityDoneTraceEvent.ItemReappeared(
                                cause = ActivityReappearCause.DoneFailed,
                                rowKind = meta.rowKind,
                                wasUnreadAtClick = meta.wasUnreadAtClick,
                                msSinceClick = nowMillis() - meta.clickedAtMillis,
                                seqChanged = ActivitySeqChange.None,
                            ),
                        )
                        val latest = _state.value
                        if (overlayOwner(latest) == owner && latest.snapshot != null) {
                            refreshAfterFailure(latest, "activity_mark_done_frontier_catch_up_failed")
                        }
                    }
                }
            }
        }
    }

    /**
     * Done on an object row (web `markObjectRowDone`): out of the list at once, through its newest
     * event (`doneFrontierSeq`), held against a lagging list by the Done overlay; a failure brings it
     * back with a refresh. The object counts move with it.
     *
     * When flushed across a server switch (`listOwnerServerId != activeServerId` within the same
     * account), sends Done to the captured server without mutating or refreshing the newly active
     * server's snapshot or `objectCounts`.
     */
    private fun markObjectDone(intent: SharedActivityIntent.MarkDone) {
        val requestedItem = intent.item
        val previous = _state.value
        if (intent.listOwnerUserId != null && previous.ownerUserId != null && intent.listOwnerUserId != previous.ownerUserId) {
            return
        }
        val activeServerId = previous.ownerServerId ?: previous.snapshot?.server?.id?.value
        val targetServerId = intent.listOwnerServerId ?: activeServerId ?: return
        val sameServer = intent.listOwnerServerId == null || intent.listOwnerServerId == activeServerId
        val heldItem = if (sameServer) previous.items.firstOrNull { it.key == requestedItem.key } else null
        val item = heldItem ?: requestedItem
        val row = item.activityObject ?: return
        val overlayOwner = if (sameServer) overlayOwner(previous) else null
        val doneGenerations =
            overlayOwner
                ?.let { owner -> doneOverlay.remember(owner, item, awaitingSend = true) }
                ?.let { generation -> mapOf(item.key to generation) }
                .orEmpty()
        if (sameServer) removeObjectRowOptimistically(item)
        activityPinsStore?.onLocalDoneCommitted(targetServerId, item.key)
        val pressedBy = intent.listOwnerUserId ?: previous.ownerUserId
        scope.launch {
            withOverlaySettlement(doneOverlay, overlayOwner, doneGenerations) {
                val repo = activityObjectsRepository
                var clientRequestId: String? = null
                // #triage:#823: through the server's Done queue; the hold's cap runs from the send.
                val outcome =
                    sendThroughDoneQueue(
                        serverId = targetServerId,
                        pressedBy = pressedBy,
                        onSend = {
                            if (overlayOwner != null) {
                                doneGenerations[item.key]?.let { doneOverlay.startSendCap(overlayOwner, item.key, it) }
                            }
                        },
                    ) {
                        clientRequestId = repo?.let { ownActivityRequests.mint() }
                        repo?.act(targetServerId, ActivityObjectAction.Done, row, clientRequestId)
                    }
                val result =
                    when (outcome) {
                        is ActivityDoneWriteOutcome.Sent -> outcome.result
                        ActivityDoneWriteOutcome.NotSentWriterChanged -> {
                            doneOverlay.forgetAll(overlayOwner, doneGenerations)
                            diagnosticsLogger("activity_object_done result=not_sent reason=writer_changed key=${item.key}")
                            return@withOverlaySettlement
                        }
                    }
                when {
                    result is DataResult.Content -> {
                        doneOverlay.confirmAll(overlayOwner, doneGenerations)
                        recordVersionedBadgeLocalLowering(
                            serverId = targetServerId,
                            loweredUnreadCount = item.unreadCount,
                            isTimeOnlyAction = true,
                        )
                        onUnreadCountsChanged()
                    }
                    result?.isDoneTargetGone404() == true -> {
                        ownActivityRequests.forget(clientRequestId)
                        doneOverlay.confirmAll(overlayOwner, doneGenerations)
                        recordVersionedBadgeLocalLowering(
                            serverId = targetServerId,
                            loweredUnreadCount = item.unreadCount,
                            isTimeOnlyAction = true,
                        )
                        onUnreadCountsChanged()
                        if (sameServer && previous.snapshot != null) {
                            load(refresh = true, pullRefresh = false, backgroundRefresh = true, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
                        }
                    }
                    else -> {
                        ownActivityRequests.forget(clientRequestId)
                        doneOverlay.forgetAll(overlayOwner, doneGenerations)
                        if (sameServer) {
                            refreshAfterFailure(previous, "activity_object_done_failed")
                        } else {
                            diagnosticsLogger(
                                "activity_object_done_other_server result=failed serverId=$targetServerId key=${item.key}"
                            )
                        }
                    }
                }
            }
        }
    }

    /** Undo an object row's Done (its toast): the row shows again from the server. */
    private fun undoObjectDone(item: InboxItem) {
        val row = item.activityObject ?: return
        val current = _state.value
        val serverId = current.ownerServerId ?: current.snapshot?.server?.id?.value ?: return
        overlayOwner(current)?.let { owner -> doneOverlay.forget(owner, item.key) }
        val pressedBy = current.ownerUserId
        scope.launch {
            val repo = activityObjectsRepository
            var clientRequestId: String? = null
            // #triage:#823: the Done's queue, so the undo is sent after its Done.
            val outcome =
                sendThroughDoneQueue(serverId = serverId, pressedBy = pressedBy) {
                    clientRequestId = repo?.let { ownActivityRequests.mint() }
                    repo?.act(serverId, ActivityObjectAction.Undone, row, clientRequestId)
                }
            if (outcome !is ActivityDoneWriteOutcome.Sent) {
                diagnosticsLogger("activity_object_undone result=not_sent reason=writer_changed key=${item.key}")
                return@launch
            }
            val result = outcome.result
            if (result !is DataResult.Content) {
                ownActivityRequests.forget(clientRequestId)
                diagnosticsLogger("activity_object_undone result=failed key=${item.key}")
            }
            onUnreadCountsChanged()
            load(refresh = true, pullRefresh = false, backgroundRefresh = true, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
        }
    }

    /** Read on an object row (opening it, or the menu): unread clears at once; a failure refreshes. */
    private fun markObjectRead(item: InboxItem) {
        if (item.unreadCount <= 0) return
        val row = item.activityObject ?: return
        val previous = _state.value
        val snapshot = previous.snapshot ?: return
        val serverId = previous.ownerServerId ?: snapshot.server.id.value
        synchronized(realtimeOwnerLock) { retainReadRowLocked(SharedActivityIntent.MarkRead(item), item) }
        val retained = _state.value
        val retainedSnapshot = retained.snapshot ?: return
        val overlayOwner = overlayOwner(retained)
        val readGenerations = rememberUnreadCleared(overlayOwner, listOf(item))
        val keepsRow = retained.keepsReadRow(item.key)
        reduceState(
            SharedActivityIntent.MarkRead(item),
            retained.copy(
                snapshot =
                    retainedSnapshot.copy(
                        items =
                            if (keepsRow) {
                                retainedSnapshot.items.map { existing ->
                                    if (existing.key == item.key) existing.copy(unreadCount = 0, hasMention = false) else existing
                                }
                            } else {
                                retainedSnapshot.items.filterNot { it.key == item.key }
                            },
                        objectCounts = retainedSnapshot.objectCounts?.withoutUnreadRow(item, retained.selectedFilter),
                    ),
                errorCode = null,
            ),
        )
        val rollbackObjectPinRead = activityPinsStore?.applyLocalRead(serverId, item.key, read = true)
        scope.launch {
            withOverlaySettlement(readOverlay, overlayOwner, readGenerations) {
                val repo = activityObjectsRepository
                val clientRequestId = repo?.let { ownActivityRequests.mint() }
                val result = repo?.act(serverId, ActivityObjectAction.Read, row, clientRequestId)
                if (result !is DataResult.Content) {
                    ownActivityRequests.forget(clientRequestId)
                    readOverlay.forgetAll(overlayOwner, readGenerations)
                    rollbackObjectPinRead?.invoke()
                    onUnreadCountsChanged()
                    refreshAfterFailure(previous, "activity_object_read_failed")
                } else {
                    readOverlay.confirmAll(overlayOwner, readGenerations)
                    onUnreadCountsChanged()
                }
            }
        }
    }

    /**
     * Unfollow an object (Artifacts `DELETE /api/artifacts/:id/subscription`). The panel sends it only
     * once its Undo toast has ended; the row then says it is no longer followed.
     */
    private fun unfollowObject(item: InboxItem) {
        val row = item.activityObject ?: return
        val current = _state.value
        val serverId = current.ownerServerId ?: current.snapshot?.server?.id?.value ?: return
        scope.launch {
            val result = activityObjectsRepository?.unfollow(serverId, row)
            if (result !is DataResult.Content) {
                diagnosticsLogger("activity_object_unfollow result=failed key=${item.key}")
                return@launch
            }
            activityPinsStore?.onLocalDoneCommitted(serverId, item.key)
            val latest = _state.value
            val snapshot = latest.snapshot ?: return@launch
            reduceState(
                SharedActivityIntent.UnfollowObject(item),
                latest.copy(
                    snapshot =
                        snapshot.copy(
                            items =
                                snapshot.items.map { existing ->
                                    if (existing.key != item.key) {
                                        existing
                                    } else {
                                        existing.copy(isFollowing = false, activityObject = existing.activityObject?.copy(isFollowing = false))
                                    }
                                },
                        ),
                ),
            )
        }
    }

    private fun removeObjectRowOptimistically(item: InboxItem) {
        val current = _state.value
        val snapshot = current.snapshot ?: return
        reduceState(
            SharedActivityIntent.MarkDone(item),
            current.copy(
                snapshot =
                    snapshot.copy(
                        items = snapshot.items.filterNot { it.key == item.key },
                        objectCounts = snapshot.objectCounts?.withoutDoneObjectRow(item),
                    ),
                errorCode = null,
                retainedReadRowKeys = current.retainedReadRowKeys - item.key,
            ),
        )
    }

    /**
     * Apply an Activity thread follow mutation through the existing shared
     * thread transport.  The optimistic projection is intentionally limited
     * to the server-owned boolean and attention clearing; it never invents
     * unread/mention state when a row is followed again.
     */
    private fun unfollowThread(intent: SharedActivityIntent.UnfollowThread) {
        val item = intent.item
        if (!item.isThreadActivityItem()) {
            intent.onSettled?.invoke(false)
            return
        }
        if (item.isUnfollowedActivityThread) {
            intent.onSettled?.invoke(true)
            return
        }
        val state = _state.value
        val heldIndex = state.items.indexOfFirst { it.key == item.key }
        val heldItem = state.items.getOrNull(heldIndex)
        // A deferred Unfollow (Activity's Undo toast) can land after the list moved to another
        // filter: still unfollow the swiped row, but only for the account and server it was listed for.
        val sameListOwner =
            intent.listOwnerUserId != null &&
                intent.listOwnerServerId != null &&
                intent.listOwnerUserId == state.ownerUserId &&
                intent.listOwnerServerId == state.ownerServerId
        val threadId = item.threadChannelId?.value
        val parentChannelId = (heldItem ?: item).parentChannelId?.value
        fun settleHome(phase: HomeThreadUnfollowPhase) {
            threadId?.let {
                onThreadUnfollowProjection(
                    SharedHomeIntent.ProjectThreadUnfollow(
                        threadChannelId = it,
                        phase = phase,
                        parentChannelId = parentChannelId,
                    )
                )
            }
        }
        // Nothing is written for a row of another list: Home gets back the unread it cleared.
        val currentItem = heldItem ?: item.takeIf { sameListOwner } ?: run {
            settleHome(HomeThreadUnfollowPhase.Restored)
            intent.onSettled?.invoke(false)
            return
        }
        // Already unfollowed (the server counts no unread for it): the clear stands.
        if (currentItem.isUnfollowedActivityThread) {
            settleHome(HomeThreadUnfollowPhase.Confirmed)
            intent.onSettled?.invoke(true)
            return
        }
        if (!beginThreadFollowMutation(item.key)) {
            intent.onSettled?.invoke(true)
            return
        }
        val previous = _state.value
        val owner = overlayOwner(previous)
        val followGeneration =
            synchronized(realtimeOwnerLock) {
                forgetKnownFollowedThreadLocked(currentItem)
                owner?.let { threadFollowOverlay.remember(it, currentItem, following = false) }
            }
        val originalRetained = item.key in previous.retainedReadRowKeys
        if (heldItem != null) updateThreadFollowProjection(item.key, following = false)
        val unfollowPinServerId = intent.listOwnerServerId ?: previous.ownerServerId ?: previous.snapshot?.server?.id?.value
        if (threadId != null) {
            activityPinsStore?.onLocalThreadUnfollowed(unfollowPinServerId, threadId)
        }
        scope.launch {
            var accepted = false
            var overlayForgotten = false
            try {
                val threadChannelId = currentItem.threadChannelId
                val result = try {
                    if (threadChannelId == null) {
                        DataResult.Error(ScreenError("activity_thread_channel_missing"))
                    } else {
                        conversationRepository.unfollowThread(threadChannelId)
                    }
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    DataResult.Error(ScreenError("activity_unfollow_failed", serverMessage = error.message))
                } finally {
                    // A cancelled request must release the duplicate-request fence;
                    // otherwise a transient scope cancellation disables the row's
                    // next explicit action until the store is reset.
                    finishThreadFollowMutation(item.key)
                }
                accepted = result.isAcceptedThreadFollowMutation()
                settleHome(
                    if (accepted) HomeThreadUnfollowPhase.Confirmed else HomeThreadUnfollowPhase.Restored
                )
                if (accepted) {
                    if (owner != null && followGeneration != null) {
                        threadFollowOverlay.confirm(owner, currentItem.key, followGeneration)
                    }
                    val targetServerId = intent.listOwnerServerId ?: previous.ownerServerId ?: previous.snapshot?.server?.id?.value
                    recordVersionedBadgeLocalLowering(
                        serverId = targetServerId,
                        loweredUnreadCount = currentItem.unreadCount,
                        isTimeOnlyAction = true,
                    )
                    if (threadChannelId != null) {
                        publishLocalViewerStateWrite(
                            serverId = targetServerId,
                            userId = intent.listOwnerUserId ?: previous.ownerUserId,
                        ) { writeOwner ->
                            SyncCoreViewerStateWrite.ThreadFollowChanged(
                                owner = writeOwner,
                                channelId = threadChannelId,
                                following = false,
                                parentChannelId = currentItem.parentChannelId,
                                taskId = currentItem.taskConversation?.taskId,
                            )
                        }
                    }
                    onUnreadCountsChanged()
                    // The mutation response is the server acknowledgement for
                    // this explicit user action.  A later Activity refresh (or
                    // re-entry) remains the canonical reconciliation point; do
                    // not issue a second request here that could race the action
                    // and briefly resurrect a stale follow state.
                } else {
                    if (owner != null && followGeneration != null) {
                        threadFollowOverlay.forget(owner, currentItem.key, followGeneration)
                        overlayForgotten = true
                    }
                    rollbackThreadUnfollowAfterFailure(
                        previous = previous,
                        originalRow = heldItem,
                        originalIndex = heldIndex,
                        originalFilter = previous.selectedFilter,
                        originalRetained = originalRetained,
                        code = result.failureCodeOr("activity_unfollow_failed"),
                    )
                }
                takeDeferredThreadFollow(item.key)?.let(::followThread)
            } finally {
                if (!accepted && !overlayForgotten && owner != null && followGeneration != null) {
                    threadFollowOverlay.forget(owner, currentItem.key, followGeneration)
                }
                intent.onSettled?.invoke(accepted)
            }
        }
    }

    /**
     * Follow an unfollowed thread row again (the menu's Follow, or Undo of a swiped Unfollow).
     *
     * A row this filter still lists is followed in place. A row the filter dropped when it was
     * unfollowed (Unread, Mentions) is followed from [item] and the list reloads in the background,
     * so the row comes back from the server rather than from a guessed position. A Follow that
     * arrives while the row's Unfollow is in flight runs once that settles.
     */
    private fun followThread(item: InboxItem) {
        if (!item.isThreadActivityItem() || !item.isUnfollowedActivityThread) return
        val currentItem = _state.value.items.firstOrNull { it.key == item.key }
        if (currentItem != null && !currentItem.isUnfollowedActivityThread) return
        if (!beginThreadFollowMutation(item.key)) {
            // Not deferred: the mutation in flight settled in between, so follow now.
            if (!deferThreadFollow(item)) followThread(item)
            return
        }
        val previous = _state.value
        val target = currentItem ?: item
        val owner = overlayOwner(previous)
        val followGeneration = owner?.let { threadFollowOverlay.remember(it, target, following = true) }
        if (currentItem != null) updateThreadFollowProjection(item.key, following = true)
        scope.launch {
            var accepted = false
            var overlayForgotten = false
            try {
                val parentMessageId = target.parentMessageId
                val taskConversationId = target.threadChannelId?.takeIf { target.isTaskConversation }
                val result = try {
                    when {
                        // Task v2 (web `followActivityThread`): a task conversation has no parent
                        // message; it is followed by its own (local) channel id.
                        taskConversationId != null -> conversationRepository.followTaskConversation(taskConversationId)
                        parentMessageId == null -> DataResult.Error(ScreenError("activity_parent_message_missing"))
                        else -> conversationRepository.followThread(parentMessageId)
                    }
                } catch (error: Throwable) {
                    if (error is CancellationException) throw error
                    DataResult.Error(ScreenError("activity_follow_failed", serverMessage = error.message))
                } finally {
                    finishThreadFollowMutation(item.key)
                }
                accepted = result.isAcceptedThreadFollowMutation()
                if (accepted) {
                    if (owner != null && followGeneration != null) {
                        threadFollowOverlay.confirm(owner, target.key, followGeneration)
                    }
                    val followServerId = _state.value.ownerServerId ?: previous.ownerServerId
                    val resolvedThreadId = (result as? DataResult.Content)?.data?.threadChannelId ?: target.threadChannelId
                    if (!followServerId.isNullOrBlank()) {
                        onThreadFollowProjection(
                            SharedHomeIntent.NoteLoungeThreadFollowed(
                                serverId = followServerId,
                                parentChannelId = target.parentChannelId?.value,
                                threadChannelId = resolvedThreadId?.value,
                            )
                        )
                        if (resolvedThreadId != null) {
                            publishLocalViewerStateWrite(
                                serverId = followServerId,
                                userId = _state.value.ownerUserId ?: previous.ownerUserId,
                            ) { writeOwner ->
                                SyncCoreViewerStateWrite.ThreadFollowChanged(
                                    owner = writeOwner,
                                    channelId = resolvedThreadId,
                                    following = true,
                                    parentChannelId = target.parentChannelId,
                                    taskId = target.taskConversation?.taskId,
                                )
                            }
                        }
                    }
                    onUnreadCountsChanged()
                    if (currentItem == null) {
                        load(refresh = true, pullRefresh = false, backgroundRefresh = true, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
                    }
                } else {
                    if (owner != null && followGeneration != null) {
                        threadFollowOverlay.forget(owner, target.key, followGeneration)
                        overlayForgotten = true
                    }
                    rollbackThreadFollowAfterFailure(
                        previous = previous,
                        originalRow = currentItem,
                        code = result.failureCodeOr("activity_follow_failed"),
                    )
                }
                takeDeferredThreadFollow(item.key)?.let(::followThread)
            } finally {
                if (!accepted && !overlayForgotten && owner != null && followGeneration != null) {
                    threadFollowOverlay.forget(owner, target.key, followGeneration)
                }
            }
        }
    }

    /** Parks [item]'s Follow behind the row's mutation in flight; false when none is in flight any more. */
    private fun deferThreadFollow(item: InboxItem): Boolean =
        synchronized(realtimeOwnerLock) {
            if (item.key !in pendingThreadFollowMutations) return@synchronized false
            deferredThreadFollows = deferredThreadFollows + (item.key to item)
            true
        }

    private fun takeDeferredThreadFollow(key: String): InboxItem? =
        synchronized(realtimeOwnerLock) {
            deferredThreadFollows[key]?.also { deferredThreadFollows = deferredThreadFollows - key }
        }

    private fun DataResult<ThreadActionResult>.failureCodeOr(fallback: String): String =
        when (this) {
            is DataResult.Error -> error.code.ifBlank { fallback }
            is DataResult.NoPermission -> blocker.code.ifBlank { fallback }
            is DataResult.Content,
            is DataResult.Empty -> fallback
        }

    /** A successful response with `ok=false` did not acknowledge the mutation. */
    private fun DataResult<ThreadActionResult>.isAcceptedThreadFollowMutation(): Boolean =
        when (this) {
            is DataResult.Content -> data.changed
            // Empty is the deployed legacy success shape for an idempotent
            // action; retain the optimistic state until the next refresh.
            is DataResult.Empty -> true
            is DataResult.Error,
            is DataResult.NoPermission -> false
        }

    private fun InboxItem.isThreadActivityItem(): Boolean =
        kind == InboxItemKind.Thread

    private fun beginThreadFollowMutation(key: String): Boolean =
        synchronized(realtimeOwnerLock) {
            if (key in pendingThreadFollowMutations) {
                false
            } else {
                pendingThreadFollowMutations += key
                true
            }
        }

    private fun finishThreadFollowMutation(key: String) {
        synchronized(realtimeOwnerLock) {
            pendingThreadFollowMutations -= key
        }
    }

    private fun projectPendingDeferredHide(intent: SharedActivityIntent.ProjectPendingDeferredHide) {
        synchronized(realtimeOwnerLock) {
            val current = _state.value
            if (current.pendingDeferredHide == intent.pending) return@synchronized
            reduceState(intent, current.copy(pendingDeferredHide = intent.pending))
        }
    }

    /**
     * Marks [threadChannelId] followed in the local Activity snapshot without sending a Follow
     * network request (used when `PUT /api/activity/pins` auto-follows an unfollowed thread on the
     * server).
     */
    private fun noteThreadFollowedLocally(threadChannelId: String) {
        val cleanId = threadChannelId.trim().takeIf { it.isNotEmpty() } ?: return
        updateThreadFollowProjection(threadPinKey(cleanId), following = true)
    }

    private fun updateThreadFollowProjection(key: String, following: Boolean) {
        synchronized(realtimeOwnerLock) {
            val current = _state.value
            val snapshot = current.snapshot ?: return@synchronized
            val target = snapshot.items.firstOrNull { it.key == key } ?: return@synchronized
            if (!following) {
                forgetKnownFollowedThreadLocked(target)
                realtimeHighWater.remove(key)
                target.activityRowScopeId()?.let { scopeId -> rowPositions.start(scopeId, target.latestActivitySeq) }
            }
            val updatedSnapshot =
                snapshot.projectActivityFollowMutation(
                    itemKey = key,
                    following = following,
                    filter = current.selectedFilter,
                    retainedReadRowKeys = current.retainedReadRowKeys
                )
            reduceState(
                if (following) {
                    SharedActivityIntent.FollowThread(target)
                } else {
                    SharedActivityIntent.UnfollowThread(target)
                },
                current.copy(
                    snapshot = updatedSnapshot,
                    errorCode = null,
                    retainedReadRowKeys =
                        if (!following && !current.selectedFilter.listsUnfollowedActivityThreads) {
                            current.retainedReadRowKeys - key
                        } else {
                            current.retainedReadRowKeys
                        },
                    pendingDeferredHide = current.pendingDeferredHide?.takeUnless { it.itemKey == key }
                )
            )
        }
    }

    private fun rollbackThreadUnfollowAfterFailure(
        previous: SharedActivityState,
        originalRow: InboxItem?,
        originalIndex: Int,
        originalFilter: InboxFilter,
        originalRetained: Boolean,
        code: String,
    ) {
        var shouldRefresh = false
        synchronized(realtimeOwnerLock) {
            val current = _state.value
            if (current.ownerServerId != previous.ownerServerId || current.ownerUserId != previous.ownerUserId) {
                return@synchronized
            }
            shouldRefresh = true
            if (originalRow != null) {
                rememberFollowedThreadLocked(originalRow, unreadBaselineConfirmed = false)
            }
            val snapshot = current.snapshot
            val nextSnapshot =
                if (snapshot == null || originalRow == null || current.selectedFilter != originalFilter) {
                    snapshot
                } else {
                    val existingIndex = snapshot.items.indexOfFirst { it.key == originalRow.key }
                    if (existingIndex >= 0) {
                        val existing = snapshot.items[existingIndex]
                        val unreadDelta =
                            if (existing.isUnfollowedActivityThread) {
                                (originalRow.unreadCount - existing.unreadCount).coerceAtLeast(0)
                            } else {
                                0
                            }
                        val restoredItems =
                            snapshot.items.toMutableList().apply {
                                this[existingIndex] =
                                    existing.copy(
                                        isFollowing = originalRow.isFollowing,
                                        unreadCount = maxOf(existing.unreadCount, originalRow.unreadCount),
                                        firstUnreadMessageId = existing.firstUnreadMessageId ?: originalRow.firstUnreadMessageId,
                                        hasMention = existing.hasMention || originalRow.hasMention,
                                    )
                            }
                        snapshot.copy(
                            items = restoredItems,
                            totalUnreadCount = snapshot.totalUnreadCount + unreadDelta,
                        )
                    } else {
                        val insertAt = originalIndex.coerceIn(0, snapshot.items.size)
                        val restoredItems =
                            snapshot.items.toMutableList().apply {
                                add(insertAt, originalRow)
                            }
                        val alreadyLeftCount =
                            !originalFilter.keepsReadActivityRows() &&
                                originalRetained &&
                                !originalRow.showsUnread
                        snapshot.copy(
                            items = restoredItems,
                            totalCount = if (alreadyLeftCount) snapshot.totalCount else snapshot.totalCount + 1,
                            totalUnreadCount = snapshot.totalUnreadCount + originalRow.unreadCount.coerceAtLeast(0),
                        )
                    }
                }
            val nextRetained =
                if (originalRetained && originalRow != null) {
                    current.retainedReadRowKeys + originalRow.key
                } else {
                    current.retainedReadRowKeys
                }
            val updatedFilters =
                if (nextSnapshot != null) {
                    mapOf(current.selectedFilter to nextSnapshot)
                } else {
                    emptyMap()
                }
            _state.value =
                current.copy(
                    snapshot = nextSnapshot,
                    filterSnapshots = updatedFilters,
                    retainedReadRowKeys = nextRetained,
                    loading = false,
                    refreshing = false,
                    pullRefreshing = false,
                    loadingMore = false,
                    errorCode = code,
                )
        }
        if (shouldRefresh) {
            load(refresh = true, pullRefresh = false, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
        }
    }

    private fun rollbackThreadFollowAfterFailure(
        previous: SharedActivityState,
        originalRow: InboxItem?,
        code: String,
    ) {
        var shouldRefresh = false
        synchronized(realtimeOwnerLock) {
            val current = _state.value
            if (current.ownerServerId != previous.ownerServerId || current.ownerUserId != previous.ownerUserId) {
                return@synchronized
            }
            shouldRefresh = true
            val snapshot = current.snapshot
            val nextSnapshot =
                if (snapshot == null || originalRow == null) {
                    snapshot
                } else {
                    val existingIndex = snapshot.items.indexOfFirst { it.key == originalRow.key }
                    if (existingIndex < 0) {
                        snapshot
                    } else {
                        val existing = snapshot.items[existingIndex]
                        forgetKnownFollowedThreadLocked(existing)
                        val restoredItems =
                            snapshot.items.toMutableList().apply {
                                this[existingIndex] =
                                    existing.copy(
                                        isFollowing = originalRow.isFollowing,
                                        unreadCount = 0,
                                        firstUnreadMessageId = null,
                                        hasMention = false,
                                    )
                            }
                        snapshot.copy(
                            items = restoredItems,
                            totalUnreadCount = (snapshot.totalUnreadCount - existing.unreadCount.coerceAtLeast(0)).coerceAtLeast(0),
                        ).projectActivityFilter(current.selectedFilter)
                    }
                }
            val updatedFilters =
                if (nextSnapshot != null) {
                    mapOf(current.selectedFilter to nextSnapshot)
                } else {
                    emptyMap()
                }
            _state.value =
                current.copy(
                    snapshot = nextSnapshot,
                    filterSnapshots = updatedFilters,
                    loading = false,
                    refreshing = false,
                    pullRefreshing = false,
                    loadingMore = false,
                    errorCode = code,
                )
        }
        if (shouldRefresh) {
            load(refresh = true, pullRefresh = false, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
        }
    }

    private fun markRead(item: InboxItem, fromOpen: Boolean = false) {
        // A row marked unread with no count is read like any unread row: the read clears the mark. A
        // mention-only row too: the read clears the @ the server keeps until a read passes it
        // (#raft-architecture:#67, a task's assignment receipt counts no unread but carries the @).
        val mentionOnly = item.hasMention && item.kind != InboxItemKind.MentionAction
        if (item.isUnfollowedActivityThread || !(item.showsUnread || mentionOnly)) return
        val flipSource = if (fromOpen) ActivityUnreadFlipSource.OpenRead else ActivityUnreadFlipSource.UserAction
        if (fromOpen) {
            unreadFlipTrace.noteOpened(item)
        }
        val previous = _state.value
        if (previous.snapshot == null) return
        val targetChannelId = item.readReceiptChannelId()
        if (targetChannelId == null) {
            refreshAfterFailure(previous, "activity_thread_channel_missing")
            return
        }
        val owner =
            _state.value.ownerServerId?.let { serverId ->
                _state.value.ownerUserId?.let { userId ->
                    readReceiptOwnerFactory?.invoke(serverId, userId)
                }
            }
        // Reading a row (opened or marked read) in Unread keeps it listed, read, until the user
        // moves on; rows read earlier in this visit stay too.
        synchronized(realtimeOwnerLock) {
            val markReadIntent = SharedActivityIntent.MarkRead(item, fromOpen = fromOpen)
            retainReadRowLocked(markReadIntent, item)
            markLatestRepliesSeenForRowLocked(item, markReadIntent)
        }
        val coordinator = readReceiptCoordinator
        if (owner != null && coordinator != null) {
            activityPinsStore?.applyLocalRead(owner.serverId, item.key, read = true)
            val knownSeq =
                if (item.isJointActivityRow()) {
                    item.readStateLatestActivitySeq?.toLongOrNull()
                } else {
                    listOfNotNull(
                        item.readStateLatestActivitySeq?.toLongOrNull(),
                        item.latestActivitySeq?.toLongOrNull(),
                    ).maxOrNull()
                }
            val prediction =
                try {
                    synchronized(realtimeOwnerLock) {
                        scopedMarkReadPredictionSource = targetChannelId to flipSource
                    }
                    coordinator.markReadAll(owner, targetChannelId, knownSeq)
                } finally {
                    synchronized(realtimeOwnerLock) {
                        if (scopedMarkReadPredictionSource?.first == targetChannelId) {
                            scopedMarkReadPredictionSource = null
                        }
                    }
                }
            applyReadReceiptPrediction(prediction, unreadFlipSource = flipSource)
            return
        }
        val key = item.key
        val retainedState = _state.value
        val retainedSnapshot = retainedState.snapshot ?: return
        val overlayOwner = overlayOwner(retainedState)
        synchronized(realtimeOwnerLock) {
            invalidateKnownFollowedThreadUnreadBaselineLocked(targetChannelId.value)
            // Fold any pre-existing ledger checkpoint before arming this local read hold (deferring any rewind).
            rowPositions.foldLedgerRead(
                targetChannelId.value,
                acceptedReadStateLookupLocked(retainedState)(targetChannelId.value),
                markedUnread = false,
                deferRewindForPendingLocalRead = true,
            )
            inPlaceDriftCheck.clearPartialReadPending(targetChannelId.value)
        }
        val readGenerations = rememberUnreadCleared(overlayOwner, listOf(item))
        val keepsRow = retainedState.keepsReadRow(key)
        val updatedItems =
            if (keepsRow) {
                retainedSnapshot.items.map { existing ->
                    if (existing.key == key) {
                        existing.copy(unreadCount = 0, firstUnreadMessageId = null, hasMention = false, markedUnread = false)
                    } else {
                        existing
                    }
                }
            } else {
                retainedSnapshot.items.filterNot { it.key == key }
            }
        reduceState(
            SharedActivityIntent.MarkRead(item, fromOpen = fromOpen),
            retainedState.copy(
                snapshot =
                    retainedSnapshot.copy(
                        items = updatedItems,
                        // The filter's count drops at once even while the read row stays listed.
                        totalCount =
                            if (retainedState.selectedFilter.keepsReadActivityRows()) {
                                retainedSnapshot.totalCount
                            } else {
                                maxOf(0, retainedSnapshot.totalCount - 1)
                            },
                        totalUnreadCount = maxOf(0, retainedSnapshot.totalUnreadCount - item.unreadCount)
                    ),
                errorCode = null
            ),
            unreadFlipSource = flipSource,
        )
        activityPinsStore?.applyLocalRead(
            retainedState.ownerServerId ?: retainedSnapshot.server.id.value,
            item.key,
            read = true,
        )
        scope.launch {
            withOverlaySettlement(readOverlay, overlayOwner, readGenerations) {
                val targetServerId =
                    retainedSnapshot.server.id.value.trim().takeIf { it.isNotBlank() }
                        ?: retainedState.ownerServerId?.trim()?.takeIf { it.isNotBlank() }
                val serverId = targetServerId?.let(::ServerId) ?: currentServerId()
                val result =
                    if (targetServerId != null) {
                        readReceiptRepository.markChannelReadAll(ServerId(targetServerId), targetChannelId)
                    } else {
                        readReceiptRepository.markChannelReadAll(targetChannelId)
                    }
                if (result !is DataResult.Content && result !is DataResult.Empty) {
                    readOverlay.forgetAll(overlayOwner, readGenerations)
                    onUnreadCountsChanged()
                    refreshAfterFailure(previous, "activity_mark_read_failed")
                } else {
                    // No coordinator: this answer is the read ack (web `markRead` -> `noteLocalReadAck`); its
                    // `maxReadSeq` bounds the hold (#raft-architecture:#67). Keep `noteReadAck` inside
                    // `realtimeOwnerLock` alongside `confirmReadAll` so no concurrent answer can race between them.
                    val ack = (result as? DataResult.Content)?.data
                    val ackMaxReadSeq = ack?.maxReadSeq ?: ack?.seq
                    val ackSeq = ackMaxReadSeq?.takeIf { it >= 0L }?.toString()
                    var rereadJob: Job? = null
                    var ackOwned = false
                    synchronized(realtimeOwnerLock) {
                        val reread = readOverlay.confirmReadAll(overlayOwner, readGenerations) { ackSeq }
                        if (reread.isNotEmpty()) {
                            rereadJob = rereadRowsPastReadAckLocked(listOfNotNull(item.activityRowScopeId()))
                        }
                        if (serverId != null && serverId.value == _state.value.ownerServerId) {
                            ackOwned = true
                            // The read ack: an answer the server computed before it does not bring the unread back.
                            if (
                                rowPositions.noteReadAck(
                                    targetChannelId.value,
                                    ackMaxReadSeq,
                                    ack?.readStateVersion,
                                    priorLedger = acceptedReadStateLookupLocked(_state.value)(targetChannelId.value),
                                )
                            ) {
                                forgetUnreadClearedForScopeLocked(targetChannelId.value)
                            }
                            foldLedgerRead(targetChannelId.value)
                        }
                    }
                    rereadJob?.start()
                    onUnreadCountsChanged()
                    val readSeq = ack?.readSeq
                    recordVersionedBadgeLocalLowering(
                        serverId = serverId?.value,
                        loweredUnreadCount = item.unreadCount,
                        readSeq = readSeq,
                        isTimeOnlyAction = false,
                    )
                    if (ackOwned) {
                        localReadAckHold.noteAck(targetChannelId.value, ackMaxReadSeq)
                    }
                }
            }
        }
    }

    private fun recordVersionedBadgeLocalLowering(
        serverId: String?,
        loweredUnreadCount: Int,
        readSeq: Long? = null,
        isTimeOnlyAction: Boolean = false,
        countReadSeqHeader: Boolean = true,
    ) {
        val cleanServerId = serverId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val badgeState = RaftVersionedBadgeStore.state.value
        val cleanReadSeq = readSeq?.takeIf { it > 0L }
        if (badgeState.hasFullSnapshot && loweredUnreadCount > 0) {
            val currentServerCount = badgeState.effectiveByServer[cleanServerId]
            if (currentServerCount != null && currentServerCount > 0) {
                val currentState = _state.value
                val nextCount =
                    if (
                        currentState.selectedFilter == InboxFilter.All &&
                        currentState.ownerServerId == cleanServerId &&
                        currentState.snapshot != null
                    ) {
                        minOf(currentServerCount, currentState.snapshot.totalUnreadCount.coerceAtLeast(0))
                    } else {
                        (currentServerCount - loweredUnreadCount).coerceAtLeast(0)
                    }
                if (nextCount < currentServerCount) {
                    RaftVersionedBadgeStore.recordLocalLoweringWrite(
                        serverId = cleanServerId,
                        newLocalCount = nextCount,
                        readSeq = cleanReadSeq,
                        isTimeOnlyAction = isTimeOnlyAction,
                        countReadSeqHeader = countReadSeqHeader,
                    )
                    return
                }
            }
        }
        if (cleanReadSeq != null && countReadSeqHeader) {
            RaftVersionedBadgeStore.recordObservedReadSeq(
                serverId = cleanServerId,
                readSeq = cleanReadSeq,
            )
        }
    }

    @RaftCoreInternalApi fun applyReadReceiptPrediction(
        prediction: ReadReceiptPrediction,
        unreadFlipSource: ActivityUnreadFlipSource? = null,
    ) {
        scope.raftRunOnStoreScope {
            applyReadReceiptPredictionOnStore(prediction, unreadFlipSource)
        }
    }

    private fun applyReadReceiptPredictionOnStore(
        prediction: ReadReceiptPrediction,
        unreadFlipSource: ActivityUnreadFlipSource? = null,
    ) {
        synchronized(realtimeOwnerLock) {
            onReadReceiptPredictionOwnerEntered()
            val effectiveFlipSource =
                unreadFlipSource
                    ?: scopedMarkReadPredictionSource
                        ?.takeIf { it.first == prediction.channelId }
                        ?.second
                    ?: ActivityUnreadFlipSource.LocalRead
            val current = _state.value
            if (!current.matchesReadReceiptOwner(prediction.owner)) return@synchronized
            val previousRevision = readPredictionRevisions[prediction.channelId]
            if (previousRevision != null && previousRevision >= prediction.revision) return@synchronized
            val snapshot = current.snapshot ?: return@synchronized
            invalidateKnownFollowedThreadUnreadBaselineLocked(prediction.channelId.value)
            // #raft-architecture:#67 (report-android §7.2): the next drift check of the row says this read was predicted.
            inPlaceDriftCheck.notePredictedRead(
                prediction.channelId.value,
                target = (prediction.target as? ReadReceiptTarget.ToSeq)?.seq?.toString() ?: "all",
                rowPosition = snapshot.items.firstOrNull { it.readReceiptChannelId() == prediction.channelId }?.latestActivitySeq,
            )
            // #raft-architecture:#67: a read clears a row's @ only up to where it goes. A read to a seq
            // below the row's latest message may leave the @ after it (a task's assignment receipt that
            // came in after the page's read), and the server keeps that @.
            // #raft-architecture:#81 (web clearReadForChannel): the count goes when the read covers every
            // message it counts; a line after the read that the row does not count (that receipt, on a task
            // conversation) keeps only its @. A count the read does not cover leaves the row as it is
            // until the server's own answer says otherwise.
            val matchingUnread =
                snapshot.items.filter { item ->
                    item.showsUnread && item.readReceiptChannelId() == prediction.channelId &&
                        coversRowUnreadLocked(prediction, item) &&
                        (coversRowMentionLocked(prediction, item) || item.unreadCount > 0)
                }
            val partialReadSeq = (prediction.target as? ReadReceiptTarget.ToSeq)?.seq
            val hasUncoveredUnread =
                partialReadSeq != null &&
                    snapshot.items.any { item ->
                        item.showsUnread && item.readReceiptChannelId() == prediction.channelId &&
                            !coversRowUnreadLocked(prediction, item)
                    }
            if (hasUncoveredUnread) {
                inPlaceDriftCheck.notePartialReadPending(prediction.channelId.value, partialReadSeq!!)
            } else if (matchingUnread.isNotEmpty()) {
                inPlaceDriftCheck.clearPartialReadPending(prediction.channelId.value)
            }
            val unreadOnlyKeys =
                matchingUnread.filterNot { item -> coversRowMentionLocked(prediction, item) }.mapTo(mutableSetOf(), InboxItem::key)
            // Web inboxStore clearReadForChannel (conversationReadInboxItem, slock #14805): the read
            // covers every mention up to it, also one the unread does not count (a task lifecycle
            // line), so a listed row with an @ and no unread loses the @ and its jump target too. A
            // mention-only row (its first unread is the @) keeps it, as the server does until Done.
            val uncountedMentionKeys =
                snapshot.items
                    .filter { item ->
                        !item.showsUnread && item.hasUncountedMention &&
                            item.readReceiptChannelId() == prediction.channelId && current.keepsReadRow(item.key) &&
                            coversRowMentionLocked(prediction, item)
                    }.mapTo(mutableSetOf(), InboxItem::key)
            readPredictionRevisions = readPredictionRevisions + (prediction.channelId to prediction.revision)
            val nextReplies =
                if (activityReplyLineOnLocked()) {
                    current.latestRepliesState.markSeenForChannel(snapshot.items, prediction.channelId)
                } else {
                    current.latestRepliesState
                }
            if (matchingUnread.isEmpty() && uncountedMentionKeys.isEmpty()) {
                val unlisted = snapshot.items.none { item -> item.readReceiptChannelId() == prediction.channelId }
                if (unlisted && current.mayHaveUnlistedUnread(snapshot)) {
                    offPageReadPredictionRevisions =
                        offPageReadPredictionRevisions + (prediction.channelId to prediction.revision)
                }
                if (nextReplies !== current.latestRepliesState) {
                    reduceState(
                        SharedActivityIntent.ApplyReadReceiptPrediction(prediction),
                        current.copy(latestRepliesState = nextReplies),
                        unreadFlipSource = effectiveFlipSource,
                    )
                }
                return@synchronized
            }
            offPageReadPredictionRevisions = offPageReadPredictionRevisions - prediction.channelId
            // Fold any pre-existing ledger checkpoint before arming this local read hold (deferring any rewind).
            rowPositions.foldLedgerRead(
                prediction.channelId.value,
                acceptedReadStateLookupLocked(current)(prediction.channelId.value),
                markedUnread = false,
                deferRewindForPendingLocalRead = true,
            )
            // Pending until the coordinator reports this channel's write result
            // (handleReadReceiptResult); the hold starts at server confirmation.
            val (unreadOnly, wholeRead) = matchingUnread.partition { item -> item.key in unreadOnlyKeys }
            val toSeqCap = (prediction.target as? ReadReceiptTarget.ToSeq)?.seq
            // A row whose @ stays: its hold reaches no further than the read, so the @ after it stays lit.
            // #raft-architecture:#81: a bounded `ToSeq` read also caps `wholeRead` at `toSeqCap` while in flight
            // (leaving `readSeq`/ack null until server confirmation so `hasPendingLocalRead` stays true), so a
            // newer served answer past `toSeqCap` releases immediately instead of hiding unread messages until
            // the ack triggers `row_unjudged` (web only holds unbounded `read-all` in flight).
            val generations =
                rememberUnreadCleared(
                    overlayOwner(current),
                    wholeRead,
                    readCapSeq = toSeqCap,
                ) +
                    rememberUnreadCleared(
                        overlayOwner(current),
                        unreadOnly,
                        readCapSeq = toSeqCap,
                        mentionKeptKeys = unreadOnlyKeys,
                    )
            if (generations.isNotEmpty()) {
                readPredictionHolds = readPredictionHolds + (prediction.channelId to (prediction.revision to generations))
            }
            val matchingKeys = matchingUnread.mapTo(mutableSetOf(), InboxItem::key)
            readPredictionItemKeys = readPredictionItemKeys + (prediction.channelId to matchingKeys)
            val removedUnreadCount = matchingUnread.sumOf(InboxItem::unreadCount)
            if (removedUnreadCount > 0) {
                readPredictionRemovedUnread =
                    readPredictionRemovedUnread + (prediction.channelId to (prediction.revision to removedUnreadCount))
            }
            val updatedItems =
                snapshot.items.mapNotNull { item ->
                    when {
                        item.key in uncountedMentionKeys -> item.copy(hasMention = false, firstMentionMessageId = null)
                        item.key !in matchingKeys -> item
                        item.key in unreadOnlyKeys -> item.copy(unreadCount = 0, firstUnreadMessageId = null, markedUnread = false)
                        current.keepsReadRow(item.key) ->
                            item.copy(unreadCount = 0, firstUnreadMessageId = null, hasMention = false, markedUnread = false)
                        else -> null
                    }
                }
            reduceState(
                SharedActivityIntent.ApplyReadReceiptPrediction(prediction),
                current.copy(
                    snapshot =
                        snapshot.copy(
                            items = updatedItems,
                            totalCount =
                                if (current.selectedFilter.keepsReadActivityRows()) {
                                    snapshot.totalCount
                                } else {
                                    maxOf(0, snapshot.totalCount - (matchingKeys.size - unreadOnlyKeys.size))
                                },
                            totalUnreadCount = maxOf(0, snapshot.totalUnreadCount - removedUnreadCount)
                        ),
                    errorCode = null,
                    latestRepliesState = nextReplies,
                ),
                unreadFlipSource = effectiveFlipSource,
            )
        }
    }

    @RaftCoreInternalApi fun handleReadReceiptFailure(request: ReadReceiptRequest) {
        scope.raftRunOnStoreScope {
            handleReadReceiptFailureOnStore(request)
        }
    }

    private fun handleReadReceiptFailureOnStore(request: ReadReceiptRequest) {
        if (settleArrivalRead(request, succeeded = false)) {
            load(refresh = true, pullRefresh = false, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
            return
        }
        val shouldRefresh =
            synchronized(realtimeOwnerLock) {
                val current = _state.value
                if (!current.matchesReadReceiptOwner(request.owner)) return@synchronized false
                if (readPredictionRevisions[request.channelId] != request.revision) return@synchronized false
                readPredictionRevisions = readPredictionRevisions - request.channelId
                readPredictionItemKeys[request.channelId].orEmpty().forEach(::forgetUnreadCleared)
                readPredictionItemKeys = readPredictionItemKeys - request.channelId
                readPredictionHolds = readPredictionHolds - request.channelId
                readPredictionRemovedUnread = readPredictionRemovedUnread - request.channelId
                offPageReadPredictionRevisions = offPageReadPredictionRevisions - request.channelId
                inPlaceDriftCheck.clearPartialReadPending(request.channelId.value)
                true
            }
        if (shouldRefresh) {
            load(refresh = true, pullRefresh = false, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
        }
    }

    /**
     * The coordinator finished a read write for ([ReadReceiptRequest.owner],
     * channel, revision). A success at or after the revision that registered the
     * channel's local read starts that hold now; a failure is left to
     * [handleReadReceiptFailure] (current revision) or to the superseding
     * request's own result. An entry no result ever reaches lapses at its
     * pending backstop.
     */
    @RaftCoreInternalApi fun handleReadReceiptResult(
        request: ReadReceiptRequest,
        succeeded: Boolean,
        maxReadSeq: Long? = null,
        readSeq: Long? = null,
        readStateVersion: Long? = null,
    ) {
        scope.raftRunOnStoreScope {
            handleReadReceiptResultOnStore(request, succeeded, maxReadSeq, readSeq, readStateVersion)
        }
    }

    private fun handleReadReceiptResultOnStore(
        request: ReadReceiptRequest,
        succeeded: Boolean,
        maxReadSeq: Long? = null,
        readSeq: Long? = null,
        readStateVersion: Long? = null,
    ) {
        if (!succeeded) return
        settleArrivalRead(request, succeeded = true)
        val effectiveMaxReadSeq = maxReadSeq ?: (request as? ReadReceiptRequest.ToSeq)?.seq?.takeIf { it >= 0L }
        var offPageReconcileJob: Job? = null
        var loweredUnreadForBadge = 0
        val owned =
            synchronized(realtimeOwnerLock) {
                val current = _state.value
                if (!current.matchesReadReceiptOwner(request.owner)) return@synchronized false
                val scopeId = request.channelId.value
                invalidateKnownFollowedThreadUnreadBaselineLocked(scopeId)
                // #raft-architecture:#67 (report-android §7.2): the next drift check of the row says where the ack read to.
                effectiveMaxReadSeq?.let { seq ->
                    val listedSeq =
                        current.snapshot?.items
                            ?.firstOrNull { it.activityRowScopeId() == scopeId }
                            ?.latestActivitySeq
                            ?.toLongOrNull()
                    inPlaceDriftCheck.noteReadAck(scopeId, seq, rowLatestSeq = listedSeq)
                    triggerDeferredSyncRowAckRecheckLocked(scopeId, seq)
                }
                val removedEntry = readPredictionRemovedUnread[request.channelId]
                val held = readPredictionHolds[request.channelId]
                if (held != null) {
                    val (revision, generations) = held
                    if (request.revision < revision) {
                        rowPositions.noteReadAck(
                            scopeId,
                            effectiveMaxReadSeq,
                            readStateVersion,
                            priorLedger = acceptedReadStateLookupLocked(current)(scopeId),
                        )
                        return@synchronized true
                    }
                    if (removedEntry != null && request.revision >= removedEntry.first) {
                        loweredUnreadForBadge = removedEntry.second
                        readPredictionRemovedUnread = readPredictionRemovedUnread - request.channelId
                    }
                    val ackSeq = effectiveMaxReadSeq?.takeIf { it >= 0L }?.toString()
                    val reread = readOverlay.confirmReadAll(overlayOwner(current), generations) { ackSeq }
                    if (reread.isNotEmpty()) offPageReconcileJob = rereadRowsPastReadAckLocked(listOf(scopeId))
                    readPredictionHolds = readPredictionHolds - request.channelId
                    offPageReadPredictionRevisions = offPageReadPredictionRevisions - request.channelId
                    // #raft-architecture:#81: record the ack and settle any deferred ledger fold atomically under
                    // realtimeOwnerLock so a concurrent answer or read state cannot race between confirmReadAll
                    // and noteReadAck.
                    if (
                        rowPositions.noteReadAck(
                            scopeId,
                            effectiveMaxReadSeq,
                            readStateVersion,
                            priorLedger = acceptedReadStateLookupLocked(current)(scopeId),
                        )
                    ) {
                        forgetUnreadClearedForScopeLocked(scopeId)
                    }
                    foldLedgerRead(scopeId)
                    return@synchronized true
                }
                if (removedEntry != null && request.revision >= removedEntry.first) {
                    loweredUnreadForBadge = removedEntry.second
                    readPredictionRemovedUnread = readPredictionRemovedUnread - request.channelId
                }
                val offPageRevision = offPageReadPredictionRevisions[request.channelId]
                if (offPageRevision != null && request.revision >= offPageRevision) {
                    offPageReadPredictionRevisions = offPageReadPredictionRevisions - request.channelId
                }
                if (
                    rowPositions.noteReadAck(
                        scopeId,
                        effectiveMaxReadSeq,
                        readStateVersion,
                        priorLedger = acceptedReadStateLookupLocked(current)(scopeId),
                    )
                ) {
                    forgetUnreadClearedForScopeLocked(scopeId)
                }
                foldLedgerRead(scopeId)
                val snapshot = current.snapshot
                val unlisted =
                    snapshot != null &&
                        snapshot.items.none { item -> item.readReceiptChannelId() == request.channelId }
                if (
                    snapshot != null &&
                    unlisted &&
                    !hasLocalReadOverlayForChannelLocked(current, scopeId) &&
                    current.mayHaveUnlistedUnread(snapshot)
                ) {
                    diagnosticsLogger(
                        "activity_off_page_read_reconcile channelId=$scopeId " +
                            "totalUnread=${snapshot.totalUnreadCount} hasMore=${snapshot.hasMore}"
                    )
                    offPageReconcileJob = scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.ReadPersisted)
                }
                true
            }
        offPageReconcileJob?.start()
        // Web `markRead` -> `noteLocalReadAck(channelId, maxReadSeq)` (slock #15197), off the realtime lock.
        if (owned) {
            localReadAckHold.noteAck(request.channelId.value, effectiveMaxReadSeq)
            if (loweredUnreadForBadge > 0) {
                recordVersionedBadgeLocalLowering(
                    serverId = request.owner.serverId,
                    loweredUnreadCount = loweredUnreadForBadge,
                    readSeq = readSeq,
                    countReadSeqHeader = false,
                )
            }
        }
    }

    private fun SharedActivityState.mayHaveUnlistedUnread(snapshot: InboxSnapshot): Boolean {
        if (snapshot.totalUnreadCount <= 0) return false
        if (snapshot.hasMore) return true
        if (selectedFilter != InboxFilter.All) return true
        val loadedConversationUnread =
            snapshot.items
                .filter { it.kind != InboxItemKind.Object && it.kind != InboxItemKind.MentionAction }
                .sumOf(InboxItem::unreadCount)
        return snapshot.totalUnreadCount > loadedConversationUnread
    }

    private fun hasLocalReadOverlayForChannelLocked(current: SharedActivityState, channelId: String): Boolean {
        val owner = overlayOwner(current) ?: return false
        if (!readOverlay.hasEntries(owner)) return false
        return readOverlay.contains(owner, "channel:$channelId") ||
            readOverlay.contains(owner, "dm:$channelId") ||
            readOverlay.contains(owner, "thread:$channelId")
    }

    private fun SharedActivityState.matchesReadReceiptOwner(owner: ReadReceiptOwner): Boolean {
        val serverId = ownerServerId ?: return false
        val accountId = ownerUserId ?: return false
        if (serverId != owner.serverId || accountId != owner.accountId) return false
        val ownerFactory = readReceiptOwnerFactory ?: return true
        return ownerFactory(serverId, accountId) == owner
    }

    private fun markUnread(item: InboxItem) {
        if (item.isUnfollowedActivityThread) return
        val previous = _state.value
        val snapshot = previous.snapshot ?: return
        val targetChannelId = item.readReceiptChannelId()
        if (targetChannelId == null) {
            refreshAfterFailure(previous, "activity_thread_channel_missing")
            return
        }
        val wasUnread = item.unreadCount > 0
        val optimisticUnreadCount = item.unreadCount.takeIf { it > 0 } ?: 1
        val key = item.key
        forgetUnreadCleared(key)
        synchronized(realtimeOwnerLock) {
            invalidateKnownFollowedThreadUnreadBaselineLocked(targetChannelId.value)
            inPlaceDriftCheck.clearPartialReadPending(targetChannelId.value)
        }
        // The read cursor moves back: the row's read seq no longer holds (ActivityRowEvent.MarkUnread). A read
        // the ledger accepted unfolded is folded first, so it cannot raise the read seq after the mark (web
        // markUnreadByPosition).
        item.activityRowScopeId()?.let { scopeId ->
            foldLedgerRead(scopeId, deferPendingLocalRead = false)
            rowPositions.forgetRead(scopeId)
            readAllSettledTrace.noteMarkedUnread(overlayOwner(previous), scopeId)
        }
        val updatedItems =
            snapshot.items.map { existing ->
                if (existing.key == key) {
                    existing.copy(
                        unreadCount = optimisticUnreadCount,
                        firstUnreadMessageId = existing.firstUnreadMessageId ?: existing.activityUnreadAnchor()
                    )
                } else {
                    existing
                }
            }
        reduceState(
            SharedActivityIntent.MarkUnread(item),
            previous.copy(
                snapshot =
                    snapshot.copy(
                        items = updatedItems,
                        totalUnreadCount =
                            if (wasUnread) {
                                snapshot.totalUnreadCount
                            } else {
                                snapshot.totalUnreadCount + optimisticUnreadCount
                            }
                    ),
                errorCode = null
            )
        )
        activityPinsStore?.applyLocalRead(
            previous.ownerServerId ?: snapshot.server.id.value,
            item.key,
            read = false,
        )
        scope.launch {
            val targetServerId =
                snapshot.server.id.value.trim().takeIf { it.isNotBlank() }
                    ?: previous.ownerServerId?.trim()?.takeIf { it.isNotBlank() }
            val readOwner =
                readReceiptOwnerFactory?.invoke(targetServerId.orEmpty(), currentUserId().orEmpty())
            if (readOwner != null) readReceiptCoordinator?.settleReadsBeforeUnread(readOwner, targetChannelId)
            val result =
                if (targetServerId != null) {
                    readReceiptRepository.markChannelUnread(ServerId(targetServerId), targetChannelId)
                } else {
                    readReceiptRepository.markChannelUnread(targetChannelId)
                }
            if (result is DataResult.Content) {
                // Again once answered: the mark waits for earlier reads to settle, and an ack landing then
                // (above the ceiling set when the mark started) raised the read seq. Clearing it here
                // makes that ack's seq the ceiling, so a later stale ack cannot raise it again.
                foldLedgerRead(targetChannelId.value, deferPendingLocalRead = false)
                rowPositions.forgetRead(targetChannelId.value)
                // The read point moved back, or stayed and the conversation was marked unread: the next
                // open must send its read again (that is what clears it), not reuse an acknowledgement.
                if (readOwner != null) {
                    readReceiptCoordinator?.forgetAcknowledged(readOwner, targetChannelId)
                    readReceiptCoordinator?.noteUnreadAnswer(readOwner, targetChannelId, result.data)
                }
                applyMarkUnreadOutcome(item, optimisticUnreadCount, targetChannelId, result.data)
                val markOutcome = result.data.markUnreadOutcome()
                if (markOutcome != MarkUnreadOutcome.NothingToMark) {
                    val isDotOnly = markOutcome == MarkUnreadOutcome.Marked
                    publishLocalViewerStateWrite(
                        serverId = targetServerId,
                        userId = currentUserId() ?: previous.ownerUserId,
                    ) { writeOwner ->
                        SyncCoreViewerStateWrite.MarkedUnread(
                            owner = writeOwner,
                            channelId = targetChannelId,
                            unreadCount = if (isDotOnly) 0 else optimisticUnreadCount,
                            markedUnread = isDotOnly,
                            taskId = item.taskConversation?.taskId,
                            source = SyncCoreViewerWriteSource.Activity,
                        )
                    }
                }
            }
            val owner =
                readReceiptOwnerFactory
                    ?.invoke(targetServerId.orEmpty(), currentUserId().orEmpty())
                    ?.toReadStateV1ProductionOwner()
            val disposition =
                if (result is DataResult.Content && owner != null) {
                    readStateV1Canary?.applyMutationAck(
                        owner = owner,
                        channelId = targetChannelId.value,
                        readStateVersion = result.data.readStateVersion,
                        maxReadSeq = result.data.maxReadSeq,
                    )
                } else {
                    null
                }
            if (disposition != null && disposition !is ReadStateV1ProductionDisposition.Legacy) {
                onUnreadCountsChanged()
            } else if (result is DataResult.Content || result is DataResult.Empty) {
                onUnreadCountsChanged()
            } else {
                onUnreadCountsChanged()
                refreshAfterFailure(previous, "activity_mark_unread_failed")
            }
        }
    }

    /**
     * botiverse/slock #11792 / #11795: Mark as Unread's answer. A rewind keeps the row unread (the next
     * load brings the exact count). A mark takes back the optimistic count and shows the dot, through
     * the same version-ordered read state as its `read_state:updated` (an answer later than a newer
     * read never brings the mark back). Nothing to mark takes the row back to read and says why.
     */
    private fun applyMarkUnreadOutcome(
        item: InboxItem,
        optimisticUnreadCount: Int,
        targetChannelId: ChannelId,
        result: ReadReceiptResult
    ) {
        val outcome = result.markUnreadOutcome()
        diagnosticsLogger("activity_mark_unread_outcome key=${item.key} outcome=${outcome.name}")
        // Pending (202): the optimistic count stays and the `read_state:updated` that follows corrects it.
        if (outcome == MarkUnreadOutcome.Counted || outcome == MarkUnreadOutcome.Pending) return
        val reconcileJob =
            synchronized(realtimeOwnerLock) {
                val current = _state.value
                val snapshot = current.snapshot ?: return@synchronized null
                var restored = 0
                val items =
                    snapshot.items.map { existing ->
                        // Only the optimistic count goes back: a message that arrived meanwhile keeps its count.
                        if (existing.key == item.key && item.unreadCount <= 0 && existing.unreadCount == optimisticUnreadCount) {
                            restored += optimisticUnreadCount
                            existing.copy(unreadCount = item.unreadCount, firstUnreadMessageId = item.firstUnreadMessageId)
                        } else {
                            existing
                        }
                    }
                if (restored > 0) {
                    reduceState(
                        SharedActivityIntent.MarkUnread(item),
                        current.copy(
                            snapshot =
                                snapshot.copy(
                                    items = items,
                                    totalUnreadCount = (snapshot.totalUnreadCount - restored).coerceAtLeast(0)
                                )
                        )
                    )
                }
                if (outcome != MarkUnreadOutcome.Marked) return@synchronized null
                val serverId = current.ownerServerId?.takeIf { it.isNotBlank() } ?: return@synchronized null
                val userId = current.ownerUserId?.takeIf { it.isNotBlank() } ?: return@synchronized null
                val version = result.readStateVersion ?: return@synchronized null
                val maxReadSeq = result.maxReadSeq ?: return@synchronized null
                val fact =
                    perReceiverStateVersionStore.applyOrObserveReadStateFact(
                        serverId = ServerId(serverId),
                        memberId = MemberId(userId),
                        scopeId = targetChannelId,
                        incomingVersion = version,
                        incomingMaxReadSeq = maxReadSeq
                    )
                if (fact == PerReceiverReadStateFactResult.Stale) return@synchronized null
                foldLedgerRead(targetChannelId.value, markedUnread = true)
                projectRemoteMarkedUnreadLocked(
                    channelId = targetChannelId.value,
                    markedUnread = true,
                    intent = SharedActivityIntent.MarkUnread(item)
                )
            }
        reconcileJob?.start()
        if (outcome == MarkUnreadOutcome.NothingToMark) {
            _readToggleNotices.tryEmit(RaftReadToggleNotice.MarkUnreadNothing)
        }
    }

    /**
     * Another device marked conversation [channelId] Done (incremental sync), exactly like web
     * `inboxStore.applyRemoteDone` (botiverse/slock bab9dd8c0, inboxStore.ts:2592; server #11685
     * pins `done.doneFrontierSeq` equal to the frontier a Done stores, web #11696): the
     * conversation's rows leave when the Done covers every one of them, compared exactly as decimal
     * seqs with the row's `latestActivitySeq` (equal = covered), and are held against a lagging
     * list like a Done made here. A row with newer activity stays as shown. Unread and total counts
     * move with the rows, as for a local Done.
     *
     * [ActivityRemoteDoneOutcome.CannotTell] (the caller reads the list again): no row of the
     * conversation is held, no frontier, a thread row (a thread's Done comes as `follow`), or a row
     * without `latestActivitySeq`.
     */
    @RaftCoreInternalApi suspend fun applyRemoteDoneOnStore(
        channelId: String,
        doneFrontierSeq: String?,
    ): ActivityRemoteDoneOutcome =
        scope.raftWithStoreScope { applyRemoteDone(channelId, doneFrontierSeq) }

    @RaftCoreInternalApi fun applyRemoteDone(channelId: String, doneFrontierSeq: String?): ActivityRemoteDoneOutcome =
        synchronized(realtimeOwnerLock) {
            invalidateKnownFollowedThreadUnreadBaselineLocked(channelId)
            val current = _state.value
            val snapshot = current.snapshot ?: return@synchronized ActivityRemoteDoneOutcome.CannotTell
            val rows =
                snapshot.items.filter { item ->
                    item.kind != InboxItemKind.Object && item.kind != InboxItemKind.MentionAction &&
                        item.readReceiptChannelId()?.value == channelId
                }
            val outcome =
                when {
                    rows.isEmpty() || doneFrontierSeq == null -> ActivityRemoteDoneOutcome.CannotTell
                    rows.any { it.kind == InboxItemKind.Thread } -> ActivityRemoteDoneOutcome.CannotTell
                    // #raft-architecture:#67: joint row served display seq can name a different message than storage-latest; never compare seq (matches applyActivityDoneUpdatedLocked).
                    rows.any { it.isJointActivityRow() } -> {
                        rows.forEach { row ->
                            realtimeHighWater.remove(row.key)
                            optimisticSendBaselines.remove(row.key)
                            pendingOptimisticLocalIds.remove(row.key)
                        }
                        if (realtimeCatchUpTarget?.channelId?.value == channelId) {
                            resetRealtimeCatchUpLocked()
                        }
                        ActivityRemoteDoneOutcome.CannotTell
                    }
                    rows.any { it.latestActivitySeq == null } -> ActivityRemoteDoneOutcome.CannotTell
                    rows.any { compareActivitySeq(it.latestActivitySeq, doneFrontierSeq) > 0 } ->
                        ActivityRemoteDoneOutcome.KeptNewerActivity
                    else -> ActivityRemoteDoneOutcome.Removed
                }
            if (outcome == ActivityRemoteDoneOutcome.Removed) {
                // Already on the server: the hold starts now, as for a confirmed Done made here.
                overlayOwner(current)?.let { owner ->
                    rows.forEach { row ->
                        doneOverlay.remember(owner, row)?.let { generation -> doneOverlay.confirm(owner, row.key, generation) }
                    }
                }
                inPlaceDriftCheck.clearPartialReadPending(channelId)
                cancelDeferredSyncRowCheckLocked(channelId)
                inPlaceDriftCheck.noteSyncRowDeleted(channelId)
                val keys = rows.mapTo(HashSet()) { it.key }
                keys.forEach { key ->
                    realtimeHighWater.remove(key)
                    optimisticSendBaselines.remove(key)
                    pendingOptimisticLocalIds.remove(key)
                }
                reduceState(
                    SharedActivityIntent.ApplyRemoteDone(channelId, doneFrontierSeq),
                    current.copy(
                        snapshot =
                            snapshot.copy(
                                items = snapshot.items.filterNot { it.key in keys },
                                totalCount = maxOf(0, snapshot.totalCount - rows.size),
                                totalUnreadCount = maxOf(0, snapshot.totalUnreadCount - rows.sumOf { it.unreadCount })
                            ),
                        retainedReadRowKeys = current.retainedReadRowKeys - keys,
                        pendingDeferredHide = current.pendingDeferredHide?.takeUnless { it.itemKey in keys }
                    )
                )
            }
            diagnosticsLogger(
                "activity_remote_done channelId=$channelId rows=${rows.size} outcome=${outcome.name}"
            )
            outcome
        }

    /**
     * `inbox_row` changes of a `GET /api/sync/changes` page (inbox_row capability, botiverse/slock #15312;
     * web `applySyncInboxRowChange`), in seq order, for [serverId]'s list. Taken only by a fresh All list
     * kept by the position rule (`mobile_inbox_inplace_v0` + `inbox_row_position_v1`): any other list
     * answers [RaftSyncInboxRowsOutcome.NotApplied] and sync reads it as before.
     *
     * - upsert: the row as `?ids=` answers it, after the store's read and Done holds. A listed row merges
     *   by the per-row rule exactly as a row re-read's answer ([mergeServedRowLocked], with the row's
     *   served read seq): older than the held position ignored, equal replaces. An unlisted row is
     *   added at its place by time (not past the loaded window while more pages wait).
     * - delete: removes the listed row when its position is null or at or past the position the row
     *   shows; a `done` one is held against a lagging list like a Done made here.
     * A row that does not read (or is not the rule's: a joint row) re-reads the list.
     */
    @RaftCoreInternalApi suspend fun applySyncInboxRowsOnStore(
        serverId: String,
        changes: List<RaftSyncInboxRowChange>,
    ): RaftSyncInboxRowsOutcome =
        scope.raftWithStoreScope { applySyncInboxRows(serverId, changes) }

    @RaftCoreInternalApi fun applySyncInboxRows(serverId: String, changes: List<RaftSyncInboxRowChange>): RaftSyncInboxRowsOutcome {
        var job: Job? = null
        val outcome =
            synchronized(realtimeOwnerLock) {
                val current = _state.value
                val snapshot = current.snapshot
                if (current.ownerServerId != serverId || snapshot == null || !rowPositionOnLocked() ||
                    freshListOwner != (serverId to current.ownerUserId)
                ) {
                    diagnosticsLogger("activity_sync_rows serverId=$serverId changes=${changes.size} result=not_applied")
                    // #raft-architecture:#81: the list is this server's and kept by the position rule, only not
                    // fresh (its last reset read failed or was a remembered page, or it came from the cache). It
                    // cannot take the changes, but it still shows those rows, and live messages keep patching them
                    // in place: the rows the changes name are read again (`?ids=`), even while the list is hidden,
                    // instead of waiting for the read on the show.
                    if (current.ownerServerId == serverId && snapshot != null && rowPositionOnLocked()) {
                        requestNotFreshSyncRowRereadsLocked(snapshot, changes)
                    }
                    return@synchronized RaftSyncInboxRowsOutcome.NotApplied
                }
                val owner = overlayOwner(current)
                val items = snapshot.items.toMutableList()
                var totalCount = snapshot.totalCount
                var delta = 0
                val settled = mutableSetOf<String>()
                val moved = mutableSetOf<String>()
                var unreadable = 0
                var upserts = 0
                var deletes = 0
                var offPageInsert = false
                var offPageUnreadUncertain = false
                var syncKeptCount = 0
                var syncMergedCount = 0
                var syncNewerCount = 0
                var syncRereadCount = 0
                val inserted = mutableListOf<String>()
                // #raft-architecture:#81: the upserts' rows as served (before holds and keeps), for the clears they make.
                val answered = mutableListOf<InboxItem>()
                val readStateLookup = if (!inPlaceDriftCheck.hasPendingWork) null else acceptedReadStateLookupLocked(current)
                fun listedIndex(id: String) = items.indexOfFirst { it.isActivityPositionRow() && it.activityRowScopeId() == id }
                for (change in changes) {
                    when (change) {
                        is RaftSyncChange.InboxRowUpsert -> {
                            val parsed = parseSharedInboxRow(change.row)
                            if (parsed == null || !parsed.isActivityPositionRow() || parsed.activityRowScopeId() != change.id) {
                                if (parsed == null) reportProjectionRowDropped("sync_inbox_row", "decode_failed")
                                unreadable += 1
                                continue
                            }
                            settled += change.id
                            answered += parsed
                            current.ownerUserId?.let { ownerUserId ->
                                onIngestActivityPreviews?.invoke(serverId, ownerUserId, listOf(parsed))
                            }
                            // The store's read and Done holds, as for a row re-read's answer.
                            val taskProjectedParsed =
                                listOf(parsed)
                                    .withActivityThreadTaskProjection(serverId, tasksDataStore)
                                    .single()
                            val served =
                                listOf(taskProjectedParsed)
                                    .reconcileLocallyFollowedThreads(current.selectedFilter, owner, fresh = true)
                                    .items
                                    .reconcileLocallyClearedUnreadItems(current.selectedFilter, owner)
                                    .reconcileLocallyDoneItems(owner)
                                    .items
                                    .singleOrNull() ?: continue
                            upserts += 1
                            val syncReadBehind =
                                change.id in servedReadBehindScopes(listOf(parsed), readStateLookup ?: acceptedReadStateLookupLocked(current))
                            rememberFollowedThreadLocked(taskProjectedParsed, unreadBaselineConfirmed = !syncReadBehind)
                            val index = listedIndex(change.id)
                            val preMergeShown = if (index >= 0) items[index] else null
                            val optimisticSendHeldOver = preMergeShown != null && optimisticSendHeldOverLocked(preMergeShown, served)
                            val mergedNext =
                                if (preMergeShown != null && !optimisticSendHeldOver) {
                                    realtimeHighWater.remove(preMergeShown.key)
                                    mergeServedRowLocked(
                                        preMergeShown,
                                        served,
                                        base = served,
                                        readSeq = parsed.readStateMaxReadSeq,
                                        emitLog = false,
                                    )
                                } else {
                                    null
                                }
                            if (readStateLookup != null && inPlaceDriftCheck.hasPendingWork) {
                                val localRow = preMergeShown
                                val parsedList = listOf(parsed)
                                val readBehind = change.id in servedReadBehindScopes(parsedList, readStateLookup)
                                val jointNoAnchor = change.id in servedJointNoAnchorScopes(parsedList, readStateLookup)
                                val syncRead = ActivityInPlaceRead(fetchReason = "sync_inbox_rows", resumed = false)
                                // #raft-architecture:#67 (class B1), web: the served row as the ledger adjudicates it
                                // (a newer read that covers its activity), as the merge keeps it.
                                val judged = ledgerAdjudicated(listOf(served), readStateLookup).single()
                                inPlaceDriftCheck.settleServedAheadFollowupForRow(
                                    scopeId = change.id,
                                    localRow = localRow,
                                    servedRow = judged,
                                    readBehind = readBehind,
                                    scope = ActivityInPlaceScopeSyncRow,
                                    read = syncRead,
                                    jointNoAnchor = jointNoAnchor,
                                )?.let { check ->
                                    emitInPlaceCheckLocked(serverId, check)
                                }
                                val sentRead = sentReadSeqSnapshotLocked(change.id)
                                val targetSeq = localRow?.latestActivitySeq?.toLongOrNull()
                                val pendingArrivalSeq =
                                    if (targetSeq != null) {
                                        pendingArrivalReadSeqLocked(change.id, targetSeq, parsed.readStateMaxReadSeq)
                                    } else {
                                        null
                                    }
                                when (
                                    val syncOutcome =
                                        inPlaceDriftCheck.checkSyncRowWithDeferral(
                                            scopeId = change.id,
                                            localRow = localRow,
                                            servedRow = judged,
                                            adoptedRow = if (optimisticSendHeldOver) preMergeShown else mergedNext?.row,
                                            servedReadSeq = parsed.readStateMaxReadSeq,
                                            readBehind = readBehind,
                                            jointNoAnchor = jointNoAnchor,
                                            readSeqs =
                                                activityReadSeqDetail(
                                                    sentRead.seq,
                                                    parsed.readStateMaxReadSeq,
                                                    pendingReplay = sentRead.pendingReplay,
                                                ),
                                            pendingArrivalReadSeq = pendingArrivalSeq,
                                        )
                                ) {
                                    is ActivitySyncRowCheckOutcome.Emit -> {
                                        cancelDeferredSyncRowCheckLocked(change.id)
                                        emitInPlaceCheckLocked(serverId, syncOutcome.check)
                                    }
                                    is ActivitySyncRowCheckOutcome.Deferred -> {
                                        if (localRow != null) {
                                            scheduleDeferredSyncRowCheckLocked(
                                                serverId = serverId,
                                                scopeId = change.id,
                                                targetSeq = syncOutcome.targetSeq,
                                                deadlineMillis = syncOutcome.deadlineMillis,
                                                localRow = localRow,
                                                servedRow = judged,
                                                rawServedReadSeq = parsed.readStateMaxReadSeq,
                                                jointNoAnchor = jointNoAnchor,
                                            )
                                        }
                                    }
                                    ActivitySyncRowCheckOutcome.None -> {
                                        if (!inPlaceDriftCheck.hasPendingExpectation(change.id)) {
                                            cancelDeferredSyncRowCheckLocked(change.id)
                                            inPlaceDriftCheck.reconcilePartialReadSettled(
                                                scopeId = change.id,
                                                servedUnreadCount = judged.unreadCount,
                                                servedHasMention = judged.hasMention,
                                                servedReadSeq = parsed.readStateMaxReadSeq,
                                            )
                                        }
                                    }
                                }
                            } else {
                                inPlaceDriftCheck.reconcilePartialReadSettled(
                                    scopeId = change.id,
                                    servedUnreadCount = served.unreadCount,
                                    servedHasMention = served.hasMention,
                                    servedReadSeq = parsed.readStateMaxReadSeq,
                                )
                            }
                            if (index >= 0) {
                                if (optimisticSendHeldOver) {
                                    syncKeptCount += 1
                                    continue
                                }
                                val next = mergedNext!!
                                val shown = preMergeShown!!
                                if (next.kept && !next.newer) syncKeptCount += 1 else syncMergedCount += 1
                                if (next.newer) syncNewerCount += 1
                                if (next.reread) syncRereadCount += 1
                                delta += next.row.unreadCount - shown.unreadCount
                                if (!next.kept && next.row.activityRowTimeValue() != shown.activityRowTimeValue()) moved += next.row.key
                                items[index] = next.row
                            } else {
                                if (snapshot.hasMore && items.isNotEmpty() && served.isOlderThan(items.last())) {
                                    if (served.unreadCount > 0 || snapshot.totalUnreadCount > 0) {
                                        offPageUnreadUncertain = true
                                    }
                                    continue
                                }
                                rowPositions.start(change.id, served.latestActivitySeq)
                                foldLedgerRead(change.id)
                                rowPositions.noteRead(change.id, parsed.readStateMaxReadSeq)
                                items += served
                                moved += served.key
                                inserted += change.id
                                if (snapshot.hasMore) {
                                    // While more pages wait, an unlisted upsert inserted into page 1
                                    // may already have had unreads on an unloaded page: avoid blindly
                                    // adding served.unreadCount and reconcile with the server total.
                                    offPageInsert = true
                                    if (served.unreadCount > 0 || snapshot.totalUnreadCount > 0) {
                                        offPageUnreadUncertain = true
                                    }
                                } else {
                                    totalCount += 1
                                    delta += served.unreadCount
                                }
                            }
                        }
                        is RaftSyncChange.InboxRowDelete -> {
                            settled += change.id
                            invalidateKnownFollowedThreadUnreadBaselineLocked(change.id)
                            val index = listedIndex(change.id)
                            if (index < 0) {
                                if (snapshot.hasMore && snapshot.totalUnreadCount > 0) {
                                    offPageUnreadUncertain = true
                                }
                                continue
                            }
                            val shown = items[index]
                            val result = applySyncInboxRowChange(rowPositions.stateOf(shown), ActivitySyncRowChange.Delete(change.position))
                            if (result.row != null) continue
                            deletes += 1
                            inPlaceDriftCheck.settleServedAheadFollowupDeleted(change.id)?.let { check ->
                                emitInPlaceCheckLocked(serverId, check)
                            }
                            inPlaceDriftCheck.noteSyncRowDeleted(change.id)
                            cancelDeferredSyncRowCheckLocked(change.id)
                            rowRereadPending.remove(change.id)?.let { pending ->
                                recordAuditNotJudgedLocked(pending, ActivityAuditNotJudgedCause.RowUnlisted)
                            }
                            auditFollowups.remove(change.id)?.let { followup ->
                                followup.job.cancel()
                                emitInPlaceCheckLocked(
                                    followup.serverId,
                                    inPlaceDriftCheck.notJudged(
                                        followup.row,
                                        ActivityAuditNotJudgedCause.RowUnlisted,
                                        detail = activityAuditFollowupDetail(followup.origin) + followup.cause,
                                    ),
                                )
                            }
                            if (change.reason == RaftSyncInboxRowDeleteReason.Done && owner != null) {
                                // Already on the server: the hold starts now, as for a confirmed Done made here.
                                doneOverlay.remember(owner, shown)?.let { generation -> doneOverlay.confirm(owner, shown.key, generation) }
                            }
                            realtimeHighWater.remove(shown.key)
                            optimisticSendBaselines.remove(shown.key)
                            pendingOptimisticLocalIds.remove(shown.key)
                            items.removeAt(index)
                            moved -= shown.key
                            totalCount -= 1
                            delta -= shown.unreadCount
                        }
                    }
                }
                val syncEvaluated = syncKeptCount + syncMergedCount
                if (syncEvaluated > 0) {
                    diagnosticsLogger(
                        "activity_row_position event=answer_batch source=sync rows=$syncEvaluated " +
                            "kept=$syncKeptCount merged=$syncMergedCount newer=$syncNewerCount reread=$syncRereadCount"
                    )
                }
                val ordered =
                    if (moved.isEmpty()) {
                        items
                    } else {
                        activityRowsWithHeldRowsAtTheirTime(
                            served = items.filterNot { it.key in moved },
                            held = items.filter { it.key in moved }
                        )
                    }
                if (ordered != snapshot.items) {
                    val removedKeys = snapshot.items.map { it.key }.toSet() - ordered.map { it.key }.toSet()
                    val loadedConversationCount =
                        if (offPageInsert) {
                            ordered.count { it.kind != InboxItemKind.Object && it.kind != InboxItemKind.MentionAction }
                        } else {
                            0
                        }
                    val loadedConversationUnread =
                        if (offPageInsert) {
                            ordered
                                .filter { it.kind != InboxItemKind.Object && it.kind != InboxItemKind.MentionAction }
                                .sumOf(InboxItem::unreadCount)
                        } else {
                            0
                        }
                    // An upsert's row carries `answered_*` on the clear it makes (web `withInboxAnsweredRows`); a delete has no row.
                    withAnsweredRowsForFlips(answered, backend = ActivitySyncInboxRowsAnsweredBackend) {
                        reduceState(
                            SharedActivityIntent.Refresh,
                            current.copy(
                                snapshot =
                                    snapshot.copy(
                                        items = ordered,
                                        totalCount = maxOf(0, totalCount, loadedConversationCount),
                                        totalUnreadCount = maxOf(0, snapshot.totalUnreadCount + delta, loadedConversationUnread)
                                    ),
                                retainedReadRowKeys = current.retainedReadRowKeys - removedKeys,
                                pendingDeferredHide = current.pendingDeferredHide?.takeUnless { it.itemKey in removedKeys }
                            ),
                            summarySource = "activity_sync_inbox_rows",
                            unreadFlipSource = ActivityUnreadFlipSource.BackgroundReread,
                        )
                    }
                }
                inserted.forEach(::replayAbsentLiveLocked)
                // A row this list cannot apply by the rule, or an off-page change while more pages
                // wait whose effect on totalUnreadCount cannot be proved locally: reconcile the list.
                expireServedAheadFollowupsLocked(forceAll = false)
                if (unreadable > 0 || offPageUnreadUncertain) {
                    val trigger =
                        if (offPageUnreadUncertain && unreadable == 0) {
                            InboxRefreshTrigger.OffpageUnreadUncertain
                        } else {
                            InboxRefreshTrigger.Other
                        }
                    job = scheduleRealtimeBackgroundReconcileLocked(trigger)
                }
                diagnosticsLogger(
                    "activity_sync_rows serverId=$serverId changes=${changes.size} upserts=$upserts deletes=$deletes " +
                        "unreadable=$unreadable offPageReconcile=$offPageUnreadUncertain result=applied"
                )
                RaftSyncInboxRowsOutcome.Applied(settled)
            }
        job?.start()
        return outcome
    }

    /** This row's activity is older than [other]'s (a row without a time is not). */
    private fun InboxItem.isOlderThan(other: InboxItem): Boolean {
        val mine = parseRaftTimestampEpochMillisOrNull(activityRowTimeValue()) ?: return false
        val theirs = parseRaftTimestampEpochMillisOrNull(other.activityRowTimeValue()) ?: return false
        return mine < theirs
    }

    private fun removeItemOptimistically(item: InboxItem, clearFollowedUnread: Boolean = true) {
        synchronized(realtimeOwnerLock) {
            if (clearFollowedUnread) rememberFollowedThreadLocked(item, unreadCleared = true)
            realtimeHighWater.remove(item.key)
            optimisticSendBaselines.remove(item.key)
            pendingOptimisticLocalIds.remove(item.key)
        }
        val current = _state.value
        val snapshot = current.snapshot ?: return
        val alreadyLeftCount =
            !current.selectedFilter.keepsReadActivityRows() &&
                item.key in current.retainedReadRowKeys &&
                !item.showsUnread
        reduceState(
            SharedActivityIntent.MarkDone(item),
            current.copy(
                snapshot =
                    snapshot.copy(
                        items = snapshot.items.filterNot { it.key == item.key },
                        totalCount = if (alreadyLeftCount) snapshot.totalCount else maxOf(0, snapshot.totalCount - 1),
                        totalUnreadCount = maxOf(0, snapshot.totalUnreadCount - item.unreadCount)
                    ),
                errorCode = null,
                // Done leaves at once, retained or not.
                retainedReadRowKeys = current.retainedReadRowKeys - item.key,
                pendingDeferredHide = current.pendingDeferredHide?.takeUnless { it.itemKey == item.key }
            )
        )
    }

    private fun refreshAfterFailure(
        previous: SharedActivityState,
        code: String
    ) {
        synchronized(realtimeOwnerLock) {
            // Preserve the live Undo-window projection instead of rolling back to a stale
            // pendingDeferredHide captured before the failed mutation committed or expired.
            val livePendingHide = _state.value.pendingDeferredHide
            _state.value =
                previous.copy(
                    loading = false,
                    refreshing = false,
                    pullRefreshing = false,
                    loadingMore = false,
                    errorCode = code,
                    pendingDeferredHide = livePendingHide
                )
        }
        load(refresh = true, pullRefresh = false, intent = SharedActivityIntent.Refresh, fetchReason = InboxFetchReason.Manual)
    }

    private fun setLoadError(code: String, append: Boolean = false) {
        _state.value =
            _state.value.copy(
                loading = false,
                refreshing = false,
                pullRefreshing = false,
                loadingMore = false,
                errorCode = if (append) null else code,
                loadMoreErrorCode = if (append) code else null
            )
    }

    /**
     * #triage:#632 (botiverse/slock #16816, web `inboxDoneEvent.ts`): live `activity_done:updated`
     * from the person's own room (`user:<id>`). Applied to that one row:
     * - `done == true`: drops the row when `position == null` (unconditionally, e.g. deleted thread
     *   residue) or when its `latestActivitySeq` (object row: `doneFrontierSeq`) <= `position` via
     *   exact decimal compare, holding it in `doneOverlay` against lagging refreshes. Joint-channel
     *   rows and threads under a joint channel are skipped when `position != null` (display vs
     *   storage seq spaces; sync pull handles joint rows). Already unlisted (originating device) is
     *   a clean no-op.
     * - `done == false`: releases any local Done hold for the row; already listed is a clean no-op.
     *   For `channel`/`dm`/`thread`/`task` on a settled All list, reads that single row via
     *   `GET /api/channels/inbox?ids=<rowId>` (`row_undone`, even with `inbox_row_position_v1` off)
     *   and inserts it without reloading the whole list. For `object` rows, schedules a single
     *   throttled refresh unless one (e.g. from the paired `activity:changed`) is already running.
     */
    private fun notePressedDoneLocked(
        owner: ActivityOverlayOwner,
        channelId: ChannelId,
        shownRow: InboxItem,
        taskId: build.raft.app.model.TaskId?,
    ): Long {
        val generation = ++nextPressedDoneGeneration
        pressedDoneAwaitingPosition[channelId.value] =
            ActivityPressedDoneAwaiting(
                generation = generation,
                owner = owner,
                channelId = channelId,
                shownLatestActivitySeq = shownRow.latestActivitySeq?.takeIf(::isCanonicalActivitySeq),
                taskId = taskId,
                unreadCount = shownRow.unreadCount,
                followedRow = shownRow.takeIf { it.kind == InboxItemKind.Thread },
            )
        return generation
    }

    private fun forgetPressedDoneLocked(scopeId: String, generation: Long?) {
        val existing = pressedDoneAwaitingPosition[scopeId] ?: return
        if (generation != null && existing.generation != generation) return
        pressedDoneAwaitingPosition.remove(scopeId)
    }

    private fun knownSeqsForScopeLocked(scopeId: String): List<String> {
        val state = _state.value
        val result = mutableListOf<String>()
        latestLiveActivitySeqByScope[scopeId]?.takeIf(::isCanonicalActivitySeq)?.let(result::add)
        knownFollowedThreads[scopeId]?.latestActivitySeq?.takeIf(::isCanonicalActivitySeq)?.let(result::add)
        for (item in state.items) {
            if (item.kind != InboxItemKind.MentionAction && item.kind != InboxItemKind.Object && item.activityRowScopeId() == scopeId) {
                item.latestActivitySeq?.takeIf(::isCanonicalActivitySeq)?.let(result::add)
            }
        }
        for (snap in state.filterSnapshots.values) {
            for (item in snap.items) {
                if (item.kind != InboxItemKind.MentionAction && item.kind != InboxItemKind.Object && item.activityRowScopeId() == scopeId) {
                    item.latestActivitySeq?.takeIf(::isCanonicalActivitySeq)?.let(result::add)
                }
            }
        }
        for (key in listOf("channel:$scopeId", "dm:$scopeId", "thread:$scopeId")) {
            realtimeHighWater[key]?.seq?.takeIf(::isCanonicalActivitySeq)?.let(result::add)
        }
        return result
    }

    private fun settlePressedDoneLocked(serverId: String, scopeId: String, position: String?): ActivityPressedDoneAwaiting? {
        val awaiting = pressedDoneAwaitingPosition[scopeId] ?: return null
        if (awaiting.owner.serverId != serverId) return null
        val canonicalPosition = position?.takeIf(::isCanonicalActivitySeq)
        if (canonicalPosition == null) {
            pressedDoneAwaitingPosition.remove(scopeId)
            return null
        }
        val known = buildList {
            awaiting.shownLatestActivitySeq?.let(::add)
            addAll(knownSeqsForScopeLocked(scopeId))
        }
        // slock #20071: keep waiting if any known seq is newer than `position` (this may be an
        // older Done's position while a newer Done of the same conversation is still in flight).
        if (known.any { seq -> compareActivitySeq(seq, canonicalPosition) > 0 }) return null
        pressedDoneAwaitingPosition.remove(scopeId)
        awaiting.followedRow?.let { rememberFollowedThreadLocked(it, unreadCleared = true) }
        return awaiting
    }

    /** Publishes cross-store unread clears for a settled as-pressed Done OUTSIDE [realtimeOwnerLock]. */
    private fun publishSettledPressedDone(settled: ActivityPressedDoneAwaiting?) {
        val awaiting = settled ?: return
        recordVersionedBadgeLocalLowering(
            serverId = awaiting.owner.serverId,
            loweredUnreadCount = awaiting.unreadCount,
            isTimeOnlyAction = true,
        )
        publishLocalViewerStateWrite(
            serverId = awaiting.owner.serverId,
            userId = awaiting.owner.userId,
        ) { writeOwner ->
            SyncCoreViewerStateWrite.MarkedDone(
                owner = writeOwner,
                channelId = awaiting.channelId,
                taskId = awaiting.taskId,
            )
        }
        onUnreadCountsChanged()
    }

    private fun applyActivityDoneEventLocked(
        event: ActivityDoneUpdated,
        current: SharedActivityState,
        keys: Set<String>,
        intent: SharedActivityIntent,
    ): Job? {
        val snapshot = current.snapshot
        val listed = snapshot?.items?.filter { it.key in keys }.orEmpty()
        if (listed.isEmpty()) {
            invalidateKnownFollowedThreadUnreadBaselineLocked(event.rowId)
            if (event.rowKind != ActivityDoneRowKind.Object) {
                inPlaceDriftCheck.clearPartialReadPending(event.rowId)
                cancelDeferredSyncRowCheckLocked(event.rowId)
                inPlaceDriftCheck.noteSyncRowDeleted(event.rowId)
            }
            // #wg-mobile-sync:#619 (slock #20069): on the device that pressed Done the row is
            // already gone, but the server may have stored Done past unseen system lines; move
            // the local Done hold forward to `event.position` so lagging list reads stay hidden.
            if (event.rowKind != ActivityDoneRowKind.Object && event.position != null) {
                val isThreadRow =
                    event.rowKind == ActivityDoneRowKind.Thread || event.rowKind == ActivityDoneRowKind.Task
                overlayOwner(current)?.let { owner ->
                    keys.forEach { key ->
                        if (!doneOverlay.advanceDoneHoldIfBehind(owner, key, event.position) &&
                            doneFrontierHold.releaseIfBehind(owner, key, event.position)
                        ) {
                            doneOverlay.rememberAtPosition(
                                owner = owner,
                                key = key,
                                position = event.position,
                                isThread = isThreadRow,
                            )
                        }
                    }
                }
            }
            if (snapshot == null) return null
            val alreadyLocallyDone =
                overlayOwner(current)?.let { owner ->
                    keys.any { doneOverlay.contains(owner, it) || doneFrontierHold.contains(owner, it) }
                } == true
            val mayAffectUnlistedUnread =
                !alreadyLocallyDone &&
                    if (event.rowKind == ActivityDoneRowKind.Object) {
                        snapshot.hasMore && (snapshot.objectCounts?.objectUnreadCount ?: 0) > 0
                    } else {
                        current.mayHaveUnlistedUnread(snapshot)
                    }
            diagnosticsLogger(
                "activity_done_event action=done rowKind=${event.rowKind.wireValue} rowId=${event.rowId} " +
                    "outcome=${if (mayAffectUnlistedUnread) "not_listed_reconcile" else "not_listed"}"
            )
            return if (mayAffectUnlistedUnread) {
                scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.RemoteDoneOffpage)
            } else {
                null
            }
        }
        val activeSnapshot = snapshot ?: return null
        val objects = listed.filter { it.kind == InboxItemKind.Object }
        val conversations =
            listed.filter { item ->
                item.kind != InboxItemKind.Object &&
                    item.kind != InboxItemKind.MentionAction &&
                    item.activityRowScopeId() == event.rowId
            }
        if (objects.isEmpty() && conversations.isEmpty()) {
            diagnosticsLogger(
                "activity_done_event action=done rowKind=${event.rowKind.wireValue} rowId=${event.rowId} outcome=not_listed"
            )
            return null
        }
        if (event.position != null && conversations.any { it.isJointActivityRow() }) {
            conversations.forEach { row ->
                realtimeHighWater.remove(row.key)
                optimisticSendBaselines.remove(row.key)
                pendingOptimisticLocalIds.remove(row.key)
            }
            if (realtimeCatchUpTarget?.channelId?.value == event.rowId) {
                resetRealtimeCatchUpLocked()
            }
            diagnosticsLogger(
                "activity_done_event action=done rowKind=${event.rowKind.wireValue} rowId=${event.rowId} outcome=joint"
            )
            return null
        }
        fun covers(seq: String?): Boolean =
            event.position == null ||
                (seq != null && isCanonicalActivitySeq(seq) && compareActivitySeq(seq, event.position) <= 0)
        val allCovered =
            objects.all { covers(it.activityObject?.doneFrontierSeq) } &&
                conversations.all { covers(it.latestActivitySeq) }
        if (!allCovered) {
            diagnosticsLogger(
                "activity_done_event action=done rowKind=${event.rowKind.wireValue} rowId=${event.rowId} outcome=newer"
            )
            return null
        }
        overlayOwner(current)?.let { owner ->
            listed.forEach { row ->
                doneOverlay.remember(owner, row)?.let { generation ->
                    doneOverlay.confirm(owner, row.key, generation)
                    if (event.rowKind != ActivityDoneRowKind.Object && event.position != null) {
                        doneOverlay.advanceDoneHoldIfBehind(owner, row.key, event.position)
                    }
                }
            }
        }
        conversations.forEach { row ->
            rememberFollowedThreadLocked(row, unreadCleared = true)
            row.activityRowScopeId()?.let { scopeId ->
                inPlaceDriftCheck.clearPartialReadPending(scopeId)
                cancelDeferredSyncRowCheckLocked(scopeId)
                inPlaceDriftCheck.noteSyncRowDeleted(scopeId)
            }
        }
        val droppedKeys = listed.mapTo(HashSet()) { it.key }
        droppedKeys.forEach { key ->
            realtimeHighWater.remove(key)
            optimisticSendBaselines.remove(key)
            pendingOptimisticLocalIds.remove(key)
        }
        val droppedConvCount =
            conversations.count { item ->
                val alreadyLeftCount =
                    !current.selectedFilter.keepsReadActivityRows() &&
                        item.key in current.retainedReadRowKeys &&
                        !item.showsUnread
                !alreadyLeftCount
            }
        val droppedConvUnread = conversations.sumOf { it.unreadCount }
        var nextObjectCounts = activeSnapshot.objectCounts
        for (obj in objects) {
            nextObjectCounts = nextObjectCounts?.withoutDoneObjectRow(obj)
        }
        reduceState(
            intent = intent,
            nextState =
                current.copy(
                    snapshot =
                        activeSnapshot.copy(
                            items = activeSnapshot.items.filterNot { it.key in droppedKeys },
                            totalCount = maxOf(0, activeSnapshot.totalCount - droppedConvCount),
                            totalUnreadCount = maxOf(0, activeSnapshot.totalUnreadCount - droppedConvUnread),
                            objectCounts = nextObjectCounts,
                        ),
                    retainedReadRowKeys = current.retainedReadRowKeys - droppedKeys,
                    pendingDeferredHide = current.pendingDeferredHide?.takeUnless { it.itemKey in droppedKeys },
                ),
            summarySource = "activity_done_event",
            invalidateOtherFilters = true,
        )
        diagnosticsLogger(
            "activity_done_event action=done rowKind=${event.rowKind.wireValue} rowId=${event.rowId} outcome=dropped rows=${listed.size}"
        )
        return null
    }

    private fun applyActivityDoneUpdatedLocked(
        event: ActivityDoneUpdated,
        intent: SharedActivityIntent,
    ): ActivityDoneUpdatedOutcome {
        val current = _state.value
        val serverId = current.ownerServerId ?: current.snapshot?.server?.id?.value
        if (serverId == null || serverId != event.serverId.value) {
            return ActivityDoneUpdatedOutcome(reconcileJob = null, settledPressedDone = null)
        }
        val keys = event.activityDoneRowKeys()
        if (keys.isEmpty()) return ActivityDoneUpdatedOutcome(reconcileJob = null, settledPressedDone = null)
        doneReappearTrace.noteDoneEventElsewhere(keys, done = event.done)
        if (event.done) {
            val reconcileJob = applyActivityDoneEventLocked(event, current, keys, intent)
            val settled =
                if (event.rowKind != ActivityDoneRowKind.Object) {
                    settlePressedDoneLocked(serverId = serverId, scopeId = event.rowId, position = event.position)
                } else {
                    null
                }
            return ActivityDoneUpdatedOutcome(reconcileJob = reconcileJob, settledPressedDone = settled)
        }
        return ActivityDoneUpdatedOutcome(
            reconcileJob = applyActivityUndoneEventLocked(event, current, keys),
            settledPressedDone = null,
        )
    }

    private fun applyActivityUndoneEventLocked(
        event: ActivityDoneUpdated,
        current: SharedActivityState,
        keys: Set<String>,
    ): Job? {
        var releasedHold = false
        overlayOwner(current)?.let { owner ->
            keys.forEach { key ->
                if (doneOverlay.contains(owner, key)) releasedHold = true
                doneOverlay.forget(owner, key)
                if (doneFrontierHold.forget(owner, key)) releasedHold = true
            }
        }
        if (releasedHold && current.filterSnapshots.size > 1) {
            val keep = current.filterSnapshots[current.selectedFilter]
            _state.value =
                current.copy(
                    filterSnapshots = if (keep != null) mapOf(current.selectedFilter to keep) else emptyMap(),
                )
        }
        val latestState = _state.value
        val snapshot = latestState.snapshot
        if (snapshot?.items?.any { it.key in keys } == true) {
            diagnosticsLogger(
                "activity_done_event action=undone rowKind=${event.rowKind.wireValue} rowId=${event.rowId} outcome=listed"
            )
            return null
        }
        if (event.rowKind == ActivityDoneRowKind.Object) {
            if (snapshot == null) {
                diagnosticsLogger(
                    "activity_done_event action=undone rowKind=object rowId=${event.rowId} outcome=not_loaded"
                )
                return null
            }
            if (loadJob?.isActive == true || realtimeBackgroundReconcileJob?.isActive == true || realtimeBackgroundReconcileDirty) {
                diagnosticsLogger(
                    "activity_done_event action=undone rowKind=object rowId=${event.rowId} outcome=object_refresh_in_flight"
                )
                return null
            }
            diagnosticsLogger(
                "activity_done_event action=undone rowKind=object rowId=${event.rowId} outcome=object_list_read"
            )
            return scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.RowUndone)
        }
        val settledPlainAll =
            snapshot != null &&
                latestState.loaded &&
                !latestState.loading &&
                latestState.selectedFilter == InboxFilter.All &&
                loadJob?.isActive != true &&
                realtimeBackgroundReconcileJob?.isActive != true &&
                !realtimeBackgroundReconcileDirty
        if (!settledPlainAll) {
            diagnosticsLogger(
                "activity_done_event action=undone rowKind=${event.rowKind.wireValue} rowId=${event.rowId} outcome=not_settled"
            )
            return null
        }
        requestRowInsertLocked(event.rowId, InboxRefreshTrigger.RowUndone)
        diagnosticsLogger(
            "activity_done_event action=undone rowKind=${event.rowKind.wireValue} rowId=${event.rowId} outcome=row_insert"
        )
        return null
    }

    private fun reduceState(
        intent: SharedActivityIntent,
        nextState: SharedActivityState,
        summaryAuthoritative: Boolean = false,
        summaryFactCounts: Pair<Int, Int>? = null,
        summarySource: String = "activity:${intent.activitySummarySource()}",
        invalidateOtherFilters: Boolean = false,
        unreadFlipSource: ActivityUnreadFlipSource = intent.defaultUnreadFlipSource(),
    ): Boolean {
        val previousState = _state.value
        val overlaidNextState =
            channelEntityStore?.state?.value?.let { entityState ->
                val nextSnap = nextState.snapshot?.withCanonicalChannelEntities(entityState)
                if (nextSnap !== nextState.snapshot) nextState.copy(snapshot = nextSnap) else nextState
            } ?: nextState
        val stateWithFilterCache =
            if (overlaidNextState.snapshot != null) {
                val updatedMap = overlaidNextState.filterSnapshots.toMutableMap()
                updatedMap[overlaidNextState.selectedFilter] = overlaidNextState.snapshot
                if (invalidateOtherFilters ||
                    intent is SharedActivityIntent.MarkRead ||
                    // The swipe's / menu's Unread (#793): an Unread page cached before it lacks the row.
                    intent is SharedActivityIntent.MarkUnread ||
                    intent is SharedActivityIntent.MarkDone ||
                    intent is SharedActivityIntent.ApplyRemoteDone ||
                    intent is SharedActivityIntent.UnfollowThread ||
                    intent is SharedActivityIntent.FollowThread ||
                    intent is SharedActivityIntent.ApplyReadReceiptPrediction
                ) {
                    // Invalidate other filter caches when mutations occur so switching to them re-fetches fresh data
                    // (`MarkAllRead` updates every cached peer filter snapshot in place so switching back
                    // from `Unread` to `All` never falls back to a stale pre-press disk snapshot).
                    val keysToRemove = updatedMap.keys.filter { it != overlaidNextState.selectedFilter }
                    keysToRemove.forEach { updatedMap.remove(it) }
                }
                overlaidNextState.copy(filterSnapshots = updatedMap)
            } else {
                overlaidNextState
            }
        val hydratedState =
            persistSlices.fold(stateWithFilterCache) { state, slice ->
                slice.reduce(previous = previousState, intent = intent, reduced = state)
            }
        val finalState =
            if (stateWithFilterCache.snapshot == null && hydratedState.snapshot != null) {
                val hydratedOwner = overlayOwner(hydratedState)
                val markAllAt =
                    hydratedOwner?.let { owner ->
                        synchronized(readAllTotalHoldLock) { lastMarkAllReadAtMillis[owner] }
                    }
                val freshFilterAt =
                    hydratedOwner?.let { owner ->
                        freshFilterReadAtMillis[owner.serverId to hydratedState.selectedFilter]
                    }
                if (markAllAt != null && (freshFilterAt == null || freshFilterAt < markAllAt)) {
                    val cleared =
                        clearSnapshotForMarkAllRead(
                            hydratedState.snapshot,
                            hydratedState.selectedFilter.keepsReadActivityRows(),
                        )
                    hydratedState.copy(
                        snapshot = cleared,
                        filterSnapshots = hydratedState.filterSnapshots + (hydratedState.selectedFilter to cleared),
                    )
                } else {
                    hydratedState
                }
            } else {
                hydratedState
            }
        if (finalState == previousState) return false
        _state.value = finalState
        val liveItems = finalState.snapshot?.items
        val overlayServerId = finalState.ownerServerId ?: finalState.snapshot?.server?.id?.value
        if (
            finalState.loaded &&
            !overlayServerId.isNullOrBlank() &&
            !liveItems.isNullOrEmpty() &&
            liveItems !== previousState.snapshot?.items
        ) {
            activityPinsStore?.overlayInboxItems(overlayServerId, liveItems)
        }
        unreadFlipTrace.observeTransition(
            previous = previousState,
            next = finalState,
            source = unreadFlipSource,
            sink = unreadFlipSink,
            answered = unreadFlipAnswered,
        )
        doneReappearTrace.observeTransition(
            previous = previousState,
            next = finalState,
            source = unreadFlipSource,
            sink = activityDoneTraceSink,
        )
        persistSlices.forEach { slice ->
            slice.onTransition(previous = previousState, intent = intent, next = finalState)
        }
        emitSummarySignalIfChanged(
            intent = intent,
            previous = previousState,
            next = finalState,
            authoritative = summaryAuthoritative,
            source = summarySource,
            countOverride = summaryFactCounts
        )
        return true
    }

    private fun emitSummarySignalIfChanged(
        intent: SharedActivityIntent,
        previous: SharedActivityState,
        next: SharedActivityState,
        authoritative: Boolean,
        source: String,
        countOverride: Pair<Int, Int>?
    ) {
        val serverId = next.ownerServerId?.trim()?.takeIf { it.isNotBlank() } ?: return
        val accountId = next.ownerUserId?.trim()?.takeIf { it.isNotBlank() } ?: return
        val snapshot = next.snapshot ?: return
        val previousVisibleCounts =
            previous.snapshot?.activityVisibleSummaryCounts(pendingDeferredHide = previous.pendingDeferredHide)
        val visibleCounts =
            snapshot.activityVisibleSummaryCounts(
                totalUnreadCountOverride = countOverride?.first,
                totalCountOverride = countOverride?.second,
                pendingDeferredHide = next.pendingDeferredHide
            )
        val summaryChanged =
            previous.ownerServerId != next.ownerServerId ||
                previous.ownerUserId != next.ownerUserId ||
                previousVisibleCounts != visibleCounts
        if (!summaryChanged && countOverride == null) return
        if (next.selectedFilter != InboxFilter.All) {
            if (intent is SharedActivityIntent.MarkAllRead) {
                // `#triage:#1055`: Mark all as read always clears the global unread count to 0
                // regardless of which filter (Unread/Mentions/Threads/Pinned) is active. Publish
                // the 0-unread fact directly (preserving All's totalCount) instead of firing a
                // pre-write invalidation fetch that would race ahead of `inbox/read-all` and
                // repopulate the stale count when the user switches back to All.
                runCatching {
                    onSummaryFact(
                        ActivityUnreadSummaryFact(
                            accountId = accountId,
                            serverId = serverId,
                            totalUnreadCount = 0,
                            totalCount = 0,
                            authoritative = false,
                            source = source,
                            preserveTotalCount = true,
                        )
                    )
                }.onFailure { error ->
                    diagnosticsLogger(
                        "activity_summary_fact result=failure serverId=$serverId source=$source " +
                            "errorType=${error::class.simpleName.orEmpty()}"
                    )
                }
                return
            }
            if (!intent.invalidatesGlobalActivitySummary()) return
            runCatching {
                onSummaryInvalidated(
                    ActivityUnreadSummaryInvalidation(
                        accountId = accountId,
                        serverId = serverId,
                        source = source,
                        trigger = intent.summaryInvalidationTrigger()
                    )
                )
            }.onFailure { error ->
                diagnosticsLogger(
                    "activity_summary_invalidation result=failure serverId=$serverId source=$source " +
                        "errorType=${error::class.simpleName.orEmpty()}"
                )
            }
            return
        }
        runCatching {
            onSummaryFact(
                    ActivityUnreadSummaryFact(
                        accountId = accountId,
                        serverId = serverId,
                        totalUnreadCount = visibleCounts.first,
                        totalCount = visibleCounts.second,
                    authoritative = authoritative,
                    source = source
                )
            )
        }.onFailure { error ->
            diagnosticsLogger(
                "activity_summary_fact result=failure serverId=$serverId source=$source " +
                    "errorType=${error::class.simpleName.orEmpty()}"
            )
        }
    }

    private suspend fun currentServerId(): ServerId? =
        authStore.readSession()?.currentServerId?.takeIf { it.isNotBlank() }?.let(::ServerId)

    /**
     * Runs one Done write through [serverId]'s Done queue ([doneWriteQueue], `#triage:#823`) as
     * [pressedBy] (the list's account when pressed; else the signed-in person now): when its turn
     * comes, and before any `429 read_mutation_busy` resend, a different signed-in person drops it
     * unsent (slock #18915).
     */
    private suspend fun <T> sendThroughDoneQueue(
        serverId: String?,
        pressedBy: String?,
        onSend: () -> Unit = {},
        write: suspend () -> T,
    ): ActivityDoneWriteOutcome<T> {
        val writer = pressedBy?.trim()?.takeIf { it.isNotEmpty() } ?: currentUserId()
        return doneWriteQueue.send(
            serverId = serverId,
            mayStillSend = { writer != null && currentUserId() == writer },
            onSend = onSend,
            write = write,
        )
    }

    private suspend fun currentUserId(): String? =
        authStore.readSession()
            ?.user
            ?.id
            ?.trim()
            ?.takeIf { it.isNotBlank() }

    /**
     * The rows went out before the member list (Hands b91f94e5); its profiles join the rows
     * when it lands, as long as the store still shows that server for that user. Off the load
     * job, so a late member list never holds a later refresh back.
     */
    private fun applyLateSenderProfiles(
        intent: SharedActivityIntent,
        serverId: ServerId,
        userId: String,
        senderProfilesLoad: Deferred<Map<String, SharedActivitySenderProfile>>
    ) {
        diagnosticsLogger("store_load domain=activity phase=sender_profiles_pending serverId=${serverId.value}")
        scope.launch {
            val profiles = senderProfilesLoad.await()
            if (synchronized(realtimeOwnerLock) { isBackgroundTabHiddenLocked() } && isBackgroundProjectionDeferred()) {
                awaitBackgroundProjectionWindow(panelActiveWake)
            }
            synchronized(realtimeOwnerLock) {
                val current = _state.value
                if (current.ownerServerId != serverId.value || current.ownerUserId != userId) return@synchronized
                val merged = current.senderProfiles + profiles
                if (merged != current.senderProfiles) reduceState(intent, current.copy(senderProfiles = merged))
            }
        }
    }

    private suspend fun loadSenderProfiles(serverId: ServerId): Map<String, SharedActivitySenderProfile> =
        try {
            val cachedProfiles = currentSenderProfiles(serverId)
            val profilesById =
                serverMembersStore?.let { store ->
                    when (store.refreshMembers(serverId, DataRequestPriority.Visible)) {
                        is DataResult.Content -> store.currentKnownMemberProfilesById(serverId)
                        else -> emptyMap()
                    }
                } ?: when (val result = memberRepository?.getMembers(DataRequestPriority.Visible, serverId)) {
                    is DataResult.Content ->
                        result.data.members
                            .filter { it.id.value.trim().isNotBlank() }
                            .associateBy { it.id.value.trim() }
                    else -> emptyMap()
                }
            cachedProfiles + profilesById.toActivitySenderProfiles()
        } catch (_: Throwable) {
            currentSenderProfiles(serverId)
        }

    private fun currentSenderProfiles(serverId: ServerId): Map<String, SharedActivitySenderProfile> =
        serverMembersStore
            ?.currentKnownMemberProfilesById(serverId)
            ?.toActivitySenderProfiles()
            .orEmpty()

    private fun Map<String, MemberProfile>.toActivitySenderProfiles(): Map<String, SharedActivitySenderProfile> =
        mapValues { (_, profile) ->
            SharedActivitySenderProfile(
                displayName = profile.displayName.ifBlank { profile.handle.ifBlank { profile.id.value } }
            )
        }

    /**
     * task #399: hydrate peer display names for DM-parent thread rows. The
     * inbox row's `parentChannelName` is the raw channel name, which is not a
     * reliable peer projection for DMs — the Home `directMessages` snapshot is
     * the authority (web `itemFilterChannelLabel` joins the same way).
     * Runs after each canonical load and safe realtime patch; a channel that
     * stays missing after a fetch is parked so a flood of DM rows cannot
     * refetch the DM list per row.
     */
    private fun ensureDmPeerNames() {
        val repository = channelRepository ?: return
        val missing: Set<ChannelId> =
            synchronized(realtimeOwnerLock) {
                if (dmPeerNamesFetchInFlight) return
                val state = _state.value
                val alreadyResolved = state.dmPeerNames
                val unresolved =
                    dmParentThreadChannelIds(state)
                        .filter {
                            alreadyResolved[it.value].isNullOrBlank() && it !in unresolvedDmPeerChannelIds
                        }
                        .toSet()
                if (unresolved.isEmpty()) return
                dmPeerNamesFetchInFlight = true
                unresolved
            }
        scope.launch {
            // true only when the DM list actually came back; a failed fetch
            // must NOT park ids (Mahua review: one network blip would
            // otherwise disable hydration for those rows for the store's
            // lifetime) and must not tail-retry (that would hot-loop against
            // an unreachable server — the next load/patch trigger retries).
            var fetchSucceeded = false
            try {
                val serverId = currentServerId() ?: return@launch
                val resolved: Map<String, String>? =
                    when (val result = repository.getDirectMessages(serverId)) {
                        is DataResult.Content ->
                            result.data.directMessages.associate { row ->
                                row.channelId.value to row.name
                            }
                        else -> null
                    }
                if (resolved != null) {
                    fetchSucceeded = true
                    synchronized(realtimeOwnerLock) {
                        val current = _state.value
                        val merged = current.dmPeerNames + resolved
                        // Park only the ids a successful fetch could not
                        // resolve; ids that arrived while the fetch was in
                        // flight stay eligible for the tail-call ensure below.
                        unresolvedDmPeerChannelIds =
                            unresolvedDmPeerChannelIds +
                                missing.filter { merged[it.value].isNullOrBlank() }
                        if (merged != current.dmPeerNames) {
                            _state.value = current.copy(dmPeerNames = merged)
                        }
                    }
                }
            } finally {
                synchronized(realtimeOwnerLock) {
                    dmPeerNamesFetchInFlight = false
                }
            }
            if (fetchSucceeded) {
                ensureDmPeerNames()
            }
        }
    }

    private fun dmParentThreadChannelIds(state: SharedActivityState): Set<ChannelId> =
        buildSet {
            state.snapshot?.items?.let(::addAll)
            state.filterSnapshots.values.forEach { addAll(it.items) }
        }
            .asSequence()
            .filter {
                it.kind == InboxItemKind.Thread &&
                    it.parentChannelKind == ConversationKind.DirectMessage &&
                    it.parentChannelId != null
            }
            .mapNotNull { it.parentChannelId }
            .toSet()

    /**
     * Null only before the first load has resolved a server (no rows to hold yet).
     * An unknown account keys by server alone rather than disabling the overlay.
     */
    private fun overlayOwner(state: SharedActivityState = _state.value): ActivityOverlayOwner? {
        val serverId = state.ownerServerId?.trim()?.takeIf { it.isNotBlank() } ?: return null
        return ActivityOverlayOwner(serverId, state.ownerUserId?.trim()?.takeIf { it.isNotBlank() })
    }

    private fun rememberResolvedMentionAction(owner: ActivityOverlayOwner, key: String) {
        val keys = resolvedMentionActionKeys[owner].orEmpty()
        resolvedMentionActionKeys = resolvedMentionActionKeys + (owner to (keys + key))
    }

    /**
     * Runs a mutation's write and guarantees its pending overlay entries settle:
     * if [block] throws or is cancelled before it confirmed or forgot them, they
     * are forgotten (server truth shows on the next load) instead of staying
     * pending until the backstop.
     */
    private suspend inline fun withOverlaySettlement(
        overlay: ActivityLocalMutationOverlay,
        owner: ActivityOverlayOwner?,
        generations: Map<String, Long>,
        block: () -> Unit
    ) {
        var settled = false
        try {
            block()
            settled = true
        } finally {
            if (!settled) overlay.forgetAll(owner, generations)
        }
    }

    /**
     * Records a local read for every unread row; returns key -> overlay generation. [readSeq]: the seq a read of
     * another device went to (null: this device's read of the rows as shown). The hold then reaches no further than
     * that read, so an @ applied above it stays lit through later answers; [mentionKeptKeys] are the rows whose @ the
     * read left lit (#raft-architecture:#67).
     */
    private fun rememberUnreadCleared(
        owner: ActivityOverlayOwner?,
        items: List<InboxItem>,
        readSeq: Long? = null,
        readCapSeq: Long? = readSeq,
        mentionKeptKeys: Set<String> = emptySet(),
    ): Map<String, Long> {
        if (owner == null) return emptyMap()
        val ackSeq = readSeq?.takeIf { it >= 0L }?.toString()
        val capSeq = readCapSeq?.takeIf { it >= 0L }?.toString()
        return items
            .filter { it.unreadCount > 0 }
            .mapNotNull { item ->
                readOverlay.remember(
                    owner,
                    item,
                    readThroughSeq = appliedThroughLocked(item),
                    readCapSeq = capSeq,
                    keepsMention = item.key in mentionKeptKeys,
                    // #raft-architecture:#67 (Tenny f9020bd2): a conversation's read is held until past its own
                    // cursor; another device's read is already persisted, so its seq is the ack.
                    readCursor = item.kind != InboxItemKind.Object,
                    ackSeq = ackSeq,
                )?.let { item.key to it }
            }
            .toMap()
    }

    /**
     * #raft-architecture:#67: whether [prediction]'s read reaches [item]'s @. A read of the whole
     * conversation does; a read to a seq does when it is at or past the newest message the row is
     * known to hold (its served read-state latest activity, the position it shows, or a live message
     * applied since). The message carrying the @ is at or before that. A row with no @, or with no
     * known position, is read as before. Conservative: a row kept lit wrongly is settled by the
     * server's next answer, while one cleared wrongly loses an @ the server keeps.
     */
    private fun coversRowMentionLocked(prediction: ReadReceiptPrediction, item: InboxItem): Boolean {
        val readSeq = (prediction.target as? ReadReceiptTarget.ToSeq)?.seq ?: return true
        return coversRowMentionThroughLocked(readSeq, item)
    }

    /**
     * #raft-architecture:#81: whether [prediction]'s read reaches [item]'s unread. A read of the whole conversation
     * does; a read to a seq (a page's visible read while it does not show the newest message: scrolled up, or the
     * reply not on screen yet) does when it is at or past the newest message the row shows (its position, or a live
     * message applied since). Below it the read covers only part of the row's count, which cannot be split here:
     * clearing the row showed it read while the server kept the newer message unread, until the next answer brought
     * it back (`background_reread`). The row stays as it is; the read's own read state settles it (a partial read
     * re-reads the row). A joint row's display seq is not comparable with the read's: read as before.
     */
    private fun coversRowUnreadLocked(prediction: ReadReceiptPrediction, item: InboxItem): Boolean {
        val readSeq = (prediction.target as? ReadReceiptTarget.ToSeq)?.seq ?: return true
        if (item.isJointActivityRow()) return true
        val rowSeq = unreadThroughLocked(item) ?: return true
        return compareActivitySeq(readSeq.toString(), rowSeq) >= 0
    }

    /**
     * #raft-architecture:#81: the newest message [item]'s unread can count: the position its last answer counted up
     * to and each live message applied since that counted. A live line applied since that did not count (a task
     * conversation's system line, such as the assignment receipt; a history-only message) holds none of the count,
     * so a read below it still covers the count (web clearReadForChannel clears it). Without the row's position
     * state (a joint row, `inbox_row_position_v1` off, a state the row no longer shows): the row as shown.
     */
    private fun unreadThroughLocked(item: InboxItem): String? {
        val state = if (item.isActivityPositionRow() && rowPositions.keptStateValid(item)) rowPositions.stateOf(item) else null
        val seqs =
            if (state == null) {
                listOfNotNull(item.latestActivitySeq, appliedThroughLocked(item))
            } else {
                listOfNotNull(state.position) + state.applied.filter { it.counts }.map { it.seq }
            }
        return seqs.filter(::isCanonicalActivitySeq).maxWithOrNull { a, b -> compareActivitySeq(a, b) }
    }

    /** [coversRowMentionLocked] for a read through [readSeq] (this device's or another's). */
    private fun coversRowMentionThroughLocked(readSeq: Long, item: InboxItem): Boolean {
        if (!item.hasMention) return true
        // #raft-architecture:#67: a joint row's display seq is not comparable against a partial read seq
        // (its served display pair can name a different message from storage-latest); keep the @ conservatively
        // on ToSeq reads until ReadReceiptTarget.All or the server answer settles it.
        if (item.isJointActivityRow()) return false
        val rowSeq =
            listOfNotNull(
                item.readStateLatestActivitySeq?.takeIf(::isCanonicalActivitySeq),
                item.latestActivitySeq?.takeIf(::isCanonicalActivitySeq),
                appliedThroughLocked(item),
            ).maxWithOrNull { a, b -> compareActivitySeq(a, b) }
                ?: return true
        return compareActivitySeq(readSeq.toString(), rowSeq) >= 0
    }

    /**
     * The highest live seq the row's position state has applied (null: none): what a read of the row as shown covers
     * beyond its activity marker (a live message that did not move the row's frontier, past a mute with a mention).
     */
    private fun appliedThroughLocked(item: InboxItem): String? {
        if (!item.isActivityPositionRow()) return null
        return rowPositions.stateOf(item).applied
            .map { it.seq }
            .filter(::isCanonicalActivitySeq)
            .maxWithOrNull { a, b -> compareActivitySeq(a, b) }
    }

    private fun ActivityLocalMutationOverlay.confirmAll(
        owner: ActivityOverlayOwner?,
        generations: Map<String, Long>,
        /** A read: the ack's `maxReadSeq` for each row key (null: the answer carried none for it). */
        ackSeqFor: (String) -> String? = { null },
    ) {
        if (owner == null) return
        generations.forEach { (key, generation) -> confirm(owner, key, generation, ackSeqFor(key)) }
    }

    /**
     * This device's read write answered: starts each row's hold with the ack's `maxReadSeq` ([ackSeqFor]) and returns
     * the row keys whose hold kept an answer the ack does not cover ([ActivityLocalMutationOverlay.confirmRead]).
     */
    private fun ActivityLocalMutationOverlay.confirmReadAll(
        owner: ActivityOverlayOwner?,
        generations: Map<String, Long>,
        ackSeqFor: (String) -> String?,
    ): Set<String> {
        if (owner == null) return emptySet()
        return generations
            .filter { (key, generation) -> confirmRead(owner, key, generation, ackSeqFor(key)) == ActivityReadAckOutcome.Reread }
            .keys
    }

    /**
     * #raft-architecture:#67 (web `releaseInFlightRead`): a read hold kept an answer its ack does not cover; nothing
     * else may come to show it (the Unread filter, a missed live message), so the row is read once (`row_unjudged`),
     * and inserted if the list no longer has it (or the list is reconciled when `inbox_row_position_v1` is off).
     */
    private fun rereadRowsPastReadAckLocked(scopeIds: Collection<String>): Job? {
        val distinct = scopeIds.distinct()
        if (distinct.isEmpty()) return null
        if (!rowPositionOnLocked()) {
            diagnosticsLogger("activity_read_hold_reread scopes=${distinct.size} trigger=row_unjudged mode=list")
            return scheduleRealtimeBackgroundReconcileLocked(InboxRefreshTrigger.RowUnjudged)
        }
        distinct.forEach { scopeId ->
            diagnosticsLogger("activity_read_hold_reread scopeId=$scopeId trigger=row_unjudged")
            requestRowInsertLocked(scopeId, InboxRefreshTrigger.RowUnjudged)
        }
        return null
    }

    private fun ActivityLocalMutationOverlay.forgetAll(
        owner: ActivityOverlayOwner?,
        generations: Map<String, Long>
    ) {
        if (owner == null) return
        generations.forEach { (key, generation) -> forget(owner, key, generation) }
    }

    private data class ActivityFollowReconcileResult(
        val items: List<InboxItem>,
        val suppressedUnreadCount: Int = 0,
        val removedRows: Int = 0,
    )

    private fun List<InboxItem>.reconcileLocallyFollowedThreads(
        filter: InboxFilter,
        owner: ActivityOverlayOwner?,
        fresh: Boolean,
    ): ActivityFollowReconcileResult {
        if (owner == null || !threadFollowOverlay.hasEntries(owner)) {
            return ActivityFollowReconcileResult(items = this)
        }
        val reconciled = ArrayList<InboxItem>(size)
        var suppressedUnreadCount = 0
        var removedRows = 0
        for (item in this) {
            when (threadFollowOverlay.evaluate(owner, item, fresh = fresh)) {
                ActivityThreadFollowHoldOutcome.NoOverride,
                ActivityThreadFollowHoldOutcome.AlreadyMatches -> {
                    reconciled += item
                }
                ActivityThreadFollowHoldOutcome.OverrideToUnfollowed -> {
                    suppressedUnreadCount += item.unreadCount.coerceAtLeast(0)
                    if (filter.listsUnfollowedActivityThreads) {
                        reconciled +=
                            item.copy(
                                isFollowing = false,
                                unreadCount = 0,
                                firstUnreadMessageId = null,
                                hasMention = false,
                            )
                    } else {
                        removedRows += 1
                    }
                }
                ActivityThreadFollowHoldOutcome.OverrideToFollowed -> {
                    reconciled += item.copy(isFollowing = true)
                }
            }
        }
        return ActivityFollowReconcileResult(
            items = reconciled,
            suppressedUnreadCount = suppressedUnreadCount,
            removedRows = removedRows,
        )
    }

    private fun forgetUnreadCleared(key: String) {
        overlayOwner()?.let { owner -> readOverlay.forget(owner, key) }
    }

    private fun List<InboxItem>.reconcileLocallyClearedUnreadItems(
        filter: InboxFilter,
        owner: ActivityOverlayOwner?
    ): ActivityUnreadReconcileResult {
        // #proj-mobile:#740: a Joint row's answer from before one that showed it read does not bring its unread back.
        forEach(jointRemoteReads::noteServed)
        val olderJointKeys = mapNotNullTo(mutableSetOf()) { item -> item.key.takeIf { jointRemoteReads.olderThanSettled(item) } }
        if (owner == null || (olderJointKeys.isEmpty() && !readOverlay.hasEntries(owner))) {
            return ActivityUnreadReconcileResult(items = this)
        }
        val reconciled = mutableListOf<InboxItem>()
        var suppressedUnreadCount = 0
        var removedUnreadRows = 0
        val suppressedUnreadObjects = mutableListOf<InboxItem>()
        for (item in this) {
            if (item.key in olderJointKeys) {
                diagnosticsLogger(
                    "activity_joint_remote_read entity=${item.key} outcome=older_answer_kept_read served_unread=${item.unreadCount} " +
                        "served_msg=${item.activityOverlayMarker().anchor?.value ?: "-"} served_seq=${item.latestActivitySeq ?: "-"} " +
                        "served_read_version=${item.readStateVersion ?: "-"}"
                )
                suppressedUnreadCount += item.unreadCount
                if (filter.keepsReadActivityRows()) {
                    reconciled += item.copy(unreadCount = 0, firstUnreadMessageId = null, firstMentionMessageId = null, hasMention = false)
                } else {
                    removedUnreadRows += 1
                }
                continue
            }
            // An already-read row keeps its entry: a later stale copy may still
            // carry the pre-read unread state for the same activity marker.
            if (item.unreadCount <= 0) {
                // #raft-architecture:#67: a joint row served read at the message read here has the read: its hold
                // ends (jointReadHoldEnds; web applyJointOpenReadHolds). Other rows keep theirs, as below.
                if (!item.hasMention && item.isJointActivityRow()) readOverlay.holds(owner, item)
                reconciled += item
                continue
            }
            if (!readOverlay.holds(owner, item)) {
                reconciled += item
                continue
            }
            if (item.kind == InboxItemKind.Object) {
                suppressedUnreadObjects += item
            } else {
                suppressedUnreadCount += item.unreadCount
            }
            // #raft-architecture:#67: a read that did not reach the row's @ (another device's, below it) leaves it lit.
            val keepsMention = item.hasMention && readOverlay.keepsMention(owner, item.key)
            val clearedItem = item.copy(unreadCount = 0, firstUnreadMessageId = null, hasMention = keepsMention)
            if (filter.keepsReadActivityRows() || keepsMention) {
                reconciled += clearedItem
            } else {
                if (item.kind != InboxItemKind.Object) removedUnreadRows += 1
            }
        }
        return ActivityUnreadReconcileResult(
            items = reconciled,
            suppressedUnreadCount = suppressedUnreadCount,
            removedUnreadRows = removedUnreadRows,
            suppressedUnreadObjects = suppressedUnreadObjects
        )
    }

    private fun releaseDoneFrontierHoldForLiveEvent(event: RealtimeEvent, current: SharedActivityState) {
        val owner = overlayOwner(current) ?: return
        val viewerId = current.ownerUserId?.trim()?.takeIf { it.isNotBlank() }
        val fullRule = peopleActivityRowsOn(current.ownerServerId)
        when (event) {
            is MessageNew -> {
                val streamChannelId = (event.message.channelId ?: event.message.threadChannelId)?.value ?: return
                val rowKind =
                    when {
                        event.message.conversationContext?.channelKind == ConversationKind.Task -> ActivityUnreadRowKind.Task
                        event.message.conversationContext?.channelKind == ConversationKind.Thread ||
                            event.message.conversationContext?.parentChannelId != null ||
                            event.message.parentMessageId != null -> ActivityUnreadRowKind.Thread
                        event.message.conversationContext?.channelKind == ConversationKind.DirectMessage -> ActivityUnreadRowKind.Dm
                        else -> ActivityUnreadRowKind.Channel
                    }
                if (!quietLineLeavesRow(event.message, event.systemProvenance, viewerId, rowKind, fullRule = fullRule)) {
                    doneFrontierHold.releaseForChannel(owner, streamChannelId)
                }
            }
            is ThreadUpdated -> {
                val reply = event.latestReply?.toActivityLiveMessage(event)
                val rowKind =
                    if (event.latestReplyChannelType == "task") ActivityUnreadRowKind.Task else ActivityUnreadRowKind.Thread
                if (reply == null || !quietLineLeavesRow(reply, provenance = null, viewerId = viewerId, rowKind = rowKind, fullRule = fullRule)) {
                    doneFrontierHold.releaseForChannel(owner, event.threadChannelId.value)
                }
            }
            else -> Unit
        }
    }

    private fun ActivityUnreadReconcileResult.reconcileLocallyDoneItems(
        owner: ActivityOverlayOwner?
    ): ActivityReconcileResult {
        val resolvedMentionActions = owner?.let { resolvedMentionActionKeys[it] }.orEmpty()
        val hasDoneOverlay = owner != null && doneOverlay.hasEntries(owner)
        val hasFrontierHold = owner != null && doneFrontierHold.hasEntries(owner)
        if (owner == null || (resolvedMentionActions.isEmpty() && !hasDoneOverlay && !hasFrontierHold)) {
            return ActivityReconcileResult(
                items = items,
                suppressedUnreadCount = suppressedUnreadCount,
                removedUnreadRows = removedUnreadRows,
                suppressedUnreadObjects = suppressedUnreadObjects
            )
        }
        val reconciled = mutableListOf<InboxItem>()
        var suppressedDoneUnreadCount = 0
        var removedDoneRows = 0
        val suppressedDoneObjects = mutableListOf<InboxItem>()
        for (item in items) {
            if (item.key in resolvedMentionActions) {
                suppressedDoneUnreadCount += item.unreadCount
                removedDoneRows += 1
                continue
            }
            if (!doneOverlay.contains(owner, item.key)) {
                val frontierHeld = doneFrontierHold.keepsOut(owner, item)
                if (frontierHeld != null) {
                    if (frontierHeld) {
                        suppressedDoneUnreadCount += item.unreadCount
                        removedDoneRows += 1
                    } else {
                        reconciled += item
                    }
                    continue
                }
            }
            when (val outcome = doneOverlay.evaluateDoneHold(owner, item)) {
                ActivityDoneHoldOutcome.Held -> {
                    if (item.kind == InboxItemKind.Object) {
                        suppressedDoneObjects += item
                    } else {
                        suppressedDoneUnreadCount += item.unreadCount
                        removedDoneRows += 1
                    }
                }
                is ActivityDoneHoldOutcome.FrontierCaughtUp -> {
                    suppressedDoneUnreadCount += item.unreadCount
                    removedDoneRows += 1
                    scheduleFrontierCatchUpDone(owner, item, outcome.meta)
                }
                is ActivityDoneHoldOutcome.LiftedMarkerNewer -> {
                    doneReappearTrace.forget(item.key)
                    outcome.meta?.let { meta ->
                        activityDoneTraceSink(
                            owner.serverId,
                            ActivityDoneTraceEvent.ItemReappeared(
                                cause = ActivityReappearCause.SuppressionMarkerNewer,
                                rowKind = meta.rowKind,
                                wasUnreadAtClick = meta.wasUnreadAtClick,
                                msSinceClick = nowMillis() - meta.clickedAtMillis,
                                seqChanged =
                                    if (outcome.newerActivity) ActivitySeqChange.Both else ActivitySeqChange.Frontier,
                            ),
                        )
                    }
                    reconciled += item
                }
                ActivityDoneHoldOutcome.NotHeld,
                ActivityDoneHoldOutcome.Expired -> {
                    reconciled += item
                }
            }
        }
        return ActivityReconcileResult(
            items = reconciled,
            suppressedUnreadCount = suppressedUnreadCount,
            removedUnreadRows = removedUnreadRows,
            suppressedDoneUnreadCount = suppressedDoneUnreadCount,
            removedDoneRows = removedDoneRows,
            suppressedUnreadObjects = suppressedUnreadObjects,
            suppressedDoneObjects = suppressedDoneObjects
        )
    }
}

private fun ActivityDoneUpdated.activityDoneRowKeys(): Set<String> =
    when (rowKind) {
        ActivityDoneRowKind.Object -> objectKind?.takeIf { it.isNotBlank() }?.let { setOf(activityObjectRowKey(it, rowId)) }.orEmpty()
        ActivityDoneRowKind.Thread,
        ActivityDoneRowKind.Task -> setOf("thread:$rowId")
        ActivityDoneRowKind.Channel,
        ActivityDoneRowKind.Dm -> setOf("channel:$rowId", "dm:$rowId")
    }

private data class ActivityUnreadReconcileResult(
    val items: List<InboxItem>,
    val suppressedUnreadCount: Int = 0,
    val removedUnreadRows: Int = 0,
    val suppressedUnreadObjects: List<InboxItem> = emptyList()
)

private data class ActivityReconcileResult(
    val items: List<InboxItem>,
    val suppressedUnreadCount: Int = 0,
    val removedUnreadRows: Int = 0,
    val suppressedDoneUnreadCount: Int = 0,
    val removedDoneRows: Int = 0,
    val suppressedUnreadObjects: List<InboxItem> = emptyList(),
    val suppressedDoneObjects: List<InboxItem> = emptyList()
)

/** The counts once [item], unread, is read: it leaves every unread count (all filters list it under `objectCount` when unread-only). */
@RaftCoreInternalApi fun ActivityObjectCounts.withoutUnreadRow(item: InboxItem, filter: InboxFilter): ActivityObjectCounts =
    if (item.unreadCount <= 0) {
        this
    } else {
        copy(
            objectUnreadCount = (objectUnreadCount - 1).coerceAtLeast(0),
            objectMentionUnreadCount = (objectMentionUnreadCount - if (item.hasMention) 1 else 0).coerceAtLeast(0),
            objectCount = if (filter == InboxFilter.Unread) (objectCount - 1).coerceAtLeast(0) else objectCount,
        )
    }

/** The counts once object row [item] is marked Done: removes it from total, unread, and mention counts. */
@RaftCoreInternalApi fun ActivityObjectCounts.withoutDoneObjectRow(item: InboxItem): ActivityObjectCounts {
    val unread = item.unreadCount > 0
    return copy(
        objectUnreadCount = (objectUnreadCount - if (unread) 1 else 0).coerceAtLeast(0),
        objectMentionUnreadCount = (objectMentionUnreadCount - if (unread && item.hasMention) 1 else 0).coerceAtLeast(0),
        objectCount = (objectCount - 1).coerceAtLeast(0),
    )
}

@RaftCoreInternalApi fun List<InboxItem>.dedupeActivityItems(): List<InboxItem> =
    if (size <= 1) {
        this
    } else {
        distinctBy { it.key }
    }

data class SharedActivityState(
    val selectedFilter: InboxFilter = InboxFilter.All,
    val snapshot: InboxSnapshot? = null,
    val filterSnapshots: Map<InboxFilter, InboxSnapshot> = emptyMap(),
    val senderProfiles: Map<String, SharedActivitySenderProfile> = emptyMap(),
    /** task #399: DM channel id → peer display name, hydrated from the Home DM
     * list for `parentChannelKind == DirectMessage` thread rows. */
    val dmPeerNames: Map<String, String> = emptyMap(),
    val ownerServerId: String? = null,
    val ownerUserId: String? = null,
    val loaded: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val pullRefreshing: Boolean = false,
    /**
     * A background load (realtime reconcile, sync-triggered or periodic refresh) is reading the
     * list behind rows already shown. It never sets [refreshing], so the page keeps its rows and
     * error state, and shows no refresh chrome at all (ticket 67609860).
     */
    val backgroundRefreshing: Boolean = false,
    /**
     * A reconnect or foreground freshness catch-up (`refreshForFreshness`) is in flight over
     * already shown rows (#proj-mobile:#653). Surfaces `"Updating…"` in the header only if it runs
     * past `RaftHeaderStatusTitleDefaults.ShowDelayMillis` (500 ms).
     */
    val catchUpRefreshing: Boolean = false,
    /**
     * A user-initiated silent pull-to-refresh (`mobile_realtime_pull_refresh_off_v0`) is in flight
     * over shown rows (#proj-mobile:#653). Surfaces `"Updating…"` in the header only if it runs
     * past `RaftHeaderStatusTitleDefaults.ShowDelayMillis` (500 ms).
     */
    val silentPullRefreshing: Boolean = false,
    /**
     * A user-visible return-to-Activity refresh ([SharedActivityIntent.Refresh] with
     * [InboxFetchReason.Visibility]) is in flight over already shown rows (dm:@artin:#233).
     * Surfaces `"Updating…"` in the header only if it runs past
     * `RaftHeaderStatusTitleDefaults.ShowDelayMillis` (500 ms), so fast refreshes stay quiet while
     * slower returns never feel frozen.
     */
    val visibilityRefreshing: Boolean = false,
    /**
     * The current [refreshing] load may show the header indicator ([headerRefreshing]): it is the
     * open, a server / filter switch, or a visible-route Refresh (resume, re-entry) over rows last
     * read [ActivityHeaderRefreshStaleAfterMillis] ago. Each foreground load sets it afresh.
     */
    val headerRefreshAllowed: Boolean = false,
    val loadingMore: Boolean = false,
    val errorCode: String? = null,
    val loadMoreErrorCode: String? = null,
    /**
     * The rows the user read during this visit to a filter that drops read rows (Unread): opened,
     * marked read, or listed at "Mark all read". They stay listed, shown read, until the user moves
     * on (switches filter, leaves Activity, pulls to refresh, switches server). Background loads,
     * reconciles and realtime keep them; Done removes a row at once. Gmail / Apple Mail unread view
     * (stdrc 10-23).
     */
    val retainedReadRowKeys: Set<String> = emptySet(),
    /**
     * Task #164: the rows and counts shown may be old because the read warehouse is behind: the
     * last canonical read was the server's remembered body (`X-Raft-Stale`) or a `503
     * rw_overloaded` while rows were shown. The list keeps its last good rows; no notice is
     * shown (artin); a fresh read clears the flag.
     */
    val stale: Boolean = false,
    /**
     * botiverse/slock #12066: the last canonical read failed with `503 rw_unconfigured` (a
     * self-hosted server without RisingWave). Waiting will not help, so the page says Activity is
     * temporarily unavailable (web `thread.unavailableNotice`) instead of "may be out of date".
     */
    val unavailable: Boolean = false,
    /**
     * A conversation row currently hidden behind Activity's 8 s Undo toast (Mark as Done or
     * Unfollow) before the mutation is dispatched. Counts (header, filter bar, process unread
     * summary) project it out at once and restore it if Undo cancels the action.
     */
    val pendingDeferredHide: SharedActivityPendingDeferredHide? = null,
    /**
     * `activity_reply_line_v0` (`#wg-mobile-sync:#556`, slock `#19378`/`#19397`): session-scoped
     * live replies under channel/DM rows' latest messages and seen timestamps, keyed by
     * `parentMessageId` (plus deleted-for-me reply ids). Reset on server switch and sign-out.
     */
    val latestRepliesState: ActivityLatestRepliesState = ActivityLatestRepliesState(),
) {
    val items: List<InboxItem>
        get() = snapshot?.items.orEmpty()
    val totalCount: Int
        get() = snapshot?.totalCount ?: 0
    val totalUnreadCount: Int
        get() = snapshot?.totalUnreadCount ?: 0
    val hasMore: Boolean
        get() = snapshot?.hasMore == true
    val nextOffset: Int?
        get() = snapshot?.nextOffset

    /**
     * Header counts `(totalCount, totalUnreadCount)` for [selectedFilter]:
     * conversation totals with [pendingDeferredHide] projected out plus object rows for this filter.
     */
    fun activityHeaderCounts(): Pair<Int, Int> {
        val current = snapshot
        val (pendingCountDelta, pendingUnreadDelta) =
            current?.activityPendingDeferredDeltas(
                pendingDeferredHide = pendingDeferredHide,
                selectedFilter = selectedFilter,
                retainedReadRowKeys = retainedReadRowKeys
            ) ?: (0 to 0)
        val total = (totalCount - pendingCountDelta).coerceAtLeast(0) + (current?.objectCounts?.objectCount ?: 0)
        val unread =
            (totalUnreadCount - pendingUnreadDelta).coerceAtLeast(0) +
                (current?.objectCounts?.unreadFor(selectedFilter) ?: 0)
        return total to unread
    }

    /**
     * The header's unread count, or null while no list has been read from the server or restored
     * from the saved copy: "0 unread" is not known to be true then (web `countsKnown`,
     * botiverse/slock #19798).
     */
    fun activityHeaderUnreadCountOrNull(): Int? =
        if (snapshot == null) null else activityHeaderCounts().second

    /**
     * Conversation-only unread count for [selectedFilter] with [pendingDeferredHide] projected out.
     * Used by "Mark all read" (which clears conversations only, not workspace Artifact object rows).
     */
    fun activityConversationUnreadCount(): Int {
        val current = snapshot
        val (_, pendingUnreadDelta) =
            current?.activityPendingDeferredDeltas(
                pendingDeferredHide = pendingDeferredHide,
                selectedFilter = selectedFilter,
                retainedReadRowKeys = retainedReadRowKeys
            ) ?: (0 to 0)
        return (totalUnreadCount - pendingUnreadDelta).coerceAtLeast(0)
    }

    /** Whether [pendingDeferredHide] currently matches a countable conversation row in [snapshot]. */
    @RaftCoreInternalApi fun hasActivePendingDeferredHide(): Boolean {
        val hide = pendingDeferredHide ?: return false
        return snapshot?.items?.any { item ->
            item.key == hide.itemKey &&
                item.kind != InboxItemKind.Object &&
                !item.hasUnopenableInternalJointParentSource()
        } == true
    }

    /**
     * The Activity header shows its top-right refresh indicator (ticket 67609860, artin 10-28):
     * only for a foreground refresh over shown rows that [headerRefreshAllowed] (open, server /
     * filter switch, resume or re-entry after a while). Background loads (realtime, sync,
     * periodic: [backgroundRefreshing]) show nothing, and a user pull owns the refresh chrome
     * alone (the pull indicator, artin task #22), so this is false while [pullRefreshing].
     */
    val headerRefreshing: Boolean
        get() = refreshing && headerRefreshAllowed && !pullRefreshing
}

/**
 * Web `isUnreadInboxFilter` (slock 1bb70cbeb, inboxStore.ts:124): only Unread
 * drops a row once it is read. The server keeps read rows in Mentions (an
 * independent `message_mentions` EXISTS, channelService.ts:13136-13168), so a
 * read / mark-all-read clears the row's attention there instead of removing it.
 */
@RaftCoreInternalApi fun InboxFilter.keepsReadActivityRows(): Boolean =
    this != InboxFilter.Unread

/** A read row stays listed (shown read) when the filter keeps read rows or it was read this visit. */
private fun SharedActivityState.keepsReadRow(key: String): Boolean =
    selectedFilter.keepsReadActivityRows() || key in retainedReadRowKeys

/**
 * Forgets the rows retained for this visit; the read ones leave the list, as they no longer match
 * the filter (they were read in a filter that drops read rows). A retained row that turned unread
 * again stays. The counts already left them when they were read, so they stay.
 */
@RaftCoreInternalApi fun SharedActivityState.withRetainedReadRowsReleased(): SharedActivityState {
    if (retainedReadRowKeys.isEmpty()) return this
    val current = snapshot
    val leaving =
        if (current == null || selectedFilter.keepsReadActivityRows()) {
            emptyList()
        } else {
            current.items.filter { item -> item.key in retainedReadRowKeys && item.unreadCount <= 0 }
        }
    return copy(
        retainedReadRowKeys = emptySet(),
        snapshot = if (leaving.isEmpty()) current else current?.copy(items = current.items - leaving.toSet())
    )
}

private fun InboxItem.touchesChannel(channelIds: Set<String>): Boolean =
    channelId.value in channelIds ||
        threadChannelId?.value in channelIds ||
        parentChannelId?.value in channelIds

/**
 * Drops the retained rows [matching] from the list and from the retained set; the other retained rows
 * stay. A read row already left the counts; a retained row that turned unread leaves them now. Returns this when nothing is retained and matches.
 */
@RaftCoreInternalApi fun SharedActivityState.withRetainedRowsDropped(matching: (InboxItem) -> Boolean): SharedActivityState {
    val current = snapshot
    val leaving = current?.items.orEmpty().filter { item -> item.key in retainedReadRowKeys && matching(item) }
    val leavingKeys = leaving.mapTo(mutableSetOf(), InboxItem::key)
    if (leavingKeys.isEmpty()) return this
    return copy(
        retainedReadRowKeys = retainedReadRowKeys - leavingKeys,
        snapshot =
            current?.copy(
                items = current.items.filterNot { it.key in leavingKeys },
                totalCount = (current.totalCount - leaving.count { it.unreadCount > 0 }).coerceAtLeast(0),
                totalUnreadCount = (current.totalUnreadCount - leaving.sumOf { it.unreadCount }).coerceAtLeast(0)
            )
    )
}

/**
 * A canonical page in a filter that drops read rows no longer lists the retained rows once they
 * are read; each is put back, read, where it stood (before the first row that followed it and is
 * still on the page). Background loads and reconciles never drop a row read this visit.
 *
 * Only rows read here are put back: a retained row that is unread locally (the user marked it unread
 * again, #793) and that the page no longer lists was read elsewhere or is gone, so it drops; putting
 * back its stale unread copy would show an unread row the server no longer has. Except [revivedKey]
 * (#triage:#244): the row a live message brought back unread, which an answer from before the server
 * had the message leaves out. It stays, shown read with its new preview, while the catch-up re-reads
 * (web keepRevivedRowShown).
 */
private fun List<InboxItem>.withRetainedReadRows(current: SharedActivityState, revivedKey: String? = null): List<InboxItem> {
    val keys = current.retainedReadRowKeys
    if (keys.isEmpty()) return this
    val pageKeys = mapTo(mutableSetOf(), InboxItem::key)
    fun putsBack(item: InboxItem) = item.key in keys && (item.unreadCount <= 0 || item.key == revivedKey)
    if (current.items.none { item -> item.key !in pageKeys && putsBack(item) }) return this
    // Anchor each missing retained row to the next row after it that the page still lists (null:
    // the end), walking the previous list backwards so rows sharing an anchor keep their order.
    val anchored = linkedMapOf<String?, MutableList<InboxItem>>()
    var anchor: String? = null
    for (item in current.items.asReversed()) {
        if (item.key in pageKeys) {
            anchor = item.key
        } else if (putsBack(item)) {
            anchored.getOrPut(anchor) { mutableListOf() }
                .add(0, item.copy(unreadCount = 0, firstUnreadMessageId = null, hasMention = false))
        }
    }
    return buildList(size + anchored.values.sumOf { it.size }) {
        for (item in this@withRetainedReadRows) {
            anchored[item.key]?.let(::addAll)
            add(item)
        }
        anchored[null]?.let(::addAll)
    }
}

sealed interface SharedActivityIntent {
    /** The shell switched server: show [serverId]'s cached feed and revalidate it. */
    data class ServerSelected(val serverId: String) : SharedActivityIntent
    data object LoadInitial : SharedActivityIntent
    data object Refresh : SharedActivityIntent
    data object PullRefresh : SharedActivityIntent
    /** Silent pull-to-refresh release (#proj-mobile:#512): 10 s debounced background catch-up. */
    data object SilentPull : SharedActivityIntent
    data object LoadMore : SharedActivityIntent
    data object MarkAllRead : SharedActivityIntent
    data class SetFilter(val filter: InboxFilter) : SharedActivityIntent
    /**
     * Mark [item] Done. When flushed after a filter or server change within the same account,
     * [listOwnerUserId] / [listOwnerServerId] identify the list that held [item] so the write lands
     * on the right server without mutating or failing the newly active server's state.
     */
    data class MarkDone(
        val item: InboxItem,
        val listOwnerUserId: String? = null,
        val listOwnerServerId: String? = null,
        val commitTrigger: ActivityDoneCommitTrigger = ActivityDoneCommitTrigger.NoToast,
        val waitMs: Long = 0L,
        val wasUnreadAtClick: Boolean? = null,
        val frontierCaughtUp: Boolean = false,
        val asPressed: Boolean = false,
    ) : SharedActivityIntent
    /**
     * Reports a UI-side Activity Done trace event (`undo`, `calloff_newer_activity`,
     * `calloff_frontier_moved`) through the store's `activityDoneTraceSink`.
     */
    data class ReportDoneTrace(
        val event: ActivityDoneTraceEvent,
        val serverId: String? = null,
    ) : SharedActivityIntent
    /**
     * Unfollow [item]'s thread. A row the store no longer lists (a deferred Unfollow sent after the
     * filter changed) is still unfollowed when [listOwnerUserId] / [listOwnerServerId] name the
     * account and server the store holds now; without them, a row not held writes nothing.
     */
    data class UnfollowThread(
        val item: InboxItem,
        val listOwnerUserId: String? = null,
        val listOwnerServerId: String? = null,
        val onSettled: ((keepCommitted: Boolean) -> Unit)? = null,
    ) : SharedActivityIntent
    data class FollowThread(val item: InboxItem) : SharedActivityIntent
    /** Updates local follow state to true without sending a Follow request (server auto-follow on pin). */
    data class NoteThreadFollowedLocally(val threadChannelId: String) : SharedActivityIntent
    data class MarkRead(val item: InboxItem, val fromOpen: Boolean = false) : SharedActivityIntent
    data class MarkUnread(val item: InboxItem) : SharedActivityIntent
    data class ApplyReadReceiptPrediction(val prediction: ReadReceiptPrediction) : SharedActivityIntent
    data class ApplyReadReceiptFailure(val request: ReadReceiptRequest) : SharedActivityIntent
    /**
     * A coordinator read write completed; a success starts the local read hold. [maxReadSeq] is the
     * ack's `maxReadSeq` (else `seq`), null when the answer had none: it settles held `local_read`
     * lowerings of the channel (slock #15197).
     */
    data class ApplyReadReceiptResult(
        val request: ReadReceiptRequest,
        val succeeded: Boolean,
        val maxReadSeq: Long? = null,
        val readSeq: Long? = null,
        /** The ack's `readStateVersion`: an older read state that reaches the row after it is not a Mark as Unread. */
        val readStateVersion: Long? = null,
    ) : SharedActivityIntent
    data class PrewarmVisibleReplyThreads(
        val markers: Set<ActivityReplyThreadPrewarmMarker>
    ) : SharedActivityIntent
    data class PrewarmActivityTail(
        val orderedMarkers: List<ActivityReplyThreadPrewarmMarker>
    ) : SharedActivityIntent
    /** #proj-mobile:#743: a row is pressed (finger down), before its open. */
    data class PrewarmPressedRow(val marker: ActivityReplyThreadPrewarmMarker) : SharedActivityIntent
    data object DetachPrewarmViewport : SharedActivityIntent
    /**
     * The Activity surface stopped being visible (another tab, a pushed page, the app went to the
     * background). A load already in flight then is never joined by the next entry's Refresh: it
     * may have hung across the background, and the monotonic clock does not advance while the
     * device sleeps, so its age alone cannot tell.
     */
    data object SurfaceHidden : SharedActivityIntent

    /**
     * The Activity surface is out of sight while the visit goes on: a page opened over it (on a phone,
     * the conversation a row opened, or any page pushed over the Activity tab). Hidden as
     * [SurfaceHidden] for its loads, but the rows read this visit stay retained: Back to the list
     * shows them where they were, read (web `activityVisit`; mobile #499). Only [SurfaceHidden]
     * (another tab, the route left), a filter change, a pull to refresh or another server let them go.
     */
    data object SurfaceCovered : SharedActivityIntent

    /**
     * The Activity panel is active (shown) or not: sent on its mount and on every Entered / Left edge.
     * Read with `inbox_row_position_v1` on (which list reads, at which window, run while hidden); off,
     * nothing changes.
     */
    data class SurfaceActive(val active: Boolean) : SharedActivityIntent

    /**
     * The user opened [item] (a row pick, or the wide layout reopening it beside the list). In a
     * filter that drops read rows, an unread [item] joins the rows retained for this visit, so
     * reading it keeps it in place; rows retained earlier stay.
     */
    data class RowOpened(val item: InboxItem, val automatic: Boolean = false) : SharedActivityIntent
    /**
     * The user lost access to [channelIds] (left or deleted through the app; an archived channel is still readable).
     * Retained rows of those channels, their threads, or threads under them leave at once.
     */
    data class ChannelAccessLost(val channelIds: Set<String>) : SharedActivityIntent
    /** Canonical channel entities overlaid onto Activity rows from [SharedChannelEntityStore]. */
    data class ChannelEntitiesOverlaid(val serverId: ServerId) : SharedActivityIntent
    /** Workspace Artifacts: undo an object row's Done (`POST /api/objects/activity/undone`). */
    data class UndoObjectDone(val item: InboxItem) : SharedActivityIntent
    /** Workspace Artifacts: stop following the row's object (sent after its Undo toast ends). */
    data class UnfollowObject(val item: InboxItem) : SharedActivityIntent

    /**
     * Web #11687: the person unfollowed [item]'s thread here (its request waits for the undo toast:
     * [HomeThreadUnfollowPhase.Unfollowed]) or took it back with Undo
     * ([HomeThreadUnfollowPhase.Restored]); Home's unread for the thread follows at once.
     */
    data class ProjectThreadUnfollow(val item: InboxItem, val phase: HomeThreadUnfollowPhase) : SharedActivityIntent
    /**
     * A row hidden in Activity behind the 8 s Undo toast before MarkDone / UnfollowThread commits
     * (null once committed, undone, or cleared). Projects header & badge counts immediately.
     */
    data class ProjectPendingDeferredHide(val pending: SharedActivityPendingDeferredHide?) : SharedActivityIntent
    data class ApplyRealtimeEvent(
        val event: RealtimeEvent,
        val allowLocalPatch: Boolean = true,
        /**
         * The conversation open on screen (the shell's seen selection): with
         * `mobile_inbox_inplace_v0` a live message there patches its row without one more unread.
         */
        val activeConversationId: String? = null,
        /**
         * The message is past its conversation's Activity mute (the shell knows the mute; then
         * [allowLocalPatch] is false). Read only with `inbox_row_position_v1` on: the per-row rule
         * judges it in place (it does not count; a mention of the reader still lights the @).
         */
        val activityMuted: Boolean = false
    ) : SharedActivityIntent
    data class ApplyRealtimeSummaryEvent(
        val event: RealtimeEvent,
        val activeConversationId: String?,
        /** See [ApplyRealtimeEvent.activityMuted]; read only with `inbox_row_position_v1` on. */
        val activityMuted: Boolean = false,
        /**
         * The shell's primary surface is visible. Off it, the event is applied only by a list that
         * owns the badge (`inbox_row_position_v1`, [SharedActivityStore.ownsBadgeFor]); otherwise it
         * is dropped, as when the shell did not send it.
         */
        val primarySurfaceVisible: Boolean = true
    ) : SharedActivityIntent

    /**
     * Another device marked conversation [channelId] Done, through [doneFrontierSeq] (incremental
     * sync): [SharedActivityStore.applyRemoteDone]; a list that can't tell reads again.
     */
    data class ApplyRemoteDone(val channelId: String, val doneFrontierSeq: String?) : SharedActivityIntent

    /**
     * `task_waiting_on_you_v0` (botiverse/slock #16759 / #17085): an accepted `task:updated` for
     * [serverId] with its prior canonical fact [previous]. Re-reads a listed task row when a new
     * waiting-on-you hold lands on the signed-in user.
     */
    data class ReconcileTaskWaiting(
        val serverId: String,
        val task: TaskSummary,
        val previous: TaskSummary? = null,
    ) : SharedActivityIntent

    /** Sync Core local message write projection (`dm:@artin:#188`): optimistic send, confirmed send, revert, edit, retract, hide-for-me. */
    data class ApplyLocalMessageWrite(val write: SyncCoreLocalMessageWrite) : SharedActivityIntent
}

/** What [SharedActivityStore.applyRemoteDone] did with another device's Done. */
enum class ActivityRemoteDoneOutcome {
    /** The Done covered the conversation's rows: they left the list. */
    Removed,

    /** A row shows activity newer than the Done covered: it stays as shown. */
    KeptNewerActivity,

    /** This list can't judge it (no row, no frontier, a thread row, no `latestActivitySeq`): read again. */
    CannotTell,
}

private fun SharedActivityIntent.activitySummarySource(): String =
    when (this) {
        is SharedActivityIntent.ServerSelected -> "server_selected"
        SharedActivityIntent.LoadInitial -> "load_initial"
        SharedActivityIntent.Refresh -> "refresh"
        SharedActivityIntent.PullRefresh -> "pull_refresh"
        SharedActivityIntent.SilentPull -> "silent_pull"
        SharedActivityIntent.LoadMore -> "load_more"
        SharedActivityIntent.MarkAllRead -> "mark_all_read"
        is SharedActivityIntent.SetFilter -> "set_filter:${filter.wireValue}"
        is SharedActivityIntent.MarkDone -> "mark_done"
        is SharedActivityIntent.ReportDoneTrace -> "report_done_trace"
        is SharedActivityIntent.UnfollowThread -> "unfollow_thread"
        is SharedActivityIntent.FollowThread -> "follow_thread"
        is SharedActivityIntent.NoteThreadFollowedLocally -> "note_thread_followed_locally"
        is SharedActivityIntent.MarkRead -> "mark_read"
        is SharedActivityIntent.MarkUnread -> "mark_unread"
        is SharedActivityIntent.ApplyReadReceiptPrediction -> "read_prediction"
        is SharedActivityIntent.ApplyReadReceiptFailure -> "read_failure"
        is SharedActivityIntent.ApplyReadReceiptResult -> "read_result"
        is SharedActivityIntent.PrewarmVisibleReplyThreads -> "prewarm_visible"
        is SharedActivityIntent.PrewarmActivityTail -> "prewarm_tail"
        is SharedActivityIntent.PrewarmPressedRow -> "prewarm_pressed"
        SharedActivityIntent.DetachPrewarmViewport -> "prewarm_detach"
        SharedActivityIntent.SurfaceHidden -> "surface_hidden"
        SharedActivityIntent.SurfaceCovered -> "surface_covered"
        is SharedActivityIntent.SurfaceActive -> "surface_active"
        is SharedActivityIntent.RowOpened -> "row_opened"
        is SharedActivityIntent.ChannelAccessLost -> "channel_access_lost"
        is SharedActivityIntent.ChannelEntitiesOverlaid -> "channel_entities_overlaid"
        is SharedActivityIntent.UndoObjectDone -> "undo_object_done"
        is SharedActivityIntent.UnfollowObject -> "unfollow_object"
        is SharedActivityIntent.ProjectThreadUnfollow -> "project_thread_unfollow"
        is SharedActivityIntent.ProjectPendingDeferredHide -> "project_pending_deferred_hide"
        is SharedActivityIntent.ApplyRealtimeEvent -> "realtime"
        is SharedActivityIntent.ApplyRealtimeSummaryEvent -> "realtime_summary"
        is SharedActivityIntent.ApplyRemoteDone -> "remote_done"
        is SharedActivityIntent.ReconcileTaskWaiting -> "reconcile_task_waiting"
        is SharedActivityIntent.ApplyLocalMessageWrite -> "local_message_write"
    }

private fun SharedActivityIntent.defaultUnreadFlipSource(): ActivityUnreadFlipSource =
    when (this) {
        is SharedActivityIntent.MarkRead ->
            if (fromOpen) ActivityUnreadFlipSource.OpenRead else ActivityUnreadFlipSource.UserAction
        SharedActivityIntent.MarkAllRead,
        is SharedActivityIntent.MarkUnread,
        is SharedActivityIntent.MarkDone,
        is SharedActivityIntent.UnfollowThread,
        is SharedActivityIntent.FollowThread,
        is SharedActivityIntent.NoteThreadFollowedLocally,
        is SharedActivityIntent.UndoObjectDone,
        is SharedActivityIntent.UnfollowObject,
        is SharedActivityIntent.ProjectThreadUnfollow,
        is SharedActivityIntent.ProjectPendingDeferredHide -> ActivityUnreadFlipSource.UserAction
        is SharedActivityIntent.ApplyReadReceiptPrediction,
        is SharedActivityIntent.ApplyLocalMessageWrite -> ActivityUnreadFlipSource.LocalRead
        is SharedActivityIntent.ApplyRealtimeEvent ->
            when (event) {
                is MessageNew,
                is MessageUpdated,
                is build.raft.app.model.MessageHidden,
                is ThreadUpdated -> ActivityUnreadFlipSource.InPlacePatch
                else -> ActivityUnreadFlipSource.RealtimeEvent
            }
        is SharedActivityIntent.ApplyRealtimeSummaryEvent,
        is SharedActivityIntent.ApplyRemoteDone,
        is SharedActivityIntent.ReconcileTaskWaiting,
        is SharedActivityIntent.ChannelAccessLost,
        is SharedActivityIntent.ChannelEntitiesOverlaid -> ActivityUnreadFlipSource.RealtimeEvent
        SharedActivityIntent.LoadInitial,
        SharedActivityIntent.Refresh,
        SharedActivityIntent.PullRefresh,
        SharedActivityIntent.SilentPull,
        SharedActivityIntent.LoadMore,
        is SharedActivityIntent.SetFilter,
        is SharedActivityIntent.ServerSelected -> ActivityUnreadFlipSource.ListRefresh
        is SharedActivityIntent.ApplyReadReceiptFailure,
        is SharedActivityIntent.ApplyReadReceiptResult,
        is SharedActivityIntent.PrewarmVisibleReplyThreads,
        is SharedActivityIntent.PrewarmActivityTail,
        is SharedActivityIntent.PrewarmPressedRow,
        SharedActivityIntent.DetachPrewarmViewport,
        SharedActivityIntent.SurfaceHidden,
        SharedActivityIntent.SurfaceCovered,
        is SharedActivityIntent.SurfaceActive,
        is SharedActivityIntent.ReportDoneTrace,
        is SharedActivityIntent.RowOpened -> ActivityUnreadFlipSource.Unknown
    }

/** The realtime event behind a summary invalidation (#13126); null (`other`) for the person's own actions. */
@RaftCoreInternalApi fun SharedActivityIntent.summaryInvalidationTrigger(): InboxRefreshTrigger? =
    when (this) {
        is SharedActivityIntent.ApplyRealtimeEvent -> event.inboxRefreshTrigger()
        is SharedActivityIntent.ApplyRealtimeSummaryEvent -> event.inboxRefreshTrigger()
        else -> null
    }

/** The list already shows [messageId] as a row's latest message (web: the message store already had it). */
private fun SharedActivityState.showsMessage(messageId: MessageId): Boolean =
    snapshot?.items?.any { item -> item.lastMessageId == messageId || item.latestActivityMessageId == messageId } == true

@RaftCoreInternalApi fun SharedActivityIntent.invalidatesGlobalActivitySummary(): Boolean =
    when (this) {
        SharedActivityIntent.MarkAllRead,
        is SharedActivityIntent.MarkDone,
        is SharedActivityIntent.UnfollowThread,
        is SharedActivityIntent.FollowThread,
        is SharedActivityIntent.NoteThreadFollowedLocally,
        is SharedActivityIntent.MarkRead,
        is SharedActivityIntent.MarkUnread,
        is SharedActivityIntent.ApplyReadReceiptFailure,
        is SharedActivityIntent.ApplyRealtimeEvent,
        is SharedActivityIntent.UndoObjectDone,
        is SharedActivityIntent.ApplyRemoteDone,
        is SharedActivityIntent.ApplyRealtimeSummaryEvent -> true
        is SharedActivityIntent.UnfollowObject,
        is SharedActivityIntent.ProjectThreadUnfollow,
        is SharedActivityIntent.ProjectPendingDeferredHide,
        is SharedActivityIntent.ServerSelected,
        SharedActivityIntent.LoadInitial,
        SharedActivityIntent.Refresh,
        SharedActivityIntent.PullRefresh,
        SharedActivityIntent.SilentPull,
        SharedActivityIntent.LoadMore,
        is SharedActivityIntent.SetFilter,
        is SharedActivityIntent.ApplyReadReceiptPrediction,
        is SharedActivityIntent.ApplyReadReceiptResult,
        is SharedActivityIntent.PrewarmVisibleReplyThreads,
        is SharedActivityIntent.PrewarmActivityTail,
        is SharedActivityIntent.PrewarmPressedRow,
        SharedActivityIntent.DetachPrewarmViewport,
        SharedActivityIntent.SurfaceHidden,
        SharedActivityIntent.SurfaceCovered,
        is SharedActivityIntent.SurfaceActive,
        is SharedActivityIntent.RowOpened,
        is SharedActivityIntent.ReconcileTaskWaiting,
        is SharedActivityIntent.ApplyLocalMessageWrite,
        is SharedActivityIntent.ReportDoneTrace,
        is SharedActivityIntent.ChannelAccessLost,
        is SharedActivityIntent.ChannelEntitiesOverlaid -> false
    }

private fun RealtimeEvent.refreshesActivity(): Boolean = affectsActivityContent()

/**
 * Only realtime events that actually update Activity state count as a recent sync for the
 * silent-pull debounce gate. Unrelated presence/typing/worker frames must not block silent pull.
 */
private fun RealtimeEvent.notesActivitySilentPullRealtimeSync(): Boolean =
    refreshesActivity() ||
        this is PerReceiverReadStateChanged ||
        this is NotificationRetracted ||
        this is ActivityDoneUpdated ||
        this is ThreadFollowersUpdated ||
        this is build.raft.app.model.TaskDeleted ||
        this is build.raft.app.model.NotificationLevelChanged ||
        this is build.raft.app.model.PerReceiverNotificationPrefsChanged ||
        (this is RealtimeRefreshRequired && scope == RealtimeRefreshScope.Reminders)

/**
 * `inbox_row_position_v1`: an event a hidden list that owns the badge cannot count by its +1 path
 * (a new DM, an `activity:changed` for its server, a Home refresh): it re-reads itself instead.
 */
private fun RealtimeEvent.rereadsHiddenOwnedList(ownerServerId: String?): Boolean =
    when (this) {
        is DirectMessageCreated -> true
        is ActivityChanged -> ownerServerId != null && serverId.value == ownerServerId
        is RealtimeRefreshRequired -> scope == RealtimeRefreshScope.Home
        else -> false
    }

private fun InboxItem.replyThreadPrewarmKey(serverId: String): ActivityReplyThreadPrewarmKey? {
    if (kind != InboxItemKind.Thread) return null
    val normalizedServerId = serverId.trim().takeIf { it.isNotBlank() } ?: return null
    val normalizedParentChannelId = parentChannelId?.value?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val normalizedParentMessageId = parentMessageId?.value?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val normalizedThreadChannelId = threadChannelId?.value?.trim()?.takeIf { it.isNotBlank() } ?: return null
    if (normalizedThreadChannelId == normalizedParentChannelId) return null
    return ActivityReplyThreadPrewarmKey(
        serverId = normalizedServerId,
        parentChannelId = normalizedParentChannelId,
        parentMessageId = normalizedParentMessageId,
        threadChannelId = normalizedThreadChannelId
    )
}

/**
 * Hands 3ebf97ba: the timeline channel id whose [SharedThreadFreshnessLedger] generation tracks
 * this Activity row — covering reply threads, task conversations, channels, joint channels, and DMs.
 */
private fun InboxItem.activityFreshnessThreadId(): String? =
    when (kind) {
        InboxItemKind.Thread -> {
            val normalizedThreadChannelId = threadChannelId?.value?.trim()?.takeIf { it.isNotBlank() }
            val normalizedParentChannelId = parentChannelId?.value?.trim()?.takeIf { it.isNotBlank() }
            normalizedThreadChannelId?.takeUnless { it == normalizedParentChannelId }
        }
        InboxItemKind.Channel,
        InboxItemKind.DirectMessage -> channelId.value.trim().takeIf { it.isNotBlank() }
        else -> null
    }

private fun InboxItem.matchesPrewarmMarkerKey(key: ActivityReplyThreadPrewarmKey): Boolean =
    if (key.isConversation) {
        when {
            isTaskConversation -> threadChannelId?.value?.trim() == key.threadChannelId
            else -> isChannelOrDmRow() && channelId.value.trim() == key.threadChannelId
        }
    } else {
        replyThreadPrewarmKey(key.serverId) == key
    }

private fun InboxItem.replyThreadSummaryFact(): SharedThreadSummaryFact =
    SharedThreadSummaryFact(
        replyCount = replyCount,
        latestActivityMessageId = latestActivityMessageId?.value,
        latestActivityPreview = latestActivityPreview,
        latestActivityAt = latestActivityAt,
        lastMessageId = lastMessageId?.value,
        lastMessagePreview = lastMessagePreview,
        lastMessageAt = lastMessageAt,
        // #raft-architecture:#67: never compare seqs on joint rows in SharedThreadFreshness.acceptSummary;
        // omit seq so freshness advances by replyCount + latestActivityAt/lastMessageAt.
        latestActivitySeq = if (isJointActivityRow()) null else latestActivitySeq,
    )

private fun List<InboxItem>.withActivityThreadTaskProjection(
    serverId: String,
    tasksDataStore: SharedTasksDataStore?
): List<InboxItem> {
    tasksDataStore ?: return this
    val projection = tasksDataStore.projection(serverId, SharedTasksScope.Server)
    if (projection.status == SharedTasksDataStoreStatus.Idle || projection.tasks.isEmpty()) return this
    // Only tasks bound to a Thread row on this page can change it. Filtering first keeps
    // the work proportional to the page instead of the Server's whole task list.
    val pageParentMessageIds =
        mapNotNullTo(mutableSetOf()) { item ->
            item.parentMessageId?.value?.trim()?.takeIf { item.kind == InboxItemKind.Thread && it.isNotBlank() }
        }
    if (pageParentMessageIds.isEmpty()) return this
    val pageTasks =
        projection.tasks.filter { task ->
            listOfNotNull(task.messageId, task.parentMessageId).any { messageId ->
                messageId.value.trim() in pageParentMessageIds
            }
        }
    if (pageTasks.isEmpty()) return this
    val notificationProjections = tasksDataStore.notificationProjections(pageTasks.map { it.id })
    val taskBindingsByMessageId =
        pageTasks
            .flatMap { task ->
                val notificationProjection = notificationProjections[task.id]
                val localRoute =
                    notificationProjection
                        ?.routes
                        ?.singleOrNull { route -> route.serverId == serverId }
                listOfNotNull(task.messageId, task.parentMessageId)
                    .mapNotNull { messageId -> messageId.value.trim().takeIf { it.isNotBlank() } }
                    .distinct()
                    .map { messageId ->
                        messageId to
                            ActivityTaskNotificationBinding(
                                task = task,
                                canonicalMessageId = notificationProjection?.messageId,
                                localRoute = localRoute
                            )
                    }
            }
            .toMap()
    if (taskBindingsByMessageId.isEmpty()) return this

    // The Server normally persists one personal inbox fact for one canonical
    // message. Keep the client fail-safe too: if host + peer candidates are
    // both present during a refresh/realtime overlap, retain one row and
    // prefer the row already carrying this Server's local parent route.
    val preferredIndexByCanonicalMessage = mutableMapOf<MessageId, Int>()
    forEachIndexed { index, item ->
        val binding = item.activityTaskNotificationBinding(taskBindingsByMessageId) ?: return@forEachIndexed
        val canonicalMessageId = binding.canonicalMessageId ?: return@forEachIndexed
        val currentPreferred = preferredIndexByCanonicalMessage[canonicalMessageId]
        if (currentPreferred == null) {
            preferredIndexByCanonicalMessage[canonicalMessageId] = index
        } else {
            val preferredItem = this[currentPreferred]
            val localChannelId = binding.localRoute?.channelId
            val preferredIsLocal = preferredItem.parentChannelId == localChannelId
            val incomingIsLocal = item.parentChannelId == localChannelId
            if (!preferredIsLocal && incomingIsLocal) {
                preferredIndexByCanonicalMessage[canonicalMessageId] = index
            }
        }
    }
    return mapIndexedNotNull { index, item ->
        val binding = item.activityTaskNotificationBinding(taskBindingsByMessageId)
        val canonicalMessageId = binding?.canonicalMessageId
        if (canonicalMessageId != null && preferredIndexByCanonicalMessage[canonicalMessageId] != index) {
            null
        } else {
            item.withActivityThreadTaskProjection(binding)
        }
    }
}

private data class ActivityTaskNotificationBinding(
    val task: TaskSummary,
    val canonicalMessageId: MessageId?,
    val localRoute: SharedTaskNotificationRoute?
)

private fun InboxItem.activityTaskNotificationBinding(
    bindingsByMessageId: Map<String, ActivityTaskNotificationBinding>
): ActivityTaskNotificationBinding? {
    if (kind != InboxItemKind.Thread) return null
    val parentMessageKey = parentMessageId?.value?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return bindingsByMessageId[parentMessageKey]
}

private fun InboxItem.withActivityThreadTaskProjection(binding: ActivityTaskNotificationBinding?): InboxItem {
    if (kind != InboxItemKind.Thread || binding == null) return this
    val task = binding.task
    return copy(
        parentChannelId = binding.localRoute?.channelId ?: parentChannelId,
        taskNumber = task.taskNumber ?: taskNumber,
        taskStatus = task.status,
        taskClaimedByName = task.assignee?.displayName?.takeIf { it.isNotBlank() }
    )
}

private const val ActivityRealtimeCountedSeqLimit = 512

/**
 * [markCounted] records a counted message seq and answers false when it was counted before: a message
 * delivered live and again in a `sync:resume` batch is one unread.
 */
private fun RealtimeEvent.activitySummaryUnreadIncrement(
    snapshot: InboxSnapshot,
    activeConversationId: String?,
    currentUserId: String,
    /** `inbox_row_position_v1`: whether a message counts, by the shared rule. Null: today's checks. */
    sharedRule: ((Message) -> Boolean)?,
    markCounted: (seq: Long) -> Boolean,
): Int =
    when (this) {
        is MessageNew -> snapshot.unreadIncrementForMessage(message, activeConversationId, currentUserId, sharedRule, markCounted)
        is SyncResumeResponse ->
            messages
                .distinctBy { it.id }
                .sumOf { message ->
                    snapshot.unreadIncrementForMessage(message, activeConversationId, currentUserId, sharedRule, markCounted)
                }
        is ThreadUpdated ->
            if (sharedRule != null) {
                // `inbox_row_position_v1`: the frame's reply judged as a message (deduped by its seq with
                // the reply's own `message:new`); its `unreadCount` is the thread's total, not one more.
                latestReply
                    ?.toActivityLiveMessage(this)
                    ?.let { reply -> snapshot.unreadIncrementForMessage(reply, activeConversationId, currentUserId, sharedRule, markCounted) }
                    ?: 0
            } else {
                unreadCount
                    ?.takeIf {
                        it > 0 &&
                            !isActiveActivityConversation(threadChannelId.value, activeConversationId, snapshot) &&
                            snapshot.items.none {
                                it.isUnfollowedActivityThread &&
                                    (it.threadChannelId == threadChannelId || it.channelId == threadChannelId)
                            }
                    }
                    ?: 0
            }
        else -> 0
    }

private fun InboxSnapshot.unreadIncrementForMessage(
    message: Message,
    activeConversationId: String?,
    currentUserId: String,
    sharedRule: ((Message) -> Boolean)?,
    markCounted: (seq: Long) -> Boolean,
): Int {
    val channelId = message.channelId ?: message.threadChannelId ?: return 0
    if (sharedRule != null) {
        if (!sharedRule(message)) return 0
    } else {
        if (!message.countsUnread) return 0
        if (message.quietForPeople) return 0
        if (message.author.id.value == currentUserId) return 0
        if (isActiveActivityConversation(channelId.value, activeConversationId, this)) return 0
        if (items.any { item ->
                item.isUnfollowedActivityThread &&
                    (item.threadChannelId == channelId || item.channelId == channelId)
            }) return 0
    }
    if (items.any { item -> item.latestActivityMessageId == message.id || item.lastMessageId == message.id }) return 0
    val seq = message.seq ?: return 1
    return if (markCounted(seq)) 1 else 0
}

/**
 * `inbox_row_position_v1`: a live message counts on a hidden list's badge as the shared rule says
 * ([activityLiveUnread]): by its listed row, or, for a conversation the list does not show, as a
 * followed thread reply or a channel/DM message. One the rule cannot judge (a system line without
 * its provenance) does not count: the list reads the row when it shows.
 */
private fun InboxSnapshot.hiddenListMessageCounts(
    message: Message,
    provenance: MessageSystemProvenance?,
    principalId: String,
    activityMuted: Boolean,
    activeConversationId: String?,
    peopleActivityRows: Boolean = false,
): Boolean {
    val streamChannelId = message.channelId ?: message.threadChannelId ?: return false
    val readOnArrival = isActiveActivityConversation(streamChannelId.value, activeConversationId, this)
    val threadIndex = threadRowIndex(streamChannelId)
    val row =
        if (threadIndex >= 0) {
            items[threadIndex]
        } else {
            items.firstOrNull { item -> item.isChannelOrDmRow() && item.channelId == message.channelId }
        }
    if (row != null) {
        return activityRowLiveVerdict(row, message, provenance, principalId, activityMuted, readOnArrival, peopleActivityRows).counts == true
    }
    val taskConversation = message.conversationContext?.channelKind == ConversationKind.Task
    val threadReply = taskConversation || message.conversationContext?.parentChannelId != null || message.parentMessageId != null
    val rowKind =
        when {
            taskConversation -> ActivityUnreadRowKind.Task
            threadReply -> ActivityUnreadRowKind.Thread
            else -> ActivityUnreadRowKind.Channel
        }
    return activityLiveUnread(
        message.toActivityUnreadMessage(provenance),
        ActivityUnreadViewer(type = "user", id = principalId),
        ActivityUnreadScope(
            rowKind = rowKind,
            activityMuted = activityMuted && !threadReply,
            readOnArrival = readOnArrival
        ),
        rules = ActivityUnreadRules(peopleActivityRows = peopleActivityRows),
    ).counts == true
}

/** The stream a live message lands in (a reply thread's own channel, a channel's or DM's id); null for other events. */
private fun RealtimeEvent.liveStreamChannelId(): String? =
    when (this) {
        is MessageNew -> (message.channelId ?: message.threadChannelId)?.value
        is ThreadUpdated -> threadChannelId.value
        else -> null
    }?.takeIf { it.isNotBlank() }

/**
 * Whether [streamChannelId] is the conversation [activeConversationId] names: by its stream id, its
 * row's key, or, for a reply thread opened from an Activity row or a push, the
 * `parentChannelId:parentMessageId` it is selected as ([threadIdentity]).
 */
private fun isActiveActivityConversation(
    streamChannelId: String,
    activeConversationId: String?,
    snapshot: InboxSnapshot
): Boolean {
    if (activeConversationId.isNullOrBlank()) return false
    if (streamChannelId == activeConversationId) return true
    return snapshot.items.any { item ->
        item.channelId.value == streamChannelId &&
            (
                item.key == activeConversationId ||
                    item.channelId.value == activeConversationId ||
                    item.threadChannelId?.value == activeConversationId ||
                    item.parentMessageId?.value == activeConversationId ||
                    item.threadIdentityOrNull() == activeConversationId
                )
    }
}

private fun InboxItem.threadIdentityOrNull(): String? {
    if (kind != InboxItemKind.Thread) return null
    val parentChannel = parentChannelId ?: return null
    val parentMessage = parentMessageId ?: return null
    return threadIdentity(parentChannel, parentMessage).value
}

private fun DataResult<InboxSnapshot>.activityDiagnosticsResult(): String =
    when (this) {
        is DataResult.Content -> "content items=${data.items.size} unread=${data.totalUnreadCount}"
        is DataResult.Empty -> "empty code=${reason.name}"
        is DataResult.Error -> "error code=${error.code}"
        is DataResult.NoPermission -> "no_permission code=${blocker.code}"
    }

@Serializable
data class SharedActivitySenderProfile(
    val displayName: String
)

@RaftCoreInternalApi fun InboxItem.readReceiptChannelId(): ChannelId? =
    if (kind == InboxItemKind.Thread) threadChannelId else channelId

/**
 * An @ on a message the unread does not count (web `conversationReadInboxItem` `uncountedMention`): a
 * task conversation's lifecycle line, a thread line the person caused. A conversation row only.
 */
private val InboxItem.hasUncountedMention: Boolean
    get() =
        hasMention && firstUnreadMessageId == null &&
            kind != InboxItemKind.MentionAction && kind != InboxItemKind.Object

private fun InboxItem.activityUnreadAnchor(): MessageId? =
    firstUnreadMessageId ?: latestActivityMessageId ?: lastMessageId ?: parentMessageId

/** Web inboxStore `retractInboxItemPreview`: this row with [placeholder] for [messageId]'s previews. */
/**
 * Updates the preview text of an edited message across matching channel/DM rows AND reply-thread /
 * task conversation rows (`lastMessageId`, `latestActivityMessageId`, `parentMessageId`, and
 * `latestReplies`).
 */
@RaftCoreInternalApi fun InboxItem.withEditedPreview(messageId: MessageId, body: String): InboxItem {
    val next =
        when {
            isChannelOrDmRow() ->
                if (lastMessageId == messageId) {
                    copy(
                        lastMessagePreview = body,
                        latestMessageArtifactIds = extractLatestMessageArtifactIds(body),
                    )
                } else {
                    this
                }
            kind == InboxItemKind.Thread ->
                copy(
                    lastMessagePreview = if (lastMessageId == messageId) body else lastMessagePreview,
                    latestActivityPreview = if (latestActivityMessageId == messageId) body else latestActivityPreview,
                    latestMessageArtifactIds =
                        if (latestActivityMessageId == messageId) {
                            extractLatestMessageArtifactIds(body)
                        } else {
                            latestMessageArtifactIds
                        },
                    parentMessagePreview = if (parentMessageId == messageId) body else parentMessagePreview,
                    latestReplies =
                        latestReplies.map { reply ->
                            if (reply.messageId == messageId.value) reply.copy(content = body) else reply
                        },
                )
            else -> this
        }
    return if (next == this) this else next
}

@RaftCoreInternalApi fun InboxItem.withRetractedPreview(messageId: MessageId, placeholder: String): InboxItem {
    val next =
        when {
            isChannelOrDmRow() ->
                if (lastMessageId == messageId) {
                    copy(
                        lastMessagePreview = placeholder,
                        latestRetracted = true,
                        latestMessageArtifactIds = emptyList(),
                    )
                } else {
                    this
                }
            kind == InboxItemKind.Thread ->
                copy(
                    lastMessagePreview = if (lastMessageId == messageId) placeholder else lastMessagePreview,
                    latestActivityPreview =
                        if (latestActivityMessageId == messageId) placeholder else latestActivityPreview,
                    latestRetracted = latestRetracted || latestActivityMessageId == messageId,
                    latestMessageArtifactIds =
                        if (latestActivityMessageId == messageId) emptyList() else latestMessageArtifactIds,
                    parentMessagePreview = if (parentMessageId == messageId) placeholder else parentMessagePreview,
                    parentRetracted = parentRetracted || parentMessageId == messageId,
                    latestReplies =
                        latestReplies.map { reply ->
                            if (reply.messageId == messageId.value) reply.copy(content = placeholder) else reply
                        },
                )
            else -> this
        }
    return if (next == this) this else next
}

/** Delete for me (slock #18123): clears previews & sender for [messageId] until the server's next read. */
@RaftCoreInternalApi fun InboxItem.withHiddenForMePreview(messageId: MessageId): InboxItem {
    val next =
        when {
            isChannelOrDmRow() ->
                if (lastMessageId == messageId) {
                    copy(
                        lastMessagePreview = "",
                        lastMessageSenderName = null,
                        lastMessageSenderId = null,
                        lastMessageSenderKind = null,
                        lastMessageSenderAvatarWireValue = null,
                        latestDelegatedBy = null,
                        latestHiddenForMe = true,
                        latestMessageArtifactIds = emptyList(),
                    )
                } else {
                    this
                }
            kind == InboxItemKind.Thread -> {
                val hideLatest = latestActivityMessageId == messageId
                val hideLast = lastMessageId == messageId
                val hideParent = parentMessageId == messageId
                if (!hideLatest && !hideLast && !hideParent && latestReplies.none { it.messageId == messageId.value }) {
                    this
                } else {
                    copy(
                        lastMessagePreview = if (hideLast) "" else lastMessagePreview,
                        latestActivityPreview = if (hideLatest) "" else latestActivityPreview,
                        latestActivitySenderName = if (hideLatest) null else latestActivitySenderName,
                        latestActivitySenderId = if (hideLatest) null else latestActivitySenderId,
                        latestActivitySenderKind = if (hideLatest) null else latestActivitySenderKind,
                        latestActivitySenderAvatarWireValue = if (hideLatest) null else latestActivitySenderAvatarWireValue,
                        latestDelegatedBy = if (hideLatest) null else latestDelegatedBy,
                        latestHiddenForMe = latestHiddenForMe || hideLatest,
                        latestMessageArtifactIds = if (hideLatest) emptyList() else latestMessageArtifactIds,
                        parentMessagePreview = if (hideParent) "" else parentMessagePreview,
                        hiddenForMe = hiddenForMe || hideParent,
                        latestReplies = latestReplies.filterNot { it.messageId == messageId.value },
                    )
                }
            }
            else -> this
        }
    return if (next == this) this else next
}

private fun InboxItem.isChannelOrDmRow(): Boolean =
    kind == InboxItemKind.Channel || kind == InboxItemKind.DirectMessage

/**
 * Never bound to a server and nothing shown or picked yet: the state the store is created
 * with. Its filter is the default, not a choice, so the first load may replace it with the
 * server's remembered one.
 */
@RaftCoreInternalApi fun SharedActivityState.isUnboundStart(): Boolean =
    ownerServerId == null && snapshot == null && filterSnapshots.isEmpty() && selectedFilter == InboxFilter.All

/** The merge note's `read_through`: `-` no read hold, `all` a hold with no seq, else the seq it reaches. */
private fun ActivityHeldRead.auditValue(): String =
    when (this) {
        ActivityHeldRead.None -> "-"
        ActivityHeldRead.All -> "all"
        is ActivityHeldRead.Through -> seq
    }

/** #raft-architecture:#81: a live `message:new` for a row the list did not show ([intent]), at [seq], seen at [atMillis]. */
private class ActivityAbsentLive(
    val intent: SharedActivityIntent.ApplyRealtimeEvent,
    val seq: String,
    val atMillis: Long,
    val readingOnSight: Set<String>? = null,
)

/** Live messages kept per unlisted row for its listing ([ActivityAbsentLive]); the newest stay. */
private const val ActivityAbsentLivePerRowCap = 20

/** #proj-mobile:#723: a read on arrival held for its burst ([SharedActivityStore] `holdReadOnArrival`). */
private class PendingArrivalRead(
    val coordinator: ReadReceiptCoordinator,
    val owner: ReadReceiptOwner,
    /** [ReadReceiptCoordinator.unreadMark] when the burst began. */
    val unreadMark: Long,
    var seq: Long,
    val capJob: Job,
    var quietJob: Job? = null,
    /** #wg-mobile-sync:#582: the seq it waits past, for the page's missed messages, and that wait's end. */
    var waitsPast: Long? = null,
    var unfilledJob: Job? = null,
    /** #raft-architecture:#67: unread/mention suppressed locally by this held read, retracted if dropped before sending. */
    var suppressedUnreadCount: Int = 0,
    var suppressedMention: Boolean = false,
    var firstSuppressedUnreadId: MessageId? = null,
    var firstSuppressedMentionId: MessageId? = null,
    val suppressedSeqs: MutableMap<Long, Pair<Boolean, Boolean>> = mutableMapOf(),
)

/** #proj-mobile:#723: a read on arrival queued in the coordinator, until its answer. */
private class SentArrivalRead(val owner: ReadReceiptOwner, val seq: Long)

/** #proj-mobile:#723 (same as web): a read on arrival goes once its stream has had no newer arrival this long. */
@RaftCoreInternalApi const val ActivityReadOnArrivalQuietMillis: Long = 500L

/** #proj-mobile:#723 (same as web): ... and at most this long after the burst's first arrival. */
@RaftCoreInternalApi const val ActivityReadOnArrivalMaxWaitMillis: Long = 2_000L

/** #wg-mobile-sync:#582 (same as web): a read on arrival waits this long for messages missed below it. */
@RaftCoreInternalApi const val ActivityReadOnArrivalUnfilledMillis: Long = 5_000L
