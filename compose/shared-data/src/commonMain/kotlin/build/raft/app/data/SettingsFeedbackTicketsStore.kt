package build.raft.app.data

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/** The web page's status tabs: All, Active (open / in progress), Ended (resolved / closed). */
enum class FeedbackTicketFilter { All, Active, Ended }

enum class FeedbackTicketsListPhase { Loading, Ready, Failed }

data class FeedbackTicketsListState(
    val phase: FeedbackTicketsListPhase = FeedbackTicketsListPhase.Loading,
    val tickets: List<FeedbackTicket> = emptyList(),
    val nextCursor: String? = null,
    val filter: FeedbackTicketFilter = FeedbackTicketFilter.All,
    /** A refresh of a list on screen (pull, resume, Retry over a list). */
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    /** Why the list could not be read: the whole page when [phase] is Failed, else a banner over the rows. */
    val error: FeedbackErrorKind? = null,
    /** [error]'s server trace id, shown under it (AGENTS.md "Errors carry the trace ID"). */
    val errorTraceId: String? = null,
    /** A Retry of [error] is running. */
    val retrying: Boolean = false,
    /** The server answered "can't read right now"; the store is asking again (web onListDegradedChange). */
    val degraded: Boolean = false,
) {
    val visibleTickets: List<FeedbackTicket>
        get() =
            when (filter) {
                FeedbackTicketFilter.All -> tickets
                FeedbackTicketFilter.Active -> tickets.filter { it.status.isActive }
                FeedbackTicketFilter.Ended -> tickets.filter { !it.status.isActive }
            }

    /** Which empty state shows: none at all ("No feedback yet"), else the filter's. */
    val emptyKind: FeedbackTicketFilter get() = if (tickets.isEmpty()) FeedbackTicketFilter.All else filter
}

data class FeedbackTicketDetailState(
    val ticketId: String,
    /** The list row it was opened from, for the head while the first read runs. */
    val summary: FeedbackTicket? = null,
    val detail: FeedbackTicketDetail? = null,
    val loading: Boolean = true,
    val loadError: FeedbackErrorKind? = null,
    /** [loadError]'s server trace id (AGENTS.md "Errors carry the trace ID"). */
    val loadErrorTraceId: String? = null,
    val retrying: Boolean = false,
    val refreshing: Boolean = false,
    val loadingMoreReplies: Boolean = false,
    val replyDraft: String = "",
    val sending: Boolean = false,
    val replyError: FeedbackErrorKind? = null,
    val closing: Boolean = false,
    val closeError: FeedbackErrorKind? = null,
    /** An attachment is being read or exported (image preview or file save). */
    val openingAttachmentId: String? = null,
    val attachmentError: Boolean = false,
) {
    val ticket: FeedbackTicket? get() = detail?.ticket ?: summary

    /** The ticket can still be closed by the reporter (web `canClose`). */
    val canClose: Boolean get() = ticket?.let { it.status != FeedbackTicketStatus.Closed } == true

    val canSend: Boolean get() = replyDraft.isNotBlank() && !sending && replyDraft.trim().length <= FEEDBACK_REPLY_MAX_CHARS
}

data class SettingsFeedbackTicketsState(
    val list: FeedbackTicketsListState = FeedbackTicketsListState(),
    val detail: FeedbackTicketDetailState? = null,
    /**
     * The list's "Did you know?" tip that any agent can draft feedback (web FeedbackAgentHint,
     * slock #14053): shown until this person has sent an agent's draft (#14076).
     */
    val showAgentHint: Boolean = false,
)

/** An attachment read from the server, handed to the page once (image viewer or file save). */
data class FeedbackOpenedAttachment(val attachment: FeedbackAttachment, val bytes: FeedbackAttachmentBytes)

/**
 * Ticket mutations observed inside a pushed detail stack page, propagated back to the underlying
 * feedback list so the list row is already up to date during interactive swipe-back peek.
 */
