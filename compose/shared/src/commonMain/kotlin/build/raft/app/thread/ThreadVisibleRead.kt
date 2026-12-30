package build.raft.app.thread

import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProvenance
import build.raft.app.data.ConversationReadOnSight
import build.raft.app.data.DataResult
import build.raft.app.data.MarkUnreadOutcome
import build.raft.app.data.RaftReadToggleNotice
import build.raft.app.data.leftMarkedUnread
import build.raft.app.data.markUnreadOutcome
import build.raft.app.get
import build.raft.app.model.PerReceiverReadStateChanged
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.threadPayloadOwnerScopeId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val ThreadVisibleReadCoalesceWindowMillis = 2_000L

/**
 * Visible read (the coalesce window, the in-flight follow-up and the deferred retry) and Mark as
 * Unread with its hold, for [SharedThreadStore].
 *
 * The store dispatches into it on its own scope, on the same thread as before; it starts no scope
 * of its own and takes no lock. It owns the read markers and the unread hold; the store resets the
 * markers from `clear()` ([resetReadMarkers]) and opens the visible-read gate from `dispatch`
 * ([showVisibleRead]). The store keeps `deferredReadJob` (clear() cancels it with its other jobs):
 * the deferred retry still launches on the store's scope and is read and written here through
 * [getDeferredReadJob] / [setDeferredReadJob]. [readOnSight] is keyed by the store
 * ([readOnSightOwner]), as before. Store state is only read ([currentState]).
 */
