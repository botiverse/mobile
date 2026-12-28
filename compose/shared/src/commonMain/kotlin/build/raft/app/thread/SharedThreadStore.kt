package build.raft.app.thread

import build.raft.app.thread.ThreadRealtimeFolding.InFlightRealtimeFold
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.threadPayloadOwnerScopeId
import build.raft.app.traceId
import build.raft.app.data.CanonicalChannelEntity
import build.raft.app.data.ChannelEntityPatch
import build.raft.app.data.ChannelPendingPatchOverlay
import build.raft.app.data.ConversationReadOnSight
import build.raft.app.data.SharedChannelEntityStore
import build.raft.app.data.raftConversationReadOnSight
import build.raft.app.data.DataResult
import build.raft.app.data.EmptyReason
import build.raft.app.data.appendSharedThreadSentMessageFromPage
import build.raft.app.data.RaftReadToggleNotice
import build.raft.app.data.MessageMutationSummary
import build.raft.app.data.InboxFetchReason
import build.raft.app.data.MviStaleToken
import build.raft.app.data.ProcessRaftHostNetworkState
import build.raft.app.data.RaftFreshnessEvent
import build.raft.app.data.RaftFreshnessGate
import build.raft.app.data.RaftFreshnessSignal
import build.raft.app.data.RaftFreshnessTrigger
import build.raft.app.data.SharedForegroundLoadGate
import build.raft.app.data.SharedForegroundThreadKey
import build.raft.app.data.raftForegroundGateNowMillis
import build.raft.app.data.realtime.RaftRealtimeConnectionCauses
import build.raft.app.data.ThreadActionCard
import build.raft.app.data.ThreadPendingSendDrainer
import build.raft.app.data.ThreadPendingSendJournal
import build.raft.app.data.ThreadPendingSendJournalDrainStore
import build.raft.app.data.ThreadMessagesPage
import build.raft.app.data.ThreadReplySummariesSnapshot
import build.raft.app.data.ThreadSnapshot
import build.raft.app.data.hasUnmodeledLocalSendMetadata
import build.raft.app.data.map
import build.raft.app.data.toAuthoritativeReplySnapshots
import build.raft.app.data.toDomainAttachment
import build.raft.app.data.toMessageDelegatedBy
import build.raft.app.data.toMessageMentions
import build.raft.app.data.realtime.RealtimeVisibleStreamGapRequest
import build.raft.app.get
import build.raft.app.isConversationAccessLost
import build.raft.app.isPendingSendEquivalentTo
import build.raft.app.isValidPendingSendRoute
import build.raft.app.messages
import build.raft.app.model.ChannelId
import build.raft.app.model.MessageId
import build.raft.app.model.RealtimeEvent
import build.raft.app.model.ServerId
import build.raft.app.network.sync.CanonicalMessageV2ThreadJoinConfirmed
import build.raft.app.network.sync.MessageSyncScopeChangeReason
import build.raft.app.network.sync.ReplyPreview
import build.raft.app.network.sync.SyncCoreLocalMessageWrite
import build.raft.app.network.sync.SyncCoreLocalMessageWriteCoordinator
import build.raft.app.network.sync.SyncCoreLocalWriteOwner
import build.raft.app.network.sync.SyncScopeKey
import build.raft.messagesync.core.ScopeGapFetchPlan
import build.raft.messagesync.core.ViewportGapRequest
import build.raft.app.network.sync.ThreadDurableReplyParent
import build.raft.app.network.sync.ThreadDurableEnterTicket
import build.raft.app.network.sync.ThreadDurableEnteredPage
import build.raft.app.network.sync.ThreadDurableRequestStamp
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesAuthoritativeSnapshot
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesScopeIdentity
import build.raft.app.network.sync.ThreadRepliesSyncHost
import build.raft.app.network.sync.ThreadReplyScopeProjection
import build.raft.app.resolve
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.strictProjectionDiagnosticsLogger
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import build.raft.app.RaftTaskConversationChannelKind
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProducerContext
import build.raft.app.ReplyCacheProvenance
import build.raft.app.ReplyCacheProvenanceStaleCode
import build.raft.app.ThreadRouteIdentity
import build.raft.app.canRetainThreadPageFor
import build.raft.app.isCurrentOrSuccessorForLocalSend
import build.raft.app.normalizedThreadChannelKind
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

private const val SharedThreadFirstFrameDelayMillis = 16L
internal const val DurableFirstFrameVisibleViewportWindow = 16

private fun RaftThreadScreenPayload.partitionDurableFirstFrameViewport(
    focusedMessageId: String?,
): Pair<RaftThreadScreenPayload, RaftThreadScreenPayload?> {
    if (messages.size <= DurableFirstFrameVisibleViewportWindow) {
        return this to null
    }
    val cleanFocusId = focusedMessageId?.trim()?.takeIf { it.isNotEmpty() }
    val focusIndex =
        if (cleanFocusId != null) {
            messages.indexOfFirst { it.id == cleanFocusId }
        } else {
            -1
        }
    val (visibleStart, visibleEndExclusive) =
        if (focusIndex >= 0) {
            val half = DurableFirstFrameVisibleViewportWindow / 2
            val start = (focusIndex - half).coerceIn(0, messages.size - DurableFirstFrameVisibleViewportWindow)
            start to (start + DurableFirstFrameVisibleViewportWindow)
        } else {
            (messages.size - DurableFirstFrameVisibleViewportWindow) to messages.size
        }
    val visibleMessages = messages.subList(visibleStart, visibleEndExclusive)
    val offscreenMessages =
        buildList(messages.size - visibleMessages.size) {
            if (visibleStart > 0) addAll(messages.subList(0, visibleStart))
            if (visibleEndExclusive < messages.size) addAll(messages.subList(visibleEndExclusive, messages.size))
        }
    val visiblePayload = copy(messages = visibleMessages)
    val offscreenPayload = copy(messages = offscreenMessages, originMessage = null)
    return visiblePayload to offscreenPayload
}

/**
 * Hands 4b6ccb0d: how long after a confirmed send the durable frame is checked for it. Long enough for the
 * realtime echo to reach a continuous window (then nothing is fetched), short enough to land before a page close.
 */

/**
 * Task #390: on a memory-miss entry the store waits at most this long for the entered-scope
 * baseline load ([SharedThreadStore.start] step 4) to finish before asking the durable
 * last-known reader for the first frame. When the load committed inside the window the disk
 * read returns the just-written snapshot and the first frame is the content itself instead of
 * a loading shell that is replaced a beat later. This is a wait bound only, not a requirement:
 * a timeout (or a load that committed nothing) falls back to today's behaviour — loading shell
 * or an older durable frame, then the refresh result. The load keeps running past the timeout;
 * nothing it wrote is rolled back.
 */
private const val ThreadInitialAccessLookupTimeoutMillis = 1_000L
/**
 * A reply thread whose parent write authority is still Resolving / Unknown this long after the
 * initial access pass reads the parent conversation itself (`GET /channels/:id`) instead of
 * waiting for a directory row that may never arrive (an agent's Lounge is in no list).
 */
private const val ReplyParentAuthorityFallbackDelayMillis = 4_000L

/**
 * Bounded silent retry delays when a canonical thread load fails transiently (or returns without
 * covering a truncated Activity preview) while a shown message still has
 * [RaftThreadMessageItem.activityPreviewTruncated] = true.
 */
internal val SharedThreadActivityPreviewSilentRetryDelaysMillis: List<Long> = listOf(1_500L, 3_000L)