sealed interface FeedbackTicketSyncEvent {
    data class Read(val ticket: FeedbackTicket) : FeedbackTicketSyncEvent

    data class Replied(val ticket: FeedbackTicket, val reply: FeedbackComment) : FeedbackTicketSyncEvent

    data class Closed(val ticket: FeedbackTicket) : FeedbackTicketSyncEvent
}

/**
 * Owner/environment-scoped identity for caching the Settings › Feedback ticket list across visits
 * so reopening "My Feedback" renders warm rows on Frame 1 while refreshing in the background.
 */
data class FeedbackTicketsListCacheKey(
    val environmentId: String,
    val accountId: String,
)

fun feedbackTicketsListCacheKey(environmentId: String?, accountId: String?): FeedbackTicketsListCacheKey? {
    val cleanEnv = environmentId?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return null
    val cleanAccount = accountId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return FeedbackTicketsListCacheKey(environmentId = cleanEnv, accountId = cleanAccount)
}

/** Cached ticket list snapshot for Frame-1 warm rendering. */
data class FeedbackTicketsListSnapshot(
    val tickets: List<FeedbackTicket>,
    val nextCursor: String?,
)

/**
 * In-memory, owner/environment-scoped snapshot cache for [SettingsFeedbackTicketsStore].
 * Cleared on sign-out and account switch; isolated by both environment and account so switching
 * either never displays another subject's tickets.
 */
class SettingsFeedbackTicketsListCache {
    private val lock = SynchronizedObject()
    private var entry: Pair<FeedbackTicketsListCacheKey, FeedbackTicketsListSnapshot>? = null

    fun peek(key: FeedbackTicketsListCacheKey): FeedbackTicketsListSnapshot? =
        synchronized(lock) { entry?.takeIf { it.first == key }?.second }

    fun put(key: FeedbackTicketsListCacheKey, snapshot: FeedbackTicketsListSnapshot) {
        synchronized(lock) { entry = key to snapshot }
    }

    fun clear() {
        synchronized(lock) { entry = null }
    }
}

/**
 * The native Settings › Feedback ticket list and ticket (the web page's FeedbackWorkspace, with
 * the same reads, rules and order): list with status tabs, pull to refresh, "Load More"; a ticket
 * with its thread, "Load More Replies", a reply, and close with a reason.
 */