internal class ThreadVisibleRead(
    private val dataSource: SharedThreadDataSource,
    private val scope: CoroutineScope,
    private val diagnosticsLogger: ((String) -> Unit)?,
    private val readCoalesceTimeSource: TimeSource,
    private val readOnSight: ConversationReadOnSight,
    private val readOnSightOwner: Any,
    readToggleNotices: MutableSharedFlow<RaftReadToggleNotice>,
    private val currentState: () -> SharedThreadState,
    private val currentVisiblePayloadOwnerScopeId: () -> String?,
    private val getDeferredReadJob: () -> Job?,
    private val setDeferredReadJob: (Job?) -> Unit,
    /**
     * #raft-architecture:#67: the list follows the latest message (its bottom auto-anchor owns the
     * viewport). Only then does a live append become the visible tail and get read, so only then is
     * the conversation read on sight.
     */
    private val currentViewportFollowsLatest: () -> Boolean = { true },
) {
    private val _readToggleNotices = readToggleNotices

    private var readInFlightMarker: ThreadVisibleReadMarker? = null
    private var pendingReadMarker: ThreadVisibleReadMarker? = null
    private var lastCompletedReadMarker: ThreadVisibleReadMarker? = null
    private var lastCompletedReadAt: TimeMark? = null
    // #raft-architecture:#67: the marker the deferred retry ([deferredReadJob]) will read. It was shown,
    // so leaving the page sends it at once instead of dropping it.
    private var deferredReadMarker: ThreadVisibleReadMarker? = null
    // #raft-architecture:#67: the highest seq a read of this page went out for, per channel. A message
    // past it that @-mentions the viewer is read at once, never held by the coalesce window.
    private var requestedThroughSeq: Pair<String, Long>? = null
    // fb-4440a18c (artin, 1.22.0): whether the page still shows this conversation. The page's
    // visible-read gate only covers its own dispatch; the deferred retry and the queued in-flight
    // follow-up run later, after the page may have been left, covered or backgrounded, and must not
    // mark anything read then. MarkVisibleRead opens it, [SharedThreadIntent.VisibleReadHidden] shuts it.
    private var visibleReadShown: Boolean = true
    // botiverse/slock #11687: the thread this page marked unread. Its visible reads are held while
    // the page shows it (web threadUnreadHold / autoReadHold), so the open page does not read it
    // again at once; leaving the page (a new store) or showing another thread ends the hold, and so
    // does sending in a channel or DM marked here (#16250, [endConversationUnreadHoldOnSend]).
    private var markedUnreadHoldChannelId: String? = null
    // #proj-mobile:#70: the thread whose Mark as Unread was answered 202 (admitted, result unknown). The
    // `read_state:updated` for it decides; it says so (the nothing toast) only while the hold is still on.
    private var pendingMarkUnreadChannelId: String? = null
    /** The store's visible payload owner scope, read at each use. */
    private val visiblePayloadOwnerScopeId: String?
        get() = currentVisiblePayloadOwnerScopeId()

    /** The store's field, read and written at each use. */
    private var deferredReadJob: Job?
        get() = getDeferredReadJob()
        set(value) {
            setDeferredReadJob(value)
        }

    /** `dispatch(MarkVisibleRead)`: opened there, not in the launched read. */
    fun showVisibleRead() {
        visibleReadShown = true
    }

    /** `clear()`: the read markers of the cleared route. */
    fun resetReadMarkers() {
        readInFlightMarker = null
        pendingReadMarker = null
        lastCompletedReadMarker = null
        lastCompletedReadAt = null
        deferredReadMarker = null
        requestedThroughSeq = null
    }

    /**
     * The page stopped showing this conversation (fb-4440a18c): nothing shown after this is read. A
     * read it already queued for what it showed still goes out (#raft-architecture:#67, Tenny): the
     * deferred retry of the coalesce window and the read parked behind one in flight
     * ([pendingReadMarker]) are handed now to the process read coordinator
     * ([SharedThreadDataSource.enqueueVisibleChannelRead]), which saves and sends them on its own scope
     * (#proj-mobile:#722). Sent from this page's scope, a page disposed or cleared right after
     * cancelled them, and the parked one waited for a loop that died with the page. Dropping them left
     * the server's cursor below messages the person saw, an @ on them included, while Activity had
     * shown them read. The store's `clear()` calls this too, before it resets the route, with
     * [sendWithoutCoordinator] false: without a coordinator it drops them, as it did before.
     */
    fun hideVisibleRead(sendWithoutCoordinator: Boolean = true) {
        visibleReadShown = false
        readOnSight.hide(readOnSightOwner)
        val deferred = deferredReadMarker?.takeIf { deferredReadJob?.isActive == true }
        deferredReadJob?.cancel()
        deferredReadJob = null
        deferredReadMarker = null
        val pending = pendingReadMarker
        if (deferred != null || pending != null) {
            diagnosticsLogger?.invoke(
                "thread_read_flush channelId=${(deferred ?: pending)?.channelId.orEmpty()} reason=not_shown " +
                    "deferred=${deferred?.latestMessageId.orEmpty()} pending=${pending?.latestMessageId.orEmpty()}"
            )
        }
        // The newest of the two: the coordinator's read to it covers the other.
        val queued = if (deferred != null && pending != null && pending.isNewerThan(deferred)) pending else deferred ?: pending
        if (queued == null) return
        when (handOffQueuedRead(queued)) {
            QueuedReadHandoff.Enqueued ->
                if (pending?.channelId == queued.channelId) pendingReadMarker = null
            // Not for this route or held unread: the loop would refuse the parked one too.
            QueuedReadHandoff.Refused -> Unit
            // No coordinator (tests, a data source without one): as before, sent from this page.
            QueuedReadHandoff.NoCoordinator ->
                if (deferred != null && sendWithoutCoordinator) scope.launch { sendQueuedRead(deferred) }
        }
    }

    private enum class QueuedReadHandoff { Enqueued, Refused, NoCoordinator }

    /**
     * #proj-mobile:#722: [sendQueuedRead]'s checks, then the read handed to the process read coordinator
     * at once (no suspension), so it no longer depends on this page's scope.
     */
    private fun handOffQueuedRead(marker: ThreadVisibleReadMarker): QueuedReadHandoff {
        if (marker.channelId == markedUnreadHoldChannelId) return QueuedReadHandoff.Refused
        if (marker == lastCompletedReadMarker) return QueuedReadHandoff.Refused
        val authorityState = currentState()
        if (
            authorityState.accessResolution != ThreadAccessResolution.Resolved ||
            !authorityState.writeActionsEnabled
        ) {
            return QueuedReadHandoff.Refused
        }
        val provenance = dataSource.currentReplyCacheProvenance() ?: return QueuedReadHandoff.Refused
        if (visiblePayloadOwnerScopeId != provenance.threadPayloadOwnerScopeId) return QueuedReadHandoff.Refused
        return when (dataSource.enqueueVisibleChannelRead(marker.channelId, marker.latestSeq, provenance)) {
            null -> QueuedReadHandoff.NoCoordinator
            false -> QueuedReadHandoff.Refused
            true -> {
                diagnosticsLogger?.invoke(
                    "thread_read_handoff channelId=${marker.channelId} seq=${marker.latestSeq ?: -1} latest=${marker.latestMessageId}"
                )
                marker.latestSeq?.takeIf { it > 0L }?.let { seq ->
                    val previous = requestedThroughSeq?.takeIf { it.first == marker.channelId }?.second
                    if (previous == null || seq > previous) requestedThroughSeq = marker.channelId to seq
                }
                QueuedReadHandoff.Enqueued
            }
        }
    }

    /** #raft-architecture:#67: the list stopped following the latest message; a live append is not read on sight. */
    fun viewportStoppedFollowingLatest() {
        readOnSight.hide(readOnSightOwner)
    }

    suspend fun markVisibleRead(visibleTailIndex: Int? = null) {
        if (!visibleReadShown) {
            readOnSight.hide(readOnSightOwner)
            diagnosticsLogger?.invoke("thread_read_skip reason=not_shown")
            return
        }
        val authorityState = currentState()
        if (
            authorityState.accessResolution != ThreadAccessResolution.Resolved ||
            !authorityState.writeActionsEnabled
        ) {
            readOnSight.hide(readOnSightOwner)
            diagnosticsLogger?.invoke("thread_read_skip reason=write_authority_closed")
            return
        }
        val expectedProvenance = dataSource.currentReplyCacheProvenance()
        if (expectedProvenance == null || visiblePayloadOwnerScopeId != expectedProvenance.threadPayloadOwnerScopeId) {
            readOnSight.hide(readOnSightOwner)
            return
        }
        val expectedRoute = authorityState.payload.resolveThreadRouteIdentity()
        fun authorityStillCurrent(): Boolean {
            val currentState = currentState()
            return currentState.accessResolution == ThreadAccessResolution.Resolved &&
                currentState.writeActionsEnabled &&
                currentState.payload.resolveThreadRouteIdentity() == expectedRoute &&
                dataSource.isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)
        }
        if (!authorityStillCurrent()) {
            readOnSight.hide(readOnSightOwner)
            return
        }
        val marker = authorityState.payload.visibleReadMarker(visibleTailIndex)
        if (marker == null) {
            readOnSight.hide(readOnSightOwner)
            return
        }
        if (marker.channelId == markedUnreadHoldChannelId) {
            readOnSight.hide(readOnSightOwner)
            diagnosticsLogger?.invoke(
                "thread_read_skip channelId=${marker.channelId} reason=marked_unread_hold latest=${marker.latestMessageId}"
            )
            return
        }
        // Reading another thread here means the person left the one they marked: its hold ends.
        markedUnreadHoldChannelId = null
        pendingMarkUnreadChannelId = null
        // Read on sight only at the live tail: scrolled up, a live append is not read (task #232),
        // so Activity must count it as the server does. Nor is the end of a window that stops short of the
        // conversation's newest message its live tail (#wg-mobile-sync:#582).
        // Update readOnSight atomically instead of calling hide() at entry: a transient hide/show
        // while staying at the tail synchronously fires leftListeners and falsely drops held
        // arrival reads as `missed_messages` during brief live gap-fills (#raft-architecture:#81).
        if (
            !authorityState.payload.canLoadMoreAfter &&
            (visibleTailIndex == null || authorityState.payload.visibleReadMarker(null) == marker) &&
            currentViewportFollowsLatest()
        ) {
            readOnSight.show(readOnSightOwner, marker.channelId) { readOnSightThrough(marker.channelId) }
        } else {
            readOnSight.hide(readOnSightOwner)
        }
        // #raft-architecture:#67: a newly shown message that @-mentions the viewer (a task's assignment
        // receipt, which the unread does not count) is read now: the server keeps the @ until the read
        // cursor passes it, and a coalesced read could still be lost or late.
        val mentionsViewer =
            authorityState.payload.mentionsUserThrough(
                marker = marker,
                afterSeq = requestedThroughSeq?.takeIf { it.first == marker.channelId }?.second,
                userId = expectedProvenance.principalId
            )
        if (!mentionsViewer && marker.wasRecentlyMarkedRead()) {
            // Task #19 (Hands 2aa74345): the window only coalesces. A marker NEWER than the completed one
            // (a message that arrived, or a stand-in replaced by the network page, right after the last
            // read) must still be marked once the window ends: nothing else re-runs the visible read while
            // the user just stays on the page, and the conversation kept one unread forever.
            val deferMs = if (marker != lastCompletedReadMarker) readCoalesceRemainingMillis() else null
            diagnosticsLogger?.invoke(
                "thread_read_skip channelId=${marker.channelId} reason=recently_marked latest=${marker.latestMessageId}" +
                    (deferMs?.let { " deferredMs=$it" } ?: "")
            )
            // #proj-mobile:#722: a read already deferred for a newer message the person was shown (they
            // scrolled up within the window, so this marker is an older tail) is kept, not replaced:
            // replacing it left the newest shown messages unread on the server until a return to the bottom.
            val newerDeferred =
                deferredReadMarker?.takeIf { deferredReadJob?.isActive == true && it.isNewerThan(marker) }
            if (deferMs != null && newerDeferred != null) {
                diagnosticsLogger?.invoke(
                    "thread_read_skip channelId=${marker.channelId} reason=newer_deferred " +
                        "latest=${marker.latestMessageId} deferred=${newerDeferred.latestMessageId}"
                )
                return
            }
            if (deferMs != null) {
                deferredReadJob?.cancel()
                deferredReadMarker = marker
                deferredReadJob =
                    scope.launch {
                        delay(deferMs)
                        // Only the marker the user was shown: anything that changed since (a newer message
                        // while the page went to the background, older rows shifting the index) is owned by
                        // the page's own next visible-read dispatch, never marked from here unseen.
                        if (deferredReadMarker == marker) deferredReadMarker = null
                        if (currentState().payload.visibleReadMarker(visibleTailIndex) == marker) {
                            markVisibleRead(visibleTailIndex)
                        } else {
                            diagnosticsLogger?.invoke(
                                "thread_read_skip channelId=${marker.channelId} reason=deferred_marker_changed " +
                                    "latest=${marker.latestMessageId}"
                            )
                        }
                    }
            }
            return
        }
        sendRead(marker, expectedProvenance, ::authorityStillCurrent)
    }

    /** How far a message of [channelId] that arrives here is read ([ConversationReadOnSight.readThrough]). */
    private fun readOnSightThrough(channelId: String): Long? =
        currentState().payload.takeIf { it.cacheThreadId() == channelId }?.let { payload ->
            payload.missedAfterSeq ?: if (payload.canLoadMoreAfter) payload.newestServerSeqOrNull() else null
        }

    /**
     * #raft-architecture:#67: a read the page queued for what it showed (the coalesce window's deferred
     * marker), sent after the page was left. Only for the route it was queued on, and never for a
     * conversation the person marked unread since.
     */
    private suspend fun sendQueuedRead(marker: ThreadVisibleReadMarker) {
        if (marker.channelId == markedUnreadHoldChannelId) return
        if (marker == lastCompletedReadMarker) return
        val authorityState = currentState()
        if (
            authorityState.accessResolution != ThreadAccessResolution.Resolved ||
            !authorityState.writeActionsEnabled
        ) {
            return
        }
        val expectedProvenance = dataSource.currentReplyCacheProvenance() ?: return
        if (visiblePayloadOwnerScopeId != expectedProvenance.threadPayloadOwnerScopeId) return
        val expectedRoute = authorityState.payload.resolveThreadRouteIdentity()
        fun authorityStillCurrent(): Boolean {
            val currentState = currentState()
            return currentState.accessResolution == ThreadAccessResolution.Resolved &&
                currentState.writeActionsEnabled &&
                currentState.payload.resolveThreadRouteIdentity() == expectedRoute &&
                dataSource.isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)
        }
        if (!authorityStillCurrent()) return
        sendRead(marker, expectedProvenance, ::authorityStillCurrent)
    }

    private suspend fun sendRead(
        marker: ThreadVisibleReadMarker,
        expectedProvenance: ReplyCacheProvenance,
        authorityStillCurrent: () -> Boolean,
    ) {
        if (readInFlightMarker != null) {
            // The newest marker waits; one queued earlier for a newer message is not replaced by an older one.
            pendingReadMarker = pendingReadMarker?.takeIf { it.isNewerThan(marker) } ?: marker
            diagnosticsLogger?.invoke(
                "thread_read_skip channelId=${marker.channelId} reason=in_flight latest=${marker.latestMessageId}"
            )
            return
        }

        var nextMarker: ThreadVisibleReadMarker? = marker
        while (nextMarker != null) {
            // A follow-up queued while the previous read was in flight was shown when it was queued: it
            // goes out even if the page was left since (#raft-architecture:#67), but only for this route.
            if (!authorityStillCurrent()) {
                pendingReadMarker = null
                return
            }
            val current = nextMarker
            pendingReadMarker = null
            readInFlightMarker = current
            current.latestSeq?.takeIf { it > 0L }?.let { seq ->
                val previous = requestedThroughSeq?.takeIf { it.first == current.channelId }?.second
                if (previous == null || seq > previous) requestedThroughSeq = current.channelId to seq
            }
            val startedAt = TimeSource.Monotonic.markNow()
            diagnosticsLogger?.invoke(
                "thread_read_start channelId=${current.channelId} latest=${current.latestMessageId}"
            )
            try {
                val result =
                    dataSource.markVisibleChannelRead(
                        current.channelId,
                        current.latestSeq,
                        expectedProvenance = expectedProvenance
                    )
                if (
                    authorityStillCurrent() &&
                    (result is DataResult.Content || result is DataResult.Empty)
                ) {
                    lastCompletedReadMarker = current
                    lastCompletedReadAt = readCoalesceTimeSource.markNow()
                }
                diagnosticsLogger?.invoke(
                    "thread_read_result channelId=${current.channelId} result=${result.threadDiagnosticsResult()} " +
                        "mode=${if (current.latestSeq != null && current.latestSeq > 0L) "seq" else "all"} " +
                        "seq=${current.latestSeq ?: -1} latest=${current.latestMessageId} " +
                        "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                )
            } finally {
                readInFlightMarker = null
            }
            val pending = pendingReadMarker
            nextMarker =
                if (pending != null && pending != current && pending != lastCompletedReadMarker) {
                    pending
                } else {
                    pendingReadMarker = null
                    null
                }
        }
    }

    /**
     * botiverse/slock #11687 (web threadUnreadHold.markOpenThreadUnread): the hold starts before the
     * write, so no visible read of this page goes out after it; a read still queued is dropped. The
     * answer is read as the Activity row reads it ([markUnreadOutcome]): Counted / Marked keep the
     * hold; Nothing to mark says so (the Activity toast) and, like a failed write, ends the hold, as
     * nothing was marked. A 202 (Pending, #proj-mobile:#70) keeps the hold with no toast until the
     * `read_state:updated` for the thread answers ([resolvePendingMarkUnread]).
     */
    suspend fun markThreadUnread(threadChannelId: String) {
        val channelId = threadChannelId.trim().takeIf { it.isNotBlank() } ?: return
        // botiverse/slock #14222: a followed thread marked from a channel's list is not the one this
        // page shows: the same write with no hold (web markThreadUnreadFromThread), so the page's
        // own reads (and a hold on its conversation) go on as before.
        val holds = channelId == currentState().payload.cacheThreadId()
        if (holds) {
            markedUnreadHoldChannelId = channelId
            readOnSight.hide(readOnSightOwner)
            pendingMarkUnreadChannelId = null
            deferredReadJob?.cancel()
            deferredReadJob = null
            if (pendingReadMarker?.channelId == channelId) pendingReadMarker = null
            deferredReadMarker = null
            lastCompletedReadMarker = null
            lastCompletedReadAt = null
            if (requestedThroughSeq?.first == channelId) requestedThroughSeq = null
        }
        val result = dataSource.markThreadChannelUnread(channelId)
        val outcome = (result as? DataResult.Content)?.data?.markUnreadOutcome()
        diagnosticsLogger?.invoke(
            "thread_mark_unread channelId=$channelId result=${result.threadDiagnosticsResult()} " +
                "outcome=${outcome?.name ?: "none"}"
        )
        if (outcome == MarkUnreadOutcome.Counted || outcome == MarkUnreadOutcome.Marked) return
        if (outcome == MarkUnreadOutcome.Pending) {
            if (markedUnreadHoldChannelId == channelId) pendingMarkUnreadChannelId = channelId
            return
        }
        if (markedUnreadHoldChannelId == channelId) markedUnreadHoldChannelId = null
        if (outcome == MarkUnreadOutcome.NothingToMark) {
            _readToggleNotices.tryEmit(RaftReadToggleNotice.MarkUnreadNothing)
        }
    }

    /**
     * botiverse/slock #14222: the conversation this page shows (its timeline channel), marked unread
     * and held as [markThreadUnread] holds an open thread (web messageStore.markUnread keeps it
     * unread while the person stays in it).
     */
    suspend fun markConversationUnread() {
        val payload = currentState().payload
        if (payload.surfaceKind == RaftThreadSurfaceKind.ReplyThread) return
        val channelId = payload.cacheThreadId() ?: return
        markThreadUnread(channelId)
    }

    /**
     * botiverse/slock #16250 (web messageStore.sendMessage forgetManualUnread): a message the person
     * sends from this page into the channel or DM they marked unread here ends that hold. It ends as
     * the send starts, whatever its answer, as web forgets the mark before its request: their own
     * message reads the conversation and later ones are read on sight again. A reply thread's hold
     * stays, as web's thread hold (threadUnreadHold) is not ended by a reply.
     */
    fun endConversationUnreadHoldOnSend(payload: RaftThreadScreenPayload) {
        if (payload.surfaceKind == RaftThreadSurfaceKind.ReplyThread) return
        val channelId = markedUnreadHoldChannelId?.takeIf { it == payload.cacheThreadId() } ?: return
        markedUnreadHoldChannelId = null
        pendingMarkUnreadChannelId = null
        diagnosticsLogger?.invoke("thread_mark_unread_hold_end channelId=$channelId reason=sent")
    }

    /**
     * #proj-mobile:#70 (Tenny): the `read_state:updated` that answers a 202 Mark as Unread. Marked (a
     * count or the mark) keeps the hold; not marked reads as a 200 nothing to mark (the toast, the
     * hold ends), but only while the person is still on the thread (the hold is on). Once they left,
     * the event only updates the state, with no toast.
     */
    fun resolvePendingMarkUnread(event: PerReceiverReadStateChanged, sessionServerId: String?) {
        val channelId = pendingMarkUnreadChannelId ?: return
        if (event.serverId != null && !sessionServerId.isNullOrBlank() && event.serverId?.value != sessionServerId) return
        val scope = event.scopes.lastOrNull { it.scopeId.value == channelId } ?: return
        pendingMarkUnreadChannelId = null
        val marked = scope.leftMarkedUnread()
        val stillThere = markedUnreadHoldChannelId == channelId
        diagnosticsLogger?.invoke(
            "thread_mark_unread_pending_resolved channelId=$channelId marked=$marked stillThere=$stillThere"
        )
        if (marked || !stillThere) return
        markedUnreadHoldChannelId = null
        _readToggleNotices.tryEmit(RaftReadToggleNotice.MarkUnreadNothing)
    }

    /** Time left in the coalesce window of the last completed read (at least 1 ms). */
    private fun readCoalesceRemainingMillis(): Long {
        val ageMs = lastCompletedReadAt?.elapsedNow()?.inWholeMilliseconds ?: 0L
        return (ThreadVisibleReadCoalesceWindowMillis - ageMs).coerceAtLeast(1L)
    }

    private fun ThreadVisibleReadMarker.isNewerThan(other: ThreadVisibleReadMarker): Boolean {
        if (channelId != other.channelId) return false
        val seq = latestSeq ?: return false
        val otherSeq = other.latestSeq ?: return false
        return seq > otherSeq
    }

    private fun ThreadVisibleReadMarker.wasRecentlyMarkedRead(): Boolean {
        val completed = lastCompletedReadMarker ?: return false
        if (completed.channelId != channelId) return false
        if (completed == this) return true
        val completedAt = lastCompletedReadAt ?: return false
        val ageMs = completedAt.elapsedNow().inWholeMilliseconds
        return ageMs in 0L until ThreadVisibleReadCoalesceWindowMillis
    }
}