internal class SharedThreadStore(
    private val dataSource: SharedThreadDataSource,
    private val scope: CoroutineScope,
    private val diagnosticsLogger: ((String) -> Unit)? = null,
    initialPayload: RaftThreadScreenPayload = RaftThreadScreenPayload(),
    private val beforeFocusedOriginCommit: (suspend (RaftThreadScreenPayload) -> Unit)? = null,
    private val afterRefreshLoadingStateApplied: (suspend (RaftThreadScreenPayload) -> Unit)? = null,
    private val threadRepliesSyncHost: ThreadRepliesSyncHost = ThreadRepliesSyncHost(),
    // task #243: the initial-access lookup deadline as an injectable SIGNAL rather than a bare
    // duration. Production keeps the wall clock; a test can hand in a barrier it completes
    // itself, so the timeout branch is reached because the test said so - not because a second
    // of real time happened to elapse on a loaded runner. A shorter duration was deliberately
    // NOT used: that shrinks the flake window instead of removing the nondeterminism.
    // ⚠️ Invoked once per resolution attempt (launchInitialAccessResolution cancels and relaunches),
    // so an injected implementation must be safe to call repeatedly. A one-shot CompletableDeferred
    // parks the first attempt and then completes instantly for every attempt after it.
    private val initialAccessLookupDeadline: suspend () -> Unit = {
        delay(ThreadInitialAccessLookupTimeoutMillis)
    },
    // How long a reply thread's parent write authority may stay undetermined (Resolving /
    // Unknown) before the store reads the parent itself. Injectable for the same reason as
    // [initialAccessLookupDeadline]; invoked once per route open.
    private val replyParentAuthorityFallbackDelay: suspend () -> Unit = {
        delay(ReplyParentAuthorityFallbackDelayMillis)
    },
    // task #41: the clock of the visible-read coalesce window. Its deferred retry is a `delay`, so a
    // virtual-time test hands in the scheduler's time source to keep the window and the retry on
    // one clock; production keeps the monotonic wall clock.
    private val readCoalesceTimeSource: TimeSource = TimeSource.Monotonic,
    /**
     * Where this page says which conversation it reads on sight (shown, at its live tail, reads
     * not held): Activity counts no unread for a live message only there.
     */
    private val readOnSight: ConversationReadOnSight = raftConversationReadOnSight,
    /**
     * #proj-mobile:#265: grace window before revealing [ThreadLoadingState] while an initial
     * load has no renderable content yet. Injectable for tests; production uses
     * [ThreadInitialLoadingRevealDelayMs].
     */
    private val initialLoadingRevealDelayMillis: Long = ThreadInitialLoadingRevealDelayMs,
    /** Process-wide freshness signal (#wg-mobile-feedback:#274 Phase 2). */
    private val freshness: Flow<RaftFreshnessEvent> = RaftFreshnessSignal.events,
    private val freshnessNowMillis: () -> Long = ::raftForegroundGateNowMillis,
    private val freshnessLiveConnectionToken: (serverId: String) -> Long? =
        RaftRealtimeConnectionCauses::liveConnectionToken,
    private val resolvedQuotesStore: build.raft.app.data.SharedResolvedQuotesStore? = null,
    private val localMessageWriteCoordinator: SyncCoreLocalMessageWriteCoordinator? = null,
    private val projectionDispatcher: CoroutineDispatcher? = null,
    private val activityPreviewSilentRetryDelaysMillis: List<Long> = SharedThreadActivityPreviewSilentRetryDelaysMillis,
    private val isNetworkAvailable: () -> Boolean = { ProcessRaftHostNetworkState.online.value },
    private val channelEntityStore: SharedChannelEntityStore? = null,
) {
    private val freshnessLock = SynchronizedObject()
    private val freshnessGate =
        RaftFreshnessGate(
            foreground = false,
            reconnect = true,
            nowMillis = freshnessNowMillis,
            trackOutcome = true,
            liveConnectionToken = freshnessLiveConnectionToken,
        )
    private var freshnessObserveJob: Job? = null
    private var freshnessCatchUpJob: Job? = null
    private var channelMetadataObserveJob: Job? = null
    private var freshnessServerId: String? = null
    private var freshnessActive: Boolean = false
    private var freshnessCatchUpInFlight: Boolean = false
    private val _freshnessCatchUpInFlight = MutableStateFlow(false)
    /** True while a reconnect or foreground freshness catch-up is in flight (#proj-mobile:#653). */
    val freshnessCatchUpInFlightFlow: StateFlow<Boolean> = _freshnessCatchUpInFlight.asStateFlow()
    private var onFreshnessCatchUpTriggered: ((RaftFreshnessTrigger, String) -> Unit)? = null

    private data class SyncCoreRepliesObserverBinding(
        val provenance: ReplyCacheProvenance,
        val page: ThreadRepliesPageIdentity,
    )

    private val syncCoreRepliesObserverLock = SynchronizedObject()
    private var syncCoreRepliesObserverJob: Job? = null
    private var syncCoreRepliesObserverBinding: SyncCoreRepliesObserverBinding? = null
    private var syncCoreRepliesObserverEpoch: Long = 0L
    private var syncCoreRepliesObserverCleared: Boolean = false

    private val readStateProjection = ThreadReadStateProjection()
    // task #387: seed the first frame from the in-memory reply cache synchronously, so a warm
    // channel entry renders content immediately instead of flashing the loading shell for the
    // ~one frame the async Start intent needs to reach the same cache. Only the memory cache is
    // consulted here (all synchronous); the durable last-known frame stays with start(), which
    // re-runs the full seed chain right after and converges to the same payload.
    private val _state =
        MutableStateFlow(SharedThreadState(payload = initialPayload).synchronizeTimelineAndReplies())
    val state: StateFlow<SharedThreadState> = _state.asStateFlow()
    /** Channel name/description updates from the thread page; see [ThreadChannelProfileUpdater]. */
    private val channelProfileUpdater =
        ThreadChannelProfileUpdater(
            dataSource = dataSource,
            diagnosticsLogger = diagnosticsLogger,
            currentState = { _state.value },
            currentRouteStaleToken = { routeStaleToken },
            reduceState = ::reduceState,
            reducePayloadPatch = ::reducePayloadPatch,
            onProfileCommitted = { canonical ->
                val targetServerId = activeChannelEntityServerId()?.let(::ServerId)
                if (targetServerId != null) {
                    channelEntityStore?.applyPatch(
                        serverId = targetServerId,
                        channelId = canonical.channelId,
                        patch =
                            ChannelEntityPatch(
                                name = canonical.name,
                                description = canonical.description,
                                updateDescription = true,
                            ),
                    )
                }
            },
        )

    fun payloadFlow(): Flow<RaftThreadScreenPayload> =
        state
            .map { threadState -> threadState.payload.withoutThreadTimelineContent() }
            .distinctUntilChanged()

    fun renderSliceFlow(): Flow<SharedThreadRenderSlice> =
        state
            .map { threadState -> threadState.toRenderSlice() }
            .distinctUntilChanged()

    fun timelineSliceFlow(): Flow<ThreadTimelineSlice> =
        state
            .map { threadState -> threadState.timelineSlice }
            .distinctUntilChanged()

    /** Tenny rule 2 leave signal (see [SharedThreadState.conversationAccessLost]). */
    fun conversationAccessLostFlow(): Flow<Boolean> =
        state
            .map { threadState -> threadState.conversationAccessLost }
            .distinctUntilChanged()

    fun replyMetadataFlow(): Flow<Map<String, ThreadReplyMetadata>> =
        state
            .map { threadState -> threadState.replyMetadataByParentId }
            .distinctUntilChanged()

    fun highlightedMentionsFlow(): Flow<Set<String>> =
        state
            .map { threadState -> threadState.highlightedMentions }
            .distinctUntilChanged()

    fun unreadThreadParentsFlow(): Flow<Map<String, ThreadUnreadThreadParent>> =
        state
            .map { threadState -> threadState.unreadThreadParents }
            .distinctUntilChanged()

    fun unreadThreadJumpFocusNonceFlow(): Flow<Int> =
        state
            .map { threadState -> threadState.unreadThreadJumpFocusNonce }
            .distinctUntilChanged()

    fun unreadThreadJumpLoadingFlow(): Flow<Boolean> =
        state
            .map { threadState -> threadState.unreadThreadJumpLoading }
            .distinctUntilChanged()

    fun entryUnreadLatchFlow(): Flow<ThreadEntryUnreadLatch?> =
        state
            .map { threadState -> threadState.entryUnreadLatch }
            .distinctUntilChanged()

    // Event-driven drainer for durably journaled pending sends. Resends reuse the journaled
    // randomId so a request that committed server-side before its response was lost is deduped
    // by the server rather than duplicated; row fencing stays with the journal's exact
    // provenance/route partition.
    private val pendingSendDrainer: ThreadPendingSendDrainer? =
        dataSource.pendingSendJournalOrNull()?.let { journal ->
            ThreadPendingSendDrainer(
                drainStore = ThreadPendingSendJournalDrainStore(journal),
                scope = scope,
                provenanceResolver = { dataSource.currentReplyCacheProvenance() },
                routeResolver = { _state.value.payload.resolveThreadRouteIdentity() },
                send = { context ->
                    dataSource.sendMessage(
                        context.channelId,
                        context.body,
                        context.asTask,
                        context.attachmentIds,
                        context.randomId,
                        context.mentions,
                    )
                },
                onSent = { localId, page, provenance, route ->
                    accept(
                        SharedThreadIntent.ReplaceLocalSendWithSentPage(
                            localId,
                            page,
                            provenance,
                            route,
                        )
                    )
                    publishDrainedSendConfirmedToSyncCore(localId, page, provenance, route)
                },
                onRowFailed = { localId, provenance, route, errorCode, errorMessage ->
                    emitLocalSendFailureProjection(
                        messageId = localId,
                        errorCode = errorCode,
                        errorMessage = errorMessage,
                        expectedProvenance = provenance,
                        expectedRoute = route,
                    )
                },
                logger = { message -> diagnosticsLogger?.invoke(message) },
            )
        }

    internal fun triggerPendingSendDrain(reason: String) {
        pendingSendDrainer?.trigger(reason)
    }

    private var loadJob: Job? = null
    // #proj-mobile:#265: grace-delay timer before revealing the loading indicator on initial opens.
    private val loadingRevealLock = SynchronizedObject()
    private var loadingRevealJob: Job? = null
    private var loadingRevealGeneration: Long = 0L
    private var loadingRevealElapsedGeneration: Long = -1L
    // Foreground priority lease for this page's first-content load (see [SharedForegroundLoadGate]).
    private val foregroundLoadLeaseLock = SynchronizedObject()
    private var foregroundLoadLease: SharedForegroundLoadGate.Lease? = null
    // The authority-verified producer context captured by this store's own [start], exposed for
    // frame-1 seeding when `ensureStarted()` completes inline (fail-closed null if it suspended).
    private val initialProducerContextLock = SynchronizedObject()
    private var initialProducerContextRef: ReplyCacheProducerContext? = null

    internal fun currentInitialProducerContext(): ReplyCacheProducerContext? =
        synchronized(initialProducerContextLock) { initialProducerContextRef }
    /** Message storage Phase 2b: the durable write of the last refresh's own page (a context page write waits for it). */
    private var threadJoinCatchUpJob: Job? = null
    /** Unified Message Sync Engine Phase 2a: reactive scope observer job (strictly behind mobile_unified_message_store_v0). */
    private var unifiedScopeObserverJob: Job? = null
    private var pendingSendJournalObserverJob: Job? = null
    private val dismissedLocalSendIdsLock = SynchronizedObject()
    private val dismissedLocalSendIds = mutableSetOf<String>()
    private var secondaryTimelineRefreshJob: Job? = null
    private var focusedOriginHydrationJob: Job? = null
    private var durableFirstFrameEnrichmentJob: Job? = null
    private var initialAccessResolutionJob: Job? = null
    // The bounded parent-authority fallback of the current route (see [ThreadAccessResolver.launchReplyParentAuthorityFallback]).
    private var replyParentAuthorityFallbackJob: Job? = null
    // A positive parent-directory hint that arrived before the access passes it needs had run; it
    // is applied once they have (see [applyParentDirectoryHint]) instead of being lost.
    private var deferredParentDirectoryHintJob: Job? = null
    private var cappedRefreshFollowUpJob: Job? = null
    private var activityPreviewRetryJob: Job? = null
    private var appForeground: Boolean = true
    private var homeContextHydrationJob: Job? = null
    private var taskConversationTitleJob: Job? = null
    private var taskConversationTitleJobKey: String? = null
    private var backgroundMembersHydrationJob: Job? = null
    // Task #19: a newer marker coalesced away by the window is re-tried when the window ends.
    private var deferredReadJob: Job? = null
    private val _readToggleNotices = MutableSharedFlow<RaftReadToggleNotice>(extraBufferCapacity = 4)

    /** One-shot Mark as Unread notices (Nothing to mark), shown by the page as a toast. */
    val readToggleNotices: SharedFlow<RaftReadToggleNotice> = _readToggleNotices.asSharedFlow()

    /**
     * Visible read and Mark as Unread for this page; see [ThreadVisibleRead]. [deferredReadJob] stays
     * here (clear() cancels it with the other jobs); [readOnSight] is still owned by this store (it
     * stays the owner key).
     */
    private val threadVisibleRead =
        ThreadVisibleRead(
            dataSource = dataSource,
            scope = scope,
            diagnosticsLogger = diagnosticsLogger,
            readCoalesceTimeSource = readCoalesceTimeSource,
            readOnSight = readOnSight,
            readOnSightOwner = this,
            readToggleNotices = _readToggleNotices,
            currentState = { _state.value },
            currentVisiblePayloadOwnerScopeId = { visiblePayloadOwnerScopeId },
            getDeferredReadJob = { deferredReadJob },
            setDeferredReadJob = { deferredReadJob = it },
            currentViewportFollowsLatest = { viewportFollowsLatest },
        )
    private val _jumpFailures = MutableSharedFlow<ThreadJumpFailure>(extraBufferCapacity = 4)

    /**
     * One-shot: a jump to a message that had to load the messages around it ([jumpToMessage]) could
     * not load them. The page shows the error toast (with the failed request's trace ID) and offers
     * the jump again. A jump replaced by a newer one, or by leaving the conversation, is not a failure.
     */
    val jumpFailures: SharedFlow<ThreadJumpFailure> = _jumpFailures.asSharedFlow()

    /** [jumpToLatest] is loading the canonical tail: a second call while it does starts no second request. */
    private var latestJumpInFlight = false

    /** The target of the non-pill jump loading around it now ([jumpToMessageOutsidePill]): a repeat tap is ignored. */
    private var messageJumpInFlightTarget: String? = null
    private var lastRoutePayload: RaftThreadScreenPayload? = null
    /**
     * Hands 7e198cab: the local frame an anchored open did not show because it lacks the anchor
     * (see `thread_start_anchor_pending`). Only a failed main load shows it, as before; any
     * canonical answer replaces it. Reset per route.
     */
    private var anchorPendingStandIn: RaftThreadScreenPayload? = null
    private var visiblePayloadOwnerScopeId: String? = null
    // #proj-mobile:#437: pre-read unread fallback captured before Frame 1 commits / MarkVisibleRead runs.
    @kotlin.concurrent.Volatile private var markVisibleReadDispatchedForRoute: Boolean = false
    @kotlin.concurrent.Volatile private var preReadFallbackUnreadForRoute: Int? = null
    // #proj-mobile:#646: pre-read unread latch for the floating "↑ N unread" jump pill on latest-open visits.
    private var entryVisitGeneration: Long = 0L
    private var preReadSeedForVisit: ThreadPreReadUnreadSeed = ThreadPreReadUnreadSeed()
    private var preReadOpenedAtLatestForVisit: Boolean = false
    private var entryWitnessSettledForVisit: Boolean = false
    private var routeStaleToken = MviStaleToken.Initial
    private var routeStaleTokenValue = MviStaleToken.Initial.value
    private var nextThreadRepliesRebaselineGeneration: Long = 0L
    /**
     * What loads after the main content; see [ThreadSecondaryHydration]. It owns [firstContentReadyRouteKey]
     * and [pendingAuxiliaryHydration]; start, clear and the jumps still reset them here. Its jobs stay here:
     * start / refresh and [clear] cancel them.
     */
    private val threadSecondaryHydration =
        ThreadSecondaryHydration(
            dataSource = dataSource,
            scope = scope,
            diagnosticsLogger = diagnosticsLogger,
            beforeFocusedOriginCommit = beforeFocusedOriginCommit,
            threadRepliesSyncHost = threadRepliesSyncHost,
            storeState = _state,
            currentRouteStaleToken = { routeStaleToken },
            getSecondaryTimelineRefreshJob = { secondaryTimelineRefreshJob },
            setSecondaryTimelineRefreshJob = { secondaryTimelineRefreshJob = it },
            getFocusedOriginHydrationJob = { focusedOriginHydrationJob },
            setFocusedOriginHydrationJob = { focusedOriginHydrationJob = it },
            getHomeContextHydrationJob = { homeContextHydrationJob },
            setHomeContextHydrationJob = { homeContextHydrationJob = it },
            getBackgroundMembersHydrationJob = { backgroundMembersHydrationJob },
            setBackgroundMembersHydrationJob = { backgroundMembersHydrationJob = it },
            getNextThreadRepliesRebaselineGeneration = { nextThreadRepliesRebaselineGeneration },
            setNextThreadRepliesRebaselineGeneration = { nextThreadRepliesRebaselineGeneration = it },
            reducePayloadPatch = ::reducePayloadPatch,
            staleTokenStillCurrent = ::staleTokenStillCurrent,
            routeStillCurrent = ::routeStillCurrent,
            releaseForegroundLoadLease = ::releaseForegroundLoadLease,
            captureThreadRepliesPageIdentity = { payload, context -> captureThreadRepliesPageIdentity(payload, context) },
            withAcceptedThreadRepliesRebaseline = { payload, previous, page, generation, expectedProvenance, syncCoreGeneration, rawAuthoritativeSummaries ->
                payload.withAcceptedThreadRepliesRebaseline(
                    previous = previous,
                    page = page,
                    generation = generation,
                    expectedProvenance = expectedProvenance,
                    syncCoreGeneration = syncCoreGeneration,
                    rawAuthoritativeSummaries = rawAuthoritativeSummaries,
                )
            },
        )
    private var firstContentReadyRouteKey: String?
        get() = threadSecondaryHydration.firstContentReadyRouteKey
        set(value) {
            threadSecondaryHydration.firstContentReadyRouteKey = value
        }
    private var pendingAuxiliaryHydration: ThreadSecondaryHydration.PendingAuxiliaryHydration?
        get() = threadSecondaryHydration.pendingAuxiliaryHydration
        set(value) {
            threadSecondaryHydration.pendingAuxiliaryHydration = value
        }
    /**
     * The open conversation's access; see [ThreadAccessResolver]. It owns [initialAccessStateMutex]; start,
     * refresh and the superseded content passes still lock that same Mutex here. The access jobs
     * stay here: start cancels them (and [clear] the resolution one).
     */
    private val threadAccessResolver =
        ThreadAccessResolver(
            dataSource = dataSource,
            scope = scope,
            diagnosticsLogger = diagnosticsLogger,
            initialAccessLookupDeadline = initialAccessLookupDeadline,
            replyParentAuthorityFallbackDelay = replyParentAuthorityFallbackDelay,
            storeState = _state,
            currentRouteStaleToken = { routeStaleToken },
            currentLastRoutePayload = { lastRoutePayload },
            currentVisiblePayloadOwnerScopeId = { visiblePayloadOwnerScopeId },
            getInitialAccessResolutionJob = { initialAccessResolutionJob },
            setInitialAccessResolutionJob = { initialAccessResolutionJob = it },
            getReplyParentAuthorityFallbackJob = { replyParentAuthorityFallbackJob },
            setReplyParentAuthorityFallbackJob = { replyParentAuthorityFallbackJob = it },
            getDeferredParentDirectoryHintJob = { deferredParentDirectoryHintJob },
            setDeferredParentDirectoryHintJob = { deferredParentDirectoryHintJob = it },
            reduceState = ::reduceState,
            staleTokenStillCurrent = ::staleTokenStillCurrent,
            routeStillCurrent = ::routeStillCurrent,
            launchBackgroundHomeContextHydration = ::launchBackgroundHomeContextHydration,
        )
    private val initialAccessStateMutex: Mutex
        get() = threadAccessResolver.initialAccessStateMutex
    // The catch-up launched off the realtime authority lock ([ThreadRealtimeGapRecovery.launchRealtimeGapRecovery]); cancelled by [clear].
    private var realtimeGapRecoveryJob: Job? = null
    /** Test injection point: sees every catch-up job [ThreadRealtimeGapRecovery.launchRealtimeGapRecovery] starts, in launch order. */
    internal var onRealtimeGapRecoveryLaunchedForTest: ((Job) -> Unit)? = null
    // In-place held-row refresh launched by the `sync:resume` refresh arm (`slock#19146`); cancelled by [clear].
    private var refreshHeldRowsJob: Job? = null
    /** Test injection point: sees every held-row refresh job launched by `sync:resume` refresh fallback. */
    internal var onRefreshHeldRowsLaunchedForTest: ((Job) -> Unit)? = null
    private val openConversationRefreshToken = Any()
    /** SyncCore reply-store work, off the main thread on one serial queue (#proj-mobile:#269). */
    private val syncCoreReplyWorkRunner = ThreadSyncCoreReplyWorkRunner(scope)
    private var loadOlderState: LoadOlderState? = null
    private val localReplyPreviewHydrator =
        ThreadLocalReplyPreviewHydrator(
            dataSource = dataSource,
            threadRepliesSyncHost = threadRepliesSyncHost,
            captureThreadRepliesPageIdentity = ::captureThreadRepliesPageIdentity,
            diagnosticsLogger = diagnosticsLogger,
        )
    private val declarativeReplyHydrator =
        ThreadDeclarativeReplyHydrator(
            dataSource = dataSource,
            scope = scope,
            currentState = { _state.value },
            captureThreadRepliesPageIdentity = ::captureThreadRepliesPageIdentity,
            routeStillCurrent = ::routeStillCurrent,
            reducePayloadPatch = ::reducePayloadPatch,
            isNetworkAvailable = isNetworkAvailable,
            nowMillis = freshnessNowMillis,
            diagnosticsLogger = diagnosticsLogger,
        )
    /**
     * Older pages and inline timeline-gap fills; see [ThreadPaging]. [loadOlderState] stays here: start,
     * refresh and clear reset it. Newer paging is in [ThreadRealtimeGapRecovery]: it shares
     * [realtimeGapRecoveryMutex] and [loadNewerState] with realtime gap recovery.
     */
    private val threadPaging =
        ThreadPaging(
            dataSource = dataSource,
            scope = scope,
            diagnosticsLogger = diagnosticsLogger,
            currentState = { _state.value },
            currentRouteStaleToken = { routeStaleToken },
            currentVisiblePayloadOwnerScopeId = { visiblePayloadOwnerScopeId },
            getLoadOlderState = { loadOlderState },
            setLoadOlderState = { loadOlderState = it },
            reducePayloadPatch = ::reducePayloadPatch,
            staleTokenStillCurrent = ::staleTokenStillCurrent,
            routeStillCurrent = ::routeStillCurrent,
            launchSecondaryTimelineRefresh = ::launchSecondaryTimelineRefresh,
            hydrateDurablePageMessages = localReplyPreviewHydrator::hydrateDurablePageMessages,
        )
    /**
     * Newer pages and realtime gap recovery (resume / heartbeat / join-ack catch-up); see
     * [ThreadRealtimeGapRecovery]. It owns [realtimeGapRecoveryMutex] and the state it guards
     * ([realtimeGapRecoveryState], [loadNewerState]). [ThreadRealtimeFolding] uses them directly; the
     * join-ack check and refresh still read them here, through the accessors below, under the same Mutex.
     * [realtimeGapRecoveryJob] stays here: [clear] cancels it.
     */
    private val threadRealtimeGapRecovery =
        ThreadRealtimeGapRecovery(
            dataSource = dataSource,
            scope = scope,
            diagnosticsLogger = diagnosticsLogger,
            threadPaging = threadPaging,
            currentState = { _state.value },
            currentRouteStaleToken = { routeStaleToken },
            currentVisiblePayloadOwnerScopeId = { visiblePayloadOwnerScopeId },
            currentViewportFollowsLatest = { viewportFollowsLatest },
            getRealtimeGapRecoveryJob = { realtimeGapRecoveryJob },
            setRealtimeGapRecoveryJob = { realtimeGapRecoveryJob = it },
            currentOnRealtimeGapRecoveryLaunchedForTest = { onRealtimeGapRecoveryLaunchedForTest },
            getRefreshHeldRowsJob = { refreshHeldRowsJob },
            setRefreshHeldRowsJob = { refreshHeldRowsJob = it },
            currentOnRefreshHeldRowsLaunchedForTest = { onRefreshHeldRowsLaunchedForTest },
            nowEpochMillis = freshnessNowMillis,
            reducePayloadPatch = ::reducePayloadPatch,
            staleTokenStillCurrent = ::staleTokenStillCurrent,
            routeStillCurrent = ::routeStillCurrent,
            launchSecondaryTimelineRefresh = ::launchSecondaryTimelineRefresh,
            markConversationAccessLost = ::markConversationAccessLost,
        )
    private val realtimeGapRecoveryMutex: Mutex
        get() = threadRealtimeGapRecovery.realtimeGapRecoveryMutex
    private val realtimeGapRecoveryState: RealtimeGapRecoveryState?
        get() = threadRealtimeGapRecovery.realtimeGapRecoveryState
    private val loadNewerState: LoadNewerState?
        get() = threadRealtimeGapRecovery.loadNewerState
    private val gapCatchUpRetryableFailures: Long
        get() = threadRealtimeGapRecovery.gapCatchUpRetryableFailures
    /** See [setViewportFollowsLatest]. */
    private var viewportFollowsLatest: Boolean = true
    /**
     * Realtime folding; see [ThreadRealtimeFolding]. It owns the in-flight folds with their lock and
     * [pendingReactionRealtimeGuards] (armed and cleared here).
     */
    private val threadRealtimeFolding =
        ThreadRealtimeFolding(
            dataSource = dataSource,
            diagnosticsLogger = diagnosticsLogger,
            threadRepliesSyncHost = threadRepliesSyncHost,
            readStateProjection = readStateProjection,
            threadVisibleRead = threadVisibleRead,
            threadRealtimeGapRecovery = threadRealtimeGapRecovery,
            currentState = { _state.value },
            currentRouteStaleToken = { routeStaleToken },
            currentVisiblePayloadOwnerScopeId = { visiblePayloadOwnerScopeId },
            reducePayloadPatch = ::reducePayloadPatch,
            routeStillCurrent = ::routeStillCurrent,
            captureThreadRepliesPageIdentity = { payload -> captureThreadRepliesPageIdentity(payload) },
            dispatch = ::dispatch,
            resolvedQuotesStore = resolvedQuotesStore,
            declarativeReplyHydrator = declarativeReplyHydrator,
        )
    private val pendingReactionRealtimeGuards: MutableMap<String, PendingReactionRealtimeGuard>
        get() = threadRealtimeFolding.pendingReactionRealtimeGuards

    init {
        dataSource.registerOpenConversation(openConversationRefreshToken) {
            val payload = _state.value.payload
            val serverId =
                dataSource.currentReplyCacheProvenance()?.serverId?.trim()?.takeIf(String::isNotEmpty)
                    ?: freshnessServerId?.trim()?.takeIf(String::isNotEmpty)
                    ?: return@registerOpenConversation null
            val conversationId =
                payload.cacheThreadId()?.trim()?.takeIf(String::isNotEmpty)
                    ?: payload.sourceThreadId?.trim()?.takeIf(String::isNotEmpty)
                    ?: return@registerOpenConversation null
            val held = payload.toSyncResumeHeldMessages()
            if (held.isEmpty()) return@registerOpenConversation null
            OpenThreadHeldSnapshot(
                serverId = serverId,
                conversationId = conversationId,
                messages = held,
            )
        }
        if (channelEntityStore != null) {
            channelMetadataObserveJob =
                scope.launch {
                    channelEntityStore.state
                        .map { entityState ->
                            val activeServerId = activeChannelEntityServerId() ?: return@map null
                            val activeChannelId =
                                _state.value.payload.canonicalChannelEntityIdOrNull()
                                    ?: lastRoutePayload?.canonicalChannelEntityIdOrNull()
                                    ?: return@map null
                            ObservedChannelEntity(
                                serverId = activeServerId,
                                channelId = activeChannelId,
                                entity = entityState.entityOf(activeServerId, activeChannelId),
                                pending = entityState.pendingPatchOf(activeServerId, activeChannelId),
                            )
                        }
                        .distinctUntilChanged()
                        .collect { observed ->
                            if (observed == null || (observed.entity == null && observed.pending == null)) {
                                return@collect
                            }
                            lastRoutePayload =
                                lastRoutePayload?.withCanonicalChannelEntity(observed.entity, observed.pending)
                            reducePayloadPatch(cachePayload = true) { payload ->
                                payload.withCanonicalChannelEntity(observed.entity, observed.pending)
                            }
                        }
                }
        }
    }

    private data class ObservedChannelEntity(
        val serverId: String,
        val channelId: String,
        val entity: CanonicalChannelEntity?,
        val pending: ChannelPendingPatchOverlay?,
    )

    private fun activeChannelEntityServerId(): String? =
        dataSource.currentReplyCacheProvenance()?.serverId?.trim()?.takeIf(String::isNotEmpty)
            ?: freshnessServerId?.trim()?.takeIf(String::isNotEmpty)

    private fun RaftThreadScreenPayload.overlayCanonicalChannelEntityIfPresent(): RaftThreadScreenPayload {
        val store = channelEntityStore ?: return this
        val activeServerId = activeChannelEntityServerId() ?: return this
        val targetChannelId = canonicalChannelEntityIdOrNull() ?: return this
        val entityState = store.state.value
        val entity = entityState.entityOf(activeServerId, targetChannelId)
        val pending = if (entity == null) entityState.pendingPatchOf(activeServerId, targetChannelId) else null
        return withCanonicalChannelEntity(entity, pending)
    }

    private fun beginInFlightRealtimeFold(staleToken: MviStaleToken): InFlightRealtimeFold =
        threadRealtimeFolding.beginInFlightRealtimeFold(staleToken)

    private fun endInFlightRealtimeFold(fold: InFlightRealtimeFold) = threadRealtimeFolding.endInFlightRealtimeFold(fold)

    private fun InFlightRealtimeFold.holdsAll(messageIds: Set<String>): Boolean =
        with(threadRealtimeFolding) { this@holdsAll.holdsAll(messageIds) }

    private fun RaftThreadScreenPayload.withInFlightRealtimeFolded(
        buffer: InFlightRealtimeFold,
        heldFacts: ThreadHeldFactsMerge = ThreadHeldFactsMerge.Legacy,
    ): RaftThreadScreenPayload =
        with(threadRealtimeFolding) { this@withInFlightRealtimeFolded.withInFlightRealtimeFolded(buffer, heldFacts) }

    internal data class LoadOlderState(
        val id: Long,
        val routeIdentity: ThreadRouteIdentity,
        val staleToken: MviStaleToken,
    )

    internal data class RealtimeGapRecoveryState(
        val id: Long,
        val routeIdentity: ThreadRouteIdentity,
        val staleToken: MviStaleToken,
        var targetSeq: Long,
        var targetVersion: Long,
        /**
         * Set by a foreground resume (ad1df6b7): re-read the loaded parents' reply summaries after the
         * recovery even when it merged nothing. While the app was in the background the socket was down,
         * so replies posted meanwhile reached neither `ThreadUpdated` nor the top-level catch-up page.
         */
        var backfillAfterRecovery: Boolean = false,
    )

    internal data class LoadNewerState(
        val id: Long,
        val routeIdentity: ThreadRouteIdentity,
        val staleToken: MviStaleToken,
        var pendingTargetSeq: Long? = null,
    )

    fun dispatch(intent: SharedThreadIntent) {
        when (intent) {
            is SharedThreadIntent.Start,
            SharedThreadIntent.Refresh,
            SharedThreadIntent.RetryActivityPreviewHydration -> {
                loadJob?.cancel()
                activityPreviewRetryJob?.cancel()
                activityPreviewRetryJob = null
                if (intent is SharedThreadIntent.Start) {
                    cancelLoadingRevealTimer()
                    _state.update { current ->
                        if (current.loadingIndicatorRevealed) {
                            current.copy(loadingIndicatorRevealed = false).synchronizeTimelineAndReplies()
                        } else {
                            current
                        }
                    }
                    initialAccessResolutionJob?.cancel()
                    initialAccessResolutionJob = null
                    replyParentAuthorityFallbackJob?.cancel()
                    replyParentAuthorityFallbackJob = null
                    deferredParentDirectoryHintJob?.cancel()
                    deferredParentDirectoryHintJob = null
                    cappedRefreshFollowUpJob?.cancel()
                    cappedRefreshFollowUpJob = null
                    refreshHeldRowsJob?.cancel()
                    refreshHeldRowsJob = null
                    unifiedScopeObserverJob?.cancel()
                    unifiedScopeObserverJob = null
                    resetSyncCoreRepliesObserverForStart()
                    declarativeReplyHydrator.resetForStart()
                    pendingSendJournalObserverJob?.cancel()
                    pendingSendJournalObserverJob = null
                }
                secondaryTimelineRefreshJob?.cancel()
                secondaryTimelineRefreshJob = null
                focusedOriginHydrationJob?.cancel()
                focusedOriginHydrationJob = null
                durableFirstFrameEnrichmentJob?.cancel()
                durableFirstFrameEnrichmentJob = null
                homeContextHydrationJob?.cancel()
                homeContextHydrationJob = null
                backgroundMembersHydrationJob?.cancel()
                backgroundMembersHydrationJob = null
                pendingReactionRealtimeGuards.clear()
                loadJob =
                    scope.launch {
                        accept(intent)
                    }
            }
            SharedThreadIntent.RetryAccessResolution,
            is SharedThreadIntent.ApplyParentDirectoryHint -> {
                scope.launch { accept(intent) }
            }
            is SharedThreadIntent.AppendSentPage,
            is SharedThreadIntent.ApplyRouteIntent,
            is SharedThreadIntent.ApplyLocalSendFailure,
            is SharedThreadIntent.CancelLocalSend,
            is SharedThreadIntent.DismissLocalFailedSend,
            is SharedThreadIntent.ReplaceLocalSendWithSentPage,
            is SharedThreadIntent.ApplyMessageReactionSelection,
            is SharedThreadIntent.RollbackMessageReactionSelection,
            is SharedThreadIntent.ApplyMessageReactions,
            is SharedThreadIntent.ApplyReplyThreadRead,
            is SharedThreadIntent.ApplyMessageThreadFollowed,
            is SharedThreadIntent.ApplyMessageMutation,
            is SharedThreadIntent.ApplyActionCard,
            is SharedThreadIntent.ApplyMessageSaved,
            is SharedThreadIntent.ApplyLocalMessageMutation,
            is SharedThreadIntent.ApplyChannelJoined,
            is SharedThreadIntent.ApplyChannelLeft,
            is SharedThreadIntent.UpdateChannelProfile,
            SharedThreadIntent.ClearChannelProfileUpdateStatus,
            is SharedThreadIntent.ApplyChannelProfile,
            is SharedThreadIntent.SelectTab,
            is SharedThreadIntent.FocusMessage,
            is SharedThreadIntent.FocusHistoryStart,
            is SharedThreadIntent.ResolveUnreadThreadParents,
            is SharedThreadIntent.JumpToMessage,
            is SharedThreadIntent.ApplyMembersPatch,
            is SharedThreadIntent.SetAddMemberStatus,
            is SharedThreadIntent.SetRemoveMemberStatus,
            is SharedThreadIntent.SetPagingAvailability ->
                scope.launch { accept(intent) }
            is SharedThreadIntent.ApplyRealtimeEvent -> {
                // An accepted realtime frame (even one later dropped as stale) is an
                // authoritative online witness: let the pending-send drainer re-evaluate
                // journaled rows. Throttled inside the drainer.
                pendingSendDrainer?.onAuthoritativeOnline()
                scope.launch {
                    applyRealtimeEvent(
                        event = intent.event,
                        activeReplyParentMessageId = intent.activeReplyParentMessageId
                    )
                }
            }
            is SharedThreadIntent.MarkVisibleRead -> {
                markVisibleReadDispatchedForRoute = true
                // Opened here, not in the launched block: a VisibleReadHidden dispatched right after
                // must not be undone by this read starting later.
                threadVisibleRead.showVisibleRead()
                scope.launch { markVisibleRead(intent.visibleTailIndex) }
            }
            SharedThreadIntent.VisibleReadHidden -> hideVisibleRead()
            is SharedThreadIntent.MarkThreadUnread -> {
                scope.launch { markThreadUnread(intent.threadChannelId) }
            }
            SharedThreadIntent.MarkConversationUnread -> {
                scope.launch { markConversationUnread() }
            }
            SharedThreadIntent.FirstContentReady -> {
                scope.launch { markFirstContentReady() }
            }
            SharedThreadIntent.LoadMembers -> {
                scope.launch { loadMembers() }
            }
            SharedThreadIntent.LoadOlder -> {
                scope.launch { loadOlder() }
            }
            SharedThreadIntent.LoadNewer -> {
                scope.launch { loadNewer() }
            }
            SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq -> {
                declarativeReplyHydrator.onReconnectOrResume()
                scope.launch { refreshLatestAfterVisibleMaxSeq() }
            }
            is SharedThreadIntent.RecoverRealtimeGap -> {
                scope.launch { recoverRealtimeGap(intent.serverSeq, intent.scopeSeqs) }
            }
            is SharedThreadIntent.SubmitSyncCorePrefetchViewport -> {
                scope.launch { submitSyncCorePrefetchViewport(intent.targets) }
            }
        }
    }

    /** #proj-mobile:#604: this page's key in the background prefetch queue (one viewport per page). */
    private val syncCorePrefetchSurfaceKey: String = "thread-store-${hashCode()}"

    private suspend fun submitSyncCorePrefetchViewport(targets: List<build.raft.app.data.SyncCorePrefetchTarget>) {
        dataSource.submitSyncCorePrefetchViewport(
            surfaceKey = syncCorePrefetchSurfaceKey,
            targets = targets,
            ownerJob = scope.coroutineContext[Job],
        )
    }

    suspend fun accept(intent: SharedThreadIntent) {
        when (intent) {
            is SharedThreadIntent.Start ->
                start(
                    initialPayload = intent.payload,
                    initialParentDirectoryHint = intent.initialParentDirectoryHint,
                    initialParentDirectoryHintServerId = intent.initialParentDirectoryHintServerId,
                    initialConversationAccessHint = intent.initialConversationAccessHint,
                )
            is SharedThreadIntent.ApplyRouteIntent -> applyRouteIntent(intent.payload)
            SharedThreadIntent.Refresh -> {
                activityPreviewRetryJob?.cancel()
                activityPreviewRetryJob = null
                markLoadingRevealElapsedImmediately()
                refresh(
                    lastRoutePayload ?: _state.value.payload,
                    advanceRouteStaleToken(),
                    explicitRetry = true
                )
            }
            SharedThreadIntent.RetryActivityPreviewHydration -> retryActivityPreviewHydration()
            SharedThreadIntent.RetryAccessResolution -> retryAccessResolution()
            is SharedThreadIntent.AppendSentPage -> appendSentPage(intent.page)
            is SharedThreadIntent.ApplyLocalSendFailure ->
                applyLocalSendFailure(
                    intent.messageId,
                    intent.errorCode,
                    intent.errorMessage,
                    intent.expectedProvenance,
                    intent.expectedRoute,
                    intent.randomId,
                )
            is SharedThreadIntent.CancelLocalSend -> cancelLocalSend(intent.messageId)
            is SharedThreadIntent.DismissLocalFailedSend -> dismissLocalFailedSend(intent.messageId)
            is SharedThreadIntent.ReplaceLocalSendWithSentPage ->
                replaceLocalSendWithSentPage(
                    intent.messageId,
                    intent.page,
                    intent.expectedProvenance,
                    intent.expectedRoute
                )
            is SharedThreadIntent.ApplyMessageReactionSelection ->
                applyMessageReactionSelection(intent.messageId, intent.emoji, intent.selected)
            is SharedThreadIntent.RollbackMessageReactionSelection ->
                rollbackMessageReactionSelection(
                    messageId = intent.messageId,
                    emoji = intent.emoji,
                    previousSelected = intent.previousSelected,
                    previousReaction = intent.previousReaction,
                )
            is SharedThreadIntent.ApplyMessageReactions ->
                applyMessageReactions(intent.messageId, intent.reactions)
            is SharedThreadIntent.ApplyReplyThreadRead ->
                applyReplyThreadRead(intent.parentMessageId, intent.threadChannelId)
            is SharedThreadIntent.ApplyMessageThreadFollowed ->
                applyMessageThreadFollowed(intent.parentMessageId, intent.threadChannelId, intent.followed, intent.replyCount)
            is SharedThreadIntent.ApplyMessageMutation ->
                applyMessageMutation(intent.summary, intent.mutatedEmoji)
            is SharedThreadIntent.ApplyActionCard -> applyActionCard(intent.messageId, intent.card)
            is SharedThreadIntent.ApplyMessageSaved -> applyMessageSaved(intent.messageId, intent.saved)
            is SharedThreadIntent.ApplyLocalMessageMutation -> {
                val evictedAttachmentIds =
                    when (intent.mutation) {
                        is ThreadLocalMessageMutation.Deleted,
                        is ThreadLocalMessageMutation.Hidden ->
                            _state.value.payload.attachmentIdsForMessage(intent.mutation.messageId)
                        else -> emptyList()
                    }
                reducePayloadPatchAndCache(cachePayload = true) { payload -> payload.withLocalMessageMutation(intent.mutation) }
                refreshQuotesOfLocallyMutatedMessage(intent.mutation.messageId)
                publishLocalMessageMutationToSyncCore(intent.mutation)
                if (evictedAttachmentIds.isNotEmpty()) {
                    build.raft.app.data.runCatchingPreservingCancellation {
                        build.raft.app.data.RaftImageCacheHooks.evictAttachmentImageCaches(evictedAttachmentIds)
                    }
                }
            }
            is SharedThreadIntent.ApplyChannelJoined -> applyChannelJoined(intent.channelId)
            is SharedThreadIntent.ApplyChannelLeft -> applyChannelLeft(intent.channelId)
            is SharedThreadIntent.ApplyParentDirectoryHint -> applyParentDirectoryHint(intent)
            is SharedThreadIntent.UpdateChannelProfile -> updateChannelProfile(intent)
            SharedThreadIntent.ClearChannelProfileUpdateStatus -> clearChannelProfileUpdateStatus()
            is SharedThreadIntent.ApplyChannelProfile -> applyChannelProfile(intent)
            is SharedThreadIntent.SelectTab -> selectTab(intent.tab)
            is SharedThreadIntent.FocusMessage -> focusMessage(intent.messageId, intent.switchToTab)
            is SharedThreadIntent.FocusHistoryStart ->
                reducePayloadPatch {
                    it.copy(
                        selectedTab = intent.switchToTab?.takeIf { tab -> tab.isNotBlank() } ?: it.selectedTab,
                        historyStartFocusRequest = it.historyStartFocusRequest + 1
                    )
                }
            is SharedThreadIntent.ResolveUnreadThreadParents -> unreadThreadParentLookup.resolve(intent.threadChannelIds)
            is SharedThreadIntent.JumpToMessage -> {
                jumpToMessage(
                    messageId = intent.messageId,
                    switchToTab = intent.switchToTab,
                    unreadThreadPill = intent.unreadThreadPill,
                    prewarmThreadChannelId = intent.prewarmThreadChannelId,
                )
                intent.prewarmThreadChannelId?.let { threadId -> prewarmUnreadThread(threadId, intent.messageId) }
            }
            is SharedThreadIntent.SubmitSyncCorePrefetchViewport -> submitSyncCorePrefetchViewport(intent.targets)
            is SharedThreadIntent.ApplyMembersPatch -> applyMembersPatch(intent)
            is SharedThreadIntent.SetAddMemberStatus -> setAddMemberStatus(intent.status, intent.errorCode)
            is SharedThreadIntent.SetRemoveMemberStatus ->
                setRemoveMemberStatus(intent.status, intent.removingMemberId, intent.errorCode)
            is SharedThreadIntent.SetPagingAvailability ->
                setPagingAvailability(intent.canLoadMoreBefore, intent.canLoadMoreAfter)
            is SharedThreadIntent.ApplyRealtimeEvent ->
                applyRealtimeEvent(
                    event = intent.event,
                    activeReplyParentMessageId = intent.activeReplyParentMessageId
                )
            is SharedThreadIntent.MarkVisibleRead -> {
                markVisibleReadDispatchedForRoute = true
                threadVisibleRead.showVisibleRead()
                markVisibleRead(intent.visibleTailIndex)
            }
            SharedThreadIntent.VisibleReadHidden -> hideVisibleRead()
            is SharedThreadIntent.MarkThreadUnread -> markThreadUnread(intent.threadChannelId)
            SharedThreadIntent.MarkConversationUnread -> markConversationUnread()
            SharedThreadIntent.FirstContentReady -> markFirstContentReady()
            SharedThreadIntent.LoadMembers -> loadMembers()
            SharedThreadIntent.LoadOlder -> loadOlder()
            SharedThreadIntent.LoadNewer -> loadNewer()
            SharedThreadIntent.RefreshLatestAfterVisibleMaxSeq -> {
                declarativeReplyHydrator.onReconnectOrResume()
                refreshLatestAfterVisibleMaxSeq()
            }
            is SharedThreadIntent.RecoverRealtimeGap -> recoverRealtimeGap(intent.serverSeq, intent.scopeSeqs)
        }
    }

    /**
     * Registers this open conversation with the store-owned outcome-tracked [RaftFreshnessGate]
     * (#wg-mobile-feedback:#274 Phase 2). Lazily collects [freshness] while observed so
     * reconnect / network-restored catch-up lives on the store rather than a page effect.
     */
    fun setFreshnessObserver(
        serverId: String?,
        active: Boolean,
        onTriggered: ((RaftFreshnessTrigger, String) -> Unit)? = null,
    ) {
        val normalizedServerId = serverId?.trim()?.takeIf { it.isNotEmpty() }
        val drainedTrigger: Pair<RaftFreshnessTrigger, String>? =
            synchronized(freshnessLock) {
                val previousServerId = freshnessServerId
                val wasActive = freshnessActive
                freshnessServerId = normalizedServerId
                freshnessActive = active
                onFreshnessCatchUpTriggered = onTriggered
                if (freshnessObserveJob?.isActive != true) {
                    freshnessObserveJob =
                        scope.launch {
                            freshness.collect { event ->
                                onFreshnessEvent(event)
                            }
                        }
                }
                if (previousServerId != null && normalizedServerId != previousServerId && !freshnessCatchUpInFlight) {
                    freshnessGate.reset()
                }
                if (!wasActive && active && normalizedServerId != null) {
                    freshnessGate.onVisibilityChanged(visible = true, serverId = normalizedServerId)?.let { trigger ->
                        freshnessCatchUpInFlight = true
                        _freshnessCatchUpInFlight.value = true
                        trigger to normalizedServerId
                    }
                } else {
                    null
                }
            }
        if (drainedTrigger != null) {
            startFreshnessCatchUp(drainedTrigger.first, drainedTrigger.second)
        }
    }

    fun clearFreshnessObserver() {
        synchronized(freshnessLock) {
            freshnessObserveJob?.cancel()
            freshnessObserveJob = null
            freshnessActive = false
            freshnessServerId = null
            onFreshnessCatchUpTriggered = null
            if (!freshnessCatchUpInFlight) {
                freshnessGate.reset()
            }
        }
    }

    private fun onFreshnessEvent(event: RaftFreshnessEvent) {
        val fired: Pair<RaftFreshnessTrigger, String>? =
            synchronized(freshnessLock) {
                val serverId = freshnessServerId ?: return
                val trigger = freshnessGate.onEvent(event, serverId, visible = freshnessActive) ?: return
                freshnessCatchUpInFlight = true
                _freshnessCatchUpInFlight.value = true
                trigger to serverId
            }
        if (fired != null) {
            startFreshnessCatchUp(fired.first, fired.second)
        }
    }

    private fun startFreshnessCatchUp(trigger: RaftFreshnessTrigger, serverId: String) {
        val callback = synchronized(freshnessLock) { onFreshnessCatchUpTriggered }
        callback?.invoke(trigger, serverId)
        declarativeReplyHydrator.onReconnectOrResume()
        freshnessCatchUpJob =
            scope.launch {
                var succeeded = false
                try {
                    val currentState = _state.value
                    val recoverFailedMainLoad =
                        (
                            currentState.payload.durableLastKnown ||
                                currentState.payload.mainLoadFailed ||
                                currentState.payload.hasFailedActivityPreview()
                        ) &&
                            currentState.accessResolution != ThreadAccessResolution.NoPermission &&
                            !isConversationUnavailableErrorCode(currentState.payload.errorCode)
                    if (recoverFailedMainLoad) {
                        val basePayload = lastRoutePayload ?: currentState.payload
                        val nextStaleToken = advanceRouteStaleToken()
                        activityPreviewRetryJob?.cancel()
                        activityPreviewRetryJob = null
                        if (!currentState.initialHomeAccessLookupComplete) {
                            launchInitialAccessResolution(basePayload, nextStaleToken)
                        }
                        refresh(basePayload, nextStaleToken)
                        val settled = _state.value
                        succeeded =
                            !settled.payload.durableLastKnown &&
                                !settled.payload.mainLoadFailed &&
                                !settled.payload.hasFailedActivityPreview() &&
                                settled.accessResolution != ThreadAccessResolution.Error
                    } else {
                        succeeded = refreshLatestAfterVisibleMaxSeq()
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Throwable) {
                    succeeded = false
                } finally {
                    completeFreshnessCatchUp(succeeded)
                }
            }
    }

    private fun completeFreshnessCatchUp(succeeded: Boolean) {
        val followUp: Pair<RaftFreshnessTrigger, String>? =
            synchronized(freshnessLock) {
                if (!freshnessCatchUpInFlight) return
                freshnessCatchUpInFlight = false
                val nextTrigger = freshnessGate.onCatchUpCompleted(succeeded = succeeded, visible = freshnessActive)
                val serverId = freshnessServerId
                if (serverId == null && freshnessObserveJob == null) {
                    freshnessGate.reset()
                    _freshnessCatchUpInFlight.value = false
                    null
                } else if (nextTrigger != null && serverId != null) {
                    freshnessCatchUpInFlight = true
                    _freshnessCatchUpInFlight.value = true
                    nextTrigger to serverId
                } else {
                    _freshnessCatchUpInFlight.value = false
                    null
                }
            }
        if (followUp != null) {
            startFreshnessCatchUp(followUp.first, followUp.second)
        }
    }

    fun clear() {
        // #proj-mobile:#722: before the route resets, the reads this page queued for what it showed are
        // handed to the process read coordinator (it hides the page from read-on-sight too). Cancelling
        // the deferred read below without that dropped it when `clear()` ran before the page's onDispose.
        threadVisibleRead.hideVisibleRead(sendWithoutCoordinator = false)
        synchronized(freshnessLock) {
            freshnessObserveJob?.cancel()
            freshnessObserveJob = null
            freshnessCatchUpJob?.cancel()
            freshnessCatchUpJob = null
            freshnessCatchUpInFlight = false
            _freshnessCatchUpInFlight.value = false
            freshnessActive = false
            freshnessServerId = null
            onFreshnessCatchUpTriggered = null
            freshnessGate.reset()
        }
        cancelLoadingRevealTimer()
        loadJob?.cancel()
        loadJob = null
        realtimeGapRecoveryJob?.cancel()
        realtimeGapRecoveryJob = null
        refreshHeldRowsJob?.cancel()
        refreshHeldRowsJob = null
        dataSource.unregisterOpenConversation(openConversationRefreshToken)
        deferredReadJob?.cancel()
        deferredReadJob = null
        threadJoinCatchUpJob?.cancel()
        threadJoinCatchUpJob = null
        unifiedScopeObserverJob?.cancel()
        unifiedScopeObserverJob = null
        cancelSyncCoreRepliesObserver(markCleared = true)
        declarativeReplyHydrator.clear()
        pendingSendJournalObserverJob?.cancel()
        pendingSendJournalObserverJob = null
        threadRealtimeGapRecovery.resetNewerHint()
        secondaryTimelineRefreshJob?.cancel()
        secondaryTimelineRefreshJob = null
        focusedOriginHydrationJob?.cancel()
        focusedOriginHydrationJob = null
        durableFirstFrameEnrichmentJob?.cancel()
        durableFirstFrameEnrichmentJob = null
        initialAccessResolutionJob?.cancel()
        initialAccessResolutionJob = null
        cappedRefreshFollowUpJob?.cancel()
        cappedRefreshFollowUpJob = null
        activityPreviewRetryJob?.cancel()
        activityPreviewRetryJob = null
        homeContextHydrationJob?.cancel()
        homeContextHydrationJob = null
        taskConversationTitleJob?.cancel()
        taskConversationTitleJob = null
        taskConversationTitleJobKey = null
        backgroundMembersHydrationJob?.cancel()
        backgroundMembersHydrationJob = null
        channelMetadataObserveJob?.cancel()
        channelMetadataObserveJob = null
        lastRoutePayload = null
        synchronized(dismissedLocalSendIdsLock) { dismissedLocalSendIds.clear() }
        firstContentReadyRouteKey = null
        pendingAuxiliaryHydration = null
        releaseForegroundLoadLease(expected = null, reason = "cleared")
        loadOlderState = null
        advanceRouteStaleToken()
        val clearResult =
            reduceStateTransition(manageLoadingTimer = false) { currentState ->
                if (
                    currentState.payload.newerMessagesStatus == "loading" ||
                    currentState.payload.olderMessagesStatus == "loading"
                ) {
                    val patchedPayload =
                        currentState.payload.copy(
                            olderMessagesStatus =
                                if (currentState.payload.olderMessagesStatus == "loading") {
                                    "idle"
                                } else {
                                    currentState.payload.olderMessagesStatus
                                },
                            newerMessagesStatus =
                                if (currentState.payload.newerMessagesStatus == "loading") {
                                    "idle"
                                } else {
                                    currentState.payload.newerMessagesStatus
                                },
                        )
                    currentState.copy(payload = patchedPayload, loadingIndicatorRevealed = false)
                } else {
                    currentState
                }
            }
        if (clearResult.emitted) {
            dataSource.cachePayload(
                clearResult.committed.payload,
                ownerScopeId = visiblePayloadOwnerScopeId.orEmpty()
            )
        }
        cancelLoadingRevealTimer()
        visiblePayloadOwnerScopeId = null
        threadVisibleRead.resetReadMarkers()
        synchronized(initialProducerContextLock) { initialProducerContextRef = null }
    }

    private fun isLoadingRevealElapsedForCurrentGeneration(): Boolean =
        synchronized(loadingRevealLock) {
            loadingRevealElapsedGeneration == loadingRevealGeneration && loadingRevealGeneration > 0L
        }

    private fun cancelLoadingRevealTimer() {
        val jobToCancel =
            synchronized(loadingRevealLock) {
                loadingRevealGeneration += 1L
                loadingRevealElapsedGeneration = -1L
                loadingRevealJob.also { loadingRevealJob = null }
            }
        jobToCancel?.cancel()
    }

    private fun markLoadingRevealElapsedImmediately() {
        val jobToCancel =
            synchronized(loadingRevealLock) {
                val previous = loadingRevealJob
                loadingRevealJob = null
                loadingRevealGeneration += 1L
                loadingRevealElapsedGeneration = loadingRevealGeneration
                previous
            }
        jobToCancel?.cancel()
    }

    private fun launchLoadingRevealTimerFor(generation: Long) {
        val scheduled =
            scope.launch {
                delay(initialLoadingRevealDelayMillis)
                val stillCurrent =
                    synchronized(loadingRevealLock) {
                        if (loadingRevealGeneration != generation) {
                            false
                        } else {
                            loadingRevealElapsedGeneration = generation
                            loadingRevealJob = null
                            true
                        }
                    }
                if (!stillCurrent) return@launch
                _state.update { latest ->
                    val currentElapsed =
                        synchronized(loadingRevealLock) {
                            loadingRevealGeneration == generation && loadingRevealElapsedGeneration == generation
                        }
                    if (currentElapsed && latest.awaitsInitialLoadingIndicator() && !latest.loadingIndicatorRevealed) {
                        latest.copy(loadingIndicatorRevealed = true).synchronizeTimelineAndReplies()
                    } else {
                        latest
                    }
                }
            }
        val keep =
            synchronized(loadingRevealLock) {
                if (loadingRevealGeneration == generation && scheduled.isActive) {
                    loadingRevealJob = scheduled
                    true
                } else {
                    false
                }
            }
        if (!keep) scheduled.cancel()
    }

    private fun armLoadingRevealTimer() {
        val (jobToCancel, generation) =
            synchronized(loadingRevealLock) {
                val previous = loadingRevealJob
                loadingRevealJob = null
                loadingRevealGeneration += 1L
                loadingRevealElapsedGeneration = -1L
                previous to loadingRevealGeneration
            }
        jobToCancel?.cancel()
        _state.update { current ->
            if (current.loadingIndicatorRevealed) {
                current.copy(loadingIndicatorRevealed = false).synchronizeTimelineAndReplies()
            } else {
                current
            }
        }
        if (initialLoadingRevealDelayMillis <= 0L) {
            synchronized(loadingRevealLock) {
                if (loadingRevealGeneration == generation) {
                    loadingRevealElapsedGeneration = generation
                }
            }
            return
        }
        launchLoadingRevealTimerFor(generation)
    }

    private fun ensureLoadingRevealTimerArmed() {
        if (initialLoadingRevealDelayMillis <= 0L) return
        val generationToSchedule =
            synchronized(loadingRevealLock) {
                val active = loadingRevealJob?.isActive == true
                val elapsed = loadingRevealElapsedGeneration == loadingRevealGeneration && loadingRevealGeneration > 0L
                if (active || elapsed) {
                    null
                } else {
                    loadingRevealGeneration += 1L
                    loadingRevealElapsedGeneration = -1L
                    loadingRevealGeneration
                }
            } ?: return
        launchLoadingRevealTimerFor(generationToSchedule)
    }

    /**
     * Holds a foreground-load lease from Start until this page's first content is ready, the
     * start/refresh finishes (content, failure, or early return), the load is cancelled, or the
     * page is cleared. Background Activity prewarm does not start new loads while it is held.
     */
    private suspend fun start(
        initialPayload: RaftThreadScreenPayload,
        initialParentDirectoryHint: SharedThreadIntent.ApplyParentDirectoryHint? = null,
        initialParentDirectoryHintServerId: String? = null,
        initialConversationAccessHint: InitialConversationAccessHint? = null,
    ) {
        activityPreviewRetryJob?.cancel()
        activityPreviewRetryJob = null
        armLoadingRevealTimer()
        val producerContext = dataSource.captureReplyCacheProducerContext()
        synchronized(initialProducerContextLock) { initialProducerContextRef = producerContext }
        val lease = acquireForegroundLoadLease(initialPayload, producerContext?.session?.currentServerId)
        try {
            startRoute(
                initialPayload = initialPayload,
                producerContext = producerContext,
                initialParentDirectoryHint = initialParentDirectoryHint,
                initialParentDirectoryHintServerId = initialParentDirectoryHintServerId,
                initialConversationAccessHint = initialConversationAccessHint,
            )
        } finally {
            releaseForegroundLoadLease(expected = lease, reason = "start_finished")
        }
    }

    private fun acquireForegroundLoadLease(
        initialPayload: RaftThreadScreenPayload,
        serverId: String?,
    ): SharedForegroundLoadGate.Lease {
        val threadId =
            initialPayload.sourceThreadId?.takeIf { it.isNotBlank() }
                ?: initialPayload.streamChannelId?.takeIf { it.isNotBlank() }
        val threadKey =
            serverId?.takeIf { it.isNotBlank() }?.let { server ->
                SharedForegroundThreadKey(
                    serverId = server,
                    threadId = threadId,
                    parentChannelId = initialPayload.parentChannelId?.takeIf { it.isNotBlank() },
                    parentMessageId = initialPayload.parentMessageId?.takeIf { it.isNotBlank() },
                )
            }
        val gate = dataSource.foregroundLoadGate
        val lease = gate.acquire(threadKey)
        val previous =
            synchronized(foregroundLoadLeaseLock) {
                val replaced = foregroundLoadLease
                foregroundLoadLease = lease
                replaced
            }
        if (previous?.release() == true) {
            diagnosticsLogger?.invoke(
                "thread_foreground_load_released reason=restarted heldMs=${previous.heldMillis()}"
            )
        }
        diagnosticsLogger?.invoke(
            "thread_foreground_load_acquired threadId=${threadId.orEmpty()} " +
                "activeForegroundLoads=${gate.activeCount()}"
        )
        return lease
    }

    /** Idempotent: [expected] null releases whatever lease this page holds. */
    private fun releaseForegroundLoadLease(expected: SharedForegroundLoadGate.Lease?, reason: String) {
        val lease =
            synchronized(foregroundLoadLeaseLock) {
                val current = foregroundLoadLease
                if (expected == null || current === expected) foregroundLoadLease = null
                expected ?: current
            } ?: return
        if (lease.release()) {
            diagnosticsLogger?.invoke(
                "thread_foreground_load_released reason=$reason heldMs=${lease.heldMillis()}"
            )
        }
    }

    private suspend fun startRoute(
        initialPayload: RaftThreadScreenPayload,
        producerContext: ReplyCacheProducerContext?,
        initialParentDirectoryHint: SharedThreadIntent.ApplyParentDirectoryHint? = null,
        initialParentDirectoryHintServerId: String? = null,
        initialConversationAccessHint: InitialConversationAccessHint? = null,
    ) {
        resetSyncCoreRepliesObserverForStart()
        declarativeReplyHydrator.resetForStart()
        focusedOriginHydrationJob?.cancel()
        focusedOriginHydrationJob = null
        durableFirstFrameEnrichmentJob?.cancel()
        durableFirstFrameEnrichmentJob = null
        val session = producerContext?.session
        val payloadOwnerScopeId = producerContext?.provenance?.threadPayloadOwnerScopeId
        val routeCandidatePayload = initialPayload.withoutRouteCandidateContent()
        val baseRouteContextPayload =
            (producerContext
                ?.let { context ->
                    dataSource.withCachedReplyParentCandidate(routeCandidatePayload, context)
                }
                ?: routeCandidatePayload)
                .withoutTransientLocalSendingMessages()
        val baseRouteIdentity = baseRouteContextPayload.resolveThreadRouteIdentity()
        val previousRoutePayload = lastRoutePayload
        if (previousRoutePayload == null || !previousRoutePayload.resolveThreadRouteIdentity().canRetainThreadPageFor(baseRouteIdentity)) {
            synchronized(dismissedLocalSendIdsLock) { dismissedLocalSendIds.clear() }
        }
        val sanitizedBaseRouteContextPayload =
            if (
                baseRouteContextPayload.focusedMessageId?.let { focusId ->
                    synchronized(dismissedLocalSendIdsLock) { focusId in dismissedLocalSendIds }
                } == true
            ) {
                baseRouteContextPayload.copy(focusedMessageId = null)
            } else {
                baseRouteContextPayload
            }
        // Hands 60eace4a: seed task conversation header title from Activity before the first
        // network/task-list fetch completes so Frame 1 shows `#channel:#N title` instead of "Channel" ("频道").
        val seededTaskTitle =
            if (
                producerContext != null &&
                sanitizedBaseRouteContextPayload.isTaskConversationSurface() &&
                (sanitizedBaseRouteContextPayload.title.isBlank() || sanitizedBaseRouteContextPayload.title.isGenericThreadHeaderFallbackLabel())
            ) {
                dataSource.activityOpenSeedTaskTitleIfCurrent(baseRouteIdentity, producerContext)
            } else {
                null
            }
        val routeContextPayload =
            if (seededTaskTitle != null) {
                sanitizedBaseRouteContextPayload.copy(title = seededTaskTitle)
            } else {
                sanitizedBaseRouteContextPayload
            }
        val rememberedAccessFailure =
            producerContext?.let { context ->
                dataSource.rememberedReplyThreadAccessFailure(routeContextPayload, context)
            }
        loadOlderState = null
        val staleToken = advanceRouteStaleToken()
        lastRoutePayload = routeContextPayload
        firstContentReadyRouteKey = null
        pendingAuxiliaryHydration = null
        val routeIdentity = routeContextPayload.resolveThreadRouteIdentity()
        val threadId = routeIdentity.timelineKey
        markVisibleReadDispatchedForRoute = false
        val homePreReadSeed =
            dataSource.immediateHomePreReadUnreadOrNull(
                serverId = session?.currentServerId,
                routeIdentity = routeIdentity,
            )
        val activityPreReadSeed =
            producerContext?.let { context ->
                dataSource.activityOpenSeedPreReadUnreadIfCurrent(routeIdentity, context)
            }
        preReadFallbackUnreadForRoute = homePreReadSeed?.unreadCount
        entryVisitGeneration += 1L
        val currentVisitGeneration = entryVisitGeneration
        val openedAtLatest = routeContextPayload.focusedMessageId.isNullOrBlank()
        val (mergedPreReadSeed, initialEntryUnreadLatch) =
            resolveInitialThreadEntryUnreadLatch(
                visitGeneration = currentVisitGeneration,
                openedAtLatest = openedAtLatest,
                homeSeed = homePreReadSeed,
                activitySeed = activityPreReadSeed,
            )
        preReadSeedForVisit = mergedPreReadSeed
        preReadOpenedAtLatestForVisit = openedAtLatest
        entryWitnessSettledForVisit = false
        anchorPendingStandIn = null
        dataSource.onReplyCacheFirstFrameAdmissionForTest?.invoke()
        // Hands 7e198cab: a realtime write of this conversation was refused (`poisoned`), so later messages
        // may be missing from every local copy. Show none of them as complete; the refresh below decides.
        val staleConversationCause =
            threadId?.let { candidateThreadId ->
                producerContext?.let { context ->
                    dataSource.staleConversationCauseIfCurrent(candidateThreadId, context.provenance)
                }
            }
        if (staleConversationCause != null) {
            diagnosticsLogger?.invoke(
                "thread_start_stale_refetch threadId=${threadId.orEmpty()} cause=$staleConversationCause"
            )
        }
        // #proj-mobile:#601: the newest message realtime or a resume delivered for this conversation. A
        // retained memory frame that misses it was left before it arrived and never received it: showing
        // it positions a stale tail the refresh then pushes away. With the gap hold flag on it is not shown
        // on a latest open; the open falls through to the durable frame, which is marked as behind when it
        // misses it too. Flag off (or an anchored open, which does not position the tail) keeps it.
        val deliveredLatest =
            threadId?.let { candidateThreadId ->
                producerContext?.let { context -> dataSource.latestDeliveredMessage(candidateThreadId, context.provenance) }
            }
        val dropMemoryBehindDelivered =
            deliveredLatest != null &&
                routeContextPayload.focusedMessageId.isNullOrBlank() &&
                dataSource.isThreadOpenGapHoldEnabledFor(producerContext?.provenance?.serverId)
        val memoryBehindDelivered: (RaftThreadScreenPayload, String) -> Boolean = { candidate, source ->
            dropMemoryBehindDelivered && candidate.isBehindDeliveredMessage(deliveredLatest).also { behind ->
                if (behind) {
                    diagnosticsLogger?.invoke(
                        "thread_start_memory_behind_delivered threadId=${threadId.orEmpty()} source=$source " +
                            "deliveredSeq=${deliveredLatest?.seq} memorySeq=${candidate.newestServerSeqOrNull()}"
                    )
                }
            }
        }
        val cached =
            threadId
                ?.takeIf { staleConversationCause == null }
                ?.let { candidateThreadId ->
                    producerContext?.let { context ->
                        dataSource.cachedPayloadIfCurrent(candidateThreadId, context.provenance)
                    }
                }
                ?.takeIf { routeIdentity.canRenderTimelineCandidates }
                ?.takeIf { it.isUsableCachedPayloadForRoute(routeContextPayload) }
                ?.takeUnless { memoryBehindDelivered(it, "cache") }
                ?.withRouteContext(routeContextPayload)
                ?.withStoreResolvedReplyOriginFrom(routeContextPayload)
                ?.withoutCachedOriginFailure()
                ?.withoutInFlightPagingLoading()
        // A thread payload cache survives independently from the process-local member profile
        // projection. Re-seed an accepted cache hit before publishing the first frame so a server
        // switch or process restore cannot render complete history with placeholder-only avatars.
        cached?.let { accepted ->
            dataSource.seedThreadAuthorProfiles(
                serverId = session?.currentServerId,
                payload = accepted,
                source = "visible_cache"
            )
        }
        val current =
            if (
                routeIdentity.canRenderTimelineCandidates &&
                    payloadOwnerScopeId != null &&
                    visiblePayloadOwnerScopeId == payloadOwnerScopeId
            ) {
                _state.value.payload.takeIf {
                    it.isUsableCachedPayloadForRoute(routeContextPayload) && it.hasRenderableThreadContent()
                }?.withRouteContext(routeContextPayload)
                    ?.withStoreResolvedReplyOriginFrom(routeContextPayload)
                    ?.withoutCachedOriginFailure()
                    ?.withoutInFlightPagingLoading()
            } else {
                null
            }
        // Hands 4b6ccb0d: an Activity summary (or any other content fact) arriving after the last commit
        // advances the memory entry's generation, so `cached` above misses even though the entry may hold
        // the newest content this process has seen (artin's own confirmed send). Keep it as a candidate
        // for the first frame; it is weighed against the durable frame below and the refresh still runs.
        val supersededMemory =
            if (cached == null && current == null && staleConversationCause == null) {
                threadId
                    ?.let { candidateThreadId ->
                        producerContext?.let { context ->
                            dataSource.supersededCachedPayloadIfCurrent(candidateThreadId, context.provenance)
                        }
                    }
                    ?.takeUnless { memoryBehindDelivered(it, "superseded") }
                    ?.takeIf { routeIdentity.canRenderTimelineCandidates }
                    ?.takeIf { it.isUsableCachedPayloadForRoute(routeContextPayload) && it.hasRenderableThreadContent() }
                    ?.withRouteContext(routeContextPayload)
                    ?.withStoreResolvedReplyOriginFrom(routeContextPayload)
                    ?.withoutCachedOriginFailure()
                    ?.withoutInFlightPagingLoading()
            } else {
                null
            }
        // artin 10-23: the row the user tapped in Activity already holds this conversation's latest
        // message (a thread row its latest replies). Read it whenever there is no live in-memory
        // candidate or an anchored open's hot memory cache lacks the focused message (#265 Phase 2),
        // so tapping an Activity row never flashes a blank loading screen while memory already holds
        // the conversation and Activity already holds the anchor.
        val activitySeed =
            if (current == null && producerContext != null && (cached == null || cached.lacksFocusedAnchor())) {
                dataSource.activityOpenSeedMessagesIfCurrent(routeIdentity, producerContext)
            } else {
                emptyList()
            }
        // Offline cache write entry (task #1124; message storage Phase 2b): the entry's own page request (the
        // refresh below) is written through to the durable partition, so there is no separate enter load to start
        // or wait for here. Task #14c: subscribed before that request can commit, so a late ack is not missed.
        if (producerContext != null) {
            watchThreadJoinConfirmations(routeIdentity, producerContext, routeContextPayload.durableReplyParentOrNull())
            watchUnifiedScopeProjection(routeContextPayload, routeIdentity, producerContext)
            ensureSyncCoreReplyProjectionsObserver(routeContextPayload, producerContext.provenance)
            declarativeReplyHydrator.onStateChanged(routeContextPayload, producerContext.provenance)
            watchPendingSendJournal()
        } else {
            unifiedScopeObserverJob?.cancel()
            unifiedScopeObserverJob = null
            cancelSyncCoreRepliesObserver()
            declarativeReplyHydrator.onStateChanged(routeContextPayload, provenanceOverride = null)
            pendingSendJournalObserverJob?.cancel()
            pendingSendJournalObserverJob = null
        }
        threadRealtimeGapRecovery.resetNewerHint()
        // #proj-mobile:#265: publish a verified in-memory frame synchronously on Frame 1 before
        // suspending on SQLite whenever either:
        // - Path 1: a superseded memory entry satisfies any focused anchor (alone or with Activity seed);
        // - Path 2: an anchored open's hot memory cache lacks the focused message, yet Activity already
        //   holds that newer message.
        // SQLite and network refresh still run right after and upgrade seamlessly if disk or server
        // holds newer messages or a richer anchored island.
        val immediateCachedAnchorSeedBodies =
            if (cached != null && cached.lacksFocusedAnchor() && activitySeed.isNotEmpty()) {
                activitySeed.withLocalFullMessages(cached.messages)
            } else {
                emptyList()
            }
        val immediateCachedAnchorCandidate =
            if (
                cached != null &&
                    current == null &&
                    cached.lacksFocusedAnchor() &&
                    immediateCachedAnchorSeedBodies.isNotEmpty() &&
                    rememberedAccessFailure == null &&
                    producerContext != null
            ) {
                cached
                    .withActivityOpenSeed(immediateCachedAnchorSeedBodies)
                    .takeUnless { it.lacksFocusedAnchor() }
                    ?.copy(
                        backgroundRefreshing = false,
                        errorCode = null,
                        errorServerMessage = null,
                        errorTraceId = null,
                    )
            } else {
                null
            }
        val immediateSupersededSeedBodies =
            if (supersededMemory != null) {
                activitySeed.withLocalFullMessages(supersededMemory.messages)
            } else {
                emptyList()
            }
        val immediateSupersededCandidate =
            if (
                cached == null &&
                    current == null &&
                    supersededMemory != null &&
                    rememberedAccessFailure == null &&
                    producerContext != null
            ) {
                supersededMemory
                    .withActivityOpenSeed(immediateSupersededSeedBodies)
                    .takeUnless { it.lacksFocusedAnchor() }
                    ?.copy(
                        backgroundRefreshing = false,
                        errorCode = null,
                        errorServerMessage = null,
                        errorTraceId = null,
                    )
            } else {
                null
            }
        val immediateFirstFrameFromCachedAnchor = immediateCachedAnchorCandidate != null
        val immediateSourceMemory = if (immediateFirstFrameFromCachedAnchor) cached else supersededMemory
        val peekedReplyWindows =
            producerContext?.let { context ->
                captureThreadRepliesPageIdentity(routeContextPayload, context)?.let { page ->
                    dataSource.peekCachedReplyWindowsIfCurrent(page, context)
                }
            }.orEmpty()
        val immediateFirstFrameCandidate =
            (immediateCachedAnchorCandidate ?: immediateSupersededCandidate)
                ?.withMergedCachedReplyWindows(peekedReplyWindows)
        val immediateFrameAddedActivitySeed =
            immediateFirstFrameCandidate != null &&
                immediateSourceMemory != null &&
                immediateFirstFrameCandidate.messages.size > immediateSourceMemory.messages.size
        val initialHighlightedMentions = session.threadSelfMentionNames()
        var publishedImmediateFrame: RaftThreadScreenPayload? = null
        var immediateFrameKeptAccess = false
        if (immediateFirstFrameCandidate != null && producerContext != null) {
            if (dataSource.isCurrentReplyCacheProvenanceForLocalSend(producerContext.provenance)) {
                dataSource.seedThreadAuthorProfiles(
                    serverId = session?.currentServerId,
                    payload = immediateFirstFrameCandidate,
                    source = if (immediateFirstFrameFromCachedAnchor) "cached_anchor_seed" else "superseded_cache",
                )
            }
            val immediateVisiblePayload =
                dataSource.restorePendingLocalSends(
                    provenance = producerContext.provenance,
                    route = routeIdentity,
                    canonicalPayload = immediateFirstFrameCandidate,
                )
            val keptAccess =
                threadId != null &&
                    routeIdentity.surfaceKind != RaftThreadSurfaceKind.ReplyThread &&
                    dataSource.hasResolvedThreadAccessIfCurrent(threadId, producerContext.provenance)
            val immediateReplyParentSeed =
                resolveInitialReplyParentAccessSeed(
                    visiblePayload = immediateVisiblePayload,
                    routeIdentity = routeIdentity,
                    hint = initialParentDirectoryHint,
                    hintServerId = initialParentDirectoryHintServerId,
                    sessionServerId = producerContext.provenance.serverId,
                ) ?: resolveInitialConversationAccessSeed(
                    visiblePayload = immediateVisiblePayload,
                    routeIdentity = routeIdentity,
                    hint = initialConversationAccessHint.takeUnless { keptAccess },
                    sessionServerId = producerContext.provenance.serverId,
                )
            var immediateStale = false
            initialAccessStateMutex.withLock {
                if (
                    !staleTokenStillCurrent(
                        staleToken,
                        "thread_start",
                        if (immediateFirstFrameFromCachedAnchor) "cached_anchor_first_frame" else "superseded_first_frame",
                        routeContextPayload,
                    )
                ) {
                    immediateStale = true
                    return@withLock
                }
                val admitted =
                    dataSource.withCurrentReplyCacheProvenanceForLocalSend(producerContext.provenance) {
                        visiblePayloadOwnerScopeId = payloadOwnerScopeId
                        reduceState {
                            val seededPayload = immediateReplyParentSeed?.payload ?: immediateVisiblePayload
                            val seededAccessResolved = keptAccess || immediateReplyParentSeed != null
                            SharedThreadState(
                                payload = seededPayload,
                                highlightedMentions = initialHighlightedMentions,
                                accessResolution =
                                    if (seededAccessResolved) ThreadAccessResolution.Resolved else ThreadAccessResolution.Loading,
                                canonicalAccessResolved = false,
                                initialHomeAccessLookupComplete = immediateReplyParentSeed != null,
                                initialHomeAccessCandidate = immediateReplyParentSeed?.candidate,
                                replyParentAuthority =
                                    if (immediateReplyParentSeed != null) {
                                        ReplyParentAuthorityStatus.Writable
                                    } else {
                                        ReplyParentAuthorityStatus.Resolving
                                    },
                                writeActionsEnabled =
                                    when {
                                        immediateReplyParentSeed != null -> immediateReplyParentSeed.writeActionsEnabled
                                        keptAccess ->
                                            seededPayload.hasWriteAuthorityForAccess(
                                                accessResolution = ThreadAccessResolution.Resolved,
                                                homeLookupComplete = false,
                                                homeAccessCandidate = null,
                                            )
                                        else -> false
                                    },
                                loadingIndicatorRevealed = false,
                                entryUnreadLatch = initialEntryUnreadLatch,
                            )
                        }
                        true
                    }
                if (admitted == true) {
                    publishedImmediateFrame = immediateVisiblePayload
                    immediateFrameKeptAccess = keptAccess
                }
            }
            if (immediateStale) return
            if (publishedImmediateFrame != null) {
                if (immediateFirstFrameFromCachedAnchor) {
                    diagnosticsLogger?.invoke(
                        "thread_start_cached_anchor_seed threadId=${threadId.orEmpty()} " +
                            "anchor=${routeContextPayload.focusedMessageId.orEmpty()} " +
                            "cachedMessages=${cached?.messages?.size ?: 0} " +
                            "seedAdded=${immediateFirstFrameCandidate.messages.size - (cached?.messages?.size ?: 0)}"
                    )
                }
                if (immediateFrameKeptAccess) {
                    diagnosticsLogger?.invoke("thread_start_access_kept threadId=${threadId.orEmpty()}")
                }
                diagnosticsLogger?.invoke(
                    "thread_visible_payload threadId=${threadId.orEmpty()} status=${immediateVisiblePayload.status} " +
                        "messages=${immediateVisiblePayload.messages.size} " + immediateVisiblePayload.originDiagnostics()
                )
            }
        }
        // Offline cache read entry (task #1123 / Phase 2d): when no in-memory candidate exists, or
        // an anchored open's in-memory cache lacks the target message, read the bounded durable window
        // (newest page or stored island around focusedMessageId).
        val unifiedMessageStoreEnabled =
            dataSource.isUnifiedMessageStoreEnabledFor(producerContext?.provenance?.serverId)
        val activitySeedKnownReplyCount =
            if (unifiedMessageStoreEnabled && producerContext != null) {
                dataSource.activityOpenSeedKnownReplyCountIfCurrent(routeIdentity, producerContext)
            } else {
                null
            }
        val needsDurableAnchoredLookup =
            cached != null && routeContextPayload.focusedMessageId?.isNotBlank() == true && cached.lacksFocusedAnchor()
        val durableLastKnownResult =
            if ((cached == null || needsDurableAnchoredLookup) && current == null && threadId != null && staleConversationCause == null) {
                producerContext?.let { context ->
                    dataSource.durableLastKnownResultIfCurrent(
                        routePayload = routeContextPayload,
                        routeIdentity = routeIdentity,
                        context = context,
                        allowNewestFallbackForMissingAnchor = !needsDurableAnchoredLookup,
                        fallbackKnownReplyCount = activitySeedKnownReplyCount,
                    )
                }
            } else {
                null
            }
        val homeLatest =
            dataSource.immediateHomeDeliveredMessageOrNull(
                serverId = session?.currentServerId,
                routeIdentity = routeIdentity,
                parentChannelId = routeContextPayload.parentChannelId,
                isJointConversation =
                    !routeContextPayload.jointChannelId.isNullOrBlank() ||
                        routeContextPayload.channelKind.trim().equals("joint", ignoreCase = true) ||
                        routeContextPayload.parentChannelKind?.trim()?.equals("joint", ignoreCase = true) == true,
            )
        val durableLastKnown =
            durableLastKnownResult?.payload?.let { durable ->
                val behindKnownTail =
                    durable.isBehindDeliveredMessage(deliveredLatest) ||
                        durable.isBehindDeliveredMessage(homeLatest)
                if (!durable.durableTailGapKnown && behindKnownTail) {
                    durable.copy(durableTailGapKnown = true)
                } else {
                    durable
                }
            }
        val durableLastKnownScope = durableLastKnownResult?.scope
        if (!staleTokenStillCurrent(staleToken, "thread_start", "after_durable_read", routeContextPayload)) {
            return
        }
        // Hands 4b6ccb0d: when no immediate superseded memory frame was already painted, superseded
        // memory wins when it holds a strictly newer server message than disk (or disk is empty).
        // Once Frame 1 already painted supersededMemory, disk only upgrades it when disk holds a
        // strictly newer server seq (equal seq keeps the richer memory payload and metadata intact).
        val memorySeq = supersededMemory?.newestServerSeqOrNull() ?: Long.MIN_VALUE
        val diskSeq = durableLastKnown?.newestServerSeqOrNull() ?: Long.MIN_VALUE
        val diskStrictlyNewerThanMemory =
            durableLastKnown != null && durableLastKnown.messages.isNotEmpty() && diskSeq > memorySeq
        val durableSatisfiesMissingMemoryAnchor =
            durableLastKnown != null &&
                routeContextPayload.focusedMessageId?.isNotBlank() == true &&
                !durableLastKnown.lacksFocusedAnchor() &&
                supersededMemory?.lacksFocusedAnchor() == true
        val supersededFirstFrame =
            supersededMemory?.takeIf { _ ->
                !durableSatisfiesMissingMemoryAnchor &&
                    (durableLastKnown == null ||
                        durableLastKnown.messages.isEmpty() ||
                        memorySeq > diskSeq)
            }
        val durableAnchoredOverCached =
            needsDurableAnchoredLookup &&
                durableLastKnown != null &&
                !durableLastKnown.lacksFocusedAnchor()
        val publishedImmediateFromCachedAnchor =
            publishedImmediateFrame != null && immediateFirstFrameFromCachedAnchor
        val shouldUpgradeImmediateFromDisk =
            when {
                publishedImmediateFromCachedAnchor -> durableAnchoredOverCached
                publishedImmediateFrame != null -> diskStrictlyNewerThanMemory
                else -> false
            }
        val shouldAdoptDurableFrame =
            when {
                publishedImmediateFrame != null -> shouldUpgradeImmediateFromDisk
                cached != null -> durableAnchoredOverCached
                else -> durableLastKnown != null && supersededFirstFrame == null
            }
        if (supersededMemory != null) {
            diagnosticsLogger?.invoke(
                "thread_start_superseded_memory threadId=${threadId.orEmpty()} " +
                    "memoryMessages=${supersededMemory.messages.size} " +
                    "memorySeq=${supersededMemory.newestServerSeqOrNull()} " +
                    "durableSeq=${durableLastKnown?.newestServerSeqOrNull()} " +
                    "chosen=${if (shouldAdoptDurableFrame) "durable" else "memory"}"
            )
        }
        if (supersededFirstFrame != null && publishedImmediateFrame == null) {
            dataSource.seedThreadAuthorProfiles(
                serverId = session?.currentServerId,
                payload = supersededFirstFrame,
                source = "superseded_cache"
            )
        }
        val shouldSeedReplyWindowsForColdOpen =
            (cached == null || durableAnchoredOverCached) && current == null && producerContext != null
        // Visible-viewport-first durable frame (#proj-mobile:#647, #6497, Hands dd79da45):
        // ThreadMessagesList uses LazyColumn(reverseLayout = true) anchored at physical index 0 (the newest
        // message at the bottom, or focusedMessageId). Enrich the visible 16-message viewport slice in
        // parallel (concurrent card prewarm + reply-window / unified inline-reply lookup) BEFORE publishing
        // frame 0 so visible rows render at their final heights with zero post-paint layout jump, while
        // older offscreen messages above the fold hydrate asynchronously right after.
        var offscreenDurableSliceForAsyncEnrichment: RaftThreadScreenPayload? = null
        val durableLastKnownForFirstFrame =
            if (durableLastKnown != null && shouldAdoptDurableFrame) {
                val (visibleDurableSlice, offscreenDurableSlice) =
                    durableLastKnown.partitionDurableFirstFrameViewport(routeContextPayload.focusedMessageId)
                offscreenDurableSliceForAsyncEnrichment = offscreenDurableSlice
                val enrichedVisibleSlice =
                    if (producerContext != null) {
                        enrichDurableSliceConcurrently(
                            slice = visibleDurableSlice,
                            routeContextPayload = routeContextPayload,
                            producerContext = producerContext,
                            staleToken = staleToken,
                            seedReplyWindowsFromDisk = shouldSeedReplyWindowsForColdOpen,
                            unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
                            stagePrefix = "thread_start_visible",
                        ) ?: return
                    } else {
                        visibleDurableSlice
                    }
                val mergedFirstFrame = durableLastKnown.withMonotonicInlineRepliesFrom(enrichedVisibleSlice)
                dataSource.seedThreadAuthorProfiles(
                    serverId = session?.currentServerId,
                    payload = mergedFirstFrame,
                    source = "durable_last_known",
                )
                mergedFirstFrame
            } else {
                durableLastKnown
            }
        diagnosticsLogger?.invoke(
            "thread_start threadId=${threadId.orEmpty()} cachedMemory=${cached != null || current != null} " +
                "durableLastKnown=${durableLastKnownForFirstFrame != null} " +
                "status=${routeContextPayload.status} messages=${routeContextPayload.messages.size} " +
                routeContextPayload.originDiagnostics()
        )
        // artin 10-26: a seed message whose Activity preview was cut shows the full copy when either
        // route-matched local frame already holds that message.
        val activitySeedBodies =
            activitySeed.withLocalFullMessages(
                listOfNotNull(cached, supersededMemory, durableLastKnownForFirstFrame).flatMap { it.messages }
            )
        var durableFramePublished = false
        if (publishedImmediateFrame != null) {
            var staleDropped = false
            var adoptedDurableScope: SyncScopeKey? = null
            var immediateMemoryAdmitted = false
            initialAccessStateMutex.withLock {
                if (!staleTokenStillCurrent(staleToken, "thread_start", "post_durable_reconcile", routeContextPayload)) {
                    staleDropped = true
                    return@withLock
                }
                val admitted =
                    producerContext?.let { context ->
                        dataSource.withCurrentReplyCacheProvenanceForLocalSend(context.provenance) {
                            immediateMemoryAdmitted = true
                            val livePayload = _state.value.payload
                            if (!shouldUpgradeImmediateFromDisk || durableLastKnownForFirstFrame == null) {
                                // Disk is equal or older than the already-rendered Frame-1 memory copy:
                                // keep the richer memory state intact (metadata, originMessage, older pages,
                                // and any live realtime/access updates) and only enrich truncated seeds.
                                if (durableLastKnownForFirstFrame != null) {
                                    reduceState { current ->
                                        val upgraded = current.payload.withActivitySeedBodiesFrom(durableLastKnownForFirstFrame)
                                        if (upgraded === current.payload) current else current.copy(payload = upgraded)
                                    }
                                }
                            } else {
                                val liveSeq = livePayload.newestServerSeqOrNull() ?: Long.MIN_VALUE
                                val diskAdvancesLive =
                                    diskSeq > liveSeq ||
                                        (immediateFrameAddedActivitySeed && livePayload.durableLastKnown && diskSeq >= liveSeq)
                                if (diskAdvancesLive) {
                                    // Merge disk timeline fields onto livePayload so ReplyThread originMessage,
                                    // header metadata (members/tasks/settingsActions), canonical access, and
                                    // live channelArchived updates are never wiped by a bare routePayload disk copy.
                                    val mergedFromDisk = livePayload.withDurableTimelineOverlay(durableLastKnownForFirstFrame)
                                    val upgradedCandidate = mergedFromDisk.withActivityOpenSeed(activitySeedBodies)
                                    val upgradedVisible =
                                        dataSource.restorePendingLocalSends(
                                            provenance = context.provenance,
                                            route = routeIdentity,
                                            canonicalPayload = upgradedCandidate,
                                        )
                                    if (!upgradedVisible.lacksFocusedAnchor()) {
                                        visiblePayloadOwnerScopeId = payloadOwnerScopeId
                                        adoptedDurableScope = durableLastKnownScope
                                        durableFramePublished = true
                                        reduceState { current ->
                                            val nextPayload =
                                                if (current.payload === livePayload) {
                                                    upgradedVisible
                                                } else {
                                                    current.payload.withDurableTimelineOverlay(upgradedVisible)
                                                }
                                            current.copy(
                                                payload = nextPayload,
                                                loadingIndicatorRevealed = false,
                                            )
                                        }
                                        diagnosticsLogger?.invoke(
                                            "thread_visible_payload threadId=${threadId.orEmpty()} status=${upgradedVisible.status} " +
                                                "messages=${upgradedVisible.messages.size} " + upgradedVisible.originDiagnostics()
                                        )
                                    }
                                } else {
                                    reduceState { current ->
                                        val upgraded = current.payload.withActivitySeedBodiesFrom(durableLastKnownForFirstFrame)
                                        if (upgraded === current.payload) current else current.copy(payload = upgraded)
                                    }
                                }
                            }
                            true
                        }
                    }
                if (admitted == null) {
                    visiblePayloadOwnerScopeId =
                        dataSource.currentReplyCacheProvenance()?.threadPayloadOwnerScopeId
                    reduceState {
                        SharedThreadState(
                            payload =
                                if (threadId == null) {
                                    routeContextPayload
                                } else {
                                    routeContextPayload.copy(
                                        status = "loading",
                                        messages = emptyList(),
                                        backgroundRefreshing = false,
                                        errorCode = null
                                    )
                                },
                            highlightedMentions = emptySet(),
                            accessResolution = ThreadAccessResolution.Loading,
                            canonicalAccessResolved = false,
                            initialHomeAccessLookupComplete = false,
                            initialHomeAccessCandidate = null,
                            writeActionsEnabled = false,
                            loadingIndicatorRevealed = isLoadingRevealElapsedForCurrentGeneration(),
                            entryUnreadLatch = initialEntryUnreadLatch,
                        )
                    }
                }
            }
            if (staleDropped) return
            val readScope = adoptedDurableScope
            if (readScope != null) {
                scope.launch { dataSource.touchDurableUserAccess(readScope) }
            } else if (immediateMemoryAdmitted && producerContext != null) {
                scope.launch {
                    dataSource.touchDurableConversationUserAccessIfCurrent(
                        routePayload = routeContextPayload,
                        routeIdentity = routeIdentity,
                        context = producerContext,
                    )
                }
            }
        } else {
            val durableWithMemoryMetadata =
                durableLastKnownForFirstFrame?.let { durable ->
                    supersededMemory?.withDurableTimelineOverlay(durable) ?: durable
                }
            val standInFirstFrame =
                supersededFirstFrame
                    ?: durableWithMemoryMetadata
                    ?: if (threadId == null) {
                        routeContextPayload
                    } else {
                        routeContextPayload.copy(status = "loading", errorCode = null, errorServerMessage = null, errorTraceId = null)
                    }
            val seededStandIn =
                standInFirstFrame.withActivityOpenSeed(activitySeedBodies).let { seeded ->
                    val behindKnownTail =
                        seeded.durableLastKnown &&
                            !seeded.durableTailGapKnown &&
                            (seeded.isBehindDeliveredMessage(deliveredLatest) || seeded.isBehindDeliveredMessage(homeLatest))
                    if (behindKnownTail) seeded.copy(durableTailGapKnown = true) else seeded
                }
            if (activitySeed.isNotEmpty()) {
                diagnosticsLogger?.invoke(
                    "thread_start_activity_seed threadId=${threadId.orEmpty()} seed=${activitySeed.size} " +
                        "truncated=${activitySeedBodies.count { it.activityPreviewTruncated }} " +
                        "standIn=${standInFirstFrame.status}/${standInFirstFrame.messages.size} " +
                        "added=${seededStandIn.messages.size - standInFirstFrame.messages.size}"
                )
            }
            // Hands 7e198cab: an open aimed at a message (Activity, a notification, a link) whose local frame
            // lacks that message would paint an older window as if it were the conversation and show the
            // message only after the network answered (or never, when the answer kept being superseded).
            // Such an open shows a loading state at the anchor instead (the Activity seed when it holds the
            // message); the candidate is kept only to stand in if the load fails.
            val durableAnchoredWinner =
                if (cached != null && durableAnchoredOverCached && durableLastKnownForFirstFrame != null) {
                    cached.withDurableTimelineOverlay(durableLastKnownForFirstFrame)
                } else {
                    null
                }
            val firstFrameCandidate =
                (durableAnchoredWinner ?: cached ?: current ?: seededStandIn)
                    .withMergedCachedReplyWindows(peekedReplyWindows)
            val anchorPending =
                current == null &&
                    firstFrameCandidate.hasRenderableThreadContent() &&
                    firstFrameCandidate.lacksFocusedAnchor()
            val anchoredFirstFrame =
                if (anchorPending) {
                    anchorPendingStandIn = firstFrameCandidate
                    val anchorId = routeContextPayload.focusedMessageId.orEmpty()
                    val candidateMatchesRoute =
                        routeIdentity.canRetainThreadPageFor(firstFrameCandidate.resolveThreadRouteIdentity())
                    val loading =
                        routeContextPayload.copy(
                            title =
                                if (candidateMatchesRoute && routeContextPayload.title.isBlank()) {
                                    firstFrameCandidate.title
                                } else {
                                    routeContextPayload.title
                                },
                            subtitle =
                                if (candidateMatchesRoute && routeContextPayload.subtitle.isNullOrBlank()) {
                                    firstFrameCandidate.subtitle
                                } else {
                                    routeContextPayload.subtitle
                                },
                            dmPeerName =
                                if (candidateMatchesRoute && routeContextPayload.dmPeerName.isNullOrBlank()) {
                                    firstFrameCandidate.dmPeerName
                                } else {
                                    routeContextPayload.dmPeerName
                                },
                            dmPeerAvatarUrl =
                                if (candidateMatchesRoute && routeContextPayload.dmPeerAvatarUrl.isNullOrBlank()) {
                                    firstFrameCandidate.dmPeerAvatarUrl
                                } else {
                                    routeContextPayload.dmPeerAvatarUrl
                                },
                            dmPeerAvatarLabel =
                                if (candidateMatchesRoute && routeContextPayload.dmPeerAvatarLabel.isNullOrBlank()) {
                                    firstFrameCandidate.dmPeerAvatarLabel
                                } else {
                                    routeContextPayload.dmPeerAvatarLabel
                                },
                            status = if (threadId == null) routeContextPayload.status else "loading",
                            errorCode = null,
                            errorServerMessage = null,
                            errorTraceId = null,
                        )
                    val seedHoldsAnchor = activitySeedBodies.any { it.id == anchorId }
                    val candidateSource =
                        when {
                            cached != null -> "memory"
                            supersededFirstFrame != null -> "superseded_memory"
                            durableLastKnownForFirstFrame != null -> "durable"
                            else -> "activity_seed"
                        }
                    diagnosticsLogger?.invoke(
                        "thread_start_anchor_pending threadId=${threadId.orEmpty()} anchor=$anchorId " +
                            "candidate=$candidateSource candidateMessages=${firstFrameCandidate.messages.size} " +
                            "seed=$seedHoldsAnchor"
                    )
                    if (seedHoldsAnchor) loading.withActivityOpenSeed(activitySeedBodies) else loading
                } else {
                    firstFrameCandidate
                }
            val visiblePayload =
                anchoredFirstFrame.let { candidate ->
                    if (!unifiedMessageStoreEnabled) {
                        candidate
                    } else {
                        val isReplyThread = candidate.surfaceKind == RaftThreadSurfaceKind.ReplyThread
                        val originReady = !isReplyThread || (candidate.originMessage != null && candidate.originStatus == "loaded")
                        val effectiveKnownReplyCount =
                            listOfNotNull(
                                activitySeedKnownReplyCount?.takeIf { it > 0 },
                                candidate.originMessage?.replyCount?.takeIf { it > 0 },
                            ).maxOrNull()
                        val focusedAtLatest =
                            canUseFocusedLatestSilentCalibration(
                                messages = candidate.messages,
                                focusedMessageId = candidate.focusedMessageId,
                                durableReachedOldest = candidate.durableReachedOldest,
                                effectiveKnownReplyCount = effectiveKnownReplyCount,
                            )
                        val silentCalibration =
                            candidate.silentFirstFrameCalibration ||
                                shouldUseSilentFirstFrameCalibration(
                                    unifiedMessageStoreEnabled = true,
                                    durableLastKnown = candidate.durableLastKnown,
                                    durableReachedOldest = candidate.durableReachedOldest,
                                    mainLoadFailed = candidate.mainLoadFailed,
                                    localReplyCount = candidate.messages.size,
                                    knownReplyCount = effectiveKnownReplyCount,
                                    hasTruncatedLocalReply = candidate.messages.any { it.activityPreviewTruncated },
                                    originReady = originReady,
                                    focusedAtLatestReply = focusedAtLatest,
                                )
                        candidate.copy(
                            silentFirstFrameCalibration = silentCalibration,
                            unifiedMessageStoreEnabled = true,
                        )
                    }
                }.let { candidate ->
                    rememberedAccessFailure?.let { failure ->
                        candidate
                            .asRefreshFailed(failure.code)
                            .withTerminalAccessWriteAuthorityClosed(ThreadAccessResolution.Error)
                    } ?: candidate
                }.let { candidate ->
                    producerContext?.let { context ->
                        dataSource.restorePendingLocalSends(
                            provenance = context.provenance,
                            route = routeIdentity,
                            canonicalPayload = candidate,
                        )
                    } ?: candidate
                }
            diagnosticsLogger?.invoke(
                "thread_visible_payload threadId=${threadId.orEmpty()} status=${visiblePayload.status} " +
                    "messages=${visiblePayload.messages.size} " + visiblePayload.originDiagnostics()
            )
            // Hands 4cf4c781: a reopen that shows this route's memory frame (or a durable anchored
            // timeline overlaid onto that memory frame's verified metadata) keeps the access this
            // owner already resolved for it, so the composer / Join bar stays up while the refresh
            // runs. The refresh still applies the canonical access it returns (canonicalAccessResolved
            // stays false) and a terminal NoPermission closes it. Reply threads keep their parent-row lookup.
            val keptResolvedAccess =
                rememberedAccessFailure == null &&
                    threadId != null &&
                    !anchorPending &&
                    (cached ?: current ?: supersededMemory) != null &&
                    routeIdentity.surfaceKind != RaftThreadSurfaceKind.ReplyThread &&
                    producerContext?.provenance?.let { provenance ->
                        dataSource.hasResolvedThreadAccessIfCurrent(threadId, provenance)
                    } == true
            if (keptResolvedAccess) {
                diagnosticsLogger?.invoke("thread_start_access_kept threadId=${threadId.orEmpty()}")
            }
            val replyParentSeed =
                if (rememberedAccessFailure == null) {
                    resolveInitialReplyParentAccessSeed(
                        visiblePayload = visiblePayload,
                        routeIdentity = routeIdentity,
                        hint = initialParentDirectoryHint,
                        hintServerId = initialParentDirectoryHintServerId,
                        sessionServerId = producerContext?.provenance?.serverId,
                    ) ?: resolveInitialConversationAccessSeed(
                        visiblePayload = visiblePayload,
                        routeIdentity = routeIdentity,
                        hint = initialConversationAccessHint.takeUnless { keptResolvedAccess },
                        sessionServerId = producerContext?.provenance?.serverId,
                    )
                } else {
                    null
                }
            val durableCandidateSelected =
                !anchorPending &&
                    rememberedAccessFailure == null &&
                    (durableAnchoredWinner != null ||
                        (cached == null && current == null && supersededFirstFrame == null && durableLastKnownForFirstFrame != null))
            val memoryCandidateSelected =
                !anchorPending &&
                    rememberedAccessFailure == null &&
                    (cached != null || current != null || supersededFirstFrame != null)
            var staleDropped = false
            var adoptedDurableScope: SyncScopeKey? = null
            var memoryCacheAdmitted = false
            initialAccessStateMutex.withLock {
                if (!staleTokenStillCurrent(staleToken, "thread_start", "initial_commit", routeContextPayload)) {
                    staleDropped = true
                    return@withLock
                }
                val admitted =
                    producerContext?.let { context ->
                        dataSource.withCurrentReplyCacheProvenanceForLocalSend(context.provenance) {
                            visiblePayloadOwnerScopeId = payloadOwnerScopeId
                            if (durableCandidateSelected) {
                                adoptedDurableScope = durableLastKnownScope
                                durableFramePublished = true
                            } else if (memoryCandidateSelected) {
                                memoryCacheAdmitted = true
                            }
                            reduceState {
                                val seededPayload = replyParentSeed?.payload ?: visiblePayload
                                SharedThreadState(
                                    payload = seededPayload,
                                    highlightedMentions = initialHighlightedMentions,
                                    accessResolution =
                                        when {
                                            rememberedAccessFailure != null -> ThreadAccessResolution.Error
                                            keptResolvedAccess || replyParentSeed != null -> ThreadAccessResolution.Resolved
                                            else -> ThreadAccessResolution.Loading
                                        },
                                    canonicalAccessResolved = false,
                                    initialHomeAccessLookupComplete = replyParentSeed != null,
                                    initialHomeAccessCandidate = replyParentSeed?.candidate,
                                    replyParentAuthority =
                                        if (replyParentSeed != null) {
                                            ReplyParentAuthorityStatus.Writable
                                        } else {
                                            ReplyParentAuthorityStatus.Resolving
                                        },
                                    writeActionsEnabled =
                                        when {
                                            rememberedAccessFailure != null -> false
                                            replyParentSeed != null -> replyParentSeed.writeActionsEnabled
                                            keptResolvedAccess ->
                                                seededPayload.hasWriteAuthorityForAccess(
                                                    accessResolution = ThreadAccessResolution.Resolved,
                                                    homeLookupComplete = false,
                                                    homeAccessCandidate = null,
                                                )
                                            else -> false
                                        },
                                    loadingIndicatorRevealed = isLoadingRevealElapsedForCurrentGeneration(),
                                    entryUnreadLatch = initialEntryUnreadLatch,
                                )
                            }
                        }
                    }
                if (admitted == null) {
                    visiblePayloadOwnerScopeId =
                        dataSource.currentReplyCacheProvenance()?.threadPayloadOwnerScopeId
                    reduceState {
                        SharedThreadState(
                            payload =
                                if (threadId == null) {
                                    routeContextPayload
                                } else {
                                    routeContextPayload.copy(
                                        status = "loading",
                                        messages = emptyList(),
                                        backgroundRefreshing = false,
                                        errorCode = null
                                    )
                                },
                            highlightedMentions = emptySet(),
                            accessResolution = ThreadAccessResolution.Loading,
                            canonicalAccessResolved = false,
                            initialHomeAccessLookupComplete = false,
                            initialHomeAccessCandidate = null,
                            writeActionsEnabled = false,
                            loadingIndicatorRevealed = isLoadingRevealElapsedForCurrentGeneration(),
                            entryUnreadLatch = initialEntryUnreadLatch,
                        )
                    }
                }
            }
            if (staleDropped) return
            val readScope = adoptedDurableScope
            if (readScope != null) {
                scope.launch { dataSource.touchDurableUserAccess(readScope) }
            } else if (memoryCacheAdmitted && producerContext != null) {
                scope.launch {
                    dataSource.touchDurableConversationUserAccessIfCurrent(
                        routePayload = routeContextPayload,
                        routeIdentity = routeIdentity,
                        context = producerContext,
                    )
                }
            }
        }
        val offscreenSlice = offscreenDurableSliceForAsyncEnrichment
        if (durableFramePublished && offscreenSlice != null && producerContext != null) {
            durableFirstFrameEnrichmentJob =
                launchDurableFirstFrameEnrichment(
                    durableSnapshot = offscreenSlice,
                    routeContextPayload = routeContextPayload,
                    producerContext = producerContext,
                    payloadOwnerScopeId = payloadOwnerScopeId,
                    serverId = session?.currentServerId,
                    staleToken = staleToken,
                    seedReplyWindowsFromDisk = shouldSeedReplyWindowsForColdOpen,
                    unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
                )
        } else if (!durableFramePublished && shouldSeedReplyWindowsForColdOpen && producerContext != null) {
            scope.launch { localReplyPreviewHydrator.seedRecentWindowsIfCurrent(routeContextPayload, producerContext) }
        }
        if (!staleTokenStillCurrent(staleToken, "thread_start", "before_refresh", routeContextPayload)) {
            return
        }
        delay(SharedThreadFirstFrameDelayMillis)
        if (
            staleTokenStillCurrent(staleToken, "thread_start", "highlight_mentions", routeContextPayload) &&
            producerContext?.provenance?.let(dataSource::isCurrentReplyCacheProvenanceForLocalSend) == true
        ) {
            val mentions = initialHighlightedMentions
            reduceState { current ->
                if (
                    (threadId == null || current.payload.sourceThreadId == threadId) &&
                    current.highlightedMentions != mentions
                ) {
                    current.copy(highlightedMentions = mentions)
                } else {
                    current
                }
            }
        }
        // Process restart / page entry: adopt journaled sends whose owning attempt died and
        // resume automatic retries. Fire-and-forget; the drainer no-ops until provenance and a
        // send-valid route are available.
        pendingSendDrainer?.onStoreStarted()
        if (rememberedAccessFailure != null) {
            diagnosticsLogger?.invoke(
                "thread_start_access_failure_reused route=${routeIdentity.instanceKey} " +
                    "code=${rememberedAccessFailure.code}"
            )
            val candidateIds =
                listOfNotNull(
                    routeIdentity.timelineChannelId,
                    routeIdentity.timelineKey,
                    routeContextPayload.sourceThreadId,
                    routeContextPayload.streamChannelId,
                ).mapNotNull { it.trim().takeIf { id -> id.isNotEmpty() } }.toSet()
            build.raft.app.data.RaftPushDeliveryTrace.completeDeferredOpenForConversation(
                serverId = session?.currentServerId,
                candidateConversationIds = candidateIds,
                parentMessageId = routeContextPayload.parentMessageId,
                landingLoadOk = false,
                landingUnread = null,
            )
            return
        }
        refresh(routeContextPayload, staleToken, reusePrewarm = true)
    }

    /**
     * Hands 4cf4c781: a task conversation's access resolves with its parent channel detail; its
     * title (the task row) is read beside the refresh when the conversation's task is already known
     * (a reopen), else right after the refresh commits, and patched in when it lands. One read per
     * route at a time; an equal title is a no-op.
     */
    private fun launchTaskConversationTitle(
        shown: RaftThreadScreenPayload,
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
    ) {
        if (!shown.isTaskConversationSurface()) return
        val conversationId = shown.resolveThreadRouteIdentity().timelineChannelId ?: return
        if (taskConversationTitleJob?.isActive == true && taskConversationTitleJobKey == conversationId) return
        taskConversationTitleJob?.cancel()
        taskConversationTitleJobKey = conversationId
        taskConversationTitleJob =
            scope.launch {
                val title =
                    dataSource.loadTaskConversationTitle(ChannelId(conversationId))
                        ?.takeIf { it.isNotBlank() }
                        ?: return@launch
                initialAccessStateMutex.withLock {
                    val emitted =
                        reducePayloadPatch(cachePayload = true) { current ->
                            if (
                                !staleTokenStillCurrent(staleToken, "thread_task_title", "apply", routePayload, current) ||
                                !routeStillCurrent(routePayload, "thread_task_title", "apply", current) ||
                                current.resolveThreadRouteIdentity().timelineChannelId != conversationId ||
                                current.title == title
                            ) {
                                current
                            } else {
                                current.copy(title = title)
                            }
                        }
                    if (emitted) {
                        diagnosticsLogger?.invoke("thread_task_title_applied threadId=$conversationId")
                    }
                }
            }
    }

    /** Hands 4cf4c781: see [SharedThreadPayloadStore.setResolvedAccess]. Reply threads are not kept. */
    private fun rememberRefreshedAccess(
        routePayload: RaftThreadScreenPayload,
        provenance: ReplyCacheProvenance,
        accessResolution: ThreadAccessResolution,
        canonicalAccessResolved: Boolean,
    ) {
        val routeIdentity = routePayload.resolveThreadRouteIdentity()
        if (routeIdentity.surfaceKind == RaftThreadSurfaceKind.ReplyThread) return
        val threadId = routeIdentity.timelineKey ?: return
        when {
            accessResolution == ThreadAccessResolution.Resolved && canonicalAccessResolved ->
                dataSource.rememberResolvedThreadAccess(threadId, provenance, resolved = true)
            accessResolution == ThreadAccessResolution.NoPermission ||
                accessResolution == ThreadAccessResolution.Error ->
                dataSource.rememberResolvedThreadAccess(threadId, provenance, resolved = false)
        }
    }

    private fun applyRouteIntent(routePayload: RaftThreadScreenPayload) {
        val rawRouteCandidatePayload = routePayload.withoutRouteCandidateContent()
        val currentPayload = _state.value.payload
        val currentIdentity = currentPayload.resolveThreadRouteIdentity()
        val incomingIdentity = rawRouteCandidatePayload.resolveThreadRouteIdentity()
        if (!currentIdentity.canRetainThreadPageFor(incomingIdentity)) {
            diagnosticsLogger?.invoke(
                "thread_route_intent_drop reason=route_changed " +
                    "current=${currentIdentity.instanceKey} incoming=${incomingIdentity.instanceKey}"
            )
            return
        }
        val routeCandidatePayload =
            if (
                rawRouteCandidatePayload.focusedMessageId?.let { focusId ->
                    synchronized(dismissedLocalSendIdsLock) { focusId in dismissedLocalSendIds }
                } == true
            ) {
                rawRouteCandidatePayload.copy(focusedMessageId = null)
            } else {
                rawRouteCandidatePayload
            }
        // Same-identity intent updates (tab/focus/nonce) do not invalidate the
        // in-flight canonical content/access generation. Content projection
        // deliberately does not own those intent fields, so the latest intent
        // remains intact when the current generation completes.
        lastRoutePayload =
            (lastRoutePayload ?: currentPayload)
                .withRouteIntentFrom(routeCandidatePayload)
                .withoutTransientLocalSendingMessages()
        val provenance = dataSource.currentReplyCacheProvenance()
        reducePayloadPatch { current ->
            val withIntent = current.withRouteIntentFrom(routeCandidatePayload)
            val targetLocalId = withIntent.focusedMessageId?.takeIf { it.isLocalPendingSendMessageId() }
            if (targetLocalId != null && provenance != null && withIntent.messages.none { it.id == targetLocalId }) {
                dataSource.restorePendingLocalSends(
                    provenance = provenance,
                    route = withIntent.resolveThreadRouteIdentity(),
                    canonicalPayload = withIntent,
                )
            } else {
                withIntent
            }
        }
    }

    private suspend fun enrichDurableSliceConcurrently(
        slice: RaftThreadScreenPayload,
        routeContextPayload: RaftThreadScreenPayload,
        producerContext: ReplyCacheProducerContext,
        staleToken: MviStaleToken,
        seedReplyWindowsFromDisk: Boolean,
        unifiedMessageStoreEnabled: Boolean,
        stagePrefix: String,
    ): RaftThreadScreenPayload? =
        coroutineScope {
            val cardPrewarmJob =
                launch {
                    if (staleTokenStillCurrent(staleToken, stagePrefix, "card_prewarm_start", routeContextPayload)) {
                        dataSource.prewarmDurableMessageCardsIfCurrent(slice, producerContext)
                    }
                }
            val hydrated =
                localReplyPreviewHydrator.hydrateDurableSlice(
                    routePayload = routeContextPayload,
                    slice = slice,
                    context = producerContext,
                    includeRecentPageWindows = seedReplyWindowsFromDisk,
                    unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
                    isStillCurrent = {
                        staleTokenStillCurrent(staleToken, stagePrefix, "reply_preview_hydration", routeContextPayload)
                    },
                )
            if (hydrated == null) {
                cardPrewarmJob.cancel()
                return@coroutineScope null
            }
            cardPrewarmJob.join()
            if (
                !staleTokenStillCurrent(staleToken, stagePrefix, "after_inline_replies", routeContextPayload) ||
                !dataSource.isCurrentReplyCacheProvenanceForLocalSend(producerContext.provenance)
            ) {
                return@coroutineScope null
            }
            hydrated.payload
        }

    private fun launchDurableFirstFrameEnrichment(
        durableSnapshot: RaftThreadScreenPayload,
        routeContextPayload: RaftThreadScreenPayload,
        producerContext: ReplyCacheProducerContext,
        payloadOwnerScopeId: String?,
        serverId: String?,
        staleToken: MviStaleToken,
        seedReplyWindowsFromDisk: Boolean,
        unifiedMessageStoreEnabled: Boolean,
    ): Job =
        scope.launch {
            val enrichedDurable =
                enrichDurableSliceConcurrently(
                    slice = durableSnapshot,
                    routeContextPayload = routeContextPayload,
                    producerContext = producerContext,
                    staleToken = staleToken,
                    seedReplyWindowsFromDisk = seedReplyWindowsFromDisk,
                    unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
                    stagePrefix = "thread_durable_enrich",
                ) ?: return@launch
            // #proj-mobile:#269: hydration copies the slice even when no reply preview changed
            // (reply-count facts are re-applied), so compare the previews themselves. With none
            // changed there is nothing to merge: skip the author-profile seeding (it can publish
            // the members store, recomposing every row) and the state reduction. With some, seed
            // only those rows' authors: every row of the snapshot was seeded with the first frame.
            val repliesChanged = enrichedDurable.messagesWithChangedInlineRepliesFrom(durableSnapshot)
            if (repliesChanged != null) {
                dataSource.seedThreadAuthorProfiles(
                    serverId = serverId,
                    payload = repliesChanged,
                    source = "durable_last_known_replies",
                )
                initialAccessStateMutex.withLock {
                    if (!staleTokenStillCurrent(staleToken, "thread_durable_enrich", "apply", routeContextPayload)) {
                        return@withLock
                    }
                    dataSource.withCurrentReplyCacheProvenanceForLocalSend(producerContext.provenance) {
                        if (visiblePayloadOwnerScopeId != payloadOwnerScopeId) {
                            return@withCurrentReplyCacheProvenanceForLocalSend
                        }
                        reduceState { currentState ->
                            if (!routeStillCurrent(routeContextPayload, "thread_durable_enrich", "apply", currentState.payload)) {
                                currentState
                            } else {
                                val patched = currentState.payload.withMonotonicInlineRepliesFrom(enrichedDurable)
                                if (patched === currentState.payload) {
                                    currentState
                                } else {
                                    currentState.copy(payload = patched)
                                }
                            }
                        }
                    }
                }
            }
        }

    private suspend fun captureThreadRepliesPageIdentity(
        payload: RaftThreadScreenPayload,
    ): ThreadRepliesPageIdentity? {
        val context = dataSource.captureReplyCacheProducerContext() ?: return null
        return captureThreadRepliesPageIdentity(payload, context)
    }

    private fun captureThreadRepliesPageIdentity(
        payload: RaftThreadScreenPayload,
        context: ReplyCacheProducerContext,
    ): ThreadRepliesPageIdentity? = captureThreadRepliesPageIdentity(payload, context.provenance)

    private fun captureThreadRepliesPageIdentity(
        payload: RaftThreadScreenPayload,
        provenance: ReplyCacheProvenance,
    ): ThreadRepliesPageIdentity? {
        val parentScopeId =
            if (payload.surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
                payload.parentChannelId?.trim()?.takeIf { it.isNotBlank() }
            } else {
                payload.sourceThreadId?.trim()?.takeIf { it.isNotBlank() }
                    ?: payload.streamChannelId?.trim()?.takeIf { it.isNotBlank() }
            } ?: return null
        val parentScopeKind =
            when (payload.surfaceKind) {
                RaftThreadSurfaceKind.ReplyThread -> payload.parentChannelKind ?: payload.parentSurfaceKind
                // Hands b6068b41: a DM route never carries a channel kind, so `channelKind` keeps its
                // "channel" default. The server's `syncCoreReplyWindow` names a DM parent scope "dm";
                // deriving "channel" here rejected every live reply frame on DM pages, so the inline
                // preview count moved (ThreadUpdated) while its rows stayed stale.
                RaftThreadSurfaceKind.DirectMessage -> RaftThreadSurfaceKind.DirectMessage
                else -> payload.channelKind.ifBlank { payload.surfaceKind }
            }.toThreadRepliesParentScopeKind()
        return ThreadRepliesPageIdentity(
            serverId = provenance.serverId,
            principalId = provenance.principalId,
            parentScopeKind = parentScopeKind,
            parentScopeId = parentScopeId,
        ).takeIf(ThreadRepliesPageIdentity::isValid)
    }

    private fun SharedThreadState.synchronizeTimelineAndReplies(): SharedThreadState {
        val provenance = dataSource.currentReplyCacheProvenance()
        val useSyncCoreReplies =
            provenance != null &&
                dataSource.hasThreadRepliesSyncStore &&
                dataSource.isThreadRepliesSyncCoreEnabledFor(provenance.serverId) &&
                RaftThreadSurfaceKind.allowsReplyInThread(payload.surfaceKind, payload.channelKind)
        if (!useSyncCoreReplies) {
            return withSynchronizedTimelineSlice()
        }
        val page = captureThreadRepliesPageIdentity(payload, provenance)
        val projections =
            if (page != null) {
                dataSource.peekSyncCoreReplyProjectionsIfCurrent(page, provenance)
            } else {
                emptyMap()
            }
        return withSynchronizedTimelineSlice(
            syncCoreProjections = projections,
            useSyncCoreReplies = true,
            syncCorePageResolved = page != null,
        )
    }

    private fun resetSyncCoreRepliesObserverForStart() {
        val toCancel =
            synchronized(syncCoreRepliesObserverLock) {
                syncCoreRepliesObserverEpoch += 1L
                syncCoreRepliesObserverCleared = false
                syncCoreRepliesObserverBinding = null
                syncCoreRepliesObserverJob.also { syncCoreRepliesObserverJob = null }
            }
        toCancel?.cancel()
    }

    private fun cancelSyncCoreRepliesObserver(markCleared: Boolean = false) {
        val toCancel =
            synchronized(syncCoreRepliesObserverLock) {
                syncCoreRepliesObserverEpoch += 1L
                if (markCleared) {
                    syncCoreRepliesObserverCleared = true
                }
                syncCoreRepliesObserverBinding = null
                syncCoreRepliesObserverJob.also { syncCoreRepliesObserverJob = null }
            }
        toCancel?.cancel()
    }

    private fun cancelSyncCoreRepliesObserverIfMatches(binding: SyncCoreRepliesObserverBinding) {
        val toCancel =
            synchronized(syncCoreRepliesObserverLock) {
                if (syncCoreRepliesObserverBinding != binding) return
                syncCoreRepliesObserverEpoch += 1L
                syncCoreRepliesObserverBinding = null
                syncCoreRepliesObserverJob.also { syncCoreRepliesObserverJob = null }
            }
        toCancel?.cancel()
    }

    private fun ensureSyncCoreReplyProjectionsObserver(
        payload: RaftThreadScreenPayload,
        provenanceOverride: ReplyCacheProvenance? = null,
    ) {
        val provenance = provenanceOverride ?: dataSource.currentReplyCacheProvenance()
        val useSyncCoreReplies =
            provenance != null &&
                dataSource.hasThreadRepliesSyncStore &&
                dataSource.isThreadRepliesSyncCoreEnabledFor(provenance.serverId) &&
                RaftThreadSurfaceKind.allowsReplyInThread(payload.surfaceKind, payload.channelKind)
        val page =
            if (useSyncCoreReplies) {
                captureThreadRepliesPageIdentity(payload, provenance)
            } else {
                null
            }
        if (!useSyncCoreReplies || page == null || provenance == null) {
            cancelSyncCoreRepliesObserver()
            return
        }
        val desiredBinding = SyncCoreRepliesObserverBinding(provenance = provenance, page = page)
        val capturedEpoch =
            synchronized(syncCoreRepliesObserverLock) {
                if (syncCoreRepliesObserverCleared) return
                val existing = syncCoreRepliesObserverBinding
                if (
                    existing != null &&
                    existing.page == desiredBinding.page &&
                    (
                        desiredBinding.provenance.isCurrentOrSuccessorForLocalSend(existing.provenance) ||
                            existing.provenance.isCurrentOrSuccessorForLocalSend(desiredBinding.provenance)
                        ) &&
                    syncCoreRepliesObserverJob?.isActive == true
                ) {
                    return
                }
                syncCoreRepliesObserverEpoch
            }
        val projectionsFlow =
            dataSource.observeSyncCoreReplyProjectionsIfCurrent(page, provenance)
                ?: run {
                    cancelSyncCoreRepliesObserver()
                    return
                }
        val initialPeeked = dataSource.peekSyncCoreReplyProjectionsIfCurrent(page, provenance)
        if (initialPeeked.isNotEmpty()) {
            dataSource.seedSyncCoreReplyAuthorProfiles(
                serverId = provenance.serverId,
                projections = initialPeeked.values,
                source = "sync_core_thread_replies_peek",
            )
        }
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                var lastSeeded = initialPeeked
                var firstEmission = true
                projectionsFlow.collect { projections ->
                    if (
                        !dataSource.isCurrentReplyCacheProvenanceForLocalSend(provenance) ||
                        !dataSource.isThreadRepliesSyncCoreEnabledFor(provenance.serverId)
                    ) {
                        cancelSyncCoreRepliesObserverIfMatches(desiredBinding)
                        return@collect
                    }
                    if (projections.isNotEmpty()) {
                        val changedProjections =
                            projections.values.filter { projection ->
                                lastSeeded[projection.identity.parentMessageId] !== projection
                            }
                        if (changedProjections.isNotEmpty()) {
                            dataSource.seedSyncCoreReplyAuthorProfiles(
                                serverId = provenance.serverId,
                                projections = changedProjections,
                                source = "sync_core_thread_replies",
                            )
                        }
                    }
                    val wasFirst = firstEmission
                    firstEmission = false
                    lastSeeded = projections
                    if (!wasFirst || projections != initialPeeked) {
                        reduceState { current -> current }
                    }
                }
            }
        var installed = false
        val previousJob =
            synchronized(syncCoreRepliesObserverLock) {
                if (syncCoreRepliesObserverCleared || syncCoreRepliesObserverEpoch != capturedEpoch) {
                    null
                } else {
                    syncCoreRepliesObserverEpoch += 1L
                    installed = true
                    val old = syncCoreRepliesObserverJob
                    syncCoreRepliesObserverBinding = desiredBinding
                    syncCoreRepliesObserverJob = job
                    old
                }
            }
        if (!installed) {
            job.cancel()
            return
        }
        previousJob?.cancel()
        job.start()
    }

    private fun RaftThreadScreenPayload.withAcceptedThreadRepliesRebaseline(
        previous: RaftThreadScreenPayload,
        page: ThreadRepliesPageIdentity?,
        generation: Long?,
        expectedProvenance: ReplyCacheProvenance? = null,
        syncCoreGeneration: Long? = null,
        rawAuthoritativeSummaries: ThreadReplySummariesSnapshot? = null,
    ): RaftThreadScreenPayload {
        val authorityAvailable =
            replySummariesAuthority == build.raft.app.data.ThreadReplySummariesAuthority.Embedded ||
                replySummariesAuthority == build.raft.app.data.ThreadReplySummariesAuthority.Targeted
        val resolvedSyncCorePage =
            page
                ?: expectedProvenance?.let { provenance ->
                    captureThreadRepliesPageIdentity(this, provenance)
                }
        if (page == null || generation == null || !authorityAvailable) {
            if (page != null && generation != null) {
                threadRepliesSyncHost.abortAuthoritativeRebaseline(page, generation)
            }
            if (page != null && syncCoreGeneration != null && expectedProvenance != null) {
                dataSource.abortSyncCoreReplyRebaseline(page, expectedProvenance, syncCoreGeneration)
            }
            if (
                page == null &&
                authorityAvailable &&
                expectedProvenance != null &&
                resolvedSyncCorePage != null &&
                rawAuthoritativeSummaries != null &&
                rawAuthoritativeSummaries.channelSummariesAuthoritative &&
                RaftThreadSurfaceKind.allowsReplyInThread(surfaceKind, channelKind) &&
                isSyncCoreReplyRebaselineEnabled(expectedProvenance)
            ) {
                // #proj-mobile:#269: O(parents) store work, off the main thread like the rebaseline commit.
                runSyncCoreReplyRebaselineWork {
                    val previousByIdFallback =
                        (previous.messages + listOfNotNull(previous.originMessage)).associateBy { it.id }
                    val existingSyncCoreProjections =
                        dataSource.peekSyncCoreReplyProjectionsIfCurrent(resolvedSyncCorePage, expectedProvenance)
                    val zeroReplyParents =
                        (messages + listOfNotNull(originMessage)).mapNotNull { message ->
                            if (message.id in rawAuthoritativeSummaries.channelSummaryParentIds) return@mapNotNull null
                            if (message.replyCount > 0) return@mapNotNull null
                            val threadChannelId =
                                message.threadChannelId?.trim()?.takeIf { it.isNotBlank() }
                                    ?: previousByIdFallback[message.id]?.threadChannelId?.trim()?.takeIf { it.isNotBlank() }
                                    ?: existingSyncCoreProjections[message.id]?.identity?.threadChannelId?.takeIf { it.isNotBlank() }
                                    ?: return@mapNotNull null
                            message.id to threadChannelId
                        }
                    val syncCoreSnapshots =
                        rawAuthoritativeSummaries.toAuthoritativeReplySnapshots(
                            page = resolvedSyncCorePage,
                            zeroReplyParents = zeroReplyParents,
                        )
                    if (syncCoreSnapshots.isNotEmpty()) {
                        // Never synthesize a post-hoc rebaseline generation after a fetch: doing so
                        // would drop concurrent live frames that arrived while the fetch was in flight
                        // and could steal another active rebaseline on the same page. Monotonic ingest
                        // safely promotes LocalCache/LocalChildSynthesized/empty scopes to Authoritative.
                        dataSource.ingestAuthoritativeReplySummariesIfCurrent(
                            page = resolvedSyncCorePage,
                            expectedProvenance = expectedProvenance,
                            snapshots = syncCoreSnapshots,
                        )
                    }
                }
            }
            return withAcceptedThreadRepliesProjection(emptyMap(), previous)
                .copy(replySummariesAuthority = previous.replySummariesAuthority)
        }
        val previousById =
            (previous.messages + listOfNotNull(previous.originMessage)).associateBy { it.id }
        val snapshots =
            (messages + listOfNotNull(originMessage)).mapNotNull { message ->
                val previousMessage = previousById[message.id]
                val threadChannelId =
                    message.threadChannelId?.trim()?.takeIf { it.isNotBlank() }
                        ?: previousMessage?.threadChannelId?.trim()?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                val model = message.inlineReplies
                when {
                    model != null ->
                        ThreadRepliesAuthoritativeSnapshot(
                            identity =
                                ThreadRepliesScopeIdentity(
                                    page = page,
                                    parentMessageId = message.id,
                                    threadChannelId = threadChannelId,
                                ),
                            replies = model.replies,
                            replyCount = model.replyCount,
                        )
                    message.replyCount <= 0 ->
                        ThreadRepliesAuthoritativeSnapshot(
                            identity =
                                ThreadRepliesScopeIdentity(
                                    page = page,
                                    parentMessageId = message.id,
                                    threadChannelId = threadChannelId,
                                ),
                            replies = emptyList(),
                            replyCount = 0,
                        )
                    else -> null // malformed/missing summary for a positive-count parent: fail closed per scope
                }
            }
        val accepted =
            threadRepliesSyncHost.ingestAuthoritativeSnapshots(
                page = page,
                generation = generation,
                snapshots = snapshots,
                withCommitAdmission =
                    expectedProvenance?.let { provenance ->
                        { commit ->
                            dataSource.withCurrentReplyCacheProvenanceForLocalSend(provenance) {
                                commit()
                            }
                        }
                    },
            )
                ?: run {
                    if (syncCoreGeneration != null && expectedProvenance != null) {
                        dataSource.abortSyncCoreReplyRebaseline(page, expectedProvenance, syncCoreGeneration)
                    }
                    return withAcceptedThreadRepliesProjection(emptyMap(), previous)
                        .copy(replySummariesAuthority = previous.replySummariesAuthority)
                }
        if (syncCoreGeneration != null && expectedProvenance != null) {
            val parentCandidates = messages + listOfNotNull(originMessage)
            runSyncCoreReplyRebaselineWork {
                commitSyncCoreReplyRebaseline(
                    page = page,
                    expectedProvenance = expectedProvenance,
                    syncCoreGeneration = syncCoreGeneration,
                    rawAuthoritativeSummaries = rawAuthoritativeSummaries,
                    parentCandidates = parentCandidates,
                    previousById = previousById,
                )
            }
        }
        // With mobile_thread_replies_sync_core_v0 on, the SyncCore store writes the windows through
        // itself; without the store, or with the flag off (no SyncCore rebaseline runs), the accepted
        // windows go to the reply-window cache here.
        if (!dataSource.hasThreadRepliesSyncStore || !isSyncCoreReplyRebaselineEnabled(expectedProvenance)) {
            dataSource.recordReplyWindows(accepted.values)
        }
        return withAcceptedThreadRepliesProjection(accepted, previous)
            .copy(replySummariesAuthority = previous.replySummariesAuthority)
    }

    private fun runSyncCoreReplyRebaselineWork(work: () -> Unit) = syncCoreReplyWorkRunner.run(work)

    /**
     * #proj-mobile:#269: the SyncCore reply rebaseline only feeds readers gated by
     * mobile_thread_replies_sync_core_v0, so it does not run while the flag is off. A null provenance keeps
     * the previous behaviour (the store owns the windows).
     */
    private fun isSyncCoreReplyRebaselineEnabled(provenance: ReplyCacheProvenance?): Boolean =
        provenance == null || dataSource.isThreadRepliesSyncCoreEnabledFor(provenance.serverId)

    private fun commitSyncCoreReplyRebaseline(
        page: ThreadRepliesPageIdentity,
        expectedProvenance: ReplyCacheProvenance,
        syncCoreGeneration: Long,
        rawAuthoritativeSummaries: ThreadReplySummariesSnapshot?,
        parentCandidates: List<RaftThreadMessageItem>,
        previousById: Map<String, RaftThreadMessageItem>,
    ) {
        if (rawAuthoritativeSummaries == null || !rawAuthoritativeSummaries.channelSummariesAuthoritative) {
            dataSource.abortSyncCoreReplyRebaseline(page, expectedProvenance, syncCoreGeneration)
            return
        }
        val existingSyncCoreProjections =
            dataSource.peekSyncCoreReplyProjectionsIfCurrent(page, expectedProvenance)
        val zeroReplyParents =
            parentCandidates.mapNotNull { message ->
                if (message.id in rawAuthoritativeSummaries.channelSummaryParentIds) return@mapNotNull null
                if (message.replyCount > 0) return@mapNotNull null
                val threadChannelId =
                    message.threadChannelId?.trim()?.takeIf { it.isNotBlank() }
                        ?: previousById[message.id]?.threadChannelId?.trim()?.takeIf { it.isNotBlank() }
                        ?: existingSyncCoreProjections[message.id]?.identity?.threadChannelId?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                message.id to threadChannelId
            }
        val syncCoreSnapshots =
            rawAuthoritativeSummaries.toAuthoritativeReplySnapshots(
                page = page,
                zeroReplyParents = zeroReplyParents,
            )
        val committed =
            dataSource.commitSyncCoreReplyRebaseline(
                page = page,
                expectedProvenance = expectedProvenance,
                generation = syncCoreGeneration,
                snapshots = syncCoreSnapshots,
            )
        if (!committed && syncCoreSnapshots.isNotEmpty()) {
            // Generation was superseded by a concurrent rebaseline on the same session-scoped
            // page (e.g., overlapping refresh + secondary hydration). Fold monotonically so
            // authoritative summaries + disk persistence are never silently dropped; if the
            // newer rebaseline already committed fresher data this is a reference-stable no-op.
            dataSource.ingestAuthoritativeReplySummariesIfCurrent(
                page = page,
                expectedProvenance = expectedProvenance,
                snapshots = syncCoreSnapshots,
            )
        }
    }

    private data class RefreshOutcome(
        val scheduleNextActivityPreviewSilentRetry: Boolean = false,
    )

    private suspend fun refresh(
        basePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken = routeStaleToken,
        reusePrewarm: Boolean = false,
        explicitRetry: Boolean = false,
        activityPreviewSilentRetryAttempt: Int = 0,
    ): RefreshOutcome {
        val refreshStartedAt = TimeSource.Monotonic.markNow()
        val realtimeFold = beginInFlightRealtimeFold(staleToken)
        return try {
            refreshOnce(
                basePayload = basePayload,
                staleToken = staleToken,
                reusePrewarm = reusePrewarm,
                explicitRetry = explicitRetry,
                refreshStartedAt = refreshStartedAt,
                realtimeFold = realtimeFold,
                activityPreviewSilentRetryAttempt = activityPreviewSilentRetryAttempt,
            )
        } catch (cancelled: CancellationException) {
            // Hands 7e198cab: a refresh cut short (the page was left, or a newer route replaced it) used to
            // leave no result line, so a log could not tell "still loading" from "abandoned".
            diagnosticsLogger?.invoke(
                "thread_refresh_result threadId=${basePayload.sourceThreadId.orEmpty()} result=cancelled " +
                    "durationMs=${refreshStartedAt.elapsedNow().inWholeMilliseconds}"
            )
            throw cancelled
        } finally {
            endInFlightRealtimeFold(realtimeFold)
        }
    }

    private suspend fun refreshOnce(
        basePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        reusePrewarm: Boolean,
        explicitRetry: Boolean,
        refreshStartedAt: TimeSource.Monotonic.ValueTimeMark,
        realtimeFold: InFlightRealtimeFold,
        activityPreviewSilentRetryAttempt: Int = 0,
    ): RefreshOutcome {
        val refreshProducerContext = dataSource.captureReplyCacheProducerContext() ?: return RefreshOutcome()
        val refreshProvenance = refreshProducerContext.provenance
        if (
            explicitRetry &&
            !dataSource.clearRememberedReplyThreadAccessFailure(basePayload, refreshProducerContext)
        ) {
            return RefreshOutcome()
        }
        var refreshStartState = _state.value
        val resolvingInitialAccessAtStart =
            refreshStartState.accessResolution != ThreadAccessResolution.Resolved
        val retryingReadOnlyParentAccess =
            refreshStartState.accessResolution == ThreadAccessResolution.Resolved &&
                !refreshStartState.writeActionsEnabled
        if (resolvingInitialAccessAtStart) {
            initialAccessStateMutex.withLock {
                val admitted =
                    dataSource.withCurrentReplyCacheProvenanceForLocalSend(refreshProvenance) {
                        refreshStartState =
                            reduceStateTransition { latest ->
                                val preservePositiveReplyCandidate =
                                    latest.payload.surfaceKind == RaftThreadSurfaceKind.ReplyThread &&
                                        latest.replyParentAuthority == ReplyParentAuthorityStatus.Writable &&
                                        latest.initialHomeAccessCandidate?.let { it.joined && it.permissions.canSend } == true
                                latest.copy(
                                    accessResolution = ThreadAccessResolution.Loading,
                                    canonicalAccessResolved = false,
                                    provisionalCanonicalAccess = false,
                                    initialHomeAccessLookupComplete =
                                        if (preservePositiveReplyCandidate) latest.initialHomeAccessLookupComplete else false,
                                    initialHomeAccessCandidate =
                                        if (preservePositiveReplyCandidate) latest.initialHomeAccessCandidate else null
                                )
                            }.committed
                    }
                if (admitted == null) {
                    return RefreshOutcome()
                }
            }
            if (!dataSource.isCurrentReplyCacheProvenanceForLocalSend(refreshProvenance)) return RefreshOutcome()
            launchInitialAccessResolution(basePayload, staleToken)
        } else if (retryingReadOnlyParentAccess) {
            // A readable reply timeline must stay terminal while Refresh retries
            // its auxiliary parent capability. Resetting canonical access here
            // would let a transient reply refresh error cover preserved history.
            launchInitialAccessResolution(basePayload, staleToken)
        }
        val existing = refreshStartState.payload
        if (!routeStillCurrent(basePayload, "thread_refresh", "start", existing)) {
            return RefreshOutcome()
        }
        launchTaskConversationTitle(existing, basePayload, staleToken)
        val refreshObservedMessageIds = existing.messages.mapTo(mutableSetOf()) { message -> message.id }
        val deliveredSeqAtRefreshStart =
            basePayload.resolveThreadRouteIdentity().timelineChannelId?.let { conversationId ->
                dataSource.latestDeliveredMessage(conversationId, refreshProvenance)?.seq
            }
        val repliesPageIdentity = captureThreadRepliesPageIdentity(basePayload, refreshProducerContext)
        val repliesRebaselineGeneration =
            repliesPageIdentity?.let { page ->
                val generation = ++nextThreadRepliesRebaselineGeneration
                generation.takeIf { threadRepliesSyncHost.beginAuthoritativeRebaseline(page, generation) }
            }
        val syncCoreRepliesRebaselineGeneration =
            if (
                basePayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread ||
                basePayload.channelKind.normalizedThreadChannelKind() == RaftTaskConversationChannelKind ||
                !dataSource.isThreadRepliesSyncCoreEnabledFor(refreshProvenance.serverId)
            ) {
                null
            } else {
                repliesPageIdentity?.let { page ->
                    dataSource.beginSyncCoreReplyRebaseline(page, refreshProvenance)
                }
            }
        var repliesRebaselineFinalized = false
        fun abortRepliesRebaseline() {
            if (repliesRebaselineFinalized) return
            repliesRebaselineFinalized = true
            if (repliesPageIdentity != null && repliesRebaselineGeneration != null) {
                threadRepliesSyncHost.abortAuthoritativeRebaseline(
                    repliesPageIdentity,
                    repliesRebaselineGeneration,
                )
            }
            if (repliesPageIdentity != null && syncCoreRepliesRebaselineGeneration != null) {
                dataSource.abortSyncCoreReplyRebaseline(
                    repliesPageIdentity,
                    refreshProvenance,
                    syncCoreRepliesRebaselineGeneration,
                )
            }
        }
        fun dropForOwnerChange(stage: String, result: DataResult<RaftThreadScreenPayload>? = null) {
            abortRepliesRebaseline()
            diagnosticsLogger?.invoke(
                "thread_refresh_result threadId=${basePayload.sourceThreadId.orEmpty()} " +
                    "result=${result?.threadDiagnosticsResult().orEmpty()} ignored=true " +
                    "reason=owner_changed stage=$stage " +
                    "durationMs=${refreshStartedAt.elapsedNow().inWholeMilliseconds}"
            )
        }
        val hasRenderableContent = existing.hasRenderableThreadContent()
        var refetchCapped = false
        var initialAuthoritativeReplySnapshot: ThreadSnapshot? = null
        val result: DataResult<RaftThreadScreenPayload>
        val latest: RaftThreadScreenPayload
        val repliesProjectedResult: RaftThreadScreenPayload?
        try {
            if (!dataSource.isCurrentReplyCacheProvenanceForLocalSend(refreshProvenance)) {
                dropForOwnerChange("before_loading")
                return RefreshOutcome()
            }
            diagnosticsLogger?.invoke(
                "thread_refresh_start threadId=${basePayload.sourceThreadId.orEmpty()} " +
                    "existingStatus=${existing.status} existingMessages=${existing.messages.size} " +
                    "hasRenderableContent=$hasRenderableContent"
            )
            val loadingBase =
                if (hasRenderableContent || existing.isDurableEmptyStandIn()) {
                    val clearSupersededOlder =
                        existing.olderMessagesStatus == "loading" &&
                            loadOlderState?.staleToken?.isCurrent(staleToken) != true
                    if (clearSupersededOlder) {
                        loadOlderState = null
                    }
                    val clearSupersededNewer =
                        existing.newerMessagesStatus == "loading" &&
                            loadNewerState?.staleToken?.isCurrent(staleToken) != true
                    existing.withRouteContext(basePayload).withActivityPreviewsRetrying().copy(
                        backgroundRefreshing = true,
                        olderMessagesStatus = if (clearSupersededOlder) "idle" else existing.olderMessagesStatus,
                        newerMessagesStatus = if (clearSupersededNewer) "idle" else existing.newerMessagesStatus,
                    )
                } else {
                    basePayload.copy(status = "loading", backgroundRefreshing = false, errorCode = null, errorServerMessage = null, errorTraceId = null)
                }
            diagnosticsLogger?.invoke(
                "thread_loading_patch threadId=${basePayload.sourceThreadId.orEmpty()} status=${loadingBase.status} " +
                    "messages=${loadingBase.messages.size} " + loadingBase.originDiagnostics()
            )
            val loadingAdmitted =
                dataSource.withCurrentReplyCacheProvenanceForLocalSend(refreshProvenance) {
                    if (explicitRetry) {
                        markLoadingRevealElapsedImmediately()
                    }
                    reducePayloadPatch { currentPayload ->
                        if (!routeStillCurrent(basePayload, "thread_refresh", "loading_apply", currentPayload)) {
                            return@reducePayloadPatch currentPayload
                        }
                        currentPayload.withThreadContentProjectionFrom(loadingBase)
                    }
                }
            if (loadingAdmitted == null) {
                dropForOwnerChange("loading_apply")
                return RefreshOutcome()
            }
            afterRefreshLoadingStateApplied?.invoke(_state.value.payload)
            if (!hasRenderableContent) {
                delay(SharedThreadFirstFrameDelayMillis)
            }
            // Message storage Phase 2b: this request's own page is the durable write (no separate enter fetch). The ticket
            // (realtime baseline, partition generation, write revision) is taken BEFORE the request.
            val enteredRoute = basePayload.resolveThreadRouteIdentity()
            val enteredReplyParent = basePayload.durableReplyParentOrNull()
            val enteredTicket = dataSource.beginEnteredPageIfCurrent(enteredRoute, refreshProducerContext, enteredReplyParent)
            // A reply route whose stream this request resolves cannot take a ticket yet; the revision and generation are
            // still read now, before the request, for the ticket taken after it.
            val resolvesItsStream =
                enteredTicket == null && enteredReplyParent != null && enteredRoute.timelineChannelId == null &&
                    dataSource.hasEnteredPageWriter
            val enteredStamp = if (resolvesItsStream) dataSource.durableRequestStampIfCurrent(refreshProducerContext) else null
            var enteredPage: ThreadDurableEnteredPage? = null
            // Capture the raw page only when it can be written (a writer that took a ticket, or will after the request).
            val onEnteredPage: ((ThreadDurableEnteredPage) -> Unit)? =
                if (enteredTicket != null || resolvesItsStream) { page -> enteredPage = page } else null
            result =
                try {
                    dataSource.fetchThreadPayloadForContext(
                        basePayload = basePayload,
                        expectedContext = refreshProducerContext,
                        persistResult = true,
                        reusePrewarm = reusePrewarm,
                        replaceReplyAccessFailure = explicitRetry,
                        onFocusedContextPage = ::launchDurableContextPagePersist,
                        onEnteredPage = onEnteredPage,
                        onSupersededCanonicalResult = { superseded ->
                            applySupersededCanonicalAccess(basePayload, staleToken, refreshProvenance, superseded)
                            applySupersededActivitySeedBodies(basePayload, staleToken, refreshProvenance, superseded)
                            applySupersededAnchorContext(
                                basePayload,
                                staleToken,
                                refreshProvenance,
                                superseded,
                                refreshObservedMessageIds,
                            )
                        },
                        onCanonicalRefetchCapped = { refetchCapped = true },
                        foldsRealtimeIntoSupersededResult = { messageIds -> realtimeFold.holdsAll(messageIds) },
                        onAuthoritativeReplySnapshot =
                            if (
                                dataSource.hasThreadRepliesSyncStore &&
                                RaftThreadSurfaceKind.allowsReplyInThread(basePayload.surfaceKind, basePayload.channelKind)
                            ) {
                                { snapshot -> initialAuthoritativeReplySnapshot = snapshot }
                            } else {
                                null
                            },
                    )
                } finally {
                    // Superseded content is not a durable baseline either.
                    if (refetchCapped) enteredPage = null
                    launchEnteredPagePersist(enteredTicket, enteredStamp, enteredPage, basePayload, refreshProducerContext)
                }
            latest = _state.value.payload
            if (
                !dataSource.isCurrentReplyCacheProvenanceForLocalSend(refreshProvenance) ||
                (result is DataResult.Error && result.error.code == ReplyCacheProvenanceStaleCode)
            ) {
                dropForOwnerChange("after_fetch", result)
                return RefreshOutcome()
            }
            if (
                !staleTokenStillCurrent(staleToken, "thread_refresh", "after_fetch", basePayload, latest) ||
                !routeStillCurrent(basePayload, "thread_refresh", "after_fetch", latest)
            ) {
                abortRepliesRebaseline()
                diagnosticsLogger?.invoke(
                    "thread_refresh_result threadId=${basePayload.sourceThreadId.orEmpty()} " +
                        "result=${result.threadDiagnosticsResult()} ignored=true reason=stale_route " +
                        "durationMs=${refreshStartedAt.elapsedNow().inWholeMilliseconds}"
                )
                return RefreshOutcome()
            }
            if (refetchCapped && result is DataResult.Content) {
                // The capped result is superseded: a delete or edit that landed mid-fetch may be missing
                // from it, and the stable-timeline merge would let it win over the live timeline. Keep the
                // visible content (the loading shell if there is none), commit and cache nothing, and
                // refresh once more after a pause; access may already be provisional from the first round.
                abortRepliesRebaseline()
                diagnosticsLogger?.invoke(
                    "thread_refresh_result threadId=${basePayload.sourceThreadId.orEmpty()} " +
                        "result=${result.threadDiagnosticsResult()} ignored=true reason=superseded_capped " +
                        "durationMs=${refreshStartedAt.elapsedNow().inWholeMilliseconds}"
                )
                launchCappedRefreshFollowUp(basePayload, staleToken)
                return RefreshOutcome()
            }
            if (
                !explicitRetry &&
                result is DataResult.Error &&
                result.isTransientThreadRefreshError() &&
                latest.hasTruncatedActivityPreview() &&
                appForeground &&
                activityPreviewSilentRetryAttempt < activityPreviewSilentRetryDelaysMillis.size
            ) {
                abortRepliesRebaseline()
                diagnosticsLogger?.invoke(
                    "thread_refresh_result threadId=${basePayload.sourceThreadId.orEmpty()} " +
                        "result=${result.threadDiagnosticsResult()} ignored=false reason=activity_preview_silent_retry " +
                        "attempt=$activityPreviewSilentRetryAttempt " +
                        "durationMs=${refreshStartedAt.elapsedNow().inWholeMilliseconds}"
                )
                if (activityPreviewSilentRetryAttempt == 0) {
                    launchActivityPreviewSilentRetry(basePayload, staleToken)
                }
                return RefreshOutcome(scheduleNextActivityPreviewSilentRetry = true)
            }
            repliesProjectedResult =
                (result as? DataResult.Content)
                    ?.data
                    ?.withRouteContext(basePayload)
                    ?.let { fetched ->
                        repliesRebaselineFinalized = true
                        fetched.withAcceptedThreadRepliesRebaseline(
                            previous = latest,
                            page = repliesPageIdentity,
                            generation = repliesRebaselineGeneration,
                            expectedProvenance = refreshProvenance,
                            syncCoreGeneration = syncCoreRepliesRebaselineGeneration,
                            rawAuthoritativeSummaries = initialAuthoritativeReplySnapshot?.replySummaries,
                        )
                    }
        } finally {
            if (!repliesRebaselineFinalized) {
                abortRepliesRebaseline()
            }
        }
        if (!dataSource.isCurrentReplyCacheProvenanceForLocalSend(refreshProvenance)) {
            dropForOwnerChange("after_rebaseline", result)
            return RefreshOutcome()
        }
        val refreshHeldFactsMerge = dataSource.refreshHeldFactsMergeFor(refreshProvenance.serverId)
        val visiblePayload =
            repliesProjectedResult
                ?.preserveStableTimelineFrom(
                    previous = latest,
                    preserveAuxiliaryProjectionFromPrevious = true,
                    heldFacts = refreshHeldFactsMerge,
                )
                ?.asLoadedEmptyReplyThreadPayload()
        val contentHasUncoveredTruncatedPreview =
            result is DataResult.Content && visiblePayload?.hasTruncatedActivityPreview() == true
        val willSilentRetryOnUncoveredContent =
            contentHasUncoveredTruncatedPreview &&
                !explicitRetry &&
                appForeground &&
                activityPreviewSilentRetryAttempt < activityPreviewSilentRetryDelaysMillis.size
        val errorBase = anchorPendingFallbackFor(latest) ?: latest
        val fellBackFromAnchorPending = result is DataResult.Error && errorBase !== latest
        val nextPayload =
            when (result) {
                is DataResult.Content ->
                    (visiblePayload ?: result.data.withRouteContext(basePayload).asLoadedEmptyReplyThreadPayload())
                        .let { payload ->
                            if (contentHasUncoveredTruncatedPreview && !willSilentRetryOnUncoveredContent) {
                                payload.withActivityPreviewsSettled()
                            } else {
                                payload
                            }
                        }
                        .copy(errorCode = null, errorServerMessage = null, errorTraceId = null)
                is DataResult.Empty ->
                    if (result.reason == EmptyReason.NoMessages) {
                        latest.asRefreshEmpty(basePayload)
                    } else {
                        latest.asRefreshFailed("empty_thread")
                    }
                is DataResult.Error ->
                    // Hands 7e198cab: an anchored open still waiting at its anchor falls back to the
                    // local frame it held back (offline keeps showing what this device has).
                    errorBase.asRefreshFailed(result.error.code, result.error.traceId)
                is DataResult.NoPermission -> {
                    // Canonical fetch says we can no longer read this thread:
                    // the cached first-frame candidate is unrecoverable-stale
                    // (permission/visibility change) — drop it. Transient
                    // network errors deliberately keep the warm cache.
                    latest.asRefreshNoPermission(
                        basePayload,
                        result.blocker.code,
                        result.blocker.serverMessage,
                        result.blocker.traceId
                    )
                }
            }.let { base ->
                // A durable last-known frame survives only a transient failure; any canonical answer
                // (content, empty, no permission) or permanent/unavailable error replaces it and clears
                // the stand-in flag.
                val nextDurableLastKnown =
                    (if (result is DataResult.Error) errorBase else latest).durableLastKnown &&
                        when (result) {
                            is DataResult.Error -> !result.isPermanentThreadAccessOrUnavailableError()
                            is DataResult.Empty -> result.reason != EmptyReason.NoMessages
                            else -> false
                        }
                val nextMainLoadFailed =
                    when (result) {
                        is DataResult.Error -> true
                        is DataResult.Empty -> result.reason != EmptyReason.NoMessages
                        else -> false
                    }
                if (nextDurableLastKnown && nextMainLoadFailed) {
                    // #proj-mobile:#388: once the initial load fails offline, keep paging open ONLY
                    // when more stored rows remain inside the SAME proven contiguous SQLite segment;
                    // otherwise close cleanly while preserving `durableReachedOldest` so the single
                    // outer boundary row renders "Older messages are not available offline".
                    val offlineCanLoadMoreBefore = base.canLoadMoreBefore && base.durableHasOlderStored
                    val offlineCanLoadMoreAfter = base.canLoadMoreAfter && base.durableHasNewerStored
                    base.copy(
                        backgroundRefreshing = false,
                        durableLastKnown = true,
                        mainLoadFailed = true,
                        canLoadMoreBefore = offlineCanLoadMoreBefore,
                        canLoadMoreAfter = offlineCanLoadMoreAfter,
                        olderMessagesStatus = if (offlineCanLoadMoreBefore) base.olderMessagesStatus else "idle",
                        newerMessagesStatus = if (offlineCanLoadMoreAfter) base.newerMessagesStatus else "idle",
                    )
                } else {
                    base.copy(
                        backgroundRefreshing = willSilentRetryOnUncoveredContent,
                        durableLastKnown = nextDurableLastKnown,
                        durableTailGapKnown = if (nextDurableLastKnown) base.durableTailGapKnown else false,
                        durableStandInSource =
                            if (nextDurableLastKnown) {
                                base.durableStandInSource
                            } else {
                                ThreadDurableStandInSource.Durable
                            },
                        mainLoadFailed = nextMainLoadFailed,
                    )
                }
            }
        // #proj-mobile:#437: settle any pending deferred `mobile.push.opened` BEFORE committing state
        // so `landing_unread` reflects pre-read-advance state before `MarkVisibleRead` runs.
        run {
            val contentData = (result as? DataResult.Content)?.data
            val landingOk =
                result is DataResult.Content ||
                    (result is DataResult.Empty && result.reason == EmptyReason.NoMessages)
            val witness = contentData?.landingUnreadWitness ?: ThreadLandingUnreadWitness.None
            val fallbackUnread = preReadFallbackUnreadForRoute
            val landingUnread =
                when {
                    !landingOk -> null
                    result is DataResult.Empty -> 0
                    markVisibleReadDispatchedForRoute -> fallbackUnread ?: witness.unreadCount
                    witness.unreadCount != null ->
                        if (witness.truncatedWindow && fallbackUnread != null && fallbackUnread > witness.unreadCount) {
                            fallbackUnread
                        } else {
                            witness.unreadCount
                        }
                    else -> fallbackUnread
                }
            val candidateIds =
                listOfNotNull(
                    basePayload.sourceThreadId,
                    basePayload.streamChannelId,
                    contentData?.sourceThreadId,
                    contentData?.streamChannelId,
                ).mapNotNull { it.trim().takeIf { id -> id.isNotEmpty() } }.toSet()
            build.raft.app.data.RaftPushDeliveryTrace.completeDeferredOpenForConversation(
                serverId = refreshProducerContext.session.currentServerId,
                candidateConversationIds = candidateIds,
                parentMessageId = basePayload.parentMessageId ?: contentData?.parentMessageId,
                landingLoadOk = landingOk,
                landingUnread = landingUnread,
            )
        }
        var committedPayload: RaftThreadScreenPayload? = null
        val committed =
            initialAccessStateMutex.withLock<Boolean?> {
                val identityPayload = _state.value.payload
                val replyIdentities =
                    repliesPageIdentity?.let { page ->
                        nextPayload.threadRepliesScopeIdentities(page, identityPayload)
                    }.orEmpty()
                fun commitWithAcceptedReplies(
                    acceptedReplies: Map<String, ThreadRepliesAcceptedProjection>,
                ): Boolean? =
                    dataSource.withCurrentReplyCacheProvenanceForLocalSend(refreshProvenance) {
                        val initialPayload = _state.value.payload
                        if (
                            !staleTokenStillCurrent(
                                staleToken,
                                "thread_refresh",
                                "access_apply",
                                basePayload,
                                initialPayload,
                            ) ||
                            !routeStillCurrent(basePayload, "thread_refresh", "apply", initialPayload)
                        ) {
                            false
                        } else {
                            // artin #110: fold held live events onto the canonical answer ONCE before the
                            // CAS loop so reaction-guard consumption never repeats across CAS retries.
                            val foldedNextPayload =
                                if (result is DataResult.Content) {
                                    nextPayload.withInFlightRealtimeFolded(realtimeFold, heldFacts = refreshHeldFactsMerge)
                                } else {
                                    nextPayload
                                }
                            var staleDropKind: String? = null
                            var staleDropPayload: RaftThreadScreenPayload? = null
                            var committedAccessResolution: ThreadAccessResolution? = null
                            var committedCanonicalResolved = false
                            val reduction =
                                reduceStateTransition { currentState ->
                                    staleDropKind = null
                                    staleDropPayload = null
                                    committedAccessResolution = null
                                    committedCanonicalResolved = false
                                    val currentPayload = currentState.payload
                                    if (!staleToken.isCurrent(routeStaleToken)) {
                                        staleDropKind = "stale_token"
                                        staleDropPayload = currentPayload
                                        return@reduceStateTransition currentState
                                    }
                                    if (!currentPayload.isUsableCachedPayloadForRoute(basePayload)) {
                                        staleDropKind = "route_changed"
                                        staleDropPayload = currentPayload
                                        return@reduceStateTransition currentState
                                    }
                                    // A positive Home candidate may resolve the footer before the canonical
                                    // fetch lands; the first canonical result still has to record itself.
                                    val resolvingInitialAccess =
                                        currentState.accessResolution != ThreadAccessResolution.Resolved ||
                                            !currentState.canonicalAccessResolved
                                    val refreshStableNextPayload =
                                        if (result is DataResult.Content) {
                                            foldedNextPayload
                                                .preserveStableTimelineFrom(
                                                    previous = currentPayload,
                                                    preserveAuxiliaryProjectionFromPrevious = true,
                                                    refreshObservedMessageIds = refreshObservedMessageIds,
                                                    sendEchoMatchPolicy = ThreadSendEchoMatchPolicy.ExactRandomId,
                                                    heldFacts = refreshHeldFactsMerge,
                                                )
                                                .let { merged ->
                                                    if (merged.hasTruncatedActivityPreview() && !willSilentRetryOnUncoveredContent) {
                                                        merged.withActivityPreviewsSettled()
                                                    } else {
                                                        merged
                                                    }
                                                }
                                        } else if (result is DataResult.Empty && result.reason == EmptyReason.NoMessages) {
                                            val retainedLocal =
                                                foldedNextPayload.messages
                                                    .withRetainedTransientLocalSendingMessagesFrom(currentPayload.messages)
                                                    .withRetainedLocalFailedMessagesFrom(currentPayload.messages)
                                            if (retainedLocal.isEmpty()) {
                                                foldedNextPayload
                                            } else {
                                                foldedNextPayload.copy(
                                                    status = "content",
                                                    messages = retainedLocal,
                                                )
                                            }
                                        } else {
                                            foldedNextPayload
                                        }
                                    val commitNextPayload =
                                        refreshStableNextPayload.withAcceptedThreadRepliesProjection(
                                            acceptedReplies,
                                            currentPayload,
                                        )
                                    val projectedPayload =
                                        currentPayload
                                            .withThreadContentProjectionFrom(commitNextPayload)
                                            .let { payload ->
                                                // A page answers for what was missed before it was asked. A hole
                                                // opened since has its own fill running, which closes it.
                                                val fillRunning =
                                                    realtimeGapRecoveryState?.staleToken?.isCurrent(staleToken) == true
                                                if (fillRunning && payload.missedAfterSeq == null) {
                                                    payload.copy(missedAfterSeq = currentPayload.missedAfterSeq)
                                                } else {
                                                    payload
                                                }
                                            }
                                            .let { payload ->
                                                // Web #16398 (bug #555): when the focused target returned a final
                                                // 404 / message_not_found and fell back quietly to the latest
                                                // messages / replies, clear the stale focusedMessageId so the
                                                // thread does not stay stuck waiting on a deleted message.
                                                if (commitNextPayload.focusedTargetMissing) {
                                                    payload.copy(
                                                        focusedMessageId = null,
                                                        focusedMessageRequestNonce = 0,
                                                        focusedTargetMissing = true,
                                                    )
                                                } else {
                                                    payload
                                                }
                                            }
                                            .let { payload ->
                                                if (
                                                    resolvingInitialAccess &&
                                                    result is DataResult.Content &&
                                                    payload.surfaceKind != RaftThreadSurfaceKind.ReplyThread
                                                ) {
                                                    if (nextPayload.canonicalAccessKnown) {
                                                        payload.withCanonicalConversationAccessFrom(nextPayload)
                                                    } else if (!currentState.canonicalAccessResolved) {
                                                        payload.copy(canonicalAccessKnown = false)
                                                    } else {
                                                        payload
                                                    }
                                                } else {
                                                    payload
                                                }
                                            }
                                            .withInitialHomeConversationAccessFallbackUnlessCanonical(
                                                canonicalAccessResolved =
                                                    currentState.canonicalAccessResolved ||
                                                        currentState.provisionalCanonicalAccess ||
                                                        (resolvingInitialAccess && result is DataResult.Content && nextPayload.canonicalAccessKnown),
                                                candidate = currentState.initialHomeAccessCandidate,
                                            )
                                            .withReadOnlyReplyAccessWhenHomeCandidateUnavailable(
                                                homeLookupComplete = currentState.initialHomeAccessLookupComplete,
                                                homeAccessCandidate = currentState.initialHomeAccessCandidate,
                                            )
                                    // A reply thread's canonical stream carries synthetic `type = "thread"`
                                    // details (`canonicalAccessKnown = false`) because write authority
                                    // belongs to its parent channel in Home. Loading the reply stream
                                    // still proves canonical read access for the reply surface.
                                    val canonicalAccessFromResultKnown =
                                        when (result) {
                                            is DataResult.Content ->
                                                nextPayload.canonicalAccessKnown ||
                                                    projectedPayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread
                                            is DataResult.Empty -> !projectedPayload.isTaskConversationSurface()
                                            else -> true
                                        }
                                    val canonicalAccessResolved =
                                        currentState.canonicalAccessResolved ||
                                            (resolvingInitialAccess && result.resolvesCanonicalConversationAccess() && canonicalAccessFromResultKnown)
                                    // When a non-reply canonical response could not attest membership (e.g.
                                    // task conversation whose parent channel detail fetch failed), keep the
                                    // timeline renderable without overwriting already-known membership or
                                    // falsely flashing "Join channel" (web tri-state parentJoined === undefined).
                                    val unknownCanonicalContentAccess =
                                        result is DataResult.Content &&
                                            !nextPayload.canonicalAccessKnown &&
                                            projectedPayload.surfaceKind != RaftThreadSurfaceKind.ReplyThread &&
                                            !canonicalAccessResolved
                                    val preserveCachedContentOnTransientError =
                                        (projectedPayload.durableLastKnown || fellBackFromAnchorPending) &&
                                            projectedPayload.status in ThreadResolvedContentStatuses
                                    val projectedAccessResolution =
                                        if (
                                            unknownCanonicalContentAccess &&
                                            currentState.accessResolution != ThreadAccessResolution.NoPermission &&
                                            currentState.accessResolution != ThreadAccessResolution.Error
                                        ) {
                                            ThreadAccessResolution.Resolved
                                        } else {
                                            currentState.accessResolution.afterRefreshResult(
                                                result = result,
                                                canonicalAccessResolved = canonicalAccessResolved,
                                                homeLookupComplete = currentState.initialHomeAccessLookupComplete,
                                                homeAccessCandidate = currentState.initialHomeAccessCandidate,
                                                requiresParentAccessCandidate =
                                                    projectedPayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread,
                                                hasReadableCanonicalReplyContent =
                                                    projectedPayload.hasReadableCanonicalReplyContent(),
                                                preserveCachedContentOnTransientError =
                                                    preserveCachedContentOnTransientError,
                                            )
                                        }
                                    val authorityProjectedPayload =
                                        projectedPayload.withTerminalAccessWriteAuthorityClosed(projectedAccessResolution)
                                    // If membership was never attested on a non-reply page (e.g. unknown task
                                    // parent followed by an offline DataResult.Error or empty task response),
                                    // preserve the existing writeActionsEnabled rather than letting Resolved
                                    // defaults turn writeActionsEnabled from false to true.
                                    val preserveUnresolvedNonReplyWriteAuthority =
                                        !canonicalAccessResolved &&
                                            !currentState.provisionalCanonicalAccess &&
                                            authorityProjectedPayload.surfaceKind != RaftThreadSurfaceKind.ReplyThread &&
                                            (result is DataResult.Error || (result is DataResult.Empty && !canonicalAccessFromResultKnown)) &&
                                            currentState.accessResolution == ThreadAccessResolution.Resolved &&
                                            projectedAccessResolution == ThreadAccessResolution.Resolved
                                    val projectedWriteActionsEnabled =
                                        when {
                                            unknownCanonicalContentAccess ->
                                                when {
                                                    currentState.accessResolution == ThreadAccessResolution.Resolved ->
                                                        currentState.writeActionsEnabled
                                                    currentState.initialHomeAccessCandidate != null &&
                                                        authorityProjectedPayload.acceptsInitialConversationAccessCandidate(
                                                            currentState.initialHomeAccessCandidate
                                                        ) &&
                                                        currentState.initialHomeAccessCandidate.joined &&
                                                        currentState.initialHomeAccessCandidate.permissions.canSend ->
                                                        true
                                                    else -> false
                                                }
                                            preserveUnresolvedNonReplyWriteAuthority -> currentState.writeActionsEnabled
                                            else ->
                                                authorityProjectedPayload.hasWriteAuthorityForAccess(
                                                    accessResolution = projectedAccessResolution,
                                                    homeLookupComplete = currentState.initialHomeAccessLookupComplete,
                                                    homeAccessCandidate = currentState.initialHomeAccessCandidate,
                                                )
                                        }
                                    val landingContentData = (result as? DataResult.Content)?.data
                                    val landingEmpty = result is DataResult.Empty && result.reason == EmptyReason.NoMessages
                                    val landingOkForLatch = result is DataResult.Content || landingEmpty
                                    val refreshIsLatestLanding = basePayload.focusedMessageId.isNullOrBlank()
                                    val shouldSettleEntryUnreadWitness = !entryWitnessSettledForVisit && landingOkForLatch
                                    val projectedEntryUnreadLatch =
                                        if (shouldSettleEntryUnreadWitness && refreshIsLatestLanding) {
                                            mergeThreadEntryUnreadLatchWithLandingWitness(
                                                visitGeneration = entryVisitGeneration,
                                                openedAtLatest = preReadOpenedAtLatestForVisit,
                                                seed = preReadSeedForVisit,
                                                currentLatch = currentState.entryUnreadLatch,
                                                witness = landingContentData?.landingUnreadWitness ?: ThreadLandingUnreadWitness.None,
                                                landingEmpty = landingEmpty,
                                                markVisibleReadDispatched = markVisibleReadDispatchedForRoute,
                                            )
                                        } else {
                                            currentState.entryUnreadLatch
                                        }
                                    if (shouldSettleEntryUnreadWitness) {
                                        entryWitnessSettledForVisit = true
                                    }
                                    committedAccessResolution = projectedAccessResolution
                                    committedCanonicalResolved = canonicalAccessResolved
                                    currentState.copy(
                                        payload = authorityProjectedPayload,
                                        accessResolution = projectedAccessResolution,
                                        canonicalAccessResolved = canonicalAccessResolved,
                                        provisionalCanonicalAccess =
                                            currentState.provisionalCanonicalAccess && !canonicalAccessResolved,
                                        lastRefreshResultReason = result.diagnosticsResultReason(),
                                        conversationAccessLost =
                                            currentState.conversationAccessLost ||
                                                (hasRenderableContent && result.isConversationAccessLost()),
                                        channelAccessDenied =
                                            currentState.channelAccessDenied ||
                                                (hasRenderableContent && result.isChannelAccessDenial()),
                                        writeActionsEnabled = projectedWriteActionsEnabled,
                                        entryUnreadLatch = projectedEntryUnreadLatch,
                                    )
                                }
                            when (staleDropKind) {
                                "stale_token" -> {
                                    staleTokenStillCurrent(
                                        staleToken,
                                        "thread_refresh",
                                        "access_apply",
                                        basePayload,
                                        staleDropPayload ?: _state.value.payload,
                                    )
                                    false
                                }
                                "route_changed" -> {
                                    routeStillCurrent(
                                        basePayload,
                                        "thread_refresh",
                                        "apply",
                                        staleDropPayload ?: _state.value.payload,
                                    )
                                    false
                                }
                                else -> {
                                    if (reduction.emitted && visiblePayload != null) {
                                        committedPayload = reduction.committed.payload
                                    }
                                    rememberRefreshedAccess(
                                        routePayload = basePayload,
                                        provenance = refreshProvenance,
                                        accessResolution = committedAccessResolution ?: reduction.committed.accessResolution,
                                        canonicalAccessResolved = committedCanonicalResolved,
                                    )
                                    true
                                }
                            }
                        }
                    }
                if (replyIdentities.isEmpty()) {
                    commitWithAcceptedReplies(emptyMap())
                } else {
                    threadRepliesSyncHost.withCurrentAcceptedProjections(replyIdentities) { accepted ->
                        commitWithAcceptedReplies(accepted)
                    }
                }
            }
        if (committed != true) {
            if (committed == null) {
                dropForOwnerChange("commit", result)
            } else {
                abortRepliesRebaseline()
            }
            return RefreshOutcome()
        }
        if (result !is DataResult.Error) anchorPendingStandIn = null
        if (committedPayload?.focusedTargetMissing == true) {
            lastRoutePayload = lastRoutePayload?.copy(focusedMessageId = null, focusedMessageRequestNonce = 0)
        }
        if (result is DataResult.Content) {
            basePayload.resolveThreadRouteIdentity().timelineChannelId?.let { conversationId ->
                dataSource.clearStaleConversation(conversationId, refreshProvenance)
                // #proj-mobile:#601: the page is as current as the server was when it was requested, so the
                // delivered record known then no longer marks copies as behind (it cannot latch on a message
                // the list never shows). One delivered during the request is kept.
                dataSource.clearDeliveredMessageUpTo(conversationId, refreshProvenance, deliveredSeqAtRefreshStart)
            }
        }
        // The route may only learn it is a task conversation from this commit.
        launchTaskConversationTitle(_state.value.payload, basePayload, staleToken)
        val currentProvenance =
            dataSource.currentReplyCacheProvenanceForLocalSend(refreshProvenance)
        if (result.isConversationAccessLost()) {
            // Tenny rule 2: drop memory + durable cache for this conversation (a 404 keeps the
            // last content on screen as a failed refresh, so it must not be re-cached below).
            dataSource.evictLostConversationAccess(basePayload, refreshProvenance)
        } else if (result is DataResult.NoPermission) {
            currentProvenance?.let { dataSource.invalidateCachedPayload(basePayload, it) }
        } else {
            committedPayload?.let { payload ->
                currentProvenance?.let { current ->
                    dataSource.cachePayload(
                        payload = payload,
                        serverId = current.serverId,
                        ownerScopeId = current.threadPayloadOwnerScopeId.orEmpty(),
                        expectedProvenance = current,
                    )
                }
            }
        }
        if (currentProvenance == null) {
            return RefreshOutcome()
        }
        diagnosticsLogger?.invoke(
            "thread_refresh_result threadId=${basePayload.sourceThreadId.orEmpty()} " +
                "result=${result.threadDiagnosticsResult()} messages=${nextPayload.messages.size} " +
                "durationMs=${refreshStartedAt.elapsedNow().inWholeMilliseconds} " +
                nextPayload.originDiagnostics()
        )
        launchReplyOriginHydrationIfNeeded(basePayload, staleToken)
        if (!resolvingInitialAccessAtStart && !retryingReadOnlyParentAccess) {
            launchBackgroundHomeContextHydration(basePayload)
        }
        queueAuxiliaryHydration(
            routePayload = basePayload,
            staleToken = staleToken,
            launchSecondaryTimelineRefresh =
                visiblePayload != null &&
                    nextPayload.hasRenderableThreadContent() &&
                    !basePayload.needsReplyThreadStreamResolution(),
            launchMembersHydration = nextPayload.hasRenderableThreadContent()
        )
        if (willSilentRetryOnUncoveredContent && _state.value.payload.hasTruncatedActivityPreview()) {
            if (activityPreviewSilentRetryAttempt == 0) {
                launchActivityPreviewSilentRetry(basePayload, staleToken)
            }
            return RefreshOutcome(scheduleNextActivityPreviewSilentRetry = true)
        }
        return RefreshOutcome()
    }

    /**
     * Task #14c late-ack catch-up: while this page shows reply thread [routeIdentity], every
     * [CanonicalMessageV2ThreadJoinConfirmed] of its thread scope runs ONE gap catch-up (the canary requests at
     * most one per ack and only after an enter, so nothing here loops). Replaced on the next route start, cancelled
     * by [clear]: a closed page never fetches. A failed catch-up is logged and not retried.
     */
    private fun watchThreadJoinConfirmations(
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
        replyParent: ThreadDurableReplyParent?,
    ) {
        threadJoinCatchUpJob?.cancel()
        threadJoinCatchUpJob = null
        val confirmations = dataSource.threadJoinConfirmationsIfCurrent(routeIdentity, context, replyParent) ?: return
        // UNDISPATCHED: subscribed before this returns, i.e. before the enter snapshot is launched.
        threadJoinCatchUpJob =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                confirmations.collect { confirmed -> catchUpAfterThreadJoinConfirmed(confirmed) }
            }
    }

    /**
     * Unified Message Sync Engine Phase 2a: subscribes to the reactive SQLite scope invalidation
     * observer for the active conversation scope (and parent message for reply threads).
     * Strictly gated on `mobile_unified_message_store_v0`: no-op when disabled. Cancelled on route
     * changes, [clear], and provenance switches.
     */
    private fun watchUnifiedScopeProjection(
        routePayload: RaftThreadScreenPayload,
        routeIdentity: ThreadRouteIdentity,
        context: ReplyCacheProducerContext,
    ) {
        unifiedScopeObserverJob?.cancel()
        unifiedScopeObserverJob = null
        val projections =
            dataSource.observeUnifiedScopeProjectionIfCurrent(
                routePayload = routePayload,
                routeIdentity = routeIdentity,
                context = context,
            ) ?: return
        unifiedScopeObserverJob =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                projections.collect { projection ->
                    // Initial baseline emission is already covered by startRoute's first-frame path.
                    if (projection.lastChangeReason == null && !projection.evicted) return@collect
                    if (!dataSource.isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) {
                        unifiedScopeObserverJob?.cancel()
                        unifiedScopeObserverJob = null
                        return@collect
                    }
                    if (!routeStillCurrent(routePayload, "unified_scope_observer", "collect")) {
                        return@collect
                    }
                    if (projection.evicted) {
                        if (
                            projection.lastChangeReason == MessageSyncScopeChangeReason.RetentionPruned ||
                            projection.lastChangeReason == MessageSyncScopeChangeReason.PartitionCleared
                        ) {
                            diagnosticsLogger?.invoke(
                                "unified_scope_observer_retention_pruned threadId=${routeIdentity.timelineChannelId.orEmpty()} " +
                                    "reason=${projection.lastChangeReason}"
                            )
                            return@collect
                        }
                        if (projection.lastChangeReason != MessageSyncScopeChangeReason.ScopeEvicted) {
                            diagnosticsLogger?.invoke(
                                "unified_scope_observer_evicted_ignored threadId=${routeIdentity.timelineChannelId.orEmpty()} " +
                                    "reason=${projection.lastChangeReason}"
                            )
                            return@collect
                        }
                        diagnosticsLogger?.invoke(
                            "unified_scope_observer_evicted threadId=${routeIdentity.timelineChannelId.orEmpty()} " +
                                "reason=${projection.lastChangeReason}"
                        )
                        reduceState { current ->
                            if (!routeStillCurrent(routePayload, "unified_scope_observer", "evict", current.payload)) {
                                return@reduceState current
                            }
                            val clearedPayload =
                                applyUnifiedScopeProjectionToPayload(
                                    currentPayload = current.payload,
                                    projection = projection,
                                    currentUserId = context.provenance.principalId,
                                    memberResolver = { memberId ->
                                        dataSource.resolveLocalMemberProfile(context.provenance.serverId, memberId)
                                    },
                                    diagnostics = { msg -> diagnosticsLogger?.invoke(msg) },
                                )
                            current.copy(
                                payload = clearedPayload,
                                conversationAccessLost = true,
                                channelAccessDenied = true,
                            )
                        }
                        return@collect
                    }
                    val memberResolver: (String) -> UnifiedLocalMemberProfile? = { memberId ->
                        dataSource.resolveLocalMemberProfile(context.provenance.serverId, memberId)
                    }
                    val diagnostics: (String) -> Unit = { msg -> diagnosticsLogger?.invoke(msg) }
                    val offloadedDispatcher = projectionDispatcher
                    if (offloadedDispatcher != null) {
                        val snapshotPayload = _state.value.payload
                        if (!routeStillCurrent(routePayload, "unified_scope_observer", "apply", snapshotPayload)) {
                            return@collect
                        }
                        val preProjected =
                            withContext(offloadedDispatcher) {
                                applyUnifiedScopeProjectionToPayload(
                                    currentPayload = snapshotPayload,
                                    projection = projection,
                                    currentUserId = context.provenance.principalId,
                                    memberResolver = memberResolver,
                                    diagnostics = diagnostics,
                                )
                            }
                        if (!dataSource.isCurrentReplyCacheProvenanceForLocalSend(context.provenance)) {
                            unifiedScopeObserverJob?.cancel()
                            unifiedScopeObserverJob = null
                            return@collect
                        }
                        if (preProjected === snapshotPayload && _state.value.payload === snapshotPayload) {
                            return@collect
                        }
                        reducePayloadPatch(cachePayload = !_state.value.payload.durableLastKnown) { currentPayload ->
                            if (!routeStillCurrent(routePayload, "unified_scope_observer", "apply", currentPayload)) {
                                return@reducePayloadPatch currentPayload
                            }
                            if (currentPayload === snapshotPayload) {
                                preProjected
                            } else {
                                applyUnifiedScopeProjectionToPayload(
                                    currentPayload = currentPayload,
                                    projection = projection,
                                    currentUserId = context.provenance.principalId,
                                    memberResolver = memberResolver,
                                    diagnostics = diagnostics,
                                )
                            }
                        }
                    } else {
                        reducePayloadPatch(cachePayload = !_state.value.payload.durableLastKnown) { currentPayload ->
                            if (!routeStillCurrent(routePayload, "unified_scope_observer", "apply", currentPayload)) {
                                return@reducePayloadPatch currentPayload
                            }
                            applyUnifiedScopeProjectionToPayload(
                                currentPayload = currentPayload,
                                projection = projection,
                                currentUserId = context.provenance.principalId,
                                memberResolver = memberResolver,
                                diagnostics = diagnostics,
                            )
                        }
                    }
                }
            }
    }

    private suspend fun catchUpAfterThreadJoinConfirmed(confirmed: CanonicalMessageV2ThreadJoinConfirmed) {
        val label = "thread_join_catch_up threadId=${confirmed.threadScopeId} epoch=${confirmed.transportEpoch}"
        val initial = _state.value.payload
        val staleToken = routeStaleToken
        val shown = initial.resolveThreadRouteIdentity()
        if (shown.surfaceKind != RaftThreadSurfaceKind.ReplyThread || shown.timelineChannelId != confirmed.threadScopeId) {
            diagnosticsLogger?.invoke("$label outcome=skipped reason=route_changed")
            return
        }
        if (realtimeGapRecoveryMutex.withLock { realtimeGapRecoveryState != null || loadNewerState != null }) {
            // A catch-up in flight registered its baseline before this ack: it cannot be the continuous one.
            diagnosticsLogger?.invoke("$label outcome=skipped reason=catch_up_in_flight")
            return
        }
        val sinceSeq = initial.messages.mapNotNull { it.seq }.maxOrNull()?.coerceAtLeast(0L) ?: 0L
        val failuresBefore = gapCatchUpRetryableFailures
        diagnosticsLogger?.invoke("$label outcome=requested")
        recoverRealtimeGap(
            initial = initial,
            initialRequest =
                RealtimeVisibleStreamGapRequest(
                    channelId = ChannelId(confirmed.threadScopeId),
                    sinceSeq = sinceSeq,
                    serverSeq = sinceSeq + 1L,
                ),
            staleToken = staleToken,
        )
        val after = _state.value.payload
        if (gapCatchUpRetryableFailures != failuresBefore || after.newerMessagesStatus == "error") {
            // Escalated by this line only: the next enter of the thread is the next chance (no retry loop).
            diagnosticsLogger?.invoke("$label outcome=failed retry=none errorCode=${after.errorCode.orEmpty()}")
        } else {
            diagnosticsLogger?.invoke("$label outcome=done")
        }
    }

    private fun queueAuxiliaryHydration(
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        launchSecondaryTimelineRefresh: Boolean,
        launchMembersHydration: Boolean
    ) = threadSecondaryHydration.queueAuxiliaryHydration(routePayload, staleToken, launchSecondaryTimelineRefresh, launchMembersHydration)

    private fun markFirstContentReady() = threadSecondaryHydration.markFirstContentReady()

    private fun launchReplyOriginHydrationIfNeeded(routePayload: RaftThreadScreenPayload, staleToken: MviStaleToken) =
        threadSecondaryHydration.launchReplyOriginHydrationIfNeeded(routePayload, staleToken)

    private fun launchInitialAccessResolution(routePayload: RaftThreadScreenPayload, staleToken: MviStaleToken) =
        threadAccessResolver.launchInitialAccessResolution(routePayload, staleToken)

    /** One more refresh after a capped (superseded) one; see [SharedThreadCappedRefreshFollowUpDelayMillis]. */
    private fun launchCappedRefreshFollowUp(basePayload: RaftThreadScreenPayload, staleToken: MviStaleToken) {
        cappedRefreshFollowUpJob?.cancel()
        cappedRefreshFollowUpJob =
            scope.launch {
                delay(SharedThreadCappedRefreshFollowUpDelayMillis)
                if (
                    staleTokenStillCurrent(staleToken, "thread_refresh", "capped_follow_up", basePayload) &&
                    routeStillCurrent(basePayload, "thread_refresh", "capped_follow_up")
                ) {
                    refresh(basePayload, staleToken)
                }
            }
    }

    /**
     * Bounded silent retries when a truncated Activity preview failed transiently on initial load.
     * Runs in a single coroutine cancelled by [clear], route switches, manual retries, or
     * [setAppForeground] (`false`).
     */
    private fun launchActivityPreviewSilentRetry(basePayload: RaftThreadScreenPayload, staleToken: MviStaleToken) {
        activityPreviewRetryJob?.cancel()
        activityPreviewRetryJob =
            scope.launch {
                for (retryIndex in activityPreviewSilentRetryDelaysMillis.indices) {
                    val delayMillis = activityPreviewSilentRetryDelaysMillis[retryIndex]
                    delay(delayMillis)
                    val current = _state.value.payload
                    if (
                        !staleTokenStillCurrent(staleToken, "thread_activity_preview_retry", "fire", basePayload, current) ||
                        !routeStillCurrent(basePayload, "thread_activity_preview_retry", "fire", current)
                    ) {
                        return@launch
                    }
                    if (!current.hasTruncatedActivityPreview()) {
                        reducePayloadPatch { latest ->
                            if (staleToken.isCurrent(routeStaleToken) && latest.backgroundRefreshing) {
                                latest.copy(backgroundRefreshing = false)
                            } else {
                                latest
                            }
                        }
                        return@launch
                    }
                    if (!appForeground) {
                        reducePayloadPatch { latest ->
                            if (staleToken.isCurrent(routeStaleToken) && latest.hasTruncatedActivityPreview()) {
                                latest.withActivityPreviewsSettled().copy(
                                    backgroundRefreshing = false,
                                    mainLoadFailed = true,
                                )
                            } else {
                                latest
                            }
                        }
                        return@launch
                    }
                    val nextAttempt = retryIndex + 1
                    diagnosticsLogger?.invoke(
                        "thread_activity_preview_silent_retry threadId=${basePayload.sourceThreadId.orEmpty()} " +
                            "attempt=$nextAttempt delayMs=$delayMillis"
                    )
                    val outcome =
                        refresh(
                            basePayload = basePayload,
                            staleToken = staleToken,
                            reusePrewarm = false,
                            explicitRetry = false,
                            activityPreviewSilentRetryAttempt = nextAttempt,
                        )
                    if (!outcome.scheduleNextActivityPreviewSilentRetry) {
                        return@launch
                    }
                }
            }
    }

    fun setAppForeground(foreground: Boolean) {
        val wasForeground = appForeground
        appForeground = foreground
        if (!foreground) {
            val hadPendingRetry = activityPreviewRetryJob?.isActive == true
            activityPreviewRetryJob?.cancel()
            activityPreviewRetryJob = null
            if (hadPendingRetry && loadJob?.isActive != true) {
                reducePayloadPatch { current ->
                    if (!current.hasTruncatedActivityPreview()) {
                        if (current.backgroundRefreshing) current.copy(backgroundRefreshing = false) else current
                    } else {
                        current.withActivityPreviewsSettled().copy(
                            backgroundRefreshing = false,
                            mainLoadFailed = true,
                        )
                    }
                }
            }
            return
        }
        if (!wasForeground) {
            val currentState = _state.value
            val canAutoRecover =
                currentState.payload.hasFailedActivityPreview() &&
                    currentState.accessResolution != ThreadAccessResolution.NoPermission &&
                    !isConversationUnavailableErrorCode(currentState.payload.errorCode) &&
                    loadJob?.isActive != true &&
                    !currentState.payload.backgroundRefreshing
            if (canAutoRecover) {
                val basePayload = lastRoutePayload ?: currentState.payload
                val nextStaleToken = advanceRouteStaleToken()
                activityPreviewRetryJob?.cancel()
                activityPreviewRetryJob = null
                reducePayloadPatch { payload ->
                    payload.withActivityPreviewsRetrying().copy(
                        backgroundRefreshing = true,
                        errorCode = null,
                        errorServerMessage = null,
                        errorTraceId = null,
                    )
                }
                loadJob =
                    scope.launch {
                        refresh(
                            basePayload = basePayload,
                            staleToken = nextStaleToken,
                            reusePrewarm = false,
                            explicitRetry = false,
                        )
                    }
            }
        }
    }

    private suspend fun retryActivityPreviewHydration() {
        val current = _state.value
        if (
            current.accessResolution == ThreadAccessResolution.NoPermission ||
            isConversationUnavailableErrorCode(current.payload.errorCode)
        ) {
            return
        }
        if (!current.payload.hasFailedActivityPreview() && !current.payload.hasTruncatedActivityPreview()) {
            return
        }
        activityPreviewRetryJob?.cancel()
        activityPreviewRetryJob = null
        markLoadingRevealElapsedImmediately()
        reducePayloadPatch { payload ->
            payload.withActivityPreviewsRetrying().copy(
                backgroundRefreshing = true,
                errorCode = null,
                errorServerMessage = null,
                errorTraceId = null,
            )
        }
        refresh(
            basePayload = lastRoutePayload ?: _state.value.payload,
            staleToken = advanceRouteStaleToken(),
            reusePrewarm = false,
            explicitRetry = true,
        )
    }

    private suspend fun applySupersededCanonicalAccess(
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        refreshProvenance: ReplyCacheProvenance,
        result: DataResult<RaftThreadScreenPayload>,
    ) = threadAccessResolver.applySupersededCanonicalAccess(routePayload, staleToken, refreshProvenance, result)

    /**
     * Hands 7e198cab: the stand-in [startRoute] held back for an anchored open, while the page still
     * shows the loading state at that anchor (nothing else landed since).
     */
    private fun anchorPendingFallbackFor(latest: RaftThreadScreenPayload): RaftThreadScreenPayload? {
        val standIn = anchorPendingStandIn ?: return null
        if (latest.hasRenderableThreadContent()) return null
        return standIn.withRouteContext(latest)
    }

    /**
     * Hands 7e198cab: an anchored open whose page still lacks the anchor shows the first canonical result
     * even when its freshness generation moved during the request (so it is fetched again): it is the
     * newest server answer this page has, and holds the message the person tapped. Only when nothing newer
     * reached the page since the request began (no message appeared that the refresh did not see at its
     * start); nothing is cached or committed, and the refetched result replaces the timeline as usual.
     */
    private suspend fun applySupersededAnchorContext(
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        refreshProvenance: ReplyCacheProvenance,
        result: DataResult<RaftThreadScreenPayload>,
        refreshObservedMessageIds: Set<String>,
    ) {
        val anchor = routePayload.focusedMessageId?.takeIf { it.isNotBlank() } ?: return
        val canonical = (result as? DataResult.Content)?.data ?: return
        if (canonical.messages.none { it.id == anchor }) return
        initialAccessStateMutex.withLock {
            dataSource.withCurrentReplyCacheProvenanceForLocalSend(refreshProvenance) {
                val currentPayload = _state.value.payload
                if (
                    !staleTokenStillCurrent(staleToken, "thread_superseded_anchor", "apply", routePayload, currentPayload) ||
                    !routeStillCurrent(routePayload, "thread_superseded_anchor", "apply", currentPayload)
                ) {
                    return@withCurrentReplyCacheProvenanceForLocalSend
                }
                if (currentPayload.hasRenderableThreadContent() && !currentPayload.lacksFocusedAnchor()) {
                    return@withCurrentReplyCacheProvenanceForLocalSend
                }
                if (currentPayload.messages.any { it.id !in refreshObservedMessageIds }) {
                    diagnosticsLogger?.invoke(
                        "thread_superseded_anchor_context threadId=${routePayload.sourceThreadId.orEmpty()} " +
                            "anchor=$anchor applied=false reason=newer_on_page"
                    )
                    return@withCurrentReplyCacheProvenanceForLocalSend
                }
                val shown =
                    canonical
                        .withRouteContext(routePayload)
                        .preserveStableTimelineFrom(
                            previous = currentPayload,
                            preserveAuxiliaryProjectionFromPrevious = true,
                            refreshObservedMessageIds = refreshObservedMessageIds,
                            sendEchoMatchPolicy = ThreadSendEchoMatchPolicy.ExactRandomId,
                            heldFacts = dataSource.refreshHeldFactsMergeFor(refreshProvenance.serverId),
                        )
                        .copy(
                            backgroundRefreshing = true,
                            durableLastKnown = false,
                            durableTailGapKnown = false,
                            durableStandInSource = ThreadDurableStandInSource.Durable,
                            mainLoadFailed = false,
                        )
                diagnosticsLogger?.invoke(
                    "thread_superseded_anchor_context threadId=${routePayload.sourceThreadId.orEmpty()} " +
                        "anchor=$anchor applied=true messages=${shown.messages.size}"
                )
                reducePayloadPatch { latest -> latest.withThreadContentProjectionFrom(shown) }
            }
        }
    }

    /**
     * artin 11-12: a cut Activity seed (the tapped message, with a loading indicator under it) takes its
     * full text from the first canonical result even when that result is superseded and fetched again;
     * see [withActivitySeedBodiesFrom]. Nothing is cached, and the final result replaces the timeline.
     */
    private suspend fun applySupersededActivitySeedBodies(
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        refreshProvenance: ReplyCacheProvenance,
        result: DataResult<RaftThreadScreenPayload>,
    ) {
        val canonical = (result as? DataResult.Content)?.data ?: return
        initialAccessStateMutex.withLock {
            dataSource.withCurrentReplyCacheProvenanceForLocalSend(refreshProvenance) {
                val initialPayload = _state.value.payload
                if (
                    !staleTokenStillCurrent(staleToken, "thread_superseded_seed", "apply", routePayload, initialPayload) ||
                    !routeStillCurrent(routePayload, "thread_superseded_seed", "apply", initialPayload)
                ) {
                    return@withCurrentReplyCacheProvenanceForLocalSend
                }
                var appliedStillCut: Int? = null
                reducePayloadPatch { currentPayload ->
                    appliedStillCut = null
                    if (
                        !staleToken.isCurrent(routeStaleToken) ||
                        !currentPayload.isUsableCachedPayloadForRoute(routePayload)
                    ) {
                        return@reducePayloadPatch currentPayload
                    }
                    val filled = currentPayload.withActivitySeedBodiesFrom(canonical)
                    if (filled === currentPayload) {
                        currentPayload
                    } else {
                        appliedStillCut = filled.messages.count { it.activityPreviewTruncated }
                        filled
                    }
                }
                appliedStillCut?.let { stillCut ->
                    diagnosticsLogger?.invoke(
                        "thread_superseded_activity_seed_bodies threadId=${routePayload.sourceThreadId.orEmpty()} " +
                            "stillCut=$stillCut"
                    )
                }
            }
        }
    }

    private suspend fun applyParentDirectoryHint(hint: SharedThreadIntent.ApplyParentDirectoryHint) =
        threadAccessResolver.applyParentDirectoryHint(hint)

    private suspend fun retryAccessResolution() = threadAccessResolver.retryAccessResolution()

    private fun launchBackgroundHomeContextHydration(routePayload: RaftThreadScreenPayload) =
        threadSecondaryHydration.launchBackgroundHomeContextHydration(routePayload)

    private fun launchSecondaryTimelineRefresh(
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        fetchReason: InboxFetchReason = InboxFetchReason.Initial,
    ) = threadSecondaryHydration.launchSecondaryTimelineRefresh(routePayload, staleToken, fetchReason)

    private suspend fun loadMembers(force: Boolean = false) = threadSecondaryHydration.loadMembers(force)

    private suspend fun applyRealtimeEvent(
        event: RealtimeEvent,
        activeReplyParentMessageId: MessageId? = null
    ) {
        if (
            event is build.raft.app.model.RealtimeRefreshRequired &&
            event.reason == build.raft.app.data.realtime.RealtimeSocketEvents.ChannelUpdated
        ) {
            val currentPayload = _state.value.payload
            val targetChannelId = event.channelId
            val activeCanonicalId =
                currentPayload.canonicalChannelEntityIdOrNull()
                    ?: lastRoutePayload?.canonicalChannelEntityIdOrNull()
            if (
                targetChannelId != null &&
                activeCanonicalId == targetChannelId.value.trim() &&
                !event.channelType.equals("dm", ignoreCase = true) &&
                !event.channelType.equals("thread", ignoreCase = true) &&
                !event.channelType.equals("task", ignoreCase = true)
            ) {
                val targetServerId = event.serverId ?: activeChannelEntityServerId()?.let(::ServerId)
                if (targetServerId != null) {
                    channelEntityStore?.applyPatch(
                        serverId = targetServerId,
                        channelId = targetChannelId,
                        patch =
                            ChannelEntityPatch(
                                name = event.channelName,
                                description = event.channelDescription,
                                updateDescription = event.channelDescriptionPresent,
                                channelType = event.channelType,
                                visitorVisible = event.channelGuestVisible,
                                archived = event.channelArchived,
                                hasAnnouncement = event.channelAnnouncement?.let { it.artifactId != null },
                            ),
                    )
                }
            }
        }
        threadRealtimeFolding.applyRealtimeEvent(event, activeReplyParentMessageId)
        if (event is build.raft.app.model.RealtimeRefreshRequired) {
            lastRoutePayload = lastRoutePayload?.withChannelUpdate(event)
        }
    }

    private suspend fun refreshQuotesOfLocallyMutatedMessage(changedMessageId: String) {
        val store = resolvedQuotesStore ?: return
        val serverId = dataSource.readSession()?.currentServerId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        store.refreshQuotesOfChangedMessage(
            serverId = serverId,
            changedMessageId = changedMessageId,
            loadedMessages = _state.value.payload.messages.map { it.id to it.body },
        )
    }

    internal data class ReplyCountRealtimeGap(
        val replyCount: Int
    )

    private fun hideVisibleRead() = threadVisibleRead.hideVisibleRead()

    private suspend fun markVisibleRead(visibleTailIndex: Int? = null) = threadVisibleRead.markVisibleRead(visibleTailIndex)

    private suspend fun markThreadUnread(threadChannelId: String) = threadVisibleRead.markThreadUnread(threadChannelId)

    private suspend fun markConversationUnread() = threadVisibleRead.markConversationUnread()

    private fun endConversationUnreadHoldOnSend(payload: RaftThreadScreenPayload) =
        threadVisibleRead.endConversationUnreadHoldOnSend(payload)

    private suspend fun loadOlder() = threadPaging.loadOlder()

    /**
     * Task #14 part C: persist the anchor context page a focused refresh (anchored open, [jumpToMessage])
     * fetched. Fire-and-forget on the store scope like [ThreadPaging.launchDurableWindowExtension]; it never touches the
     * visible payload. It first waits for this entry's enter snapshot: the enter commits a whole-page
     * snapshot, which would drop a context page written before it, and the context page can only join a
     * window that exists. Persisting does not depend on the route still being shown (the facts are the
     * identity's, re-checked by the writer); the identity gates are the writer's.
     */
    /**
     * Message storage Phase 2b: write the page a refresh fetched ([page]) under the ticket taken before its request,
     * or release the ticket when the request produced none. UNDISPATCHED and NonCancellable around the release, so
     * a baseline is always closed even when the scope is already cancelled.
     */
    private fun launchEnteredPagePersist(
        ticket: ThreadDurableEnterTicket?,
        stamp: ThreadDurableRequestStamp?,
        page: ThreadDurableEnteredPage?,
        basePayload: RaftThreadScreenPayload,
        context: ReplyCacheProducerContext,
    ) {
        if (ticket == null && page == null) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    if (page == null) {
                        ticket?.let { withContext(NonCancellable) { dataSource.abandonEnteredPage(it) } }
                        return@launch
                    }
                    // The route the page belongs to: a reply thread resolved by the request names its stream now.
                    val routeIdentity =
                        basePayload.copy(sourceThreadId = page.channelId, streamChannelId = page.channelId)
                            .takeIf { basePayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread }
                            ?.resolveThreadRouteIdentity()
                            ?: basePayload.resolveThreadRouteIdentity()
                    dataSource.persistEnteredPageIfCurrent(
                        ticket = ticket?.takeIf { it.channelId == page.channelId },
                        stamp = stamp ?: ticket?.stamp,
                        page = page,
                        routeIdentity = routeIdentity,
                        context = context,
                        replyParent = basePayload.durableReplyParentOrNull(),
                    )
                    // Task #14c: a reply route resolved by this request subscribes to its thread's late join acks now
                    // (start() could not name the thread).
                    if (ticket == null && basePayload.surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
                        watchThreadJoinConfirmations(routeIdentity, context, basePayload.durableReplyParentOrNull())
                        if (unifiedScopeObserverJob == null) {
                            val resolvedPayload = basePayload.copy(sourceThreadId = page.channelId, streamChannelId = page.channelId)
                            watchUnifiedScopeProjection(resolvedPayload, routeIdentity, context)
                        }
                    }
                    if (ticket != null && ticket.channelId != page.channelId) {
                        withContext(NonCancellable) { dataSource.abandonEnteredPage(ticket) }
                    }
                } catch (cancellation: CancellationException) {
                    ticket?.let { withContext(NonCancellable) { dataSource.abandonEnteredPage(it) } }
                    throw cancellation
                } catch (throwable: Throwable) {
                    ticket?.let { withContext(NonCancellable) { dataSource.abandonEnteredPage(it) } }
                    diagnosticsLogger?.invoke(
                        "thread_durable_entered_page_failed reason=${throwable::class.simpleName ?: "unknown"}"
                    )
                }
            }
    }

    private fun launchDurableContextPagePersist(page: SharedThreadDurableContextPage) {
        // Phase 2c: no wait for the enter page. A page that does not move the head leaves its baseline alone
        // ([CanonicalMessageV2AdjacentPageWriter]), and each write's revAtRequest was read before its own fetch.
        scope.launch {
            try {
                dataSource.persistDurableContextPageIfCurrent(page)
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (throwable: Throwable) {
                diagnosticsLogger?.invoke(
                    "thread_durable_context_page_failed anchor=${page.anchorMessageId} " +
                        "reason=${throwable::class.simpleName ?: "unknown"}"
                )
            }
        }
    }

    suspend fun loadNewer(): ThreadNewerPageLoadOutcome = threadRealtimeGapRecovery.loadNewer()

    /**
     * Replaces a focused/windowed timeline with the canonical tail in one request.
     *
     * Back-to-bottom is an explicit destination intent, not incremental pagination:
     * walking `loadNewer()` one page at a time leaves the viewport at each rendered
     * window boundary and makes progress depend on another edge/drag callback.
     */
    suspend fun jumpToLatest(): ThreadLatestJumpOutcome {
        // One request per jump: further taps while it loads (the button shows it) join nothing and
        // restart nothing; restarting would cancel the request already on the way.
        if (latestJumpInFlight) {
            diagnosticsLogger?.invoke("thread_jump_to_latest result=ignored reason=in_flight")
            return ThreadLatestJumpOutcome.AlreadyLoading
        }
        latestJumpInFlight = true
        try {
            return jumpToLatestOnce()
        } finally {
            latestJumpInFlight = false
        }
    }

    private suspend fun jumpToLatestOnce(): ThreadLatestJumpOutcome {
        val initial = _state.value.payload
        val tailRoute =
            (lastRoutePayload ?: initial.withoutThreadTimelineContent())
                .withRouteIntentFrom(initial)
                .copy(focusedMessageId = null)
                .withoutTransientLocalSendingMessages()
        lastRoutePayload = tailRoute
        if (!initial.canLoadMoreAfter) {
            reducePayloadPatch { current -> current.copy(focusedMessageId = null) }
            diagnosticsLogger?.invoke(
                "thread_jump_to_latest result=already_at_tail messages=${initial.messages.size}"
            )
            return ThreadLatestJumpOutcome.Landed
        }

        // Retire the focused-window intent before the canonical tail fetch.
        // Timeline projection deliberately does not own route-intent fields, so
        // leaving the old focus on the visible payload would preserve it when
        // the fetched tail content is committed.
        reducePayloadPatch { current -> current.copy(focusedMessageId = null) }

        // Invalidate an older focused refresh or incremental newer-page request.
        // Their stale-token checks prevent a late page from replacing the tail.
        loadJob?.cancel()
        loadJob = null
        activityPreviewRetryJob?.cancel()
        activityPreviewRetryJob = null
        secondaryTimelineRefreshJob?.cancel()
        secondaryTimelineRefreshJob = null
        val staleToken = advanceRouteStaleToken()
        diagnosticsLogger?.invoke(
            "thread_jump_to_latest result=requested visibleMessages=${initial.messages.size} " +
                "visibleMaxSeq=${initial.messages.mapNotNull { it.seq }.maxOrNull() ?: 0L}"
        )
        refresh(basePayload = tailRoute, staleToken = staleToken)

        val latest = _state.value.payload
        val reachedCanonicalTail =
            latest.resolveThreadRouteIdentity().canRetainThreadPageFor(tailRoute.resolveThreadRouteIdentity()) &&
                latest.focusedMessageId == null &&
                !latest.canLoadMoreAfter
        // Another jump, a route change or an explicit refresh took the timeline meanwhile: this
        // jump was replaced, it did not fail.
        val outcome =
            when {
                reachedCanonicalTail -> ThreadLatestJumpOutcome.Landed
                !staleToken.isCurrent(routeStaleToken) -> ThreadLatestJumpOutcome.Superseded
                else -> ThreadLatestJumpOutcome.Failed
            }
        diagnosticsLogger?.invoke(
            "thread_jump_to_latest result=${outcome.diagnosticName} " +
                "messages=${latest.messages.size} canLoadMoreAfter=${latest.canLoadMoreAfter} " +
                "errorCode=${latest.errorCode.orEmpty()}"
        )
        return outcome
    }

    private suspend fun recoverRealtimeGap(
        serverSeq: Long,
        scopeSeqs: Map<String, Long>? = null,
    ) = threadRealtimeGapRecovery.recoverRealtimeGap(serverSeq, scopeSeqs)

    private suspend fun refreshLatestAfterVisibleMaxSeq(): Boolean {
        if (messageJumpInFlightTarget != null || _state.value.unreadThreadJumpLoading) {
            diagnosticsLogger?.invoke("thread_resume_catchup_skip reason=jump_in_flight")
            return false
        }
        val currentState = _state.value
        if (
            currentState.payload.hasFailedActivityPreview() &&
            currentState.accessResolution != ThreadAccessResolution.NoPermission &&
            !isConversationUnavailableErrorCode(currentState.payload.errorCode) &&
            loadJob?.isActive != true &&
            !currentState.payload.backgroundRefreshing
        ) {
            val basePayload = lastRoutePayload ?: currentState.payload
            val nextStaleToken = advanceRouteStaleToken()
            activityPreviewRetryJob?.cancel()
            activityPreviewRetryJob = null
            refresh(
                basePayload = basePayload,
                staleToken = nextStaleToken,
                reusePrewarm = false,
                explicitRetry = false,
            )
            val settled = _state.value
            return !settled.payload.hasFailedActivityPreview() && !settled.payload.mainLoadFailed
        }
        return threadRealtimeGapRecovery.refreshLatestAfterVisibleMaxSeq()
    }

    private suspend fun recoverRealtimeGap(
        initial: RaftThreadScreenPayload,
        initialRequest: RealtimeVisibleStreamGapRequest,
        staleToken: MviStaleToken,
    ) = threadRealtimeGapRecovery.recoverRealtimeGap(initial, initialRequest, staleToken)

    /**
     * Viewport fact reported by the thread list (task #168 step 1): `true` while the list follows
     * the latest message (bottom auto-anchor owns the viewport), `false` once the user has scrolled
     * away from it. The large-gap catch-up reads it, to avoid yanking a reader's position; the
     * visible read reads a live append on sight only while it is `true`. Starts `true` (a route
     * opens at its bottom).
     */
    fun setViewportFollowsLatest(followsLatest: Boolean) {
        viewportFollowsLatest = followsLatest
        // #raft-architecture:#67: a live append no longer becomes the visible tail, so it is not read on
        // sight; Activity counts it (and lights its @) until the page reads it.
        if (!followsLatest) threadVisibleRead.viewportStoppedFollowingLatest()
    }

    private suspend fun appendSentPage(page: ThreadMessagesPage) {
        if (page.messages.isEmpty()) return
        val routePayload = _state.value.payload
        val session = dataSource.readSession()
        reducePayloadPatchAndCache(cachePayload = true) { payload ->
            if (!routeStillCurrent(routePayload, "thread_send", "append_apply", payload)) {
                return@reducePayloadPatchAndCache payload
            }
            val appended =
                appendSharedThreadSentMessageFromPage(
                    basePayload = payload,
                    page = page,
                    session = session,
                    diagnostics = diagnosticsLogger ?: strictProjectionDiagnosticsLogger,
                )
            val appendedCanonicalMessages =
                appended.messages.filter { appendedMessage ->
                    payload.messages.none { currentMessage -> currentMessage.id == appendedMessage.id }
                }
            val selected =
                appended
                    .copy(messages = appended.messages.absorbingCanonicalSendEchoes(appendedCanonicalMessages))
                    .withRouteContext(payload)
                    .preserveStableTimelineFrom(
                        payload,
                        heldFacts = dataSource.refreshHeldFactsMergeFor(dataSource.currentReplyCacheProvenance()?.serverId),
                    )
            payload.withThreadContentProjectionFrom(selected)
        }
        dataSource.currentReplyCacheProvenance()?.let { provenance ->
            applySentReplyToParentConversation(page, provenance)
        }
    }

    /**
     * #proj-mobile #120 / #wg-mobile-sync #88: a reply this page sent also moves its parent message
     * in the parent conversation (reply count, inline preview), without waiting for a
     * `thread:updated` that a joint channel may deliver only to another server's socket.
     */
    private fun applySentReplyToParentConversation(page: ThreadMessagesPage, provenance: ReplyCacheProvenance) {
        val payload = _state.value.payload
        if (payload.surfaceKind != RaftThreadSurfaceKind.ReplyThread) return
        val parent = payload.durableReplyParentOrNull() ?: return
        val threadChannelId = payload.replyThreadContentChannelId() ?: return
        val sent =
            page.messages.lastOrNull { message ->
                message.id != parent.rootMessageId && (message.seq ?: 0L) > 0L
            } ?: return
        val senderType =
            if (sent.messageType.equals("system", ignoreCase = true)) "system" else sent.senderType.trim().lowercase()
        if (senderType !in build.raft.app.data.ReplyPreviewWireSenderTypes) return
        val reply =
            ReplyPreview(
                messageId = sent.id,
                seq = sent.seq ?: return,
                content = sent.content,
                senderId = sent.senderId.trim(),
                senderType = senderType,
                senderName = sent.senderName?.trim().orEmpty(),
                createdAt = sent.createdAt?.trim().orEmpty(),
                attachmentCount = sent.attachments.size.takeIf { it > 0 },
            )
        val loadedReplies =
            if (payload.canLoadMoreBefore) {
                0
            } else {
                payload.messages.count { message ->
                    message.id != parent.rootMessageId && message.deliveryState == ThreadMessageDeliverySent
                }
            }
        val replyCountAtLeast = maxOf(payload.originMessage?.replyCount ?: 0, loadedReplies, 1)
        val parentScopeKind =
            (payload.parentChannelKind?.takeIf { it.isNotBlank() } ?: payload.parentSurfaceKind?.takeIf { it.isNotBlank() })
                ?.toThreadRepliesParentScopeKind()
        val patched =
            dataSource.applySentReplyToParentConversation(
                provenance = provenance,
                parentScopeId = parent.parentChannelId,
                parentMessageId = parent.rootMessageId,
                threadChannelId = threadChannelId,
                reply = reply,
                replyCountAtLeast = replyCountAtLeast,
                parentScopeKind = parentScopeKind,
            )
        diagnosticsLogger?.invoke(
            "thread_sent_reply_parent_patch parentMessageId=${parent.rootMessageId} " +
                "parentScopeId=${parent.parentChannelId} replyCountAtLeast=$replyCountAtLeast cachePatched=$patched"
        )
    }

    internal fun admitLocalSend(
        message: RaftThreadMessageItem,
        expectedProvenance: ReplyCacheProvenance,
        expectedRoute: ThreadRouteIdentity,
        composerSeed: ThreadLocalSendComposerSeed? = null
    ): Boolean =
        dataSource.withCurrentReplyCacheProvenance(expectedProvenance) {
            val current = _state.value
            if (
                !current.canAdmitLocalSend() ||
                expectedProvenance.threadPayloadOwnerScopeId == null ||
                !current.payload.resolveThreadRouteIdentity().isPendingSendEquivalentTo(expectedRoute)
            ) {
                false
            } else {
                val prepared =
                    current.payload.copy(
                        focusedMessageId = null,
                        canLoadMoreAfter = false,
                        newerMessagesStatus = "idle"
                    )
                val withLocalSend = prepared.withLocalSendStarted(message)
                val nextPayload =
                    composerSeed?.let { seed ->
                        withLocalSend.consumeComposerSeedForSend(
                            sentBody = seed.sentBody,
                            sentAttachmentIds = seed.sentAttachmentIds
                        )
                    } ?: withLocalSend
                val durableMessage = nextPayload.messages.firstOrNull { it.id == message.id } ?: return@withCurrentReplyCacheProvenance false
                if (!dataSource.persistPendingLocalSend(expectedProvenance, expectedRoute, durableMessage)) {
                    diagnosticsLogger?.invoke(
                        "thread_send_admission_rejected reason=pending_journal_write_failed localId=${message.id}"
                    )
                    return@withCurrentReplyCacheProvenance false
                }
                synchronized(dismissedLocalSendIdsLock) { dismissedLocalSendIds.remove(message.id) }
                val reduction =
                    reduceStateTransition { latest ->
                        if (
                            !latest.canAdmitLocalSend() ||
                            !latest.payload.resolveThreadRouteIdentity().isPendingSendEquivalentTo(expectedRoute)
                        ) {
                            latest
                        } else {
                            val latestPrepared =
                                latest.payload.copy(
                                    focusedMessageId = null,
                                    canLoadMoreAfter = false,
                                    newerMessagesStatus = "idle"
                                )
                            val latestWithLocalSend = latestPrepared.withLocalSendStarted(message)
                            val latestNextPayload =
                                composerSeed?.let { seed ->
                                    latestWithLocalSend.consumeComposerSeedForSend(
                                        sentBody = seed.sentBody,
                                        sentAttachmentIds = seed.sentAttachmentIds
                                    )
                                } ?: latestWithLocalSend
                            latest.copy(payload = latestNextPayload)
                        }
                    }
                val emitted = reduction.emitted
                if (!emitted) {
                    when (
                        dataSource.clearPendingLocalSend(
                            expectedProvenance,
                            expectedRoute,
                            durableMessage.id
                        )
                    ) {
                        ThreadPendingSendJournal.ConsumeResult.Failed ->
                            diagnosticsLogger?.invoke(
                                "thread_send_admission_rollback_failed localId=${durableMessage.id} " +
                                    "serverId=${expectedProvenance.serverId} route=${expectedRoute.instanceKey}"
                            )
                        ThreadPendingSendJournal.ConsumeResult.Deleted,
                        ThreadPendingSendJournal.ConsumeResult.NotFound -> Unit
                    }
                }
                if (emitted) endConversationUnreadHoldOnSend(reduction.committed.payload)
                emitted
            }
        } ?: false

    private suspend fun applyLocalSendFailure(
        messageId: String,
        errorCode: String?,
        errorMessage: String?,
        expectedProvenance: ReplyCacheProvenance,
        expectedRoute: ThreadRouteIdentity,
        randomId: String? = null,
    ) {
        // proj-mobile#66: the durable failure belongs to the send's own server/account, whatever
        // is selected now. A server switch while the request was in flight advances the auth
        // revision and rehomes the row, so a write fenced on the current selection (or on the
        // admission generation) missed it and the failure was lost.
        val visibleMessage = _state.value.payload.messages.firstOrNull { message -> message.id == messageId }
        val sendRandomId =
            randomId?.trim()?.takeIf { it.isNotBlank() }
                ?: visibleMessage?.pendingSendContext?.randomId?.trim()?.takeIf { it.isNotBlank() }
        val durableFailure =
            dataSource.markPendingLocalSendFailedForSendOwner(
                sendProvenance = expectedProvenance,
                route = expectedRoute,
                localId = messageId,
                randomId = sendRandomId,
                errorCode = errorCode,
                errorMessage = errorMessage,
            ) || readmitLocalSendFailureIntoSuccessor(
                messageId = messageId,
                errorCode = errorCode,
                errorMessage = errorMessage,
                expectedProvenance = expectedProvenance,
                expectedRoute = expectedRoute,
                visibleMessage = visibleMessage,
            )
        if (!durableFailure) {
            diagnosticsLogger?.invoke(
                "thread_send_failure_projection_blocked reason=pending_journal_write_failed localId=$messageId"
            )
            return
        }
        if (emitLocalSendFailureProjection(
                messageId = messageId,
                errorCode = errorCode,
                errorMessage = errorMessage,
                expectedProvenance = expectedProvenance,
                expectedRoute = expectedRoute,
            )
        ) {
            // The failure just landed in the journal as durable: arm the drainer so the
            // automatic retry path owns it from here (backoff + online/foreground triggers).
            pendingSendDrainer?.onSendFailed()
        }
    }

    /**
     * The auth lifecycle may have retired the send's journal partition while the request was in
     * flight (same binding, token rotation). Re-admit the still-visible local intent into the
     * verified successor owner and mark it failed there, so an explicit retry stays durable.
     * Never crosses a server or account boundary: the live identity must be a successor.
     */
    private fun readmitLocalSendFailureIntoSuccessor(
        messageId: String,
        errorCode: String?,
        errorMessage: String?,
        expectedProvenance: ReplyCacheProvenance,
        expectedRoute: ThreadRouteIdentity,
        visibleMessage: RaftThreadMessageItem?,
    ): Boolean {
        val pendingMessage = visibleMessage ?: return false
        val currentProvenance =
            dataSource.currentReplyCacheProvenanceForLocalSend(expectedProvenance) ?: return false
        if (currentProvenance == expectedProvenance) return false
        if (!_state.value.payload.resolveThreadRouteIdentity().isPendingSendEquivalentTo(expectedRoute)) return false
        val rehomed =
            dataSource.persistPendingLocalSend(
                provenance = currentProvenance,
                route = expectedRoute,
                message = pendingMessage,
            ) &&
                dataSource.markPendingLocalSendFailedForLocalSend(
                    expectedProvenance = currentProvenance,
                    route = expectedRoute,
                    localId = messageId,
                    errorCode = errorCode,
                    errorMessage = errorMessage,
                )
        if (rehomed) {
            when (dataSource.clearPendingLocalSendForLocalSend(expectedProvenance, expectedRoute, messageId)) {
                ThreadPendingSendJournal.ConsumeResult.Failed ->
                    diagnosticsLogger?.invoke(
                        "thread_pending_send_failure_old_owner_cleanup_failed localId=$messageId " +
                            "serverId=${expectedProvenance.serverId} route=${expectedRoute.instanceKey}"
                    )
                ThreadPendingSendJournal.ConsumeResult.Deleted,
                ThreadPendingSendJournal.ConsumeResult.NotFound -> Unit
            }
        }
        return rehomed
    }

    /**
     * Hot-updates the open page's payload for a pending-send row that just turned failed, so the
     * failure marker + retry affordance render without requiring a page re-entry. Used by both the
     * live send path ([applyLocalSendFailure]) and the drain path, whose terminal/adoption failures
     * previously only wrote the journal and left the open page stale until re-entry (#1134 cell 3
     * follow-up).
     *
     * @return true when the open payload carries this route and the projection was applied.
     */
    private fun emitLocalSendFailureProjection(
        messageId: String,
        errorCode: String?,
        errorMessage: String?,
        expectedProvenance: ReplyCacheProvenance,
        expectedRoute: ThreadRouteIdentity,
    ): Boolean {
        val currentProvenance =
            dataSource.currentReplyCacheProvenanceForLocalSend(expectedProvenance) ?: return false
        val emitted =
            dataSource.withCurrentReplyCacheProvenanceForLocalSend(expectedProvenance) { _ ->
                val payload = _state.value.payload
                if (!payload.resolveThreadRouteIdentity().isPendingSendEquivalentTo(expectedRoute)) {
                    false
                } else {
                    if (errorCode?.trim() == ThreadSendChannelArchivedErrorCode) {
                        val targetServerId = activeChannelEntityServerId()?.let(::ServerId)
                        val targetChannelId = payload.canonicalChannelEntityIdOrNull()?.let(::ChannelId)
                        if (targetServerId != null && targetChannelId != null) {
                            channelEntityStore?.applyPatch(
                                serverId = targetServerId,
                                channelId = targetChannelId,
                                patch = ChannelEntityPatch(archived = true),
                            )
                        }
                    }
                    reducePayloadPatch { current ->
                        current.withLocalSendFailure(messageId, errorCode, errorMessage)
                            .withSendRefusedAsArchived(errorCode)
                    }
                }
            } ?: false
        if (emitted) {
            dataSource.cachePayload(
                payload = _state.value.payload,
                ownerScopeId = currentProvenance.threadPayloadOwnerScopeId.orEmpty(),
                expectedProvenance = currentProvenance
            )
        }
        return emitted
    }

    private fun watchPendingSendJournal() {
        pendingSendJournalObserverJob?.cancel()
        pendingSendJournalObserverJob = null
        val journal = dataSource.pendingSendJournalOrNull() ?: return
        val initialVersion = journal.changeVersion.value
        pendingSendJournalObserverJob =
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                journal.changeVersion.collect { version ->
                    if (version == initialVersion) return@collect
                    reconcileRemovedFailedLocalSendsFromJournal()
                }
            }
    }

    private suspend fun reconcileRemovedFailedLocalSendsFromJournal() {
        val currentPayload = _state.value.payload
        if (currentPayload.messages.none { it.isFailedLocalSend() }) return
        val provenance = dataSource.currentReplyCacheProvenance() ?: return
        val route = currentPayload.resolveThreadRouteIdentity()
        if (!route.hasCompleteReplyIdentity || !route.isValidPendingSendRoute()) return
        val survivingIds = dataSource.restoredFailedOrPendingLocalSendIds(provenance, route) ?: return
        val removedIds =
            currentPayload.messages
                .asSequence()
                .filter { it.isFailedLocalSend() && it.id !in survivingIds }
                .map { it.id }
                .toSet()
        if (removedIds.isEmpty()) return
        synchronized(dismissedLocalSendIdsLock) { dismissedLocalSendIds.addAll(removedIds) }
        lastRoutePayload =
            lastRoutePayload?.let { payload ->
                if (payload.focusedMessageId in removedIds) payload.copy(focusedMessageId = null) else payload
            }
        reducePayloadPatchAndCache(cachePayload = true) { payload ->
            val filtered =
                payload.messages.filterNot { message ->
                    message.isFailedLocalSend() && message.id !in survivingIds
                }
            val clearedFocus = payload.focusedMessageId?.takeUnless { it in removedIds }
            if (filtered.size == payload.messages.size && clearedFocus == payload.focusedMessageId) {
                payload
            } else {
                payload.copy(messages = filtered, focusedMessageId = clearedFocus)
            }
        }
    }

    private suspend fun dismissLocalFailedSend(messageId: String) {
        val provenance = dataSource.currentReplyCacheProvenance() ?: return
        val currentPayload = _state.value.payload
        val route = currentPayload.resolveThreadRouteIdentity()
        val cleanup = dataSource.clearPendingLocalSendAcrossGenerations(provenance, route, messageId)
        if (dataSource.hasDurablePendingSendJournal &&
            cleanup == ThreadPendingSendJournal.ConsumeResult.Failed
        ) {
            diagnosticsLogger?.invoke(
                "thread_send_dismiss_blocked reason=pending_journal_cleanup_${cleanup.name.lowercase()} " +
                    "localId=$messageId"
            )
            return
        }
        synchronized(dismissedLocalSendIdsLock) { dismissedLocalSendIds.add(messageId) }
        lastRoutePayload =
            lastRoutePayload?.let { payload ->
                if (payload.focusedMessageId == messageId) payload.copy(focusedMessageId = null) else payload
            }
        publishOptimisticSendRevertedToSyncCore(provenance, currentPayload, messageId)
        reducePayloadPatchAndCache(cachePayload = true) { payload ->
            payload.withoutLocalFailedSendMessage(messageId)
        }
    }

    private suspend fun cancelLocalSend(messageId: String) {
        val provenance = dataSource.currentReplyCacheProvenance() ?: return
        val currentPayload = _state.value.payload
        val route = currentPayload.resolveThreadRouteIdentity()
        val cleanup = dataSource.clearPendingLocalSendAcrossGenerations(provenance, route, messageId)
        if (dataSource.hasDurablePendingSendJournal &&
            cleanup == ThreadPendingSendJournal.ConsumeResult.Failed
        ) {
            diagnosticsLogger?.invoke(
                "thread_send_cancel_blocked reason=pending_journal_cleanup_${cleanup.name.lowercase()} " +
                    "localId=$messageId"
            )
            return
        }
        synchronized(dismissedLocalSendIdsLock) { dismissedLocalSendIds.add(messageId) }
        lastRoutePayload =
            lastRoutePayload?.let { payload ->
                if (payload.focusedMessageId == messageId) payload.copy(focusedMessageId = null) else payload
            }
        publishOptimisticSendRevertedToSyncCore(provenance, currentPayload, messageId)
        reducePayloadPatchAndCache(cachePayload = true) { payload ->
            payload.withoutLocalSendMessage(messageId)
        }
    }

    private fun publishOptimisticSendRevertedToSyncCore(
        provenance: ReplyCacheProvenance,
        payload: RaftThreadScreenPayload,
        localMessageId: String,
    ) {
        val coordinator = localMessageWriteCoordinator ?: return
        val owner =
            SyncCoreLocalWriteOwner.orNull(
                environmentId = provenance.environmentId,
                serverId = provenance.serverId,
                principalId = provenance.principalId,
            ) ?: return
        val pendingItem = payload.messages.firstOrNull { it.id == localMessageId }
        val streamChannelId =
            pendingItem?.pendingSendContext?.streamChannelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                ?: pendingItem?.pendingSendContext?.channelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                ?: payload.cacheThreadId()?.let(::ChannelId)
                ?: return
        coordinator.publish(
            SyncCoreLocalMessageWrite.OptimisticSendReverted(
                owner = owner,
                streamChannelId = streamChannelId,
                localMessageId = localMessageId,
                randomId = pendingItem?.pendingSendContext?.randomId,
            )
        )
    }

    private suspend fun publishLocalMessageMutationToSyncCore(mutation: ThreadLocalMessageMutation) {
        val coordinator = localMessageWriteCoordinator ?: return
        val provenance = dataSource.currentReplyCacheProvenance() ?: return
        val owner =
            SyncCoreLocalWriteOwner.orNull(
                environmentId = provenance.environmentId,
                serverId = provenance.serverId,
                principalId = provenance.principalId,
            ) ?: return
        val streamChannelId = _state.value.payload.cacheThreadId()?.let(::ChannelId) ?: return
        val messageId = mutation.messageId.trim().takeIf { it.isNotEmpty() }?.let(::MessageId) ?: return
        val write =
            when (mutation) {
                is ThreadLocalMessageMutation.Edited ->
                    SyncCoreLocalMessageWrite.MessageEdited(
                        owner = owner,
                        streamChannelId = streamChannelId,
                        messageId = messageId,
                        body = mutation.text,
                        bodyRevision = mutation.bodyRevision?.toString(),
                        editedAt = mutation.editedAt,
                    )
                is ThreadLocalMessageMutation.Deleted ->
                    SyncCoreLocalMessageWrite.MessageRetracted(
                        owner = owner,
                        streamChannelId = streamChannelId,
                        messageId = messageId,
                        tombstoneBody = "",
                        deletedAt = mutation.deletedAt,
                    )
                is ThreadLocalMessageMutation.Hidden ->
                    SyncCoreLocalMessageWrite.MessageHiddenForMe(
                        owner = owner,
                        streamChannelId = streamChannelId,
                        messageId = messageId,
                    )
            }
        coordinator.publish(write)
    }

    private fun publishDrainedSendConfirmedToSyncCore(
        localMessageId: String,
        page: ThreadMessagesPage,
        provenance: ReplyCacheProvenance,
        route: ThreadRouteIdentity,
    ) {
        val coordinator = localMessageWriteCoordinator ?: return
        val wireSent = page.messages.lastOrNull() ?: return
        val owner =
            SyncCoreLocalWriteOwner.orNull(
                environmentId = provenance.environmentId,
                serverId = provenance.serverId,
                principalId = provenance.principalId,
            ) ?: return
        val currentPayload = _state.value.payload
        val localItem = currentPayload.messages.firstOrNull { it.id == localMessageId }
        val confirmedStreamId =
            wireSent.threadId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                ?: wireSent.channelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                ?: localItem?.pendingSendContext?.streamChannelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                ?: localItem?.pendingSendContext?.channelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
                ?: currentPayload.cacheThreadId()?.let(::ChannelId)
                ?: return
        val authorName =
            wireSent.senderName?.takeIf { it.isNotBlank() }
                ?: localItem?.authorName?.takeIf { it.isNotBlank() }
                ?: "Member"
        val confirmedAuthor =
            build.raft.app.model.MemberProfile(
                id = build.raft.app.model.MemberId(wireSent.senderId.ifBlank { owner.principalId }),
                displayName = authorName,
                handle = authorName,
                kind = build.raft.app.model.MemberKind.Human,
                avatar = build.raft.app.model.AvatarReference.fromWireValue(localItem?.avatarWireValue),
            )
        val parentMessageId =
            localItem?.pendingSendContext?.parentMessageId?.trim()?.takeIf { it.isNotEmpty() }?.let(::MessageId)
                ?: currentPayload.parentMessageId?.trim()?.takeIf {
                    it.isNotEmpty() && route.surfaceKind == RaftThreadSurfaceKind.ReplyThread
                }?.let(::MessageId)
        val parentChannelId =
            currentPayload.parentChannelId?.trim()?.takeIf {
                it.isNotEmpty() && route.surfaceKind == RaftThreadSurfaceKind.ReplyThread
            }?.let(::ChannelId)
        val confirmedMessage =
            build.raft.app.model.Message(
                id = MessageId(wireSent.id),
                threadId = build.raft.app.model.ThreadId(confirmedStreamId.value),
                channelId = confirmedStreamId,
                threadChannelId = wireSent.threadId?.takeIf { it.isNotBlank() }?.let(::ChannelId),
                seq = wireSent.seq,
                author = confirmedAuthor,
                timestampLabel = wireSent.createdAt?.takeIf { it.isNotBlank() } ?: localItem?.timestampLabel.orEmpty(),
                body = wireSent.content.ifBlank { localItem?.body.orEmpty() },
                attachments = wireSent.attachments.map { it.toDomainAttachment() },
                senderMembershipStatus = wireSent.senderMembershipStatus,
                parentMessageId = parentMessageId,
                delegatedBy = wireSent.delegatedBy.toMessageDelegatedBy(),
                mentions = wireSent.mentions.toMessageMentions(),
            )
        coordinator.publish(
            SyncCoreLocalMessageWrite.SendConfirmed(
                owner = owner,
                streamChannelId = confirmedStreamId,
                localMessageId = localMessageId,
                randomId = localItem?.pendingSendContext?.randomId ?: wireSent.randomId,
                message = confirmedMessage,
                parentChannelId = parentChannelId,
                parentMessageId = parentMessageId,
                hasUnmodeledActionMetadata = wireSent.hasUnmodeledLocalSendMetadata(),
            )
        )
    }

    private suspend fun replaceLocalSendWithSentPage(
        messageId: String,
        page: ThreadMessagesPage,
        expectedProvenance: ReplyCacheProvenance,
        expectedRoute: ThreadRouteIdentity
    ) {
        if (page.messages.isEmpty()) return
        val routePayload = _state.value.payload
        val session = dataSource.readSession()
        // Build the replacement from the latest payload inside the reducer.
        // Two send responses and a realtime agent reply may interleave while
        // readSession/network/cache work is suspended; projecting a snapshot
        // captured before that suspension would make the last completion win
        // and temporarily hide the other canonical message until reload.
        fun applyToCurrentPayload(): Boolean =
            reducePayloadPatch { payload ->
                if (!routeStillCurrent(routePayload, "thread_send", "replace_apply", payload)) {
                    return@reducePayloadPatch payload
                }
                if (!payload.resolveThreadRouteIdentity().isPendingSendEquivalentTo(expectedRoute)) {
                    return@reducePayloadPatch payload
                }
                val appended =
                    appendSharedThreadSentMessageFromPage(
                        basePayload = payload,
                        page = page,
                        session = session,
                        trustedReplyThreadChannelId =
                            payload
                                .messages
                                .firstOrNull { it.id == messageId }
                                ?.pendingSendContext
                                ?.streamChannelId,
                        diagnostics = diagnosticsLogger ?: strictProjectionDiagnosticsLogger,
                    )
                // The HTTP success is the terminal proof for [messageId] whatever state the open
                // row is in: the drainer flips an adopted orphan to failed before resending, so the
                // row may already read "failed" here. Drop it from the stability baseline too, or
                // the failed-row retention would resurrect it beside the delivered message even
                // when the canonical response carries no random-id echo (feedback 03e9a2f6).
                // #wg-mobile-feedback:#379: a page whose message this timeline filtered out (another
                // thread's row, an unreadable row) does not prove the send is on screen, so the
                // local row stays. The server has accepted it and its journal entry is cleared
                // below, so the row is marked delivered: it must not spin as "sending" or time out
                // to "failed" with a retry that would send an already delivered message again
                // (the echo and the refresh are filtered the same way, so nothing replaces it).
                val sentOnScreen =
                    page.messages.any { sent ->
                        sent.id.isNotBlank() && appended.messages.any { it.id == sent.id }
                    }
                if (!sentOnScreen) {
                    return@reducePayloadPatch payload.withLocalSendMarkedDelivered(messageId)
                }
                val selected =
                    appended
                        .withoutLocalSendMessage(messageId)
                        .withRouteContext(payload)
                        .preserveStableTimelineFrom(
                            payload.withoutLocalSendMessage(messageId),
                            heldFacts = dataSource.refreshHeldFactsMergeFor(expectedProvenance.serverId),
                        )
                payload.withThreadContentProjectionFrom(selected)
            }
        val terminalProjection =
            dataSource.withCurrentReplyCacheProvenanceForLocalSend(expectedProvenance) { current ->
                current to applyToCurrentPayload()
            } ?: return
        val currentProvenance = terminalProjection.first
        if (terminalProjection.second) {
            val cached = dataSource.cachePayload(
                payload = _state.value.payload,
                ownerScopeId = currentProvenance.threadPayloadOwnerScopeId.orEmpty(),
                expectedProvenance = currentProvenance
            )
            if (!cached) {
                diagnosticsLogger?.invoke(
                    "thread_pending_send_success_cache_skipped localId=$messageId " +
                    "serverId=${currentProvenance.serverId} route=${expectedRoute.instanceKey}"
                )
            }
        }
        applySentReplyToParentConversation(page, currentProvenance)
        // Realtime may have consumed the row first. The durable send is still terminal after the
        // HTTP success, so journal cleanup is independent of the optional payload-cache commit
        // and of whether this page is still mounted on the original route.
        when (
            dataSource.clearPendingLocalSendForLocalSend(expectedProvenance, expectedRoute, messageId)
        ) {
            ThreadPendingSendJournal.ConsumeResult.Failed ->
                diagnosticsLogger?.invoke(
                    "thread_pending_send_success_cleanup_failed localId=$messageId " +
                        "serverId=${expectedProvenance.serverId} route=${expectedRoute.instanceKey}"
                )
            ThreadPendingSendJournal.ConsumeResult.Deleted,
            ThreadPendingSendJournal.ConsumeResult.NotFound -> Unit
        }
    }

    private fun applyMessageReactionSelection(messageId: String, emoji: String, selected: Boolean) {
        val guard = PendingReactionRealtimeGuard(
            messageId = messageId.trim(),
            emoji = emoji.trim(),
            selected = selected,
            inFlight = true,
        )
        if (guard.messageId.isNotBlank() && guard.emoji.isNotBlank()) {
            pendingReactionRealtimeGuards[guard.key] = guard
        }
        reducePayloadPatch { payload ->
            payload.withMessageReaction(messageId, emoji, selected)
        }
    }

    private fun rollbackMessageReactionSelection(
        messageId: String,
        emoji: String,
        previousSelected: Boolean,
        previousReaction: RaftThreadReactionItem?,
    ) {
        clearReactionRealtimeGuard(messageId, emoji)
        reducePayloadPatch { payload ->
            payload.withRolledBackMessageReaction(
                messageId = messageId,
                emoji = emoji,
                previousSelected = previousSelected,
                previousReaction = previousReaction,
            )
        }
    }

    private fun applyMessageReactions(messageId: String, reactions: List<RaftThreadReactionItem>) {
        clearReactionRealtimeGuards(messageId)
        reducePayloadPatch { payload ->
            payload.withMessageReactions(messageId, reactions)
        }
    }

    /**
     * Clears [parentMessageId]'s inline unread replies at once, on the calling (main) thread. The
     * reply-open read deferred to after the push slide ([ThreadDeferredReplyReads]) runs through
     * here so it also lands when the page has left and its scope is cancelled.
     */
    fun applyReplyThreadReadNow(parentMessageId: String, threadChannelId: String?) =
        applyReplyThreadRead(parentMessageId, threadChannelId)

    private fun applyReplyThreadRead(parentMessageId: String, threadChannelId: String?) {
        reducePayloadPatch(cachePayload = true) { payload ->
            payload.withReplyThreadRead(parentMessageId, threadChannelId)
        }
    }

    private suspend fun applyMessageThreadFollowed(
        parentMessageId: String,
        threadChannelId: String?,
        followed: Boolean,
        replyCount: Int
    ) {
        reducePayloadPatchAndCache(cachePayload = true) { payload ->
            payload.withMessageThreadFollowed(parentMessageId, threadChannelId, followed, replyCount)
        }
    }

    private suspend fun applyMessageMutation(
        summary: MessageMutationSummary,
        mutatedEmoji: String? = null,
    ) {
        val session = dataSource.readSession()
        val currentUserId = session?.user?.id
        val currentUserName = session?.user?.bestDisplayName
        val inFlightOtherGuards = confirmReactionRealtimeGuards(summary, currentUserId, mutatedEmoji)
        val currentPayload = _state.value.payload
        val mutationHeldFactsMerge =
            dataSource.refreshHeldFactsMergeFor(dataSource.currentReplyCacheProvenance()?.serverId)
        val canonicalPayload = currentPayload.withMessageMutationSummary(summary, currentUserId, currentUserName)
        val cachedAndSelected =
            dataSource
                .cacheCanonicalPayload(canonicalPayload, visiblePayloadOwnerScopeId)
                .withRouteContext(currentPayload)
                .preserveStableTimelineFrom(
                    currentPayload,
                    preserveSelectedReactions = false,
                    heldFacts = mutationHeldFactsMerge,
                )
        val selected =
            inFlightOtherGuards.fold(cachedAndSelected) { acc, guard ->
                acc.withMessageReaction(guard.messageId, guard.emoji, guard.selected)
            }
        var rebasedCanonicalPayload: RaftThreadScreenPayload? = null
        var rebased = false
        reducePayloadPatch { payload ->
            rebasedCanonicalPayload = null
            rebased = false
            if (!routeStillCurrent(currentPayload, "thread_reaction", "mutation_apply", payload)) {
                return@reducePayloadPatch payload
            }
            // A send or a live message that landed while the cache write was suspended is on
            // [payload], not on the snapshot: apply the mutation to the timeline on screen now
            // (#wg-mobile-feedback:#379).
            val nextApplied =
                if (payload === currentPayload) {
                    selected
                } else {
                    rebased = true
                    val baseRebased =
                        payload
                            .withMessageMutationSummary(summary, currentUserId, currentUserName)
                            .withRouteContext(payload)
                            .preserveStableTimelineFrom(
                                payload,
                                preserveSelectedReactions = false,
                                heldFacts = mutationHeldFactsMerge,
                            )
                    rebasedCanonicalPayload = baseRebased
                    inFlightOtherGuards.fold(baseRebased) { acc, guard ->
                        acc.withMessageReaction(guard.messageId, guard.emoji, guard.selected)
                    }
                }
            payload.withThreadContentProjectionFrom(nextApplied)
        }
        // #wg-mobile-feedback:#378 step 1 (#6755 review): behind mobile_thread_merge_sync_core_v0,
        // cache the canonical pre-guard, pre-projection rebased payload when rebased during suspend.
        val committedToCache = rebasedCanonicalPayload
        if (
            mutationHeldFactsMerge == ThreadHeldFactsMerge.SyncCore &&
            rebased &&
            committedToCache != null &&
            !committedToCache.durableLastKnown
        ) {
            dataSource.cacheCanonicalPayload(committedToCache, visiblePayloadOwnerScopeId)
        }
    }

    private fun confirmReactionRealtimeGuards(
        summary: MessageMutationSummary,
        currentUserId: String?,
        mutatedEmoji: String? = null,
    ) = threadRealtimeFolding.confirmReactionRealtimeGuards(summary, currentUserId, mutatedEmoji)

    private fun clearReactionRealtimeGuard(messageId: String, emoji: String) =
        threadRealtimeFolding.clearReactionRealtimeGuard(messageId, emoji)

    private fun clearReactionRealtimeGuards(messageId: String) = threadRealtimeFolding.clearReactionRealtimeGuards(messageId)

    private suspend fun applyActionCard(messageId: String, card: ThreadActionCard) {
        val heldFacts =
            dataSource.refreshHeldFactsMergeFor(
                dataSource.currentReplyCacheProvenance()?.serverId ?: dataSource.readSession()?.currentServerId,
            )
        reducePayloadPatchAndCache(cachePayload = true) { payload ->
            payload.withActionCard(messageId, card, heldFacts = heldFacts)
        }
        publishActionCardUpdateToSyncCore(messageId, card)
    }

    private suspend fun publishActionCardUpdateToSyncCore(messageId: String, card: ThreadActionCard) {
        val coordinator = localMessageWriteCoordinator ?: return
        val provenance = dataSource.currentReplyCacheProvenance() ?: return
        val owner =
            SyncCoreLocalWriteOwner.orNull(
                environmentId = provenance.environmentId,
                serverId = provenance.serverId,
                principalId = provenance.principalId,
            ) ?: return
        val payload = _state.value.payload
        val streamChannelId = payload.cacheThreadId()?.let(::ChannelId) ?: return
        val parentChannelId = payload.parentChannelId?.trim()?.takeIf { it.isNotEmpty() }?.let(::ChannelId)
        val cleanMessageId = messageId.trim().takeIf { it.isNotEmpty() }?.let(::MessageId) ?: return
        coordinator.publish(
            SyncCoreLocalMessageWrite.ActionCardUpdated(
                owner = owner,
                streamChannelId = streamChannelId,
                messageId = cleanMessageId,
                card = card,
                parentChannelId = parentChannelId,
            ),
        )
    }

    private suspend fun applyMessageSaved(messageId: String, saved: Boolean) {
        reducePayloadPatchAndCache(cachePayload = true) { payload -> payload.withMessageSaved(messageId, saved) }
    }

    private suspend fun applyChannelJoined(channelId: String) {
        applyLocalChannelMembershipChange(channelId = channelId, joined = true)
    }

    private suspend fun applyChannelLeft(channelId: String) {
        applyLocalChannelMembershipChange(channelId = channelId, joined = false)
    }

    private suspend fun applyLocalChannelMembershipChange(channelId: String, joined: Boolean) =
        threadAccessResolver.applyLocalChannelMembershipChange(channelId, joined)

    private suspend fun applyMembersPatch(patch: SharedThreadIntent.ApplyMembersPatch) {
        reducePayloadPatchAndCache(cachePayload = true) { payload ->
            payload.copy(
                membersCount = patch.membersCount,
                members = patch.members,
                memberCandidates = patch.memberCandidates,
                canAddMembers = patch.canAddMembers,
                addMemberStatus = patch.addMemberStatus,
                addMemberErrorCode = patch.addMemberErrorCode,
                removeMemberStatus = patch.removeMemberStatus,
                removingMemberId = patch.removingMemberId,
                removeMemberErrorCode = patch.removeMemberErrorCode
            )
        }
    }

    private fun setAddMemberStatus(status: String, errorCode: String?) {
        reducePayloadPatch {
            it.copy(addMemberStatus = status, addMemberErrorCode = errorCode)
        }
    }

    private fun setRemoveMemberStatus(status: String, removingMemberId: String?, errorCode: String?) {
        reducePayloadPatch {
            it.copy(
                removeMemberStatus = status,
                removingMemberId = removingMemberId,
                removeMemberErrorCode = errorCode
            )
        }
    }

    private fun setPagingAvailability(canLoadMoreBefore: Boolean, canLoadMoreAfter: Boolean) {
        reducePayloadPatch {
            it.copy(
                canLoadMoreBefore = canLoadMoreBefore,
                canLoadMoreAfter = canLoadMoreAfter
            )
        }
    }

    private fun selectTab(tab: String) {
        val normalizedTab = tab.takeIf { it.isNotBlank() } ?: return
        reducePayloadPatch { it.copy(selectedTab = normalizedTab) }
    }

    private fun focusMessage(
        messageId: String,
        switchToTab: String?,
        nonce: Int = nextThreadFocusedMessageRequestNonce(),
    ) {
        val normalizedMessageId = messageId.takeIf { it.isNotBlank() } ?: return
        reducePayloadPatch {
            it.copy(
                selectedTab = switchToTab?.takeIf { tab -> tab.isNotBlank() } ?: it.selectedTab,
                focusedMessageId = normalizedMessageId,
                focusedMessageRequestNonce = nonce
            )
        }
    }

    /** Parents of unread threads outside the loaded window; see [ThreadUnreadThreadParents]. */
    private val unreadThreadParentLookup =
        ThreadUnreadThreadParents(
            dataSource = dataSource,
            scope = scope,
            diagnosticsLogger = diagnosticsLogger,
            currentState = { _state.value },
            reduceState = ::reduceState,
        )

    /** The one unread-thread jump prewarm of this page (concurrency 1) and the thread it warms. */
    private var unreadThreadPrewarmJob: Job? = null
    private var unreadThreadPrewarmThreadId: String? = null

    /**
     * artin: the unread-thread pill jumped to [parentMessageId]; warm its reply thread [threadChannelId]
     * so opening it next renders at once. Reuses the Activity reply prewarm
     * ([SharedThreadDataSource.prewarmReplyThread]): one `Background` request through the shared,
     * single-flight [SharedThreadPayloadStore] (an already-warm thread is not fetched again), whose
     * result the reply page consumes on open instead of fetching ([SharedThreadPayloadStore.joinOrConsumePrewarm]).
     * Runs after the jump's own (foreground) load. At most one per page: a jump to another thread
     * replaces it, a repeat jump to the same thread while it runs is a no-op, and leaving the page
     * (store scope cancelled) stops it.
     */
    private fun prewarmUnreadThread(threadChannelId: String, parentMessageId: String) {
        val threadId = threadChannelId.trim()
        val parentId = parentMessageId.trim()
        fun log(result: String, extra: String = "") =
            diagnosticsLogger?.invoke(
                "thread_prewarm reason=unread_jump result=$result thread=${threadId.take(8)} " +
                    "parent=${parentId.take(8)}$extra"
            )
        val routeIdentity = _state.value.payload.resolveThreadRouteIdentity()
        val parentChannelId =
            routeIdentity.timelineChannelId?.takeIf { routeIdentity.surfaceKind == RaftThreadSurfaceKind.Channel }
        if (threadId.isBlank() || parentId.isBlank() || parentChannelId == null) {
            log("skipped", " reason=identity_missing")
            return
        }
        if (unreadThreadPrewarmThreadId == threadId && unreadThreadPrewarmJob?.isActive == true) {
            log("skipped", " reason=in_flight")
            return
        }
        unreadThreadPrewarmJob?.takeIf { it.isActive }?.let { previous ->
            previous.cancel()
            diagnosticsLogger?.invoke(
                "thread_prewarm reason=unread_jump result=cancelled thread=${unreadThreadPrewarmThreadId?.take(8)} " +
                    "by=${threadId.take(8)}"
            )
        }
        unreadThreadPrewarmThreadId = threadId
        log("requested", " priority=background")
        unreadThreadPrewarmJob =
            scope.launch {
                val result = dataSource.prewarmReplyThreadOnCurrentServer(parentChannelId, parentId, threadId)
                log(
                    when (result) {
                        is DataResult.Content -> "success"
                        is DataResult.Empty -> "empty"
                        is DataResult.Error -> "error"
                        is DataResult.NoPermission -> "no_permission"
                    },
                    (result as? DataResult.Error)?.error?.code?.let { " code=$it" }.orEmpty()
                )
            }
    }

    private fun RaftThreadScreenPayload.hasLoadedJumpTarget(target: String): Boolean =
        messages.any { it.id == target } || (originStatus != "none" && originMessage?.id == target)

    /**
     * Web ChatPanel `jumpToMessage`. A loaded target is focused in place; otherwise, as
     * [jumpToLatest] replaces the window with the tail, the route intent takes the target as its
     * focus and one refresh loads the messages around it (the focused-route context load), after
     * which the page's focus anchor scrolls to and highlights it.
     */
    private suspend fun jumpToMessage(
        messageId: String,
        switchToTab: String?,
        unreadThreadPill: Boolean = true,
        prewarmThreadChannelId: String? = null,
    ) {
        val target = messageId.trim().takeIf { it.isNotBlank() } ?: return
        if (!unreadThreadPill) {
            jumpToMessageOutsidePill(target, switchToTab, prewarmThreadChannelId)
            return
        }
        // Web: a second tap while the pill is busy starts no second jump.
        if (_state.value.unreadThreadJumpLoading) {
            diagnosticsLogger?.invoke("thread_jump_to_message result=ignored reason=busy target=${target.take(8)}")
            return
        }
        // Mark this focus request as the pill's before the payload carries it, so the page sees
        // the mark by the time its focus anchor runs for this nonce (lands on the replies block).
        val nonce = nextThreadFocusedMessageRequestNonce()
        // Keep the parents of the threads loaded now, before the jump may replace the window: the
        // pill's next tap must still reach them (see toLoadedThreadParents).
        val initial =
            reduceStateTransition { before ->
                val remembered = loadedChannelThreadParents(before.payload).filterKeys { it !in before.unreadThreadParents }
                before.copy(
                    unreadThreadJumpFocusNonce = nonce,
                    unreadThreadParents = if (remembered.isEmpty()) before.unreadThreadParents else before.unreadThreadParents + remembered,
                )
            }.committed.payload
        if (initial.hasLoadedJumpTarget(target)) {
            val provenance = dataSource.currentReplyCacheProvenance()
            val syncCoreActive =
                provenance != null &&
                    dataSource.hasThreadRepliesSyncStore &&
                    dataSource.isThreadRepliesSyncCoreEnabledFor(provenance.serverId) &&
                    RaftThreadSurfaceKind.allowsReplyInThread(initial.surfaceKind, initial.channelKind)
            if (syncCoreActive) {
                declarativeReplyHydrator.primeUnreadJumpTarget(target)
            }
            focusMessage(target, switchToTab, nonce)
            if (syncCoreActive) {
                declarativeReplyHydrator.onStateChanged()
            }
            return
        }
        val tab = switchToTab?.takeIf { it.isNotBlank() }
        val focusRoute =
            (lastRoutePayload ?: initial.withoutThreadTimelineContent())
                .withRouteIntentFrom(initial)
                .copy(
                    selectedTab = tab ?: initial.selectedTab,
                    focusedMessageId = target,
                    focusedMessageRequestNonce = nonce,
                )
                .withoutTransientLocalSendingMessages()
        lastRoutePayload = focusRoute
        reducePayloadPatch { current ->
            current.copy(
                selectedTab = tab ?: current.selectedTab,
                focusedMessageId = target,
                focusedMessageRequestNonce = nonce,
            )
        }
        // Invalidate an older focused refresh or incremental page request, as jumpToLatest does.
        loadJob?.cancel()
        loadJob = null
        activityPreviewRetryJob?.cancel()
        activityPreviewRetryJob = null
        realtimeGapRecoveryJob?.cancel()
        realtimeGapRecoveryJob = null
        refreshHeldRowsJob?.cancel()
        refreshHeldRowsJob = null
        secondaryTimelineRefreshJob?.cancel()
        secondaryTimelineRefreshJob = null
        val staleToken = advanceRouteStaleToken()
        diagnosticsLogger?.invoke(
            "thread_jump_to_message result=requested target=${target.take(8)} visibleMessages=${initial.messages.size}"
        )
        reduceState { current -> current.copy(unreadThreadJumpLoading = true) }
        try {
            val coveredLocally =
                adoptDurableIslandForJumpIfAvailable(
                    focusRoute = focusRoute,
                    staleToken = staleToken,
                    prewarmThreadChannelId = prewarmThreadChannelId,
                    unreadThreadPill = true,
                )
            if (!coveredLocally) {
                refresh(basePayload = focusRoute, staleToken = staleToken)
            }
        } finally {
            // The parent landed, or the load ended without it: the pill can be pressed again.
            reduceState { current ->
                if (current.unreadThreadJumpLoading) current.copy(unreadThreadJumpLoading = false) else current
            }
        }
        val loaded = _state.value.payload.hasLoadedJumpTarget(target)
        val superseded = !loaded && !staleToken.isCurrent(routeStaleToken)
        diagnosticsLogger?.invoke(
            "thread_jump_to_message result=${if (loaded) "applied" else if (superseded) "superseded" else "failed"} " +
                "target=${target.take(8)} messages=${_state.value.payload.messages.size}"
        )
        if (!loaded && !superseded) {
            _jumpFailures.tryEmit(ThreadJumpFailure(messageId = target, switchToTab = switchToTab, unreadThreadPill = true))
        }
    }

    /**
     * A jump that is not the unread-thread pill's (the thread timeline): a loaded target is focused
     * in place; any other is loaded around first, as the pill's jump does, but top-aligned and
     * without the pill's busy state.
     */
    private suspend fun jumpToMessageOutsidePill(
        target: String,
        switchToTab: String?,
        prewarmThreadChannelId: String? = null,
    ) {
        val initial = _state.value.payload
        if (initial.hasLoadedJumpTarget(target)) {
            focusMessage(target, switchToTab)
            return
        }
        // The same jump tapped again while its messages load: restarting it would cancel the request
        // on the way and start over (the page shows the load at the top meanwhile). Another target
        // replaces it, as a new search match or timeline row should.
        if (messageJumpInFlightTarget == target) {
            diagnosticsLogger?.invoke("thread_outline_jump result=ignored reason=in_flight target=${target.take(8)}")
            return
        }
        val nonce = nextThreadFocusedMessageRequestNonce()
        val tab = switchToTab?.takeIf { it.isNotBlank() }
        val focusRoute =
            (lastRoutePayload ?: initial.withoutThreadTimelineContent())
                .withRouteIntentFrom(initial)
                .copy(
                    selectedTab = tab ?: initial.selectedTab,
                    focusedMessageId = target,
                    focusedMessageRequestNonce = nonce,
                )
                .withoutTransientLocalSendingMessages()
        lastRoutePayload = focusRoute
        reducePayloadPatch { current ->
            current.copy(
                selectedTab = tab ?: current.selectedTab,
                focusedMessageId = target,
                focusedMessageRequestNonce = nonce,
            )
        }
        loadJob?.cancel()
        loadJob = null
        activityPreviewRetryJob?.cancel()
        activityPreviewRetryJob = null
        realtimeGapRecoveryJob?.cancel()
        realtimeGapRecoveryJob = null
        refreshHeldRowsJob?.cancel()
        refreshHeldRowsJob = null
        secondaryTimelineRefreshJob?.cancel()
        secondaryTimelineRefreshJob = null
        val staleToken = advanceRouteStaleToken()
        diagnosticsLogger?.invoke("thread_outline_jump result=requested target=${target.take(8)} visibleMessages=${initial.messages.size}")
        messageJumpInFlightTarget = target
        try {
            val coveredLocally =
                adoptDurableIslandForJumpIfAvailable(
                    focusRoute = focusRoute,
                    staleToken = staleToken,
                    prewarmThreadChannelId = prewarmThreadChannelId,
                    unreadThreadPill = false,
                )
            if (!coveredLocally) {
                refresh(basePayload = focusRoute, staleToken = staleToken)
            }
        } finally {
            if (messageJumpInFlightTarget == target) messageJumpInFlightTarget = null
        }
        val loaded = _state.value.payload.hasLoadedJumpTarget(target)
        val superseded = !loaded && !staleToken.isCurrent(routeStaleToken)
        diagnosticsLogger?.invoke(
            "thread_outline_jump result=${if (loaded) "applied" else if (superseded) "superseded" else "failed"} target=${target.take(8)}"
        )
        if (!loaded && !superseded) {
            _jumpFailures.tryEmit(ThreadJumpFailure(messageId = target, switchToTab = switchToTab, unreadThreadPill = false))
        }
    }

    /**
     * Phase 2d: when jumping to a message outside the currently loaded window, adopt any stored
     * SQLite island containing [RaftThreadScreenPayload.focusedMessageId] immediately so online
     * jumps paint the island on Frame 1 before the context refresh lands and offline jumps succeed
     * instead of failing.
     */
    private suspend fun adoptDurableIslandForJumpIfAvailable(
        focusRoute: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        prewarmThreadChannelId: String? = null,
        unreadThreadPill: Boolean = false,
    ): Boolean {
        val context = dataSource.captureReplyCacheProducerContext() ?: return false
        val ownerScopeId = context.provenance.threadPayloadOwnerScopeId ?: return false
        if (visiblePayloadOwnerScopeId != null && visiblePayloadOwnerScopeId != ownerScopeId) return false
        val routeIdentity = focusRoute.resolveThreadRouteIdentity()
        val staleConversationCause =
            routeIdentity.timelineKey?.let { timelineKey ->
                dataSource.staleConversationCauseIfCurrent(timelineKey, context.provenance)
            }
        if (staleConversationCause != null) return false
        val islandResult =
            dataSource.durableLastKnownResultIfCurrent(
                routePayload = focusRoute,
                routeIdentity = routeIdentity,
                context = context,
                allowNewestFallbackForMissingAnchor = false,
            ) ?: return false
        val rawIsland = islandResult.payload
        if (rawIsland.lacksFocusedAnchor()) return false
        if (!staleTokenStillCurrent(staleToken, "thread_jump", "durable_island", focusRoute)) return false
        val targetId = focusRoute.focusedMessageId?.trim()?.takeIf { it.isNotEmpty() }
        val cleanPrewarmThreadId = prewarmThreadChannelId?.trim()?.takeIf { it.isNotEmpty() }
        val timelineChannelId = routeIdentity.timelineChannelId
        val knownUnreadThreadIdByParentId =
            buildMap<String, String> {
                if (timelineChannelId != null) {
                    _state.value.unreadThreadParents.forEach { (threadChannelId, parent) ->
                        if (
                            parent.parentChannelId == timelineChannelId &&
                            parent.parentMessageId.isNotBlank() &&
                            threadChannelId.isNotBlank()
                        ) {
                            put(parent.parentMessageId, threadChannelId)
                        }
                    }
                }
                if (targetId != null && cleanPrewarmThreadId != null) {
                    put(targetId, cleanPrewarmThreadId)
                }
            }
        val anchorSeq = targetId?.let { id -> rawIsland.messages.firstOrNull { it.id == id }?.seq }
        val anchorGapPlan =
            if (targetId != null && anchorSeq != null) {
                dataSource.planUnifiedScopeGapFetchIfCurrent(
                    routePayload = focusRoute,
                    routeIdentity = routeIdentity,
                    context = context,
                    request = ViewportGapRequest.Anchor(anchorMessageId = targetId, anchorSeq = anchorSeq),
                )
            } else {
                null
            }
        val coveredLocally = anchorGapPlan is ScopeGapFetchPlan.CoveredLocally
        val unifiedMessageStoreEnabled = dataSource.isUnifiedMessageStoreEnabledFor(context.provenance.serverId)
        val hydrated =
            localReplyPreviewHydrator.hydrateDurableSlice(
                routePayload = focusRoute,
                slice = rawIsland,
                context = context,
                includeRecentPageWindows = true,
                extraParentIds = setOfNotNull(targetId),
                knownThreadIdByParentId = knownUnreadThreadIdByParentId,
                unifiedMessageStoreEnabled = unifiedMessageStoreEnabled,
                isStillCurrent = {
                    staleTokenStillCurrent(staleToken, "thread_jump", "durable_island_replies", focusRoute)
                },
            ) ?: return false
        val withReplies = hydrated.payload
        val synthesizedFromLocalChildThreadIds = hydrated.synthesizedFromLocalChildThreadIds
        val authoritativeReplyParentIds = hydrated.authoritativeReplyParentIds
        dataSource.seedThreadAuthorProfiles(
            serverId = context.provenance.serverId,
            payload = withReplies,
            source = "durable_jump_island",
        )
        var applied = false
        var committedPayload: RaftThreadScreenPayload? = null
        val unreadJumpTargetId =
            targetId?.takeIf { cleanPrewarmThreadId != null || unreadThreadPill }
        val syncCoreDeclarativeRepliesActive =
            dataSource.hasThreadRepliesSyncStore &&
                dataSource.isThreadRepliesSyncCoreEnabledFor(context.provenance.serverId) &&
                RaftThreadSurfaceKind.allowsReplyInThread(focusRoute.surfaceKind, focusRoute.channelKind)
        val primedUnreadTarget =
            if (syncCoreDeclarativeRepliesActive && coveredLocally && unreadJumpTargetId != null) {
                declarativeReplyHydrator.primeUnreadJumpTarget(unreadJumpTargetId)
                unreadJumpTargetId
            } else {
                null
            }
        dataSource.withCurrentReplyCacheProvenanceForLocalSend(context.provenance) {
            if (
                !staleTokenStillCurrent(staleToken, "thread_jump", "durable_island_apply", focusRoute) ||
                !routeStillCurrent(focusRoute, "thread_jump", "durable_island_apply")
            ) {
                return@withCurrentReplyCacheProvenanceForLocalSend
            }
            if (visiblePayloadOwnerScopeId != null && visiblePayloadOwnerScopeId != ownerScopeId) {
                return@withCurrentReplyCacheProvenanceForLocalSend
            }
            val restoredIsland =
                dataSource.restorePendingLocalSends(
                    provenance = context.provenance,
                    route = routeIdentity,
                    canonicalPayload = withReplies,
                )
            val transition =
                reduceStateTransition { currentState ->
                    applied = false
                    val currentPayload = currentState.payload
                    if (
                        !staleTokenStillCurrent(staleToken, "thread_jump", "durable_island_apply", focusRoute, currentPayload) ||
                        !routeStillCurrent(focusRoute, "thread_jump", "durable_island_apply", currentPayload)
                    ) {
                        return@reduceStateTransition currentState
                    }
                    applied = true
                    val nextPayload =
                        currentPayload.withContentSliceFrom(restoredIsland).copy(
                            channelArchived = currentPayload.channelArchived,
                            channelCanUnarchive = currentPayload.channelCanUnarchive,
                            originMessage = restoredIsland.originMessage ?: currentPayload.originMessage,
                            originPreview = restoredIsland.originPreview ?: currentPayload.originPreview,
                            originParentMessageId = restoredIsland.originParentMessageId ?: currentPayload.originParentMessageId,
                            originStatus =
                                if (restoredIsland.originMessage != null) {
                                    restoredIsland.originStatus
                                } else {
                                    currentPayload.originStatus
                                },
                            originErrorCode =
                                if (restoredIsland.originMessage != null) {
                                    restoredIsland.originErrorCode
                                } else {
                                    currentPayload.originErrorCode
                                },
                            focusedMessageId = focusRoute.focusedMessageId,
                            focusedMessageRequestNonce = focusRoute.focusedMessageRequestNonce,
                            selectedTab = focusRoute.selectedTab,
                            durableLastKnown = if (coveredLocally) currentPayload.durableLastKnown else restoredIsland.durableLastKnown,
                            durableTailGapKnown = if (coveredLocally) currentPayload.durableTailGapKnown else restoredIsland.durableTailGapKnown,
                            durableStandInSource = if (coveredLocally) currentPayload.durableStandInSource else restoredIsland.durableStandInSource,
                            backgroundRefreshing = !coveredLocally,
                        ).withOriginReplyCountAtLeastLoadedReplies()
                    val withFreshReplyFacts =
                        focusRoute.cacheThreadId()?.let { cacheThreadId ->
                            dataSource.applyReplyCountFacts(
                                threadId = cacheThreadId,
                                expected = context.provenance,
                                payload = nextPayload,
                            )
                        } ?: nextPayload
                    currentState.copy(payload = withFreshReplyFacts)
                }
            if (applied) {
                committedPayload = transition.committed.payload
            }
        }
        if (!applied && primedUnreadTarget != null) {
            declarativeReplyHydrator.clearPrimedUnreadJumpTargetIfMatches(primedUnreadTarget)
        }
        if (applied) {
            if (coveredLocally && targetId != null && anchorSeq != null) {
                diagnosticsLogger?.invoke(
                    "unified_gap_covered_locally direction=anchor threadId=${routeIdentity.timelineChannelId.orEmpty()} " +
                        "anchor=${targetId.take(8)} seq=$anchorSeq"
                )
            }
            val finalCommitted = committedPayload
            if (
                !syncCoreDeclarativeRepliesActive &&
                coveredLocally &&
                finalCommitted != null &&
                !finalCommitted.mainLoadFailed &&
                finalCommitted.hasMissingOrBehindInlineReplies(
                    unreadJumpTargetMessageId = unreadJumpTargetId,
                    synthesizedFromLocalChildThreadIds = synthesizedFromLocalChildThreadIds,
                    authoritativeReplyParentIds = authoritativeReplyParentIds,
                ) &&
                staleToken.isCurrent(routeStaleToken) &&
                routeStillCurrent(focusRoute, "thread_jump", "durable_island_secondary", finalCommitted)
            ) {
                launchSecondaryTimelineRefresh(
                    routePayload = finalCommitted,
                    staleToken = staleToken,
                    fetchReason = InboxFetchReason.Manual,
                )
            }
            islandResult.scope?.let { readScope ->
                scope.launch { dataSource.touchDurableUserAccess(readScope) }
            }
        }
        return applied && coveredLocally
    }

    private fun applyChannelProfile(intent: SharedThreadIntent.ApplyChannelProfile) {
        val currentPayload = _state.value.payload
        val cleanChannelId = intent.channelId.trim().takeIf { it.isNotEmpty() }
        if (
            cleanChannelId != null &&
            currentPayload.surfaceKind == RaftThreadSurfaceKind.Channel &&
            currentPayload.canonicalChannelEntityIdOrNull() == cleanChannelId
        ) {
            val targetServerId = activeChannelEntityServerId()?.let(::ServerId)
            if (targetServerId != null) {
                channelEntityStore?.applyPatch(
                    serverId = targetServerId,
                    channelId = ChannelId(cleanChannelId),
                    patch =
                        ChannelEntityPatch(
                            name = intent.name,
                            description = intent.description,
                            updateDescription = true,
                        ),
                )
            }
        }
        channelProfileUpdater.applyChannelProfile(intent)
    }

    private suspend fun updateChannelProfile(intent: SharedThreadIntent.UpdateChannelProfile) =
        channelProfileUpdater.updateChannelProfile(intent)

    private fun clearChannelProfileUpdateStatus() = channelProfileUpdater.clearChannelProfileUpdateStatus()

    private data class StateReductionResult(
        val previous: SharedThreadState,
        val committed: SharedThreadState,
        val emitted: Boolean,
    )

    private fun reduceState(transform: (SharedThreadState) -> SharedThreadState): Boolean =
        reduceStateTransition(manageLoadingTimer = true, transform = transform).emitted

    private fun reduceStateTransition(
        manageLoadingTimer: Boolean = true,
        manageSyncCoreObserver: Boolean = manageLoadingTimer,
        transform: (SharedThreadState) -> SharedThreadState,
    ): StateReductionResult {
        while (true) {
            val previousState = _state.value
            val candidateState = transform(previousState)
            val projectedPayload =
                if (candidateState.payload === previousState.payload) {
                    candidateState.payload
                } else {
                    readStateProjection
                        .project(
                            payload = candidateState.payload,
                            ownerScopeId = visiblePayloadOwnerScopeId,
                            replyMetadataByParentId = previousState.replyMetadataByParentId,
                        )
                        .overlayCanonicalChannelEntityIfPresent()
                }
            val payloadUpdated =
                if (projectedPayload === candidateState.payload) {
                    candidateState
                } else {
                    candidateState.copy(payload = projectedPayload)
                }
            val awaitsLoadingIndicator = payloadUpdated.awaitsInitialLoadingIndicator()
            val desiredLoadingIndicatorRevealed =
                when {
                    !awaitsLoadingIndicator -> false
                    initialLoadingRevealDelayMillis <= 0L -> true
                    else -> payloadUpdated.loadingIndicatorRevealed || isLoadingRevealElapsedForCurrentGeneration()
                }
            val normalizedState =
                if (payloadUpdated.loadingIndicatorRevealed == desiredLoadingIndicatorRevealed) {
                    payloadUpdated
                } else {
                    payloadUpdated.copy(loadingIndicatorRevealed = desiredLoadingIndicatorRevealed)
                }
            val synchronizedState = normalizedState.synchronizeTimelineAndReplies()
            val emitted = synchronizedState != previousState
            if (!_state.compareAndSet(previousState, synchronizedState)) {
                continue
            }
            if (manageSyncCoreObserver) {
                ensureSyncCoreReplyProjectionsObserver(synchronizedState.payload)
                declarativeReplyHydrator.onStateChanged(synchronizedState.payload)
            }
            if (manageLoadingTimer) {
                if (!awaitsLoadingIndicator) {
                    cancelLoadingRevealTimer()
                } else if (!synchronizedState.loadingIndicatorRevealed) {
                    ensureLoadingRevealTimerArmed()
                }
            }
            if (
                emitted &&
                synchronizedState.accessResolution.refusesReferenceTarget() &&
                !previousState.accessResolution.refusesReferenceTarget()
            ) {
                // This page could not be read (refused, or gone): a reference resolved to it, locally
                // or by an earlier fetch, must ask the server again on its next tap.
                val forgotten = dataSource.forgetReferenceTargetsOf(synchronizedState.payload)
                if (forgotten > 0) {
                    diagnosticsLogger?.invoke(
                        "thread_markdown_ref_forget reason=${synchronizedState.accessResolution.name} count=$forgotten"
                    )
                }
            }
            return StateReductionResult(
                previous = previousState,
                committed = synchronizedState,
                emitted = emitted,
            )
        }
    }

    private suspend fun reducePayloadPatchAndCache(
        cachePayload: Boolean = false,
        patch: (RaftThreadScreenPayload) -> RaftThreadScreenPayload
    ): Boolean = reducePayloadPatch(cachePayload = cachePayload, patch = patch)

    private fun advanceRouteStaleToken(): MviStaleToken {
        routeStaleTokenValue += 1L
        routeStaleToken = MviStaleToken(routeStaleTokenValue)
        return routeStaleToken
    }

    private fun staleTokenStillCurrent(
        staleToken: MviStaleToken,
        source: String,
        stage: String,
        routePayload: RaftThreadScreenPayload,
        currentPayload: RaftThreadScreenPayload = _state.value.payload
    ): Boolean {
        if (staleToken.isCurrent(routeStaleToken)) {
            return true
        }
        diagnosticsLogger?.invoke(
            "${source}_stale_drop threadId=${routePayload.sourceThreadId.orEmpty()} " +
                "currentThreadId=${currentPayload.sourceThreadId.orEmpty()} stage=$stage " +
                "reason=stale_token token=${staleToken.value} currentToken=${routeStaleToken.value}"
        )
        return false
    }

    private fun routeStillCurrent(
        routePayload: RaftThreadScreenPayload,
        source: String,
        stage: String,
        currentPayload: RaftThreadScreenPayload = _state.value.payload
    ): Boolean {
        if (currentPayload.isUsableCachedPayloadForRoute(routePayload)) {
            return true
        }
        diagnosticsLogger?.invoke(
            "${source}_stale_drop threadId=${routePayload.sourceThreadId.orEmpty()} " +
                "currentThreadId=${currentPayload.sourceThreadId.orEmpty()} stage=$stage " +
                "routeSurface=${routePayload.surfaceKind} currentSurface=${currentPayload.surfaceKind} " +
                "routeParentMessageId=${routePayload.parentMessageId.orEmpty()} " +
                "currentParentMessageId=${currentPayload.parentMessageId.orEmpty()}"
        )
        return false
    }

    /**
     * A catch-up proved this account lost the open conversation (see [isConversationAccessLost]): the
     * page leaves ([SharedThreadState.conversationAccessLost]). The payload is not re-cached; the
     * caller evicts it.
     */
    private fun markConversationAccessLost(errorCode: String) {
        reduceState { current ->
            current.copy(
                payload = current.payload.copy(newerMessagesStatus = "error", errorCode = errorCode),
                conversationAccessLost = true,
                channelAccessDenied = true,
            )
        }
    }

    private fun RaftThreadScreenPayload.withoutInFlightPagingLoading(): RaftThreadScreenPayload =
        if (olderMessagesStatus == "loading" || newerMessagesStatus == "loading") {
            copy(
                olderMessagesStatus = if (olderMessagesStatus == "loading") "idle" else olderMessagesStatus,
                newerMessagesStatus = if (newerMessagesStatus == "loading") "idle" else newerMessagesStatus,
            )
        } else {
            this
        }

    private fun reducePayloadPatch(
        cachePayload: Boolean = false,
        patch: (RaftThreadScreenPayload) -> RaftThreadScreenPayload
    ): Boolean {
        val result =
            reduceStateTransition { current ->
                val nextPayload = patch(current.payload)
                if (nextPayload === current.payload) current else current.copy(payload = nextPayload)
            }
        if (result.emitted && cachePayload && !result.committed.payload.durableLastKnown) {
            dataSource.cachePayload(
                result.committed.payload,
                ownerScopeId = visiblePayloadOwnerScopeId.orEmpty()
            )
        }
        return result.emitted
    }
}