class SettingsFeedbackTicketsStore(
    private val repository: SettingsFeedbackTicketsRepository,
    private val scope: CoroutineScope,
    private val logger: (String) -> Unit = {},
    private val newSubmissionId: () -> String = ::newFeedbackSubmissionId,
    private val degradedRetryMaxMillis: Long = FEEDBACK_DEGRADED_RETRY_MAX_MILLIS,
    /**
     * Whether this person has sent an agent-drafted feedback card ([RaftFeedbackAgentDraftSentRepository.sent]
     * for the signed-in user); the agent tip shows while it says false. None: no tip.
     */
    private val agentDraftSent: Flow<Boolean> = flowOf(true),
    /**
     * Called as each list request is sent; what it returns takes that page's unread totals
     * (`unread_by_source`, each app's, and `unread_total`, their sum; a cursor page carries neither
     * and passes nothing): the Settings / Feedback dot ([RaftFeedbackUnreadStore.captureListRead],
     * which drops them when a push or ticket read landed while the request was out).
     */
    private val captureUnreadListRead: () -> (FeedbackUnreadRead) -> Unit = { {} },
    /**
     * A ticket's first page was read (which moves its read receipt): its answer's `unread_total` is
     * that ticket's app's own (source, total; source null: this app's), which the dot takes for that
     * app ([RaftFeedbackUnreadStore.onTicketRead]).
     */
    private val onTicketRead: (source: String?, total: Int?) -> Unit = { _, _ -> },
    /** Pages answered empty with a `next_cursor` read on at once, before Load More is left to the person. */
    private val emptyPageFollowMax: Int = FEEDBACK_EMPTY_PAGE_FOLLOW_MAX,
    /** Initial detail state seeded on frame 0 when the route opens directly onto a ticket detail. */
    initialDetail: FeedbackTicketDetailState? = null,
    /** Called when a ticket read, reply, or close completes so a parent list page can sync in-memory. */
    private val onTicketSynced: (FeedbackTicketSyncEvent) -> Unit = {},
    /** Warm list snapshot seeded on Frame 0 so revisiting "My Feedback" renders immediately while refreshing. */
    initialListSnapshot: FeedbackTicketsListSnapshot? = null,
    /** Called whenever the ready ticket list updates so the owner-scoped snapshot cache stays fresh. */
    private val onListSnapshotUpdated: (FeedbackTicketsListSnapshot) -> Unit = {},
) {
    private val mutableState =
        MutableStateFlow(
            SettingsFeedbackTicketsState(
                list =
                    initialListSnapshot?.let { cached ->
                        FeedbackTicketsListState(
                            phase = FeedbackTicketsListPhase.Ready,
                            tickets = cached.tickets,
                            nextCursor = cached.nextCursor,
                        )
                    } ?: FeedbackTicketsListState(),
                detail = initialDetail,
            )
        )
    val state: StateFlow<SettingsFeedbackTicketsState> = mutableState.asStateFlow()

    private var started = false
    private var listEnabled = true
    private var listJob: Job? = null
    private var listGeneration = 0
    private var detailJob: Job? = null
    private var detailGeneration = 0
    private var actionJob: Job? = null
    private var attachmentJob: Job? = null

    /** The reply's idempotency key, kept while the same text is retried (web stableFeedbackSubmission). */
    private var replySubmission: Pair<String, String>? = null

    /**
     * Starts the store once. When [loadList] is true (default), loads the ticket list; when false
     * (a pushed detail stack page above the list), skips list network reads and loads only
     * [initialTicketId].
     */
    fun start(
        initialTicketId: String? = null,
        loadList: Boolean = true,
        initialSummary: FeedbackTicket? = null,
    ) {
        if (started) return
        started = true
        listEnabled = loadList
        if (loadList) {
            scope.launch {
                agentDraftSent.collect { sent ->
                    if (mutableState.value.showAgentHint == sent) mutableState.update { it.copy(showAgentHint = !sent) }
                }
            }
            val startMode =
                if (mutableState.value.list.phase == FeedbackTicketsListPhase.Ready) {
                    ListLoad.Refresh
                } else {
                    ListLoad.Initial
                }
            loadList(mode = startMode)
        }
        initialTicketId?.trim()?.takeIf { it.isNotEmpty() }?.let { openTicket(it, initialSummary = initialSummary) }
    }

    /** Pull to refresh, the page reappearing: re-reads the first page (when list is active) and the open ticket. */
    fun refresh() {
        if (started && listEnabled) {
            when (mutableState.value.list.phase) {
                FeedbackTicketsListPhase.Ready -> loadList(mode = ListLoad.Refresh)
                FeedbackTicketsListPhase.Loading -> if (listJob?.isActive != true) loadList(mode = ListLoad.Initial)
                FeedbackTicketsListPhase.Failed -> loadList(mode = ListLoad.Initial)
            }
        }
        if (mutableState.value.detail?.detail != null) refreshTicket()
    }

    fun retryList() {
        if (!started || !listEnabled) return
        val list = mutableState.value.list
        loadList(mode = if (list.phase == FeedbackTicketsListPhase.Ready && list.loadingMoreFailed) ListLoad.More else ListLoad.Retry)
    }

    fun loadMore() {
        if (!started || !listEnabled) return
        val list = mutableState.value.list
        if (list.phase != FeedbackTicketsListPhase.Ready || list.nextCursor == null || list.loadingMore || list.refreshing) return
        loadList(mode = ListLoad.More)
    }

    /** Applies a read-ticket update observed by a pushed detail stack page above this list. */
    fun applyExternalTicketRead(ticket: FeedbackTicket) {
        mutableState.update { state ->
            if (state.list.phase != FeedbackTicketsListPhase.Ready) return@update state
            state.copy(list = state.list.copy(tickets = state.list.tickets.updatedWith(ticket, markRead = true)))
        }
        publishListSnapshotIfReady()
    }

    /** Applies a reply or close mutation observed by a pushed detail stack page above this list. */
    fun applyExternalTicketUpsert(ticket: FeedbackTicket, reply: FeedbackComment? = null) {
        mutableState.update { state ->
            if (state.list.phase != FeedbackTicketsListPhase.Ready) return@update state
            state.copy(list = state.list.copy(tickets = state.list.tickets.upserted(ticket, reply)))
        }
        publishListSnapshotIfReady()
    }

    private fun publishListSnapshotIfReady() {
        val list = mutableState.value.list
        if (list.phase == FeedbackTicketsListPhase.Ready) {
            onListSnapshotUpdated(FeedbackTicketsListSnapshot(tickets = list.tickets, nextCursor = list.nextCursor))
        }
    }

    fun setFilter(filter: FeedbackTicketFilter) {
        mutableState.update { it.copy(list = it.list.copy(filter = filter)) }
    }

    private enum class ListLoad { Initial, Refresh, Retry, More }

    private var lastFailedLoadWasMore = false

    private val FeedbackTicketsListState.loadingMoreFailed: Boolean get() = error != null && lastFailedLoadWasMore

    private fun loadList(mode: ListLoad) {
        listJob?.cancel()
        val generation = ++listGeneration
        val cursor = if (mode == ListLoad.More) mutableState.value.list.nextCursor else null
        mutableState.update { state ->
            val list = state.list
            state.copy(
                list =
                    when (mode) {
                        ListLoad.Initial -> list.copy(phase = FeedbackTicketsListPhase.Loading, error = null, errorTraceId = null, retrying = false)
                        ListLoad.Refresh -> list.copy(refreshing = true)
                        ListLoad.Retry ->
                            if (list.phase == FeedbackTicketsListPhase.Ready) list.copy(retrying = true, refreshing = true) else list.copy(retrying = true)
                        ListLoad.More -> list.copy(loadingMore = true, retrying = list.error != null)
                    }
            )
        }
        listJob =
            scope.launch {
                var retryMillis: Long? = null
                // The merged list may answer a page with no tickets but a next cursor (an app still
                // being read: slock #14722); it ends only at `next_cursor: null`. Such a page is read
                // on at once (up to [emptyPageFollowMax]), so Load More never answers with nothing.
                var pageCursor = cursor
                var emptyPagesFollowed = 0
                while (true) {
                    val onUnread = captureUnreadListRead()
                    val result = repository.listTickets(cursor = pageCursor)
                    if (generation != listGeneration) return@launch
                    when (result) {
                        is FeedbackResult.Ok ->
                            when (val read = result.value) {
                                is FeedbackTicketListRead.Page -> {
                                    read.page.unread.takeUnless { it.isUnknown }?.let(onUnread)
                                    val next = read.page.nextCursor
                                    if (read.page.tickets.isEmpty() && next != null && emptyPagesFollowed < emptyPageFollowMax) {
                                        emptyPagesFollowed++
                                        pageCursor = next
                                        // An empty page shows nothing; a refresh's rows stay until the next one.
                                        logger("settings_feedback_tickets_list_empty_page followed=$emptyPagesFollowed")
                                        continue
                                    }
                                    lastFailedLoadWasMore = false
                                    mutableState.update { state ->
                                        val list = state.list
                                        val tickets =
                                            if (cursor != null) mergeFeedbackTicketPages(list.tickets, read.page.tickets) else read.page.tickets
                                        state.copy(
                                            list =
                                                list.copy(
                                                    phase = FeedbackTicketsListPhase.Ready,
                                                    tickets = tickets.withReadTicket(state.detail),
                                                    nextCursor = read.page.nextCursor,
                                                    refreshing = false,
                                                    loadingMore = false,
                                                    error = null,
                                                    errorTraceId = null,
                                                    retrying = false,
                                                    degraded = false,
                                                )
                                        )
                                    }
                                    publishListSnapshotIfReady()
                                    logger("settings_feedback_tickets_list_ready count=${read.page.tickets.size} more=${read.page.nextCursor != null}")
                                    return@launch
                                }
                                is FeedbackTicketListRead.Degraded -> {
                                    // Not "no feedback": keep loading (or the rows shown) and ask again,
                                    // from the server's Retry-After, doubling up to a minute (web).
                                    val wait =
                                        retryMillis?.let { minOf(it * 2, degradedRetryMaxMillis) }
                                            ?: minOf(read.retryAfterSeconds * 1_000L, degradedRetryMaxMillis)
                                    retryMillis = wait
                                    mutableState.update { it.copy(list = it.list.copy(degraded = true)) }
                                    logger("settings_feedback_tickets_list_degraded waitMs=$wait")
                                    delay(wait)
                                    if (generation != listGeneration) return@launch
                                }
                            }
                        is FeedbackResult.Failed -> {
                            val failure = result.failure
                            logger("settings_feedback_tickets_list_failed kind=${failure.kind} code=${failure.code}")
                            // A server without the ticket routes (NotSupported) fails like any other
                            // read: the error state with Retry (no web page to hand over to).
                            lastFailedLoadWasMore = cursor != null
                            mutableState.update { state ->
                                val list = state.list
                                state.copy(
                                    list =
                                        list.copy(
                                            phase = if (list.phase == FeedbackTicketsListPhase.Ready) FeedbackTicketsListPhase.Ready else FeedbackTicketsListPhase.Failed,
                                            refreshing = false,
                                            loadingMore = false,
                                            retrying = false,
                                            degraded = false,
                                            error = failure.kind,
                                            errorTraceId = failure.traceId,
                                        )
                                )
                            }
                            return@launch
                        }
                    }
                }
            }
    }

    fun openTicket(ticketId: String, initialSummary: FeedbackTicket? = null) {
        val id = ticketId.trim().takeIf { it.isNotEmpty() } ?: return
        val summary =
            initialSummary
                ?: mutableState.value.list.tickets.firstOrNull { it.id == id }
                ?: mutableState.value.detail?.takeIf { it.ticketId == id }?.summary
        replySubmission = null
        actionJob?.cancel()
        attachmentJob?.cancel()
        mutableState.update { it.copy(detail = FeedbackTicketDetailState(ticketId = id, summary = summary)) }
        loadTicket(mode = TicketLoad.Initial)
    }

    /** Back to the list. */
    fun closeTicketView() {
        detailJob?.cancel()
        actionJob?.cancel()
        attachmentJob?.cancel()
        detailGeneration++
        replySubmission = null
        mutableState.update { it.copy(detail = null) }
    }

    fun refreshTicket() {
        if (mutableState.value.detail?.detail == null) return
        loadTicket(mode = TicketLoad.Refresh)
    }

    fun retryTicket() {
        val detail = mutableState.value.detail ?: return
        loadTicket(mode = if (detail.loadMoreRepliesFailed) TicketLoad.More else TicketLoad.Retry)
    }

    fun loadMoreReplies() {
        val detail = mutableState.value.detail ?: return
        if (detail.detail?.nextCommentCursor == null || detail.loadingMoreReplies) return
        loadTicket(mode = TicketLoad.More)
    }

    private enum class TicketLoad { Initial, Refresh, Retry, More }

    private var lastFailedTicketLoadWasMore = false

    private val FeedbackTicketDetailState.loadMoreRepliesFailed: Boolean get() = loadError != null && detail != null && lastFailedTicketLoadWasMore

    private fun loadTicket(mode: TicketLoad) {
        val current = mutableState.value.detail ?: return
        detailJob?.cancel()
        val generation = ++detailGeneration
        val ticketId = current.ticketId
        val source = current.ticket?.source
        val cursor = if (mode == TicketLoad.More) current.detail?.nextCommentCursor else null
        updateDetail(ticketId) { detail ->
            when (mode) {
                TicketLoad.Initial -> detail.copy(loading = true, loadError = null, loadErrorTraceId = null)
                TicketLoad.Refresh -> detail.copy(refreshing = true)
                TicketLoad.Retry -> detail.copy(retrying = true, loading = detail.detail == null)
                TicketLoad.More -> detail.copy(loadingMoreReplies = true, retrying = detail.loadError != null)
            }
        }
        detailJob =
            scope.launch {
                val result = repository.ticket(ticketId, commentCursor = cursor, source = source)
                if (generation != detailGeneration) return@launch
                when (result) {
                    is FeedbackResult.Ok -> {
                        lastFailedTicketLoadWasMore = false
                        val read = result.value
                        mutableState.update { state ->
                            val detail = state.detail?.takeIf { it.ticketId == ticketId } ?: return@update state
                            val merged =
                                if (cursor != null && detail.detail != null) {
                                    read.copy(comments = mergeFeedbackComments(detail.detail.comments, read.comments))
                                } else {
                                    read
                                }
                            state.copy(
                                detail =
                                    detail.copy(
                                        detail = merged,
                                        loading = false,
                                        refreshing = false,
                                        retrying = false,
                                        loadingMoreReplies = false,
                                        loadError = null,
                                        loadErrorTraceId = null,
                                    ),
                                // The first page read the ticket (web onReadSuccess): its row is no
                                // longer unread, and shows the ticket as it is now.
                                list = state.list.copy(tickets = state.list.tickets.updatedWith(read.ticket, markRead = cursor == null)),
                            )
                        }
                        if (cursor == null) {
                            publishListSnapshotIfReady()
                            onTicketRead(read.ticket.source ?: source, read.unreadTotal)
                            onTicketSynced(FeedbackTicketSyncEvent.Read(read.ticket))
                        }
                        logger("settings_feedback_tickets_detail_ready comments=${read.comments.size} more=${read.nextCommentCursor != null}")
                    }
                    is FeedbackResult.Failed -> {
                        lastFailedTicketLoadWasMore = cursor != null
                        logger("settings_feedback_tickets_detail_failed kind=${result.failure.kind} code=${result.failure.code}")
                        updateDetail(ticketId) { detail ->
                            detail.copy(
                                loading = false,
                                refreshing = false,
                                retrying = false,
                                loadingMoreReplies = false,
                                loadError = result.failure.kind,
                                loadErrorTraceId = result.failure.traceId,
                            )
                        }
                    }
                }
            }
    }

    fun setReplyDraft(text: String) {
        updateDetail(mutableState.value.detail?.ticketId ?: return) { it.copy(replyDraft = text, replyError = null) }
    }

    fun sendReply() {
        val detail = mutableState.value.detail ?: return
        if (!detail.canSend || detail.closing || detail.detail == null) return
        val ticketId = detail.ticketId
        val source = detail.ticket?.source
        val body = detail.replyDraft.trim()
        val submission = replySubmission?.takeIf { it.first == "$ticketId\n$body" } ?: ("$ticketId\n$body" to newSubmissionId())
        replySubmission = submission
        updateDetail(ticketId) { it.copy(sending = true, replyError = null) }
        actionJob =
            scope.launch {
                val result = repository.reply(ticketId, body, submission.second, source)
                when (result) {
                    is FeedbackResult.Ok -> {
                        replySubmission = null
                        logger("settings_feedback_tickets_reply_sent")
                        var syncedTicket: FeedbackTicket? = null
                        mutableState.update { state ->
                            syncedTicket = null
                            val current = state.detail?.takeIf { it.ticketId == ticketId } ?: return@update state
                            val read = current.detail
                            val next =
                                read?.copy(
                                    comments = mergeFeedbackComments(read.comments, listOf(result.value)),
                                    ticket = read.ticket.copy(commentCount = read.ticket.commentCount + 1, updatedAt = result.value.createdAt),
                                )
                            syncedTicket = next?.ticket
                            state.copy(
                                detail =
                                    current.copy(
                                        detail = next,
                                        sending = false,
                                        // A draft typed while it was sending stays.
                                        replyDraft = if (current.replyDraft.trim() == body) "" else current.replyDraft,
                                    ),
                                list = next?.let { state.list.copy(tickets = state.list.tickets.upserted(it.ticket, result.value)) } ?: state.list,
                            )
                        }
                        publishListSnapshotIfReady()
                        syncedTicket?.let { onTicketSynced(FeedbackTicketSyncEvent.Replied(it, result.value)) }
                        // Read it again as the web does after a reply (the server's own view of it).
                        loadTicket(mode = TicketLoad.Refresh)
                    }
                    is FeedbackResult.Failed -> {
                        logger("settings_feedback_tickets_reply_failed kind=${result.failure.kind} code=${result.failure.code}")
                        // The field cleared on send: the text comes back with the error.
                        updateDetail(ticketId) {
                            it.copy(
                                sending = false,
                                replyError = result.failure.kind,
                                replyDraft = if (it.replyDraft.isBlank()) body else it.replyDraft,
                            )
                        }
                    }
                }
            }
    }

    fun closeTicket(reason: FeedbackReporterCloseReason) {
        val detail = mutableState.value.detail ?: return
        if (!detail.canClose || detail.closing || detail.sending) return
        val ticketId = detail.ticketId
        val source = detail.ticket?.source
        updateDetail(ticketId) { it.copy(closing = true, closeError = null) }
        actionJob =
            scope.launch {
                when (val result = repository.close(ticketId, reason, source)) {
                    is FeedbackResult.Ok -> {
                        logger("settings_feedback_tickets_closed reason=${reason.wire}")
                        var syncedTicket: FeedbackTicket? = null
                        mutableState.update { state ->
                            syncedTicket = null
                            val current = state.detail?.takeIf { it.ticketId == ticketId } ?: return@update state
                            val closed =
                                current.detail?.let { read ->
                                    read.copy(
                                        ticket =
                                            read.ticket.copy(
                                                status = FeedbackTicketStatus.Closed,
                                                closureReason =
                                                    if (reason == FeedbackReporterCloseReason.Completed) FeedbackClosureReason.Completed else FeedbackClosureReason.NoLongerNeeded,
                                            )
                                    )
                                }
                            syncedTicket = closed?.ticket
                            state.copy(
                                detail = current.copy(detail = closed, closing = false),
                                list = closed?.let { state.list.copy(tickets = state.list.tickets.upserted(it.ticket, null)) } ?: state.list,
                            )
                        }
                        publishListSnapshotIfReady()
                        syncedTicket?.let { onTicketSynced(FeedbackTicketSyncEvent.Closed(it)) }
                        loadTicket(mode = TicketLoad.Refresh)
                    }
                    is FeedbackResult.Failed -> {
                        logger("settings_feedback_tickets_close_failed kind=${result.failure.kind} code=${result.failure.code}")
                        updateDetail(ticketId) { it.copy(closing = false, closeError = result.failure.kind) }
                    }
                }
            }
    }

    fun clearCloseError() {
        updateDetail(mutableState.value.detail?.ticketId ?: return) { it.copy(closeError = null) }
    }

    /**
     * Reads [attachment] and hands it to [onOpened] (image preview viewer for images, or device
     * save/export for non-image files such as diagnostics `.zip`); a failure says so on the page.
     * Keeps [FeedbackTicketDetailState.openingAttachmentId] set while [onOpened] suspends so the
     * row shows loading state and rejects duplicate taps until export completes.
     */
    fun openAttachment(attachment: FeedbackAttachment, onOpened: suspend (FeedbackOpenedAttachment) -> Unit) {
        val detail = mutableState.value.detail ?: return
        val ticketId = detail.ticketId
        val source = detail.ticket?.source
        attachmentJob?.cancel()
        updateDetail(ticketId) { it.copy(openingAttachmentId = attachment.id, attachmentError = false) }
        attachmentJob =
            scope.launch {
                val result = repository.attachment(ticketId, attachment.id, source)
                val stillOpen = mutableState.value.detail?.ticketId == ticketId
                when (result) {
                    is FeedbackResult.Ok -> {
                        try {
                            if (stillOpen) onOpened(FeedbackOpenedAttachment(attachment, result.value))
                        } finally {
                            updateDetail(ticketId) {
                                if (it.openingAttachmentId == attachment.id) it.copy(openingAttachmentId = null) else it
                            }
                        }
                    }
                    is FeedbackResult.Failed -> {
                        logger("settings_feedback_tickets_attachment_failed kind=${result.failure.kind}")
                        updateDetail(ticketId) { it.copy(openingAttachmentId = null, attachmentError = true) }
                    }
                }
            }
    }

    fun dismissAttachmentError() {
        updateDetail(mutableState.value.detail?.ticketId ?: return) { it.copy(attachmentError = false) }
    }

    private fun updateDetail(ticketId: String, transform: (FeedbackTicketDetailState) -> FeedbackTicketDetailState) {
        mutableState.update { state ->
            val detail = state.detail?.takeIf { it.ticketId == ticketId } ?: return@update state
            state.copy(detail = transform(detail))
        }
    }
}

