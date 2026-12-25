@file:OptIn(build.raft.app.RaftCoreInternalApi::class)

package build.raft.app.thread

import build.raft.app.RaftTaskConversationChannelKind
import build.raft.app.RaftThreadSurfaceKind
import build.raft.app.ReplyCacheProducerContext
import build.raft.app.ReplyCacheProvenance
import build.raft.app.normalizedThreadChannelKind
import build.raft.app.data.DataResult
import build.raft.app.data.InboxFetchReason
import build.raft.app.data.MviStaleToken
import build.raft.app.data.SharedForegroundLoadGate
import build.raft.app.data.ThreadReplySummariesSnapshot
import build.raft.app.data.withInboxFetchReason
import build.raft.app.get
import build.raft.app.messages
import build.raft.app.network.sync.ThreadRepliesAcceptedProjection
import build.raft.app.network.sync.ThreadRepliesPageIdentity
import build.raft.app.network.sync.ThreadRepliesSyncHost
import build.raft.app.resolveThreadRouteIdentity
import build.raft.app.thread.resolveThreadRouteIdentity
import build.raft.app.threadPayloadOwnerScopeId
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What [SharedThreadStore] loads after the main content: the secondary timeline (reply summaries and
 * saved status), members, the home conversation context and a reply thread's origin message, plus the
 * first-content gate that background member hydration waits for.
 *
 * It owns [firstContentReadyRouteKey] and [pendingAuxiliaryHydration]; the store resets them through
 * accessors, at the same points as before.
 *
 * Its jobs launch on the store's scope, as before, and the store keeps their fields (it cancels them);
 * this class reads and writes them through accessors. [storeState] is the store's own flow: the members
 * status and the origin commit still write it directly, exactly where the store did; other writes go
 * through the store's `reducePayloadPatch`. Other store fields are read through getters, at each use.
 */