internal class SharedThreadViewModel(
    private val dataSource: SharedThreadDataSource,
    private val initialPayload: RaftThreadScreenPayload = RaftThreadScreenPayload(),
    private val diagnosticsLogger: ((String) -> Unit)? = null,
    // Tests inject a plain scope: the default viewModelScope needs the Kuikly pager id, which is
    // only assigned after ViewModelStore.get() returns (the #3081 crash) and never in JUnit.
    private val scopeOverride: CoroutineScope? = null,
    private val resolvedQuotesStore: build.raft.app.data.SharedResolvedQuotesStore? = null,
    private val localMessageWriteCoordinator: SyncCoreLocalMessageWriteCoordinator? = null,
    private val projectionDispatcher: CoroutineDispatcher? = null,
    private val channelEntityStore: SharedChannelEntityStore? = null,
) : ViewModel() {
    private val storeDelegate =
        lazy {
            SharedThreadStore(
                dataSource = dataSource,
                scope = scopeOverride ?: viewModelScope,
                diagnosticsLogger = diagnosticsLogger,
                initialPayload = initialPayload,
                resolvedQuotesStore = resolvedQuotesStore,
                localMessageWriteCoordinator = localMessageWriteCoordinator,
                projectionDispatcher = projectionDispatcher,
                channelEntityStore = channelEntityStore,
            )
        }
    private val store: SharedThreadStore by storeDelegate

    private var startDispatched = false

    // task #387: dispatch Start once, but never from init — viewModelScope reads the provider-
    // assigned pagerId, which is only set after the viewModel() provider returns, so touching it
    // during construction crashes cold entry. The page calls this from composition right after
    // viewModel() returns; viewModelScope's ComposeDispatcher is then immediate on the Kuikly
    // page thread, so the store's warm path (in-memory identity capture + payload cache hit)
    // still completes inline — the first frame renders the cached timeline instead of flashing
    // the loading shell for one turn. Any genuinely suspending step (durable read, network)
    // yields and the shell renders exactly as before. This is the only Start dispatch for a
    // fresh page; the page's LaunchedEffect only records markers and handles retained-route
    // intent updates.
    fun ensureStarted(
        initialParentDirectoryHint: SharedThreadIntent.ApplyParentDirectoryHint? = null,
        initialParentDirectoryHintServerId: String? = null,
        initialConversationAccessHint: InitialConversationAccessHint? = null,
    ) {
        if (startDispatched) return
        startDispatched = true
        dispatch(
            SharedThreadIntent.Start(
                payload = initialPayload,
                initialParentDirectoryHint = initialParentDirectoryHint,
                initialParentDirectoryHintServerId = initialParentDirectoryHintServerId,
                initialConversationAccessHint = initialConversationAccessHint,
            )
        )
    }

    val state: StateFlow<SharedThreadState>
        get() = store.state
    val currentPayload: RaftThreadScreenPayload
        get() = store.state.value.payload.withoutThreadTimelineContent()
    val currentTimelineSlice: ThreadTimelineSlice
        get() = store.state.value.timelineSlice
    val currentReplyMetadataByParentId: Map<String, ThreadReplyMetadata>
        get() = store.state.value.replyMetadataByParentId
    val currentHighlightedMentions: Set<String>
        get() = store.state.value.highlightedMentions
    val currentRenderSlice: SharedThreadRenderSlice
        get() = store.state.value.toRenderSlice()
    internal val initialProducerContext: ReplyCacheProducerContext?
        get() = store.currentInitialProducerContext()

    fun payloadFlow(): Flow<RaftThreadScreenPayload> = store.payloadFlow()

    fun renderSliceFlow(): Flow<SharedThreadRenderSlice> = store.renderSliceFlow()

    fun conversationAccessLostFlow(): Flow<Boolean> = store.conversationAccessLostFlow()

    /** Mark as Unread notices from the thread's menus (Nothing to mark), shown as a toast. */
    fun readToggleNoticesFlow(): Flow<RaftReadToggleNotice> = store.readToggleNotices

    fun timelineSliceFlow(): Flow<ThreadTimelineSlice> = store.timelineSliceFlow()

    fun replyMetadataFlow(): Flow<Map<String, ThreadReplyMetadata>> = store.replyMetadataFlow()

    fun highlightedMentionsFlow(): Flow<Set<String>> = store.highlightedMentionsFlow()

    fun unreadThreadParentsFlow(): Flow<Map<String, ThreadUnreadThreadParent>> = store.unreadThreadParentsFlow()

    fun unreadThreadJumpFocusNonceFlow(): Flow<Int> = store.unreadThreadJumpFocusNonceFlow()
    fun unreadThreadJumpLoadingFlow(): Flow<Boolean> = store.unreadThreadJumpLoadingFlow()
    fun entryUnreadLatchFlow(): Flow<ThreadEntryUnreadLatch?> = store.entryUnreadLatchFlow()

    fun dispatch(intent: SharedThreadIntent) {
        store.dispatch(intent)
    }

    /** [SharedThreadStore.applyReplyThreadReadNow]: the reply-open read, applied synchronously. */
    fun applyReplyThreadReadNow(parentMessageId: String, threadChannelId: String?) {
        store.applyReplyThreadReadNow(parentMessageId, threadChannelId)
    }

    /** True while a reconnect or foreground freshness catch-up is in flight (#proj-mobile:#653). */
    val freshnessCatchUpInFlightFlow: StateFlow<Boolean>
        get() = store.freshnessCatchUpInFlightFlow

    fun setFreshnessObserver(
        serverId: String?,
        active: Boolean,
        onTriggered: ((RaftFreshnessTrigger, String) -> Unit)? = null,
    ) {
        store.setFreshnessObserver(serverId = serverId, active = active, onTriggered = onTriggered)
    }

    fun clearFreshnessObserver() {
        if (storeDelegate.isInitialized()) {
            store.clearFreshnessObserver()
        }
    }

    fun setAppForeground(foreground: Boolean) {
        if (storeDelegate.isInitialized()) {
            store.setAppForeground(foreground)
        }
    }

    internal fun triggerPendingSendDrain(reason: String) {
        store.triggerPendingSendDrain(reason)
    }

    fun admitLocalSend(
        message: RaftThreadMessageItem,
        expectedProvenance: ReplyCacheProvenance,
        expectedRoute: ThreadRouteIdentity,
        composerSeed: ThreadLocalSendComposerSeed? = null
    ): Boolean =
        store.admitLocalSend(
            message = message,
            expectedProvenance = expectedProvenance,
            expectedRoute = expectedRoute,
            composerSeed = composerSeed
        )

    suspend fun accept(intent: SharedThreadIntent) {
        store.accept(intent)
    }

    suspend fun loadNewerPage(): ThreadNewerPageLoadOutcome = store.loadNewer()

    suspend fun jumpToLatest(): ThreadLatestJumpOutcome = store.jumpToLatest()

    fun jumpFailuresFlow(): Flow<ThreadJumpFailure> = store.jumpFailures

    fun setViewportFollowsLatest(followsLatest: Boolean) = store.setViewportFollowsLatest(followsLatest)

    override fun onCleared() {
        if (storeDelegate.isInitialized()) {
            store.clear()
        }
        super.onCleared()
    }
}