/** Empty merged-list pages (with a next cursor) read on in one load before Load More is left to the person. */
const val FEEDBACK_EMPTY_PAGE_FOLLOW_MAX: Int = 5

/** Web `DEGRADED_RETRY_MAX_MS`. */
const val FEEDBACK_DEGRADED_RETRY_MAX_MILLIS: Long = 60_000L

@OptIn(ExperimentalUuidApi::class)
private fun newFeedbackSubmissionId(): String = Uuid.random().toString()

/** The open ticket's row stays read while its page is open (a refresh may still report it unread). */
private fun List<FeedbackTicket>.withReadTicket(detail: FeedbackTicketDetailState?): List<FeedbackTicket> {
    val openId = detail?.takeIf { it.detail != null }?.ticketId ?: return this
    return map { if (it.id == openId) it.copy(unread = false, unreadCount = 0) else it }
}

/** [ticket]'s row as the detail read it, keeping the list-only latest comment. */
private fun List<FeedbackTicket>.updatedWith(ticket: FeedbackTicket, markRead: Boolean): List<FeedbackTicket> =
    map { row ->
        if (row.id != ticket.id) {
            row
        } else {
            ticket.copy(
                latestComment = ticket.latestComment ?: row.latestComment,
                unread = if (markRead) false else row.unread,
                unreadCount = if (markRead) 0 else row.unreadCount,
            )
        }
    }

/**
 * A ticket changed here (replied to, closed) moves to the top as on the web (FeedbackInbox
 * `upsertTicket`), with [reply] as its latest comment when there is one.
 */
private fun List<FeedbackTicket>.upserted(ticket: FeedbackTicket, reply: FeedbackComment?): List<FeedbackTicket> {
    val previous = firstOrNull { it.id == ticket.id }
    val latest =
        reply?.let { FeedbackLatestComment(it.authorType, it.body, it.createdAt) }
            ?: ticket.latestComment
            ?: previous?.latestComment
    val row = ticket.copy(latestComment = latest, unread = false, unreadCount = 0)
    return listOf(row) + filter { it.id != ticket.id }
}