internal class ThreadSecondaryHydration(
    private val dataSource: SharedThreadDataSource,
    private val scope: CoroutineScope,
    private val diagnosticsLogger: ((String) -> Unit)?,
    private val beforeFocusedOriginCommit: (suspend (RaftThreadScreenPayload) -> Unit)?,
    private val threadRepliesSyncHost: ThreadRepliesSyncHost,
    private val storeState: MutableStateFlow<SharedThreadState>,
    private val currentRouteStaleToken: () -> MviStaleToken,
    private val getSecondaryTimelineRefreshJob: () -> Job?,
    private val setSecondaryTimelineRefreshJob: (Job?) -> Unit,
    private val getFocusedOriginHydrationJob: () -> Job?,
    private val setFocusedOriginHydrationJob: (Job?) -> Unit,
    private val getHomeContextHydrationJob: () -> Job?,
    private val setHomeContextHydrationJob: (Job?) -> Unit,
    private val getBackgroundMembersHydrationJob: () -> Job?,
    private val setBackgroundMembersHydrationJob: (Job?) -> Unit,
    private val getNextThreadRepliesRebaselineGeneration: () -> Long,
    private val setNextThreadRepliesRebaselineGeneration: (Long) -> Unit,
    reducePayloadPatch: (
        cachePayload: Boolean,
        patch: (RaftThreadScreenPayload) -> RaftThreadScreenPayload
    ) -> Boolean,
    staleTokenStillCurrent: (
        staleToken: MviStaleToken,
        source: String,
        stage: String,
        routePayload: RaftThreadScreenPayload,
        currentPayload: RaftThreadScreenPayload
    ) -> Boolean,
    routeStillCurrent: (
        routePayload: RaftThreadScreenPayload,
        source: String,
        stage: String,
        currentPayload: RaftThreadScreenPayload
    ) -> Boolean,
    releaseForegroundLoadLease: (expected: SharedForegroundLoadGate.Lease?, reason: String) -> Unit,
    captureThreadRepliesPageIdentity: (
        payload: RaftThreadScreenPayload,
        context: ReplyCacheProducerContext
    ) -> ThreadRepliesPageIdentity?,
    withAcceptedThreadRepliesRebaseline: (
        payload: RaftThreadScreenPayload,
        previous: RaftThreadScreenPayload,
        page: ThreadRepliesPageIdentity?,
        generation: Long?,
        expectedProvenance: ReplyCacheProvenance?,
        syncCoreGeneration: Long?,
        rawAuthoritativeSummaries: ThreadReplySummariesSnapshot?,
    ) -> RaftThreadScreenPayload,
) {
    private val storeReducePayloadPatch = reducePayloadPatch
    private val storeStaleTokenStillCurrent = staleTokenStillCurrent
    private val storeRouteStillCurrent = routeStillCurrent
    private val storeReleaseForegroundLoadLease = releaseForegroundLoadLease
    private val storeCaptureThreadRepliesPageIdentity = captureThreadRepliesPageIdentity
    private val storeWithAcceptedThreadRepliesRebaseline = withAcceptedThreadRepliesRebaseline

    var firstContentReadyRouteKey: String? = null
    var pendingAuxiliaryHydration: PendingAuxiliaryHydration? = null

    data class PendingAuxiliaryHydration(
        val routePayload: RaftThreadScreenPayload,
        val staleToken: MviStaleToken,
    )

    /** The store's route stale token, read at each use. */
    private val routeStaleToken: MviStaleToken
        get() = currentRouteStaleToken()

    /** The store's field, read and written at each use. */
    private var secondaryTimelineRefreshJob: Job?
        get() = getSecondaryTimelineRefreshJob()
        set(value) {
            setSecondaryTimelineRefreshJob(value)
        }

    /** The store's field, read and written at each use. */
    private var focusedOriginHydrationJob: Job?
        get() = getFocusedOriginHydrationJob()
        set(value) {
            setFocusedOriginHydrationJob(value)
        }

    /** The store's field, read and written at each use. */
    private var homeContextHydrationJob: Job?
        get() = getHomeContextHydrationJob()
        set(value) {
            setHomeContextHydrationJob(value)
        }

    /** The store's field, read and written at each use. */
    private var backgroundMembersHydrationJob: Job?
        get() = getBackgroundMembersHydrationJob()
        set(value) {
            setBackgroundMembersHydrationJob(value)
        }

    /** The store's counter (refresh uses it too), read and written at each use. */
    private var nextThreadRepliesRebaselineGeneration: Long
        get() = getNextThreadRepliesRebaselineGeneration()
        set(value) {
            setNextThreadRepliesRebaselineGeneration(value)
        }

    private fun reducePayloadPatch(
        cachePayload: Boolean = false,
        patch: (RaftThreadScreenPayload) -> RaftThreadScreenPayload
    ): Boolean = storeReducePayloadPatch(cachePayload, patch)

    private fun staleTokenStillCurrent(
        staleToken: MviStaleToken,
        source: String,
        stage: String,
        routePayload: RaftThreadScreenPayload,
        currentPayload: RaftThreadScreenPayload = storeState.value.payload
    ): Boolean = storeStaleTokenStillCurrent(staleToken, source, stage, routePayload, currentPayload)

    private fun routeStillCurrent(
        routePayload: RaftThreadScreenPayload,
        source: String,
        stage: String,
        currentPayload: RaftThreadScreenPayload = storeState.value.payload
    ): Boolean = storeRouteStillCurrent(routePayload, source, stage, currentPayload)

    private fun releaseForegroundLoadLease(expected: SharedForegroundLoadGate.Lease?, reason: String) =
        storeReleaseForegroundLoadLease(expected, reason)

    private fun captureThreadRepliesPageIdentity(
        payload: RaftThreadScreenPayload,
        context: ReplyCacheProducerContext,
    ): ThreadRepliesPageIdentity? = storeCaptureThreadRepliesPageIdentity(payload, context)

    private fun RaftThreadScreenPayload.withAcceptedThreadRepliesRebaseline(
        previous: RaftThreadScreenPayload,
        page: ThreadRepliesPageIdentity?,
        generation: Long?,
        expectedProvenance: ReplyCacheProvenance? = null,
        syncCoreGeneration: Long? = null,
        rawAuthoritativeSummaries: ThreadReplySummariesSnapshot? = null,
    ): RaftThreadScreenPayload =
        storeWithAcceptedThreadRepliesRebaseline(
            this,
            previous,
            page,
            generation,
            expectedProvenance,
            syncCoreGeneration,
            rawAuthoritativeSummaries,
        )

    fun queueAuxiliaryHydration(
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        launchSecondaryTimelineRefresh: Boolean,
        launchMembersHydration: Boolean
    ) {
        if (!launchSecondaryTimelineRefresh && !launchMembersHydration) {
            pendingAuxiliaryHydration = null
            return
        }
        if (launchSecondaryTimelineRefresh) {
            // The caller only sets this flag once the visible payload already has
            // renderable thread content, so the reply-summaries fetch does not
            // depend on FirstContentReady. Launch it immediately instead of
            // parking it behind the UI signal (~400ms) and let it race ahead of
            // the first frame.
            diagnosticsLogger?.invoke(
                "thread_auxiliary_hydration result=launched_immediate " +
                    "threadId=${routePayload.sourceThreadId.orEmpty()} " +
                    "secondary=true members=$launchMembersHydration"
            )
            launchSecondaryTimelineRefresh(routePayload, staleToken)
        }
        if (!launchMembersHydration) {
            pendingAuxiliaryHydration = null
            return
        }
        pendingAuxiliaryHydration =
            PendingAuxiliaryHydration(
                routePayload = routePayload,
                staleToken = staleToken,
            )
        diagnosticsLogger?.invoke(
            "thread_auxiliary_hydration result=queued " +
                "threadId=${routePayload.sourceThreadId.orEmpty()} " +
                "secondary=false members=true"
        )
        launchPendingAuxiliaryHydrationIfReady()
    }

    fun markFirstContentReady() {
        releaseForegroundLoadLease(expected = null, reason = "first_content_ready")
        val currentPayload = storeState.value.payload
        val routeKey = currentPayload.resolveThreadRouteIdentity().instanceKey
        firstContentReadyRouteKey = routeKey
        diagnosticsLogger?.invoke(
            "thread_first_content_ready threadId=${currentPayload.sourceThreadId.orEmpty()} routeKey=$routeKey"
        )
        launchPendingAuxiliaryHydrationIfReady()
    }

    private fun launchPendingAuxiliaryHydrationIfReady() {
        val pending = pendingAuxiliaryHydration ?: return
        val pendingRouteKey = pending.routePayload.resolveThreadRouteIdentity().instanceKey
        if (firstContentReadyRouteKey != pendingRouteKey) return
        val currentPayload = storeState.value.payload
        if (
            !pending.staleToken.isCurrent(routeStaleToken) ||
            !routeStillCurrent(
                pending.routePayload,
                "thread_auxiliary_hydration",
                "launch",
                currentPayload
            )
        ) {
            pendingAuxiliaryHydration = null
            return
        }
        pendingAuxiliaryHydration = null
        diagnosticsLogger?.invoke(
            "thread_auxiliary_hydration result=launched " +
                "threadId=${pending.routePayload.sourceThreadId.orEmpty()} " +
                "secondary=false members=true"
        )
        launchBackgroundMembersHydration(pending.routePayload)
    }

    fun launchReplyOriginHydrationIfNeeded(
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken
    ) {
        val currentPayload = storeState.value.payload
        val needsOriginHydration =
            currentPayload.originStatus == "loading" || currentPayload.originNeedsSilentHydration
        if (
            currentPayload.surfaceKind != RaftThreadSurfaceKind.ReplyThread ||
            !needsOriginHydration ||
            currentPayload.parentChannelId.isNullOrBlank() ||
            (currentPayload.parentMessageId.isNullOrBlank() && currentPayload.originParentMessageId.isNullOrBlank())
        ) {
            return
        }
        val parentChannelId = currentPayload.parentChannelId.orEmpty()
        val parentMessageId =
            currentPayload.parentMessageId?.takeIf { it.isNotBlank() }
                ?: currentPayload.originParentMessageId.orEmpty()
        val originStatusAtStart = currentPayload.originStatus
        val originMessageAtStart = currentPayload.originMessage
        focusedOriginHydrationJob?.cancel()
        focusedOriginHydrationJob =
            scope.launch {
                val originContext = dataSource.captureReplyCacheProducerContext() ?: return@launch
                val resolution =
                    dataSource.resolveReplyOrigin(
                        currentPayload,
                        expectedProvenance = originContext.provenance
                    )
                if (
                    resolution is SharedThreadOriginResolution.Error &&
                    resolution.code == "thread_reply_cache_provenance_stale"
                ) {
                    return@launch
                }
                val latest = storeState.value.payload
                if (
                    !staleTokenStillCurrent(
                        staleToken,
                        "thread_focused_origin",
                        "after_fetch",
                        routePayload,
                        latest
                    ) ||
                    !routeStillCurrent(routePayload, "thread_focused_origin", "after_fetch", latest) ||
                    !latest.acceptsFocusedOriginHydrationCompletion(
                        parentChannelId = parentChannelId,
                        parentMessageId = parentMessageId,
                        originStatusAtStart = originStatusAtStart,
                        originMessageAtStart = originMessageAtStart
                    )
                ) {
                    return@launch
                }
                val payloadBeforeCommit = storeState.value.payload
                beforeFocusedOriginCommit?.invoke(payloadBeforeCommit)
                var committedPayload: RaftThreadScreenPayload? = null
                var emitted = false
                dataSource.withCurrentReplyCacheProvenanceForLocalSend(originContext.provenance) {
                    storeState.update { currentState ->
                        emitted = false
                        committedPayload = null
                        val payload = currentState.payload
                        val nextPayload =
                            if (
                                !staleTokenStillCurrent(
                                    staleToken,
                                    "thread_focused_origin",
                                    "apply",
                                    routePayload,
                                    payload
                                ) ||
                                !routeStillCurrent(routePayload, "thread_focused_origin", "apply", payload) ||
                                !payload.acceptsFocusedOriginHydrationCompletion(
                                    parentChannelId = parentChannelId,
                                    parentMessageId = parentMessageId,
                                    originStatusAtStart = originStatusAtStart,
                                    originMessageAtStart = originMessageAtStart
                                )
                            ) {
                                payload
                            } else {
                                when (resolution) {
                                    is SharedThreadOriginResolution.Loaded -> {
                                        if (originMessageAtStart != null && originMessageAtStart.activityPreviewSeed) {
                                            build.raft.app.network.sync.MessageSyncEngineMetrics.recordPreviewRefetchResult(
                                                previousCanonicalBody = originMessageAtStart.body,
                                                refetchedCanonicalBody = resolution.message.body,
                                                scopeKind = "channel",
                                                scopeId = parentChannelId,
                                                messageId = parentMessageId,
                                            )
                                        }
                                        payload.copy(
                                            originMessage = resolution.message,
                                            originParentMessageId = parentMessageId,
                                            originStatus = "loaded",
                                            originErrorCode = null,
                                            originNeedsSilentHydration = false,
                                        )
                                    }
                                    SharedThreadOriginResolution.Missing ->
                                        if (originMessageAtStart != null) {
                                            payload.copy(originNeedsSilentHydration = false)
                                        } else {
                                            payload.copy(
                                                originMessage = null,
                                                originParentMessageId = parentMessageId,
                                                originStatus = "missing",
                                                originErrorCode = null,
                                                originNeedsSilentHydration = false,
                                            )
                                        }
                                    is SharedThreadOriginResolution.Error ->
                                        if (originMessageAtStart != null) {
                                            payload.copy(originNeedsSilentHydration = false)
                                        } else {
                                            payload.copy(
                                                originMessage = null,
                                                originParentMessageId = parentMessageId,
                                                originStatus = "error",
                                                originErrorCode = resolution.code,
                                                originHiddenTarget = resolution.hiddenTarget,
                                                originNeedsSilentHydration = false,
                                            )
                                        }
                                }
                            }
                        val nextState = currentState.copy(payload = nextPayload).withSynchronizedTimelineSlice()
                        emitted = nextState != currentState
                        if (emitted) committedPayload = nextPayload
                        nextState
                    }
                }
                if (emitted) {
                    committedPayload?.let { payload ->
                        dataSource.cachePayload(
                            payload = payload,
                            serverId = originContext.provenance.serverId,
                            ownerScopeId = originContext.provenance.threadPayloadOwnerScopeId.orEmpty(),
                            expectedProvenance = originContext.provenance
                        )
                    }
                }
                diagnosticsLogger?.invoke(
                    "thread_focused_origin_result parentChannelId=$parentChannelId " +
                        "parentMessageId=$parentMessageId result=${resolution.focusedOriginDiagnosticsResult()} " +
                        "emitted=$emitted timelineMutation=false"
                )
            }
    }

    fun launchBackgroundHomeContextHydration(routePayload: RaftThreadScreenPayload) {
        val staleToken = routeStaleToken
        homeContextHydrationJob?.cancel()
        homeContextHydrationJob =
            scope.launch {
                val hydratedPayload =
                    try {
                        dataSource.withHomeConversationContext(routePayload)
                            .withoutTransientLocalSendingMessages()
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Throwable) {
                        return@launch
                    }
                if (hydratedPayload == routePayload) {
                    return@launch
                }
                if (!staleTokenStillCurrent(staleToken, "thread_home_context", "after_fetch", routePayload)) {
                    return@launch
                }
                val emitted =
                    reducePayloadPatch { currentPayload ->
                        if (
                            !staleTokenStillCurrent(
                                staleToken,
                                "thread_home_context",
                                "apply",
                                routePayload,
                                currentPayload
                            ) ||
                            !routeStillCurrent(routePayload, "thread_home_context", "apply", currentPayload)
                        ) {
                            return@reducePayloadPatch currentPayload
                        }
                        currentPayload.withHomeContextProjectionFrom(hydratedPayload)
                    }
                if (emitted) {
                    diagnosticsLogger?.invoke(
                        "thread_home_context_applied threadId=${routePayload.sourceThreadId.orEmpty()} " +
                            "knownMarkdownChannels=${hydratedPayload.knownMarkdownChannelNames.size} " +
                            "accessMutation=false"
                    )
                }
            }
    }

    fun launchSecondaryTimelineRefresh(
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        fetchReason: InboxFetchReason = InboxFetchReason.Initial,
    ) {
        secondaryTimelineRefreshJob?.cancel()
        secondaryTimelineRefreshJob =
            scope.launch {
                refreshSecondaryTimelineData(routePayload, staleToken, fetchReason)
            }
    }

    private fun launchBackgroundMembersHydration(routePayload: RaftThreadScreenPayload) {
        backgroundMembersHydrationJob?.cancel()
        backgroundMembersHydrationJob =
            scope.launch {
                val latest = storeState.value.payload
                if (!routeStillCurrent(routePayload, "thread_members_background_load", "start", latest)) {
                    return@launch
                }
                if (!latest.hasRenderableThreadContent()) {
                    return@launch
                }
                loadMembers(force = true)
            }
    }

    private suspend fun refreshSecondaryTimelineData(
        routePayload: RaftThreadScreenPayload,
        staleToken: MviStaleToken,
        fetchReason: InboxFetchReason = InboxFetchReason.Initial,
    ) {
        val startedAt = TimeSource.Monotonic.markNow()
        val beforeFetch = storeState.value.payload
        if (!routeStillCurrent(routePayload, "thread_secondary_refresh", "start", beforeFetch)) {
            return
        }
        if (!beforeFetch.hasRenderableThreadContent()) {
            return
        }
        val producerContext = dataSource.captureReplyCacheProducerContext() ?: return
        val expectedProvenance = producerContext.provenance
        val skipWholeScreenReplySummariesForSyncCore =
            beforeFetch.surfaceKind != RaftThreadSurfaceKind.ReplyThread &&
                dataSource.hasThreadRepliesSyncStore &&
                dataSource.isThreadRepliesSyncCoreEnabledFor(expectedProvenance.serverId) &&
                (
                    !RaftThreadSurfaceKind.allowsReplyInThread(beforeFetch.surfaceKind, beforeFetch.channelKind) ||
                        (
                            fetchReason != InboxFetchReason.Visibility &&
                                beforeFetch.replySummariesAuthority !=
                                    build.raft.app.data.ThreadReplySummariesAuthority.EmbeddedInvalid
                        )
                )
        val repliesPageIdentity =
            if (beforeFetch.surfaceKind == RaftThreadSurfaceKind.ReplyThread || skipWholeScreenReplySummariesForSyncCore) {
                null
            } else {
                captureThreadRepliesPageIdentity(routePayload, producerContext)
            }
        val repliesRebaselineGeneration =
            repliesPageIdentity?.let { page ->
                val generation = ++nextThreadRepliesRebaselineGeneration
                generation.takeIf { threadRepliesSyncHost.beginAuthoritativeRebaseline(page, generation) }
            }
        // #proj-mobile:#269: the SyncCore reply store only feeds readers gated by
        // mobile_thread_replies_sync_core_v0; with the flag off neither the rebaseline nor the direct
        // ingest runs.
        val syncCoreRepliesEnabled = dataSource.isThreadRepliesSyncCoreEnabledFor(expectedProvenance.serverId)
        val syncCoreRepliesRebaselineGeneration =
            if (
                skipWholeScreenReplySummariesForSyncCore ||
                beforeFetch.surfaceKind == RaftThreadSurfaceKind.ReplyThread ||
                beforeFetch.channelKind.normalizedThreadChannelKind() == RaftTaskConversationChannelKind ||
                !syncCoreRepliesEnabled
            ) {
                null
            } else {
                repliesPageIdentity?.let { page ->
                    dataSource.beginSyncCoreReplyRebaseline(page, expectedProvenance)
                }
            }
        var rebaselineFinalized = false
        fun abortRebaseline() {
            if (rebaselineFinalized) return
            rebaselineFinalized = true
            if (repliesPageIdentity != null && repliesRebaselineGeneration != null) {
                threadRepliesSyncHost.abortAuthoritativeRebaseline(
                    repliesPageIdentity,
                    repliesRebaselineGeneration,
                )
            }
            if (repliesPageIdentity != null && syncCoreRepliesRebaselineGeneration != null) {
                dataSource.abortSyncCoreReplyRebaseline(
                    repliesPageIdentity,
                    expectedProvenance,
                    syncCoreRepliesRebaselineGeneration,
                )
            }
        }
        fun dropForOwnerChange(stage: String) {
            abortRebaseline()
            diagnosticsLogger?.invoke(
                "thread_secondary_refresh_result threadId=${routePayload.sourceThreadId.orEmpty()} " +
                    "ignored=true reason=owner_changed stage=$stage " +
                    "durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
        }
        var replySummaries: ThreadReplySummariesSnapshot? = null
        var replySummariesObservedAt: TimeSource.Monotonic.ValueTimeMark? = null
        val latest: RaftThreadScreenPayload
        val enriched: RaftThreadScreenPayload
        val replyProjectedEnriched: RaftThreadScreenPayload
        try {
            if (!dataSource.isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) {
                dropForOwnerChange("before_summary")
                return
            }
            val followedPayload =
                if (beforeFetch.surfaceKind == RaftThreadSurfaceKind.ReplyThread) {
                    // ReplyThread loads are already scoped to a single canonical stream,
                    // and RealConversationRepository.getReplyThread does not attach
                    // followed-channel summaries. Re-running it here only duplicates the
                    // complete messages/context request after the first result is visible.
                    diagnosticsLogger?.invoke(
                        "thread_secondary_followed_result threadId=${routePayload.sourceThreadId.orEmpty()} " +
                            "result=skipped:reply_thread durationMs=0"
                    )
                    beforeFetch
                } else if (skipWholeScreenReplySummariesForSyncCore) {
                    // #raft-architecture:#87 Step 3: under mobile_thread_replies_sync_core_v0,
                    // initial & paged reply summaries come from embedded responses plus
                    // ThreadDeclarativeReplyHydrator's targeted missing-only batches, completely
                    // decoupled from enrichSavedStatus below. Visibility resume backfill keeps
                    // whole-screen revalidation so 0 -> 1 reply transitions during downtime still land.
                    diagnosticsLogger?.invoke(
                        "thread_secondary_followed_result threadId=${routePayload.sourceThreadId.orEmpty()} " +
                            "result=skipped:sync_core_declarative durationMs=0"
                    )
                    beforeFetch
                } else {
                    val followedStartedAt = TimeSource.Monotonic.markNow()
                    val followedResult =
                        withInboxFetchReason(fetchReason) {
                            dataSource.fetchFollowedThreadPayloadForContext(
                                basePayload = beforeFetch,
                                expectedContext = producerContext,
                                ingestSyncCoreDirectly = syncCoreRepliesEnabled && syncCoreRepliesRebaselineGeneration == null,
                            ) { snapshot, observedAt ->
                                replySummaries = snapshot
                                replySummariesObservedAt = observedAt
                            }
                        }
                    diagnosticsLogger?.invoke(
                        "thread_secondary_followed_result threadId=${routePayload.sourceThreadId.orEmpty()} " +
                            "result=${followedResult.threadDiagnosticsResult()} " +
                            "durationMs=${followedStartedAt.elapsedNow().inWholeMilliseconds}"
                    )
                    when (followedResult) {
                        is DataResult.Content -> followedResult.data
                        is DataResult.Empty,
                        is DataResult.Error,
                        is DataResult.NoPermission -> beforeFetch
                    }
                }
            if (!dataSource.isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) {
                dropForOwnerChange("after_summary")
                return
            }
            val enrichedResult = dataSource.enrichSavedStatus(followedPayload, producerContext)
            if (!dataSource.isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) {
                dropForOwnerChange("after_saved_status")
                return
            }
            enriched =
                when (enrichedResult) {
                    is DataResult.Content -> enrichedResult.data
                    is DataResult.Empty,
                    is DataResult.Error,
                    is DataResult.NoPermission -> {
                        dropForOwnerChange("saved_status_rejected")
                        return
                    }
                }
            latest = storeState.value.payload
            if (
                !staleTokenStillCurrent(staleToken, "thread_secondary_refresh", "after_fetch", routePayload, latest) ||
                !routeStillCurrent(routePayload, "thread_secondary_refresh", "after_fetch", latest)
            ) {
                abortRebaseline()
                diagnosticsLogger?.invoke(
                    "thread_secondary_refresh_result threadId=${routePayload.sourceThreadId.orEmpty()} " +
                        "ignored=true reason=stale_route durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
                )
                return
            }
            replyProjectedEnriched =
                if (replySummaries != null) {
                    rebaselineFinalized = true
                    enriched
                        .withRouteContext(routePayload)
                        .withAcceptedThreadRepliesRebaseline(
                            previous = latest,
                            page = repliesPageIdentity,
                            generation = repliesRebaselineGeneration,
                            expectedProvenance = expectedProvenance,
                            syncCoreGeneration = syncCoreRepliesRebaselineGeneration,
                            rawAuthoritativeSummaries = replySummaries,
                        )
                } else {
                    abortRebaseline()
                    enriched
                        .withRouteContext(routePayload)
                        .withAcceptedThreadRepliesProjection(emptyMap(), latest)
                }
        } finally {
            if (!rebaselineFinalized) {
                abortRebaseline()
            }
        }
        if (!dataSource.isCurrentReplyCacheProvenanceForLocalSend(expectedProvenance)) {
            dropForOwnerChange("after_rebaseline")
            return
        }
        val heldFacts = dataSource.refreshHeldFactsMergeFor(expectedProvenance.serverId)
        val patch =
            replyProjectedEnriched.preserveStableTimelineFrom(
                previous = latest,
                heldFacts = heldFacts,
            )
        var emitted = false
        var committedPayload: RaftThreadScreenPayload? = null
        fun commitState(accepted: Map<String, ThreadRepliesAcceptedProjection>): Boolean {
            val currentPayload = storeState.value.payload
            if (
                !staleTokenStillCurrent(
                    staleToken,
                    "thread_secondary_refresh",
                    "apply",
                    routePayload,
                    currentPayload,
                ) ||
                !routeStillCurrent(routePayload, "thread_secondary_refresh", "apply", currentPayload)
            ) {
                return false
            }
            val commitPatch =
                if (skipWholeScreenReplySummariesForSyncCore) {
                    null
                } else {
                    patch.withAcceptedThreadRepliesProjection(accepted, currentPayload)
                }
            emitted = reducePayloadPatch(cachePayload = false) { applyingPayload ->
                if (
                    !staleTokenStillCurrent(
                        staleToken,
                        "thread_secondary_refresh",
                        "apply",
                        routePayload,
                        applyingPayload
                    ) ||
                    !routeStillCurrent(routePayload, "thread_secondary_refresh", "apply", applyingPayload)
                ) {
                    return@reducePayloadPatch applyingPayload
                }
                if (commitPatch == null) {
                    // Only enrichSavedStatus ran: merge ONLY `isSaved` (preserving concurrent save
                    // toggles) so we never clobber viewer reply metadata committed concurrently by
                    // ThreadDeclarativeReplyHydrator (threadChannelId, unreadReplyCount,
                    // firstUnreadReplyMessageId, isThreadFollowed, or reconciled replyCount).
                    applyingPayload.withSavedStatusProjectionOnlyFrom(
                        enriched = enriched,
                        baseline = beforeFetch,
                    )
                } else {
                    applyingPayload.withSecondaryTimelineProjectionFrom(
                        patch = commitPatch,
                        previous = latest,
                    ).let { projected ->
                        // The secondary projection merges live/baseline/patch and
                        // can overwrite a newer realtime reply-count fact with the
                        // summary snapshot's stale value. Re-apply the fact ledger
                        // (same pass as the fetch path at :3587) before committing;
                        // a null result means the provenance rotated, so the caller
                        // keeps the unprojected payload and the commit drops stale.
                        routePayload.cacheThreadId()?.let { threadId ->
                            dataSource.applyReplyCountFacts(
                                threadId = threadId,
                                expected = expectedProvenance,
                                payload = projected,
                            )
                        } ?: projected
                    }
                }
            }
            if (emitted) committedPayload = storeState.value.payload
            return true
        }
        fun commitSecondary(accepted: Map<String, ThreadRepliesAcceptedProjection>): Boolean? {
            val snapshot = replySummaries
            val observedAt = replySummariesObservedAt
            val threadId = routePayload.cacheThreadId()
            return if (snapshot != null && observedAt != null && threadId != null) {
                dataSource.cacheReplyCountProjection(
                    threadId = threadId,
                    snapshot = snapshot,
                    observedAt = observedAt,
                    serverId = expectedProvenance.serverId,
                    principalId = expectedProvenance.principalId,
                    expectedProvenance = expectedProvenance,
                ) {
                    commitState(accepted)
                }
            } else {
                dataSource.withCurrentReplyCacheProvenanceForLocalSend(expectedProvenance) {
                    commitState(accepted)
                }
            }
        }
        suspend fun applyPatch() {
            val replyIdentities =
                repliesPageIdentity?.let { page -> patch.threadRepliesScopeIdentities(page, latest) }.orEmpty()
            val committed =
                if (replyIdentities.isEmpty()) {
                    commitSecondary(emptyMap())
                } else {
                    threadRepliesSyncHost.withCurrentAcceptedProjections(replyIdentities) { accepted ->
                        commitSecondary(accepted)
                    }
                }
            if (committed != true) {
                if (committed == null) {
                    dropForOwnerChange("commit")
                } else {
                    abortRebaseline()
                }
                return
            }
            committedPayload?.let { payload ->
                dataSource.cachePayload(
                    payload = payload,
                    ownerScopeId = expectedProvenance.threadPayloadOwnerScopeId.orEmpty(),
                    expectedProvenance = expectedProvenance,
                )
            }
            diagnosticsLogger?.invoke(
                "thread_secondary_refresh_result threadId=${routePayload.sourceThreadId.orEmpty()} " +
                    "emitted=$emitted messages=${patch.messages.size} durationMs=${startedAt.elapsedNow().inWholeMilliseconds}"
            )
        }
        // Apply the ready secondary timeline patch immediately instead of parking it behind
        // FirstContentReady (which waits for the ~300ms push-slide settle): the caller already
        // ensured renderable content is present, and holding reply summaries / saved badges until
        // post-slide causes a visible post-positioned row-height jump.
        applyPatch()
    }

    private fun RaftThreadScreenPayload.withSavedStatusProjectionOnlyFrom(
        enriched: RaftThreadScreenPayload,
        baseline: RaftThreadScreenPayload,
    ): RaftThreadScreenPayload {
        val enrichedById = enriched.messages.associateBy { it.id }
        val baselineById = baseline.messages.associateBy { it.id }
        var anyChanged = false
        val updatedMessages =
            messages.map { live ->
                val enrichedMsg = enrichedById[live.id] ?: return@map live
                val baselineMsg = baselineById[live.id]
                if (baselineMsg != null && live.isSaved != baselineMsg.isSaved) {
                    live
                } else if (live.isSaved == enrichedMsg.isSaved) {
                    live
                } else {
                    anyChanged = true
                    live.copy(isSaved = enrichedMsg.isSaved)
                }
            }
        val updatedOrigin =
            originMessage?.let { liveOrigin ->
                val enrichedOrigin = enriched.originMessage?.takeIf { it.id == liveOrigin.id }
                val baselineOrigin = baseline.originMessage?.takeIf { it.id == liveOrigin.id }
                when {
                    enrichedOrigin == null -> liveOrigin
                    baselineOrigin != null && liveOrigin.isSaved != baselineOrigin.isSaved -> liveOrigin
                    liveOrigin.isSaved == enrichedOrigin.isSaved -> liveOrigin
                    else -> {
                        anyChanged = true
                        liveOrigin.copy(isSaved = enrichedOrigin.isSaved)
                    }
                }
            }
        return if (!anyChanged) {
            this
        } else {
            copy(messages = updatedMessages, originMessage = updatedOrigin)
        }
    }

    /**
     * Load the current thread's members, with idempotency guards.
     *
     * Behaviour:
     * - No-op when the current source thread is missing.
     * - No-op when the bound status is [LoadMembersStatus.InFlight] for
     *   the current thread key (concurrent taps coalesce to one request).
     * - No-op when the bound status is [LoadMembersStatus.Loaded] for the
     *   current thread key, unless [force] is true.
     * - Resets to [LoadMembersStatus.Idle] when the bound key changes
     *   (switching threads) so a previous thread's "Loaded" verdict
     *   never leaks into the next thread.
     */
    suspend fun loadMembers(force: Boolean = false) {
        val membersStartedAt = TimeSource.Monotonic.markNow()
        val existing = storeState.value.payload
        val basePayload = existing
        val threadKey = existing.sourceThreadId.orEmpty()
        if (threadKey.isBlank()) return
        var skipReason: String? = null
        storeState.update { currentState ->
            skipReason = null
            val resetState =
                if (currentState.membersLoadKey != threadKey) {
                    // Switched threads: reset status so the previous verdict does not leak.
                    currentState.copy(
                        membersLoadKey = threadKey,
                        membersLoadStatus = LoadMembersStatus.Idle
                    )
                } else {
                    currentState
                }
            when {
                !force && resetState.membersLoadStatus == LoadMembersStatus.InFlight -> {
                    skipReason = "in_flight"
                    resetState
                }
                !force && resetState.membersLoadStatus == LoadMembersStatus.Loaded -> {
                    skipReason = "already_loaded"
                    resetState
                }
                else -> resetState.copy(membersLoadStatus = LoadMembersStatus.InFlight)
            }
        }
        skipReason?.let { reason ->
            diagnosticsLogger?.invoke(
                "thread_members_load_skip threadId=$threadKey reason=$reason"
            )
            return
        }
        diagnosticsLogger?.invoke(
            "thread_members_load_start threadId=$threadKey " +
                "existingMembers=${existing.members.size} existingCandidates=${existing.memberCandidates.size}"
        )
        when (val outcome = dataSource.enrichThreadMembers(existing)) {
            is SharedThreadDataSource.MembersEnrichOutcome.Updated -> {
                if (!routeStillCurrent(basePayload, "thread_members_load", "after_fetch")) {
                    return
                }
                reducePayloadPatch(cachePayload = true) { currentPayload ->
                    if (!routeStillCurrent(basePayload, "thread_members_load", "apply", currentPayload)) {
                        return@reducePayloadPatch currentPayload
                    }
                    currentPayload.withMembersPatchFrom(outcome.payload)
                }
                storeState.update { current ->
                    if (current.membersLoadKey == threadKey) {
                        current.copy(membersLoadStatus = LoadMembersStatus.Loaded)
                    } else {
                        current
                    }
                }
                diagnosticsLogger?.invoke(
                    "thread_members_load_result threadId=$threadKey " +
                        "result=changed members=${outcome.payload.members.size} " +
                        "candidates=${outcome.payload.memberCandidates.size} canAddMembers=${outcome.payload.canAddMembers} " +
                        "durationMs=${membersStartedAt.elapsedNow().inWholeMilliseconds}"
                )
            }
            is SharedThreadDataSource.MembersEnrichOutcome.Unchanged -> {
                if (!routeStillCurrent(basePayload, "thread_members_load", "after_fetch")) {
                    return
                }
                storeState.update { current ->
                    if (current.membersLoadKey == threadKey) {
                        current.copy(membersLoadStatus = LoadMembersStatus.Loaded)
                    } else {
                        current
                    }
                }
                diagnosticsLogger?.invoke(
                    "thread_members_load_result threadId=$threadKey " +
                        "result=unchanged members=${existing.members.size} candidates=${existing.memberCandidates.size} " +
                        "durationMs=${membersStartedAt.elapsedNow().inWholeMilliseconds}"
                )
            }
            is SharedThreadDataSource.MembersEnrichOutcome.Failed -> {
                if (!routeStillCurrent(basePayload, "thread_members_load", "after_fetch")) {
                    return
                }
                // Transient failure: keep status as Error so the next
                // modal open (or Refresh) can retry. Do not reduce payload.
                storeState.update { current ->
                    if (current.membersLoadKey == threadKey) {
                        current.copy(membersLoadStatus = LoadMembersStatus.Error)
                    } else {
                        current
                    }
                }
                diagnosticsLogger?.invoke(
                    "thread_members_load_result threadId=$threadKey " +
                        "result=failed reason=${outcome.reason} " +
                        "members=${existing.members.size} candidates=${existing.memberCandidates.size} " +
                        "durationMs=${membersStartedAt.elapsedNow().inWholeMilliseconds}"
                )
            }
        }
    }
}