/**
 * #proj-mobile:#265 & Hands f8ac7fc2: overlay a durable last-known timeline (newest page or
 * anchored SQLite island) onto an owner-verified in-memory payload so header metadata
 * (title/subtitle/members/tasks/settingsActions), live channelArchived state, membership/send
 * capabilities, and ReplyThread originMessage are never wiped by a bare routePayload disk copy.
 *
 * Monotonic convergence invariant (Hands f8ac7fc2): when [durable] is a sparse, unproven loose
 * tail (`durableLastKnown && !durableReachedOldest && !durableHasOlderStored`, e.g., 1 loose
 * realtime row anchored from Activity) that is NOT strictly older than [this.messages], union
 * [this.messages] with [durable.messages] instead of collapsing a rendered 35-message timeline
 * down to 1 message (which caused a 35 -> 1 -> 30 layout bounce). Proven segments and strictly
 * older historical jumps still replace [this.messages] cleanly.
 */
internal fun RaftThreadScreenPayload.withDurableTimelineOverlay(
    durable: RaftThreadScreenPayload,
): RaftThreadScreenPayload {
    val existingMinSeq = messages.mapNotNull { it.seq }.minOrNull()
    val durableMinSeq = durable.messages.mapNotNull { it.seq }.minOrNull()
    val isSparseUnprovenDurableTail =
        durable.durableLastKnown &&
            !durable.durableReachedOldest &&
            !durable.durableHasOlderStored &&
            durable.messages.isNotEmpty() &&
            messages.size > durable.messages.size
    val sharesAnyMessageId =
        if (isSparseUnprovenDurableTail) {
            val existingIds = messages.mapTo(HashSet(messages.size)) { it.id }
            durable.messages.any { it.id in existingIds }
        } else {
            false
        }
    val durableIsNotStrictlyOlder =
        existingMinSeq != null && durableMinSeq != null && durableMinSeq >= existingMinSeq
    val mergeSparseTailWithExisting =
        isSparseUnprovenDurableTail && (sharesAnyMessageId || durableIsNotStrictlyOlder)
    val resolvedMessages =
        if (mergeSparseTailWithExisting) {
            mergeDurableOverlayMessages(existing = messages, incoming = durable.messages)
        } else {
            durable.messages
        }
    val retainedOlderThanDurable =
        mergeSparseTailWithExisting &&
            existingMinSeq != null &&
            (durableMinSeq == null || existingMinSeq < durableMinSeq)
    val resolvedCanLoadMoreBefore =
        if (retainedOlderThanDurable) {
            canLoadMoreBefore || durable.canLoadMoreBefore
        } else {
            durable.canLoadMoreBefore
        }
    val resolvedDurableReachedOldest =
        if (retainedOlderThanDurable) {
            durableReachedOldest
        } else {
            durable.durableReachedOldest
        }
    val resolvedDurableHasOlderStored =
        if (retainedOlderThanDurable) {
            false
        } else {
            durable.durableHasOlderStored
        }
    val (resolvedStandInSource, resolvedTailGapKnown) =
        if (
            mergeSparseTailWithExisting &&
            durable.durableStandInSource == ThreadDurableStandInSource.ActivitySeedOnly &&
            messages.any { !it.activityPreviewSeed }
        ) {
            val survivingPreviewIds =
                resolvedMessages.filter { it.activityPreviewSeed }.mapTo(HashSet()) { it.id }
            val canonicalIds =
                resolvedMessages.filterNot { it.activityPreviewSeed }.map { it.id }
            when {
                survivingPreviewIds.isEmpty() ->
                    ThreadDurableStandInSource.Durable to durable.durableTailGapKnown
                previewStubPastStoredTail(
                    mergedMessages = resolvedMessages,
                    previewSuppliedIds = survivingPreviewIds,
                    canonicalMessageIds = canonicalIds,
                ) ->
                    ThreadDurableStandInSource.DurableWithAppendedSeed to true
                else ->
                    ThreadDurableStandInSource.DurableWithAppendedSeed to durable.durableTailGapKnown
            }
        } else {
            durable.durableStandInSource to durable.durableTailGapKnown
        }
    return copy(
        status = durable.status,
        backgroundRefreshing = durable.backgroundRefreshing,
        durableLastKnown = durable.durableLastKnown,
        durableTailGapKnown = resolvedTailGapKnown,
        durableStandInSource = resolvedStandInSource,
        messages = resolvedMessages,
        canLoadMoreBefore = resolvedCanLoadMoreBefore,
        durableReachedOldest = resolvedDurableReachedOldest,
        durableHasOlderStored = resolvedDurableHasOlderStored,
        durableHasNewerStored = durable.durableHasNewerStored,
        canLoadMoreAfter = durable.canLoadMoreAfter,
        missedAfterSeq = null,
        olderMessagesStatus = durable.olderMessagesStatus,
        newerMessagesStatus = durable.newerMessagesStatus,
        replySummariesAuthority = durable.replySummariesAuthority,
        mainLoadFailed = false,
        errorCode = null,
        errorServerMessage = null,
        errorTraceId = null,
        originMessage = durable.originMessage ?: originMessage,
        originPreview = durable.originPreview ?: originPreview,
        originParentMessageId = durable.originParentMessageId ?: originParentMessageId,
        originStatus =
            if (durable.originMessage != null) {
                durable.originStatus
            } else {
                originStatus
            },
        originErrorCode =
            if (durable.originMessage != null) {
                durable.originErrorCode
            } else {
                originErrorCode
            },
        originNeedsSilentHydration =
            if (durable.originMessage != null) {
                durable.originNeedsSilentHydration
            } else {
                originNeedsSilentHydration
            },
        silentFirstFrameCalibration = durable.silentFirstFrameCalibration,
        unifiedMessageStoreEnabled = durable.unifiedMessageStoreEnabled || unifiedMessageStoreEnabled,
    ).withOriginReplyCountAtLeastLoadedReplies()
}

private fun mergeDurableOverlayMessages(
    existing: List<RaftThreadMessageItem>,
    incoming: List<RaftThreadMessageItem>,
): List<RaftThreadMessageItem> {
    val byId = LinkedHashMap<String, RaftThreadMessageItem>(existing.size + incoming.size)
    existing.forEach { byId[it.id] = it }
    incoming.forEach { candidate ->
        val current = byId[candidate.id]
        if (current == null) {
            byId[candidate.id] = candidate
            return@forEach
        }
        if (current.hasLocalSendState()) {
            return@forEach
        }
        val currentRev = current.bodyRevision
        val candidateRev = candidate.bodyRevision
        val adoptCandidate =
            when {
                current.activityPreviewSeed && !candidate.activityPreviewSeed -> true
                !current.activityPreviewSeed && candidate.activityPreviewSeed ->
                    candidateRev != null && currentRev != null && candidateRev > currentRev
                candidateRev != null && currentRev != null -> candidateRev >= currentRev
                else -> true
            }
        if (adoptCandidate) {
            byId[candidate.id] =
                candidate.copy(
                    authorName = candidate.authorName.takeIf { it.isNotBlank() } ?: current.authorName,
                    authorHandle = candidate.authorHandle.takeIf { it.isNotBlank() } ?: current.authorHandle,
                    avatarWireValue = candidate.avatarWireValue?.takeIf { it.isNotBlank() } ?: current.avatarWireValue,
                    replyCount = maxOf(current.replyCount, candidate.replyCount),
                    unreadReplyCount = maxOf(current.unreadReplyCount, candidate.unreadReplyCount),
                    firstUnreadReplyMessageId = candidate.firstUnreadReplyMessageId ?: current.firstUnreadReplyMessageId,
                    isThreadFollowed = current.isThreadFollowed || candidate.isThreadFollowed,
                    inlineReplies = candidate.inlineReplies ?: current.inlineReplies,
                    threadChannelId = candidate.threadChannelId ?: current.threadChannelId,
                    isSaved = current.isSaved || candidate.isSaved,
                )
        }
    }
    return byId.values.toList().sortedByThreadTimeline()
}

/**
 * #wg-mobile-feedback:#379: the local row of [localMessageId] as delivered (the server accepted the
 * send) when the sent message cannot be shown in this timeline: no "sending" spinner, no failed
 * retry, no pending-send context the drainer could resend.
 */
internal fun RaftThreadScreenPayload.withLocalSendMarkedDelivered(localMessageId: String): RaftThreadScreenPayload {
    if (messages.none { it.id == localMessageId }) return this
    return copy(
        messages =
            messages.map { message ->
                if (message.id == localMessageId) {
                    message.copy(deliveryState = ThreadMessageDeliverySent, pendingSendContext = null)
                } else {
                    message
                }
            }
    )
}
